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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Layer 1 LAN / Hotspot / Wi-Fi Direct TCP Transport:
 * - Strictly enforces `activeConnections.size < MAX_CONNECTED_PEERS` (2) inside [startTcpServer]
 *   and [handleConnectedSocket], immediately closing any 3rd peer socket or unauthenticated socket.
 * - Broadcasts immediate sub-second UDP + NSD discovery beacons so two devices on the same Wi-Fi
 *   Hotspot auto-link in `<1 second` using their saved `sessionAuthToken`.
 */
class LanDiscoveryAndTcpTransport(
    private val context: Context,
    private val scope: CoroutineScope,
    private val localDeviceId: String,
    private val localDeviceName: String,
    private val localHandshakeProvider: (() -> ControlPacket.HandshakeHelloPacket)? = null,
    private val peerAuthVerifier: ((deviceId: String, sessionAuthToken: String) -> Boolean)? = null,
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

    @Volatile
    var isHubRole: Boolean = true

    @Volatile
    var isRunning: Boolean = false
        private set

    private data class PeerTcpConnection(
        @Volatile var peerId: String,
        val remoteIp: String,
        val socket: Socket,
        val writer: BufferedWriter,
        val readerJob: Job,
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
            readerJob.cancel()
            runCatching { writer.close() }
            runCatching { socket.close() }
        }
    }

    fun start(hubMode: Boolean = true) {
        isHubRole = hubMode
        if (isRunning) return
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
        activeConnections.values.forEach { it.close() }
        activeConnections.clear()
    }

    fun connectToHost(host: String, port: Int = TCP_CONTROL_PORT, expectedPeerId: String? = null) {
        if (host.isBlank() || isLocalAddress(host)) return
        if (expectedPeerId != null && activeConnections.containsKey(expectedPeerId)) return
        if (activeConnections.values.any { it.remoteIp == host }) return
        if (activeConnections.size >= MAX_CONNECTED_PEERS) {
            Log.w(TAG, "Rejecting outgoing TCP connect to $host: MAX_CONNECTED_PEERS ($MAX_CONNECTED_PEERS) reached")
            return
        }
        if (!connectingHosts.add(host)) return

        scope.launch {
            var rawSocket: Socket? = null
            try {
                if (activeConnections.size >= MAX_CONNECTED_PEERS || !isRunning) return@launch
                val socket = Socket()
                rawSocket = socket
                socket.tcpNoDelay = true
                socket.keepAlive = true
                socket.connect(InetSocketAddress(host, port), 3_000)
                if (!isRunning || activeConnections.size >= MAX_CONNECTED_PEERS) {
                    runCatching { socket.close() }
                    return@launch
                }
                handleConnectedSocket(socket, fallbackPeerId = expectedPeerId ?: "lan-$host")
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
            val conn = activeConnections[targetPeerId] ?: return false
            val sent = conn.sendLine(raw)
            if (!sent) removeConnection(targetPeerId)
            return sent
        }
        if (activeConnections.isEmpty()) return false
        var anySent = false
        activeConnections.forEach { (id, conn) ->
            if (conn.sendLine(raw)) {
                anySent = true
            } else {
                removeConnection(id)
            }
        }
        return anySent
    }

    fun connectedPeerIds(): Set<String> = activeConnections.keys.toSet()

    fun activeConnectionCount(): Int = activeConnections.size

    fun hasPeer(peerId: String): Boolean = activeConnections.containsKey(peerId)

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
                    val remoteIp = client.inetAddress?.hostAddress.orEmpty()
                    val alreadyConnectedIp = activeConnections.values.any { it.remoteIp == remoteIp }
                    if (!alreadyConnectedIp && activeConnections.size >= MAX_CONNECTED_PEERS) {
                        Log.w(TAG, "Closing 3rd peer TCP socket from $remoteIp: MAX_CONNECTED_PEERS ($MAX_CONNECTED_PEERS) enforced")
                        runCatching { client.close() }
                        continue
                    }
                    client.tcpNoDelay = true
                    client.keepAlive = true
                    handleConnectedSocket(client, fallbackPeerId = "lan-$remoteIp")
                }
            }.onFailure { e ->
                Log.w(TAG, "TCP server stopped: ${e.message}")
            }
        }
    }

    private fun handleConnectedSocket(socket: Socket, fallbackPeerId: String) {
        val remoteIp = socket.inetAddress?.hostAddress ?: fallbackPeerId
        val existingForIp = activeConnections.values.firstOrNull { it.remoteIp == remoteIp }
        if (existingForIp == null && activeConnections.size >= MAX_CONNECTED_PEERS) {
            runCatching { socket.close() }
            return
        }

        val initialKey = existingForIp?.peerId ?: fallbackPeerId
        val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, StandardCharsets.UTF_8))
        val reader = BufferedReader(InputStreamReader(socket.inputStream, StandardCharsets.UTF_8))

        localHandshakeProvider?.invoke()?.let { hello ->
            runCatching {
                writer.write(PacketCodec.encodePacket(hello))
                writer.newLine()
                writer.flush()
            }
        }

        lateinit var connRef: PeerTcpConnection
        val readerJob = scope.launch {
            var currentKey = initialKey
            try {
                // Require initial handshake or heartbeat within HANDSHAKE_AUTH_TIMEOUT_MS
                val firstLine = withTimeoutOrNull(HANDSHAKE_AUTH_TIMEOUT_MS) {
                    reader.readLine()
                }
                if (firstLine.isNullOrBlank()) {
                    Log.w(TAG, "Closing unauthenticated TCP socket from $remoteIp (handshake timeout)")
                    runCatching { socket.close() }
                    return@launch
                }
                currentKey = processIncomingLine(firstLine, currentKey, remoteIp, socket, connRef)
                if (socket.isClosed) return@launch

                while (isActive && !socket.isClosed) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    currentKey = processIncomingLine(line, currentKey, remoteIp, socket, connRef)
                    if (socket.isClosed) break
                }
            } catch (e: Exception) {
                Log.d(TAG, "TCP reader closed for $currentKey: ${e.message}")
            } finally {
                removeConnection(currentKey)
            }
        }

        val conn = PeerTcpConnection(
            peerId = initialKey,
            remoteIp = remoteIp,
            socket = socket,
            writer = writer,
            readerJob = readerJob
        )
        connRef = conn
        activeConnections.put(initialKey, conn)?.close()
    }

    private fun processIncomingLine(
        line: String,
        currentKey: String,
        remoteIp: String,
        socket: Socket,
        connRef: PeerTcpConnection
    ): String {
        val packet = runCatching { PacketCodec.decodePacket(line) }.getOrNull() ?: return currentKey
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
                removeConnection(currentKey)
                return currentKey
            }
            connRef.isAuthenticated = true
            if (canonicalId != currentKey) {
                if (!activeConnections.containsKey(canonicalId) &&
                    activeConnections.keys.count { it != currentKey } >= MAX_CONNECTED_PEERS
                ) {
                    runCatching { socket.close() }
                    removeConnection(currentKey)
                    return currentKey
                }
                rekeyTcpConnection(oldKey = currentKey, newKey = canonicalId, conn = connRef)
                updatedKey = canonicalId
            }
        } else if (!connRef.isAuthenticated) {
            Log.w(TAG, "Closing unauthenticated TCP socket from $remoteIp: first packet must authenticate with session token")
            runCatching { socket.close() }
            removeConnection(currentKey)
            return currentKey
        }

        onPacketReceived(updatedKey, packet, TransportType.LAN_MDNS)
        return updatedKey
    }

    private fun rekeyTcpConnection(oldKey: String, newKey: String, conn: PeerTcpConnection) {
        conn.peerId = newKey
        activeConnections.remove(oldKey)
        val displaced = activeConnections.put(newKey, conn)
        if (displaced != null && displaced !== conn) {
            displaced.close()
        }
    }

    private fun removeConnection(peerId: String) {
        val removed = activeConnections.remove(peerId)
        removed?.close()
        if (removed != null) {
            onPeerDisconnected(peerId, TransportType.LAN_MDNS)
        }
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

                    onPeerEndpointDiscovered(beacon.deviceId, remoteHost, beacon.tcpPort, TransportType.LAN_MDNS)
                    if (!activeConnections.containsKey(beacon.deviceId) &&
                        activeConnections.size < MAX_CONNECTED_PEERS
                    ) {
                        connectToHost(remoteHost, beacon.tcpPort, expectedPeerId = beacon.deviceId)
                    }
                }
            }
        }
    }

    private fun startUdpBeaconSender() {
        udpBeaconJob?.cancel()
        udpBeaconJob = scope.launch {
            // Immediate sub-second broadcasts so peers on the same Wi-Fi Hotspot auto-link in <1s
            while (isActive && isRunning) {
                broadcastDiscoveryBeaconOnce()
                val interval = if (activeConnections.isEmpty()) FAST_HOTSPOT_BEACON_MS else STEADY_BEACON_MS
                delay(interval)
            }
        }
    }

    fun broadcastDiscoveryBeaconOnce() {
        scope.launch {
            runCatching {
                val beacon = UdpDiscoveryBeacon(
                    deviceId = localDeviceId,
                    deviceName = localDeviceName,
                    tcpPort = TCP_CONTROL_PORT,
                    isHubRole = isHubRole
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
    }

    private fun registerNsdService() {
        val manager = nsdManager ?: return
        val info = NsdServiceInfo().apply {
            serviceName = "OmniSync-$localDeviceId"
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
                            val peerId = resolved.serviceName.removePrefix("OmniSync-")
                            onPeerEndpointDiscovered(peerId, host, resolved.port, TransportType.LAN_MDNS)
                            if (!activeConnections.containsKey(peerId) &&
                                activeConnections.size < MAX_CONNECTED_PEERS
                            ) {
                                connectToHost(host, resolved.port, expectedPeerId = peerId)
                            }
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
                .filter { it.isUp && !it.isLoopback }
                .flatMap { Collections.list(it.inetAddresses) }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
        }.getOrDefault(emptyList())
    }

    private fun getBroadcastAddresses(): List<String> {
        val set = mutableSetOf("255.255.255.255", "192.168.43.255", "192.168.49.255")
        runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces())
                .filter { it.isUp && !it.isLoopback }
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
        private const val STEADY_BEACON_MS = 2_500L
    }
}
