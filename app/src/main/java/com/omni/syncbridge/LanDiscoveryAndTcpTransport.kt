package com.omni.syncbridge

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class UdpDiscoveryBeacon(
    val magic: String = "OMNISYNC_V4",
    val deviceId: String,
    val deviceName: String,
    val tcpPort: Int = LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT,
    val isHubRole: Boolean = true,
    val topologyMode: TopologyMode = TopologyMode.SIMULTANEOUS,
    val timestampMs: Long = System.currentTimeMillis()
)

data class DiscoveredLanPeer(
    val deviceId: String,
    val deviceName: String,
    val host: String,
    val tcpPort: Int = LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT,
    val topologyMode: TopologyMode = TopologyMode.SIMULTANEOUS,
    val isHubRole: Boolean = true,
    val lastSeenEpochMs: Long = System.currentTimeMillis()
)

/**
 * Layer 1 LAN / Hotspot / Wi-Fi Direct TCP Transport:
 * - Role-filtered discovery (Receiver sees Hosts/Simultaneous; Host sees Receivers/Simultaneous).
 * - Quick Share / Mi Share style: NEVER auto-connects on UDP beacon or NSD discovery;
 *   publishes available peers in [discoveredLanPeers] for explicit 1-tap connect.
 * - Deterministic TCP tie-breaking keeps the exact same socket on both devices when dual-connecting.
 */
class LanDiscoveryAndTcpTransport(
    private val context: Context,
    private val scope: CoroutineScope,
    private val localDeviceId: String,
    private val localDeviceName: String,
    private val localHandshakeProvider: (() -> ControlPacket.HandshakeHelloPacket)? = null,
    private val peerAuthVerifier: ((deviceId: String, sessionAuthToken: String) -> Boolean)? = null,
    private val isLowBatteryGatedProvider: () -> Boolean = { false },
    private val onPeerEndpointDiscovered: (peerId: String, host: String, tcpPort: Int, transport: TransportType) -> Unit,
    private val onPacketReceived: (peerId: String, packet: ControlPacket, transport: TransportType) -> Unit,
    private val onPeerDisconnected: (peerId: String, transport: TransportType) -> Unit
) {
    private val nsdManager: NsdManager? =
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager: WifiManager? =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private var multicastLock: WifiManager.MulticastLock? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    private var tcpServerSocket: ServerSocket? = null
    private var udpSocket: DatagramSocket? = null

    private var tcpAcceptJob: Job? = null
    private var udpListenJob: Job? = null
    private var udpBeaconJob: Job? = null

    private val activeConnections = ConcurrentHashMap<String, PeerTcpConnection>()
    private val connectingHosts = ConcurrentHashMap.newKeySet<String>()
    private val discoveredLanMap = ConcurrentHashMap<String, DiscoveredLanPeer>()
    private val _discoveredLanPeers = MutableStateFlow<List<DiscoveredLanPeer>>(emptyList())
    val discoveredLanPeers: StateFlow<List<DiscoveredLanPeer>> = _discoveredLanPeers.asStateFlow()

    @Volatile
    var isHubRole: Boolean = true

    @Volatile
    var localTopologyMode: TopologyMode = TopologyMode.SIMULTANEOUS

    @Volatile
    var isRunning: Boolean = false
        private set

    @Volatile
    private var fastBeaconWindowUntilMs: Long = 0L

    private data class PeerTcpConnection(
        @Volatile var peerId: String,
        val remoteIp: String,
        val isInbound: Boolean,
        val socket: Socket,
        val writer: BufferedWriter,
        @Volatile var readerJob: Job? = null,
        @Volatile var isAuthenticated: Boolean = false
    ) {
        private val writeLock = Any()

        fun sendLine(line: String): Boolean {
            return runCatching {
                synchronized(writeLock) {
                    writer.write(line)
                    writer.newLine()
                    writer.flush()
                }
                true
            }.getOrDefault(false)
        }

        fun close() {
            readerJob?.cancel()
            runCatching { writer.close() }
            runCatching { socket.close() }
        }
    }

    fun start(hubMode: Boolean = true, topologyMode: TopologyMode = localTopologyMode) {
        isHubRole = hubMode
        localTopologyMode = topologyMode
        fastBeaconWindowUntilMs = System.currentTimeMillis() + FAST_BEACON_WINDOW_MS
        if (isRunning) {
            publishDiscoveredLanPeers()
            return
        }
        isRunning = true
        acquireMulticastLock()
        startTcpServer()
        startUdpListener()
        startUdpBeaconSender()
        registerNsdService()
        startNsdDiscovery()
    }

    fun stop() {
        isRunning = false
        unregisterNsdService()
        stopNsdDiscovery()
        releaseMulticastLock()

        tcpAcceptJob?.cancel()
        udpListenJob?.cancel()
        udpBeaconJob?.cancel()
        tcpAcceptJob = null
        udpListenJob = null
        udpBeaconJob = null

        runCatching { tcpServerSocket?.close() }
        runCatching { udpSocket?.close() }
        tcpServerSocket = null
        udpSocket = null

        connectingHosts.clear()
        discoveredLanMap.clear()
        _discoveredLanPeers.value = emptyList()
        activeConnections.values.forEach { it.close() }
        activeConnections.clear()
    }

    fun updateRoleFilter(hubMode: Boolean, topologyMode: TopologyMode) {
        isHubRole = hubMode
        localTopologyMode = topologyMode
        publishDiscoveredLanPeers()
    }

    private fun isRoleCompatible(remoteMode: TopologyMode): Boolean {
        return when (localTopologyMode) {
            TopologyMode.HOST -> remoteMode == TopologyMode.RECEIVER || remoteMode == TopologyMode.SIMULTANEOUS
            TopologyMode.RECEIVER -> remoteMode == TopologyMode.HOST || remoteMode == TopologyMode.SIMULTANEOUS
            TopologyMode.SIMULTANEOUS -> true
        }
    }

    private fun publishDiscoveredLanPeers() {
        val cutoff = System.currentTimeMillis() - LAN_DISCOVERY_STALE_MS
        discoveredLanMap.entries.removeIf { it.value.lastSeenEpochMs < cutoff }
        _discoveredLanPeers.value = discoveredLanMap.values
            .filter { peer ->
                isRoleCompatible(peer.topologyMode) &&
                    !activeConnections.containsKey(peer.deviceId)
            }
            .sortedBy { it.deviceName.lowercase() }
    }

    suspend fun tryFastConnectToHost(
        host: String,
        port: Int = TCP_CONTROL_PORT,
        expectedPeerId: String? = null,
        timeoutMs: Int = 450
    ): Boolean = withContext(Dispatchers.IO) {
        if (host.isBlank() || isLocalAddress(host)) return@withContext false
        if (expectedPeerId != null && activeConnections.containsKey(expectedPeerId)) return@withContext true
        if (activeConnections.values.any { it.remoteIp == host }) return@withContext true

        var rawSocket: Socket? = null
        try {
            val socket = Socket()
            rawSocket = socket
            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            handleConnectedSocket(socket, fallbackPeerId = expectedPeerId ?: "lan-$host", isInbound = false)
            rawSocket = null
            true
        } catch (_: Exception) {
            runCatching { rawSocket?.close() }
            false
        }
    }

    fun connectToHost(host: String, port: Int = TCP_CONTROL_PORT, expectedPeerId: String? = null) {
        if (host.isBlank() || isLocalAddress(host)) return
        if (expectedPeerId != null && activeConnections.containsKey(expectedPeerId)) return
        if (activeConnections.values.any { it.remoteIp == host }) return
        if (!connectingHosts.add(host)) return

        scope.launch {
            var rawSocket: Socket? = null
            try {
                if (!isRunning) return@launch
                val socket = Socket()
                rawSocket = socket
                socket.tcpNoDelay = true
                socket.keepAlive = true
                socket.connect(InetSocketAddress(host, port), 3_000)
                if (!isRunning) {
                    runCatching { socket.close() }
                    return@launch
                }
                handleConnectedSocket(socket, fallbackPeerId = expectedPeerId ?: "lan-$host", isInbound = false)
                rawSocket = null
            } catch (e: Exception) {
                Log.d(TAG, "TCP connect to $host:$port failed: ${e.message}")
            } finally {
                runCatching { rawSocket?.close() }
                connectingHosts.remove(host)
            }
        }
    }

    fun sendPacket(targetPeerId: String?, packet: ControlPacket): Boolean {
        val raw = PacketCodec.encodePacket(packet)
        if (targetPeerId != null) {
            val conn = activeConnections[targetPeerId]
                ?: activeConnections.values.firstOrNull {
                    it.peerId == targetPeerId || it.remoteIp == targetPeerId.removePrefix("lan-")
                }
                ?: (if (activeConnections.size == 1) activeConnections.values.firstOrNull() else null)
                ?: return false
            val sent = conn.sendLine(raw)
            if (!sent) removeConnection(conn.peerId, expectedConn = conn)
            return sent
        }
        if (activeConnections.isEmpty()) return false
        var anySent = false
        activeConnections.forEach { (id, conn) ->
            if (conn.sendLine(raw)) {
                anySent = true
            } else {
                removeConnection(id, expectedConn = conn)
            }
        }
        return anySent
    }

    fun connectedPeerIds(): Set<String> = activeConnections.keys.toSet()

    fun connectedRemoteIps(): Set<String> =
        activeConnections.values.mapNotNull { conn ->
            conn.remoteIp.takeIf { it.isNotBlank() && !it.startsWith("lan-") }
        }.toSet()

    fun activeConnectionCount(): Int = activeConnections.size

    fun hasPeer(peerId: String): Boolean = activeConnections.containsKey(peerId) ||
        activeConnections.values.any { it.peerId == peerId || it.remoteIp == peerId.removePrefix("lan-") }

    fun disconnectPeer(peerIdOrIp: String) {
        activeConnections.remove(peerIdOrIp)?.close()
        activeConnections.entries.removeIf { (_, conn) ->
            if (conn.remoteIp == peerIdOrIp || conn.peerId == peerIdOrIp) {
                conn.close()
                true
            } else {
                false
            }
        }
        publishDiscoveredLanPeers()
    }

    private fun startTcpServer() {
        tcpAcceptJob?.cancel()
        tcpAcceptJob = scope.launch {
            runCatching {
                val server = ServerSocket()
                server.reuseAddress = true
                server.bind(InetSocketAddress(TCP_CONTROL_PORT))
                tcpServerSocket = server
                while (isActive && isRunning) {
                    val client = server.accept()
                    client.tcpNoDelay = true
                    client.keepAlive = true
                    val remoteIp = client.inetAddress?.hostAddress.orEmpty()
                    handleConnectedSocket(client, fallbackPeerId = "lan-$remoteIp", isInbound = true)
                }
            }.onFailure { e ->
                Log.w(TAG, "TCP server stopped: ${e.message}")
            }
        }
    }

    private fun handleConnectedSocket(socket: Socket, fallbackPeerId: String, isInbound: Boolean) {
        val remoteIp = socket.inetAddress?.hostAddress ?: fallbackPeerId
        val existingForIp = activeConnections.values.firstOrNull { it.remoteIp == remoteIp && !it.socket.isClosed }
        if (existingForIp != null && existingForIp.isAuthenticated) {
            runCatching { socket.close() }
            return
        }
        val initialKey = existingForIp?.peerId ?: fallbackPeerId
        val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, StandardCharsets.UTF_8))
        val reader = BufferedReader(InputStreamReader(socket.inputStream, StandardCharsets.UTF_8))

        val conn = PeerTcpConnection(
            peerId = initialKey,
            remoteIp = remoteIp,
            isInbound = isInbound,
            socket = socket,
            writer = writer,
            readerJob = null
        )
        activeConnections.put(initialKey, conn)?.close()

        val readerJob = scope.launch {
            var currentKey = initialKey
            try {
                val firstLine = withTimeoutOrNull(HANDSHAKE_AUTH_TIMEOUT_MS) {
                    reader.readLine()
                }
                if (firstLine.isNullOrBlank()) {
                    Log.w(TAG, "Closing unauthenticated TCP socket from $remoteIp (handshake timeout)")
                    runCatching { socket.close() }
                    return@launch
                }
                currentKey = processIncomingLine(firstLine, currentKey, remoteIp, socket, conn)
                if (socket.isClosed) return@launch

                while (isActive && !socket.isClosed) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    currentKey = processIncomingLine(line, currentKey, remoteIp, socket, conn)
                    if (socket.isClosed) break
                }
            } catch (e: Exception) {
                Log.d(TAG, "TCP reader closed for $currentKey: ${e.message}")
            } finally {
                removeConnection(currentKey, expectedConn = conn)
            }
        }
        conn.readerJob = readerJob

        localHandshakeProvider?.invoke()?.let { hello ->
            conn.sendLine(PacketCodec.encodePacket(hello))
        }
    }

    private fun processIncomingLine(
        line: String,
        currentKey: String,
        remoteIp: String,
        socket: Socket,
        connRef: PeerTcpConnection
    ): String {
        val packet = runCatching { PacketCodec.decodePacket(line) }.getOrNull() ?: return currentKey
        if (packet is ControlPacket.UnknownControlPacket) return currentKey
        val canonicalId = when (packet) {
            is ControlPacket.HandshakeHelloPacket -> packet.deviceId
            is ControlPacket.HeartbeatPacket -> packet.state.deviceId
            else -> null
        }
        val token = when (packet) {
            is ControlPacket.HandshakeHelloPacket -> packet.capabilities.sessionAuthToken
            is ControlPacket.HeartbeatPacket -> packet.state.capabilities.sessionAuthToken
            else -> ""
        }

        var updatedKey = currentKey
        if (!canonicalId.isNullOrBlank()) {
            val allowed = peerAuthVerifier?.invoke(canonicalId, token) ?: true
            if (!allowed) {
                Log.w(TAG, "Closing unauthenticated TCP socket from $canonicalId ($remoteIp)")
                runCatching { socket.close() }
                removeConnection(currentKey, expectedConn = connRef)
                return currentKey
            }
            connRef.isAuthenticated = true
            if (canonicalId != currentKey) {
                rekeyTcpConnection(oldKey = currentKey, newKey = canonicalId, conn = connRef)
                updatedKey = canonicalId
            }
            if (remoteIp.isNotBlank() && !remoteIp.startsWith("lan-")) {
                onPeerEndpointDiscovered(canonicalId, remoteIp, TCP_CONTROL_PORT, TransportType.LAN_MDNS)
            }
            publishDiscoveredLanPeers()
        } else if (!connRef.isAuthenticated) {
            Log.w(TAG, "Closing unauthenticated TCP socket from $remoteIp: first packet must authenticate")
            runCatching { socket.close() }
            removeConnection(currentKey, expectedConn = connRef)
            return currentKey
        }

        onPacketReceived(updatedKey, packet, TransportType.LAN_MDNS)
        return updatedKey
    }

    private fun rekeyTcpConnection(oldKey: String, newKey: String, conn: PeerTcpConnection) {
        conn.peerId = newKey
        activeConnections.remove(oldKey, conn)
        val existing = activeConnections[newKey]
        if (existing != null && existing !== conn && !existing.socket.isClosed && existing.isAuthenticated) {
            // Both sides deterministically agree: the peer with smaller deviceId keeps its OUTBOUND socket;
            // the peer with larger deviceId keeps its INBOUND socket -> same physical TCP connection!
            val shouldKeepInbound = localDeviceId > newKey
            if (conn.isInbound != shouldKeepInbound) {
                conn.close()
                return
            }
        }
        val displaced = activeConnections.put(newKey, conn)
        if (displaced != null && displaced !== conn) {
            displaced.close()
        }
    }

    private fun removeConnection(peerId: String, expectedConn: PeerTcpConnection? = null) {
        if (expectedConn != null) {
            val removed = activeConnections.remove(peerId, expectedConn)
            if (!removed) return
            expectedConn.close()
        } else {
            val removed = activeConnections.remove(peerId) ?: return
            removed.close()
        }
        publishDiscoveredLanPeers()
        onPeerDisconnected(peerId, TransportType.LAN_MDNS)
    }

    private fun startUdpListener() {
        udpListenJob?.cancel()
        udpListenJob = scope.launch {
            runCatching {
                val socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(UDP_DISCOVERY_PORT))
                }
                udpSocket = socket
                val buf = ByteArray(2048)
                while (isActive && isRunning) {
                    val dgram = DatagramPacket(buf, buf.size)
                    socket.receive(dgram)
                    val remoteHost = dgram.address?.hostAddress ?: continue
                    if (isLocalAddress(remoteHost)) continue
                    val text = String(dgram.data, dgram.offset, dgram.length, StandardCharsets.UTF_8)
                    val beacon = runCatching {
                        PacketCodec.json.decodeFromString(UdpDiscoveryBeacon.serializer(), text)
                    }.getOrNull() ?: continue
                    if (beacon.deviceId == localDeviceId) continue

                    // Quick Share / Mi Share style: publish available peer (filtered by role) without auto-connecting!
                    discoveredLanMap[beacon.deviceId] = DiscoveredLanPeer(
                        deviceId = beacon.deviceId,
                        deviceName = beacon.deviceName.ifBlank { beacon.deviceId },
                        host = remoteHost,
                        tcpPort = beacon.tcpPort,
                        topologyMode = beacon.topologyMode,
                        isHubRole = beacon.isHubRole,
                        lastSeenEpochMs = System.currentTimeMillis()
                    )
                    publishDiscoveredLanPeers()
                }
            }
        }
    }

    private fun startUdpBeaconSender() {
        udpBeaconJob?.cancel()
        udpBeaconJob = scope.launch {
            while (isActive && isRunning) {
                sendUdpDiscoveryBeaconInternal()
                val now = System.currentTimeMillis()
                val interval = when {
                    activeConnections.isNotEmpty() -> STEADY_BEACON_MS
                    isLowBatteryGatedProvider() -> IDLE_BEACON_MS
                    now < fastBeaconWindowUntilMs -> FAST_HOTSPOT_BEACON_MS
                    else -> IDLE_BEACON_MS
                }
                delay(interval)
            }
        }
    }

    fun broadcastDiscoveryBeaconOnce() {
        fastBeaconWindowUntilMs = System.currentTimeMillis() + FAST_BEACON_WINDOW_MS
        scope.launch {
            sendUdpDiscoveryBeaconInternal()
        }
    }

    private fun sendUdpDiscoveryBeaconInternal() {
        runCatching {
            val beacon = UdpDiscoveryBeacon(
                deviceId = localDeviceId,
                deviceName = localDeviceName,
                tcpPort = TCP_CONTROL_PORT,
                isHubRole = isHubRole,
                topologyMode = localTopologyMode
            )
            val bytes = PacketCodec.json.encodeToString(UdpDiscoveryBeacon.serializer(), beacon)
                .toByteArray(StandardCharsets.UTF_8)
            val sock = udpSocket ?: DatagramSocket().apply { broadcast = true }
            getBroadcastAddresses().forEach { addr ->
                runCatching {
                    sock.send(DatagramPacket(bytes, bytes.size, InetSocketAddress(addr, UDP_DISCOVERY_PORT)))
                }
            }
            if (udpSocket == null) sock.close()
        }
    }

    private fun registerNsdService() {
        val manager = nsdManager ?: return
        val info = NsdServiceInfo().apply {
            serviceName = "OmniSync-$localDeviceId-${localTopologyMode.name.take(1)}"
            serviceType = NSD_SERVICE_TYPE
            port = TCP_CONTROL_PORT
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        registrationListener = listener
        runCatching { manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    private fun unregisterNsdService() {
        val listener = registrationListener ?: return
        registrationListener = null
        runCatching { nsdManager?.unregisterService(listener) }
    }

    private fun startNsdDiscovery() {
        val manager = nsdManager ?: return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit
            override fun onServiceFound(service: NsdServiceInfo) {
                if (!service.serviceType.contains("_omnisync")) return
                if (service.serviceName.contains(localDeviceId)) return
                @Suppress("DEPRECATION")
                runCatching {
                    manager.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val host = resolved.host?.hostAddress ?: return
                            if (isLocalAddress(host)) return
                            val rawName = resolved.serviceName.removePrefix("OmniSync-")
                            val parts = rawName.split("-")
                            val roleTag = parts.lastOrNull()
                            val parsedMode = when (roleTag) {
                                "H" -> TopologyMode.HOST
                                "R" -> TopologyMode.RECEIVER
                                "S" -> TopologyMode.SIMULTANEOUS
                                else -> TopologyMode.SIMULTANEOUS
                            }
                            val peerId = if (roleTag in listOf("H", "R", "S") && parts.size >= 2) {
                                parts.dropLast(1).joinToString("-")
                            } else {
                                rawName
                            }
                            discoveredLanMap.putIfAbsent(
                                peerId,
                                DiscoveredLanPeer(
                                    deviceId = peerId,
                                    deviceName = peerId,
                                    host = host,
                                    tcpPort = resolved.port,
                                    topologyMode = parsedMode,
                                    isHubRole = parsedMode != TopologyMode.RECEIVER,
                                    lastSeenEpochMs = System.currentTimeMillis()
                                )
                            )
                            publishDiscoveredLanPeers()
                        }
                    })
                }
            }
            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        discoveryListener = listener
        runCatching { manager.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    private fun stopNsdDiscovery() {
        val listener = discoveryListener ?: return
        discoveryListener = null
        runCatching { nsdManager?.stopServiceDiscovery(listener) }
    }

    private fun acquireMulticastLock() {
        runCatching {
            val lock = wifiManager?.createMulticastLock("OmniSyncMulticastLock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
            multicastLock = lock
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
            multicastLock = null
        }
    }

    fun getPrimaryLocalIpv4(): String? = getLocalIpv4Addresses().firstOrNull()

    private fun isLocalAddress(host: String): Boolean {
        return host == "127.0.0.1" || getLocalIpv4Addresses().contains(host)
    }

    private fun getLocalIpv4Addresses(): List<String> {
        return runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces())
                .filter { ni ->
                    if (!ni.isUp || ni.isLoopback) return@filter false
                    val name = ni.name.lowercase()
                    !name.startsWith("tun") &&
                        !name.startsWith("tap") &&
                        !name.startsWith("ppp") &&
                        !name.startsWith("rmnet") &&
                        !name.startsWith("ccmni") &&
                        !name.startsWith("dummy")
                }
                .sortedByDescending { ni ->
                    val name = ni.name.lowercase()
                    when {
                        name.startsWith("p2p") -> 4
                        name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("wlan1") -> 3
                        name.startsWith("wlan") -> 2
                        name.startsWith("eth") || name.startsWith("rndis") -> 1
                        else -> 0
                    }
                }
                .flatMap { Collections.list(it.inetAddresses) }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
                .filter { !it.startsWith("10.215.173.") }
        }.getOrDefault(emptyList())
    }

    private fun getBroadcastAddresses(): List<String> {
        val set = mutableSetOf("255.255.255.255", "192.168.43.255", "192.168.49.255")
        runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces())
                .filter { ni ->
                    val name = ni.name.lowercase()
                    ni.isUp && !ni.isLoopback && !name.startsWith("tun") && !name.startsWith("rmnet") && !name.startsWith("ccmni")
                }
                .flatMap { it.interfaceAddresses }
                .mapNotNull { it.broadcast?.hostAddress }
                .forEach { set.add(it) }
        }
        return set.toList()
    }

    companion object {
        private const val TAG = "LanTcpTransport"
        const val TCP_CONTROL_PORT = 45455
        const val UDP_DISCOVERY_PORT = 45454
        const val NSD_SERVICE_TYPE = "_omnisync._tcp."
        const val HANDSHAKE_AUTH_TIMEOUT_MS = 4_000L
        private const val FAST_HOTSPOT_BEACON_MS = 650L
        private const val FAST_BEACON_WINDOW_MS = 20_000L
        private const val STEADY_BEACON_MS = 10_000L
        private const val IDLE_BEACON_MS = 25_000L
        private const val LAN_DISCOVERY_STALE_MS = 45_000L
    }
}
