package com.omni.syncbridge

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Parcelable
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class BtDeviceClassIcon {
    PHONE,
    TABLET,
    AUDIO
}

enum class BtConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED
}

data class DiscoveredBtDevice(
    val name: String,
    val macAddress: String,
    val rssi: Int = -65,
    val deviceClass: BtDeviceClassIcon = BtDeviceClassIcon.PHONE,
    val connectionStatus: BtConnectionStatus = BtConnectionStatus.DISCONNECTED,
    val isPaired: Boolean = false,
    val supportsSyncBridgeUuid: Boolean = false
) {
    val btSignalPercent: Int
        get() = computeBtSignalPercent(rssi)
}

/**
 * Layer 3 Transport: Dedicated Bluetooth Classic RFCOMM Management Module.
 *
 * - Enforces [MAX_CONNECTED_PEERS] (maximum 2 connected companion peers simultaneously).
 * - Exposes [discoveredDevices] StateFlow with device class icons (Phone / Tablet / Audio),
 *   live RSSI percentage, and connection status (Disconnected / Connecting / Connected).
 * - Prevents aggressive RFCOMM connection attempts to Bluetooth headphones, speakers, or watches
 *   by validating [BluetoothClass.Device.Major] (`PHONE` or `COMPUTER`) or SDP UUIDs
 *   ([CONTROL_UUID] / [AUDIO_UUID]) via `fetchUuidsWithSdp()`, unless explicitly selected by the user.
 * - Enforces runtime permission checks for `BLUETOOTH_SCAN` and `BLUETOOTH_CONNECT`.
 * - Exchanges [ControlPacket.HandshakeHelloPacket] immediately on socket connect to deduplicate
 *   peer identity and supports sending [ControlPacket.HotspotWakeCommand] over Bluetooth.
 */
@SuppressLint("MissingPermission")
class BluetoothRfcommTransport(
    private val context: Context,
    private val scope: CoroutineScope,
    private val localHandshakeProvider: (() -> ControlPacket.HandshakeHelloPacket)? = null,
    private val signalMonitor: HeartbeatAndSignalMonitor? = null,
    private val onPacketReceived: (peerKey: String, btAddress: String, btName: String?, packet: ControlPacket) -> Unit,
    private val onAudioStreamConnected: (peerKey: String, input: InputStream, output: OutputStream) -> Unit,
    private val onPeerDisconnected: (peerKey: String) -> Unit,
    private val onBluetoothStateChanged: (enabled: Boolean) -> Unit
) {
    private val bluetoothManager: BluetoothManager? =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter

    private var controlAcceptJob: Job? = null
    private var audioAcceptJob: Job? = null

    private var controlServerSocket: BluetoothServerSocket? = null
    private var audioServerSocket: BluetoothServerSocket? = null

    private val controlSessions = ConcurrentHashMap<String, BtControlSession>()
    private val audioSockets = ConcurrentHashMap<String, BluetoothSocket>()
    private val macToPeerKey = ConcurrentHashMap<String, String>()
    private val peerKeyToMac = ConcurrentHashMap<String, String>()
    private val manuallySelectedMacs = ConcurrentHashMap.newKeySet<String>()
    private val sdpRequestedMacs = ConcurrentHashMap.newKeySet<String>()

    private val discoveredMap = ConcurrentHashMap<String, DiscoveredBtDevice>()
    private val _discoveredDevices = MutableStateFlow<List<DiscoveredBtDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<DiscoveredBtDevice>> = _discoveredDevices.asStateFlow()

    @Volatile
    private var receiverRegistered = false

    @Volatile
    var isRunning: Boolean = false
        private set

    private data class BtControlSession(
        @Volatile var peerKey: String,
        val macAddress: String,
        val deviceName: String?,
        val socket: BluetoothSocket,
        val writer: BufferedWriter,
        val readerJob: Job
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
            runCatching { readerJob.cancel() }
            runCatching { socket.close() }
        }
    }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    when (state) {
                        BluetoothAdapter.STATE_ON -> {
                            onBluetoothStateChanged(true)
                            if (isRunning) {
                                refreshPairedDevicesInList()
                                startAcceptLoops()
                            }
                        }
                        BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                            onBluetoothStateChanged(false)
                            closeAllServers()
                        }
                    }
                }

                BluetoothDevice.ACTION_FOUND -> {
                    if (!hasConnectPermission()) return
                    val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, (-65).toShort()).toInt()
                    if (device != null) {
                        upsertDiscoveredBtDevice(device, rssi = rssi)
                    }
                }

                BluetoothDevice.ACTION_UUID -> {
                    if (!hasConnectPermission()) return
                    val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    val parcelUuids: Array<out Parcelable>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID, Parcelable::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID)
                    }
                    if (device != null) {
                        val hasBridgeUuid = parcelUuids?.any {
                            val str = it.toString()
                            str.equals(CONTROL_UUID.toString(), ignoreCase = true) ||
                                str.equals(AUDIO_UUID.toString(), ignoreCase = true)
                        } == true
                        val existing = discoveredMap[device.address]
                        upsertDiscoveredBtDevice(
                            device = device,
                            rssi = existing?.rssi ?: -65,
                            forceSupportsUuid = hasBridgeUuid
                        )
                        if (hasBridgeUuid &&
                            device.bondState == BluetoothDevice.BOND_BONDED &&
                            !hasMacConnected(device.address) &&
                            controlSessions.size < MAX_CONNECTED_PEERS
                        ) {
                            openRfcommSocketsToDevice(device, manualSelection = false)
                        }
                    }
                }
            }
        }
    }

    fun start() {
        isRunning = true
        registerStateReceiver()
        refreshPairedDevicesInList()
        if (isBluetoothEnabled() && hasConnectPermission()) {
            startAcceptLoops()
        }
    }

    fun stop() {
        isRunning = false
        stopDiscoveryScan()
        unregisterStateReceiver()
        closeAllServers()
        controlSessions.values.forEach { it.close() }
        controlSessions.clear()
        audioSockets.values.forEach { runCatching { it.close() } }
        audioSockets.clear()
        macToPeerKey.clear()
        peerKeyToMac.clear()
        discoveredMap.keys.forEach { mac ->
            discoveredMap.computeIfPresent(mac) { _, entry ->
                entry.copy(connectionStatus = BtConnectionStatus.DISCONNECTED)
            }
        }
        publishDiscoveredList()
    }

    fun isBluetoothEnabled(): Boolean = bluetoothAdapter?.isEnabled == true

    fun getLocalMacAddressOrFallback(): String {
        val raw = runCatching { bluetoothAdapter?.address }.getOrNull()
        return if (!raw.isNullOrBlank() && raw != "02:00:00:00:00:00") {
            raw.uppercase()
        } else {
            ""
        }
    }

    fun getPeerBtSignalPercent(peerKeyOrMac: String): Int {
        val normalized = peerKeyOrMac.trim()
        val directPct = signalMonitor?.getPeerBtSignalPercent(normalized) ?: 0
        if (directPct > 0) return directPct
        val mac = peerKeyToMac[normalized] ?: controlSessions[normalized]?.macAddress
        return signalMonitor?.getPeerBtSignalPercent(mac) ?: 0
    }

    fun getPeerMacAddress(peerKey: String): String? {
        return peerKeyToMac[peerKey] ?: controlSessions[peerKey]?.macAddress
    }

    fun getPeerDeviceName(peerKey: String): String? {
        val mac = getPeerMacAddress(peerKey)
        return controlSessions[peerKey]?.deviceName ?: mac?.let { discoveredMap[it]?.name }
    }

    fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_ADMIN
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    /**
     * Starts an active Bluetooth inquiry scan (`startDiscovery()`) after verifying
     * `BLUETOOTH_SCAN` and `BLUETOOTH_CONNECT` permissions, populating [discoveredDevices]
     * without blindly opening RFCOMM sockets on audio/wearable devices.
     */
    fun startDiscoveryScan(): Boolean {
        val adapter = bluetoothAdapter ?: return false
        if (!adapter.isEnabled || !hasScanPermission() || !hasConnectPermission()) return false
        refreshPairedDevicesInList()
        return runCatching {
            if (adapter.isDiscovering) {
                adapter.cancelDiscovery()
            }
            adapter.startDiscovery()
        }.getOrDefault(false)
    }

    /**
     * Stops any ongoing Bluetooth inquiry scan (`cancelDiscovery()`).
     */
    fun stopDiscoveryScan() {
        val adapter = bluetoothAdapter ?: return
        if (!hasScanPermission()) return
        runCatching {
            if (adapter.isDiscovering) {
                adapter.cancelDiscovery()
            }
        }
    }

    /**
     * Connects to a specific Bluetooth peer by MAC address (`AA:BB:CC:DD:EE:FF`).
     * Marks the device as manually selected by the user and opens the Control & Audio RFCOMM sockets.
     */
    fun connectToDevice(macAddress: String) {
        val normalizedMac = macAddress.trim().uppercase()
        if (normalizedMac.isBlank() || !isBluetoothEnabled() || !hasConnectPermission()) return
        if (!hasMacConnected(normalizedMac) && controlSessions.size >= MAX_CONNECTED_PEERS) {
            Log.w(TAG, "Rejecting BT connect to $normalizedMac: MAX_CONNECTED_PEERS ($MAX_CONNECTED_PEERS) reached")
            return
        }
        val adapter = bluetoothAdapter ?: return
        val device = runCatching { adapter.getRemoteDevice(normalizedMac) }.getOrNull() ?: return
        manuallySelectedMacs.add(normalizedMac)
        stopDiscoveryScan()
        openRfcommSocketsToDevice(device, manualSelection = true)
    }

    /**
     * Disconnects active Control and Audio RFCOMM sockets for a specific MAC address or peerId.
     */
    fun disconnectDevice(macAddress: String) {
        val normalized = macAddress.trim().uppercase()
        val peerKey = macToPeerKey.remove(normalized) ?: peerKeyToMac.entries
            .firstOrNull { it.key.equals(macAddress, ignoreCase = true) || it.value.equals(normalized, ignoreCase = true) }
            ?.key
            ?: "bt-$normalized"

        peerKeyToMac.remove(peerKey)
        manuallySelectedMacs.remove(normalized)

        controlSessions.remove(peerKey)?.close()
        controlSessions.entries.removeIf { (_, session) ->
            if (session.macAddress.equals(normalized, ignoreCase = true)) {
                session.close()
                true
            } else {
                false
            }
        }
        audioSockets.remove(peerKey)?.let { runCatching { it.close() } }
        audioSockets.remove("bt-$normalized")?.let { runCatching { it.close() } }

        updateDeviceConnectionStatus(normalized, BtConnectionStatus.DISCONNECTED)
        onPeerDisconnected(peerKey)
    }

    /**
     * Connects only to bonded Phone / Tablet / Computer peers (never headphones, speakers, or watches),
     * respecting [MAX_CONNECTED_PEERS].
     */
    fun connectToPairedDevices() {
        if (!isBluetoothEnabled() || !hasConnectPermission()) return
        val bonded = runCatching { bluetoothAdapter?.bondedDevices.orEmpty() }.getOrDefault(emptySet())
        bonded.forEach { device ->
            upsertDiscoveredBtDevice(device, rssi = -55)
            if (controlSessions.size < MAX_CONNECTED_PEERS &&
                isEligibleBondPeer(device) &&
                !hasMacConnected(device.address)
            ) {
                openRfcommSocketsToDevice(device, manualSelection = false)
            }
        }
    }

    /**
     * Fundamental Bluetooth-to-Hotspot Bridge:
     * Sends a [ControlPacket.HotspotWakeCommand] over the connected Bluetooth RFCOMM control link
     * to turn on the remote device's Wi-Fi Hotspot (or return active hotspot credentials).
     */
    fun sendHotspotWake(
        targetPeerKey: String? = null,
        enableHotspot: Boolean = true,
        preferredBand: HotspotBand = HotspotBand.BAND_5GHZ,
        preferredSsid: String? = null,
        preferredPassphrase: String? = null,
        targetIp: String? = null
    ): Boolean {
        val packet = ControlPacket.HotspotWakeCommand(
            enableHotspot = enableHotspot,
            preferredBand = preferredBand,
            preferredSsid = preferredSsid,
            preferredPassphrase = preferredPassphrase,
            targetIp = targetIp
        )
        return sendPacket(targetPeerKey = targetPeerKey, packet = packet)
    }

    fun sendPacket(targetPeerKey: String?, packet: ControlPacket): Boolean {
        val raw = PacketCodec.encodePacket(packet)
        if (targetPeerKey != null) {
            val session = controlSessions[targetPeerKey]
                ?: macToPeerKey[targetPeerKey.uppercase()]?.let { controlSessions[it] }
                ?: return false
            val ok = session.sendLine(raw)
            if (!ok) removeControlSession(session.peerKey)
            return ok
        }
        if (controlSessions.isEmpty()) return false
        var sentAny = false
        controlSessions.values.toList().forEach { session ->
            if (session.sendLine(raw)) {
                sentAny = true
            } else {
                removeControlSession(session.peerKey)
            }
        }
        return sentAny
    }

    fun connectedControlPeers(): Set<String> = controlSessions.keys.toSet()

    fun hasPeer(peerKey: String): Boolean {
        if (controlSessions.containsKey(peerKey)) return true
        val mapped = macToPeerKey[peerKey.uppercase()]
        return mapped != null && controlSessions.containsKey(mapped)
    }

    private fun hasMacConnected(macAddress: String): Boolean {
        val normalized = macAddress.uppercase()
        val peerKey = macToPeerKey[normalized]
        if (peerKey != null && controlSessions.containsKey(peerKey)) return true
        return controlSessions.values.any { it.macAddress.equals(normalized, ignoreCase = true) }
    }

    private fun isEligibleBondPeer(device: BluetoothDevice): Boolean {
        val btClass = runCatching { device.bluetoothClass }.getOrNull()
        val major = btClass?.majorDeviceClass
        val cachedUuids = runCatching { device.uuids?.mapNotNull { it.uuid } }.getOrNull()

        if (isRfcommEligiblePeer(
                majorClass = major,
                sdpUuids = cachedUuids,
                manuallySelected = manuallySelectedMacs.contains(device.address.uppercase())
            )
        ) {
            return true
        }

        // If device class is uncategorized and SDP UUIDs are not cached yet, query SDP asynchronously
        if (major == BluetoothClass.Device.Major.UNCATEGORIZED &&
            cachedUuids.isNullOrEmpty() &&
            sdpRequestedMacs.add(device.address.uppercase())
        ) {
            runCatching { device.fetchUuidsWithSdp() }
        }
        return false
    }

    private fun openRfcommSocketsToDevice(device: BluetoothDevice, manualSelection: Boolean) {
        val mac = device.address.uppercase()
        if (!manualSelection && !isEligibleBondPeer(device)) {
            return
        }
        if (hasMacConnected(mac)) return
        if (controlSessions.size >= MAX_CONNECTED_PEERS) {
            Log.w(TAG, "Skipping RFCOMM connect to $mac: MAX_CONNECTED_PEERS ($MAX_CONNECTED_PEERS) reached")
            return
        }

        updateDeviceConnectionStatus(mac, BtConnectionStatus.CONNECTING)
        val initialPeerKey = macToPeerKey[mac] ?: "bt-$mac"

        scope.launch {
            runCatching {
                stopDiscoveryScan()
                val ctrlSocket = device.createInsecureRfcommSocketToServiceRecord(CONTROL_UUID)
                ctrlSocket.connect()
                handleControlSocket(ctrlSocket, fallbackKey = initialPeerKey)
            }.onFailure { e ->
                Log.d(TAG, "BT Control connect failed for $mac: ${e.message}")
                if (!hasMacConnected(mac)) {
                    updateDeviceConnectionStatus(mac, BtConnectionStatus.DISCONNECTED)
                }
            }

            val resolvedPeerKey = macToPeerKey[mac] ?: initialPeerKey
            if (!audioSockets.containsKey(resolvedPeerKey)) {
                runCatching {
                    val audioSocket = device.createInsecureRfcommSocketToServiceRecord(AUDIO_UUID)
                    audioSocket.connect()
                    handleAudioSocket(audioSocket, fallbackKey = resolvedPeerKey)
                }.onFailure { e ->
                    Log.d(TAG, "BT Audio connect skipped for $mac: ${e.message}")
                }
            }
        }
    }

    private fun startAcceptLoops() {
        if (controlAcceptJob?.isActive != true) {
            controlAcceptJob = scope.launch {
                while (isActive && isRunning && isBluetoothEnabled() && hasConnectPermission()) {
                    try {
                        val server = bluetoothAdapter?.listenUsingInsecureRfcommWithServiceRecord(
                            SERVICE_NAME_CONTROL,
                            CONTROL_UUID
                        ) ?: break
                        controlServerSocket = server
                        while (isActive && isRunning) {
                            val socket = server.accept() ?: break
                            handleControlSocket(socket, fallbackKey = null)
                        }
                    } catch (e: Exception) {
                        Log.d(TAG, "BT Control accept loop interrupted: ${e.message}")
                        kotlinx.coroutines.delay(2_000L)
                    }
                }
            }
        }

        if (audioAcceptJob?.isActive != true) {
            audioAcceptJob = scope.launch {
                while (isActive && isRunning && isBluetoothEnabled() && hasConnectPermission()) {
                    try {
                        val server = bluetoothAdapter?.listenUsingInsecureRfcommWithServiceRecord(
                            SERVICE_NAME_AUDIO,
                            AUDIO_UUID
                        ) ?: break
                        audioServerSocket = server
                        while (isActive && isRunning) {
                            val socket = server.accept() ?: break
                            handleAudioSocket(socket, fallbackKey = null)
                        }
                    } catch (e: Exception) {
                        Log.d(TAG, "BT Audio accept loop interrupted: ${e.message}")
                        kotlinx.coroutines.delay(2_000L)
                    }
                }
            }
        }
    }

    private fun handleControlSocket(socket: BluetoothSocket, fallbackKey: String?) {
        val remoteDevice = socket.remoteDevice
        val mac = (remoteDevice?.address ?: "UNKNOWN").uppercase()
        if (!hasMacConnected(mac) && controlSessions.size >= MAX_CONNECTED_PEERS) {
            Log.w(TAG, "Rejecting incoming BT control socket from $mac: MAX_CONNECTED_PEERS ($MAX_CONNECTED_PEERS) reached")
            runCatching { socket.close() }
            return
        }

        val btName = runCatching { remoteDevice?.name }.getOrNull()
        val initialKey = macToPeerKey[mac] ?: fallbackKey ?: "bt-$mac"

        if (remoteDevice != null) {
            upsertDiscoveredBtDevice(remoteDevice, rssi = discoveredMap[mac]?.rssi ?: -50)
        }
        updateDeviceConnectionStatus(mac, BtConnectionStatus.CONNECTED)

        val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, StandardCharsets.UTF_8))
        val reader = BufferedReader(InputStreamReader(socket.inputStream, StandardCharsets.UTF_8))

        // Immediately send our canonical HandshakeHelloPacket and an initial 512-byte timed probe burst
        localHandshakeProvider?.invoke()?.let { hello ->
            runCatching {
                writer.write(PacketCodec.encodePacket(hello))
                writer.newLine()
                writer.flush()
            }
        }
        signalMonitor?.createTimedBurstPing()?.let { initialBurst ->
            runCatching {
                writer.write(PacketCodec.encodePacket(initialBurst))
                writer.newLine()
                writer.flush()
            }
        }

        lateinit var sessionRef: BtControlSession
        val readerJob = scope.launch {
            var currentKey = initialKey
            try {
                while (isActive && socket.isConnected) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    val packet = runCatching { PacketCodec.decodePacket(line) }.getOrNull() ?: continue

                    val canonicalId = when (packet) {
                        is ControlPacket.HandshakeHelloPacket -> packet.deviceId
                        is ControlPacket.HeartbeatPacket -> packet.state.deviceId
                        else -> null
                    }
                    if (!canonicalId.isNullOrBlank() && canonicalId != currentKey) {
                        rekeySession(oldKey = currentKey, newKey = canonicalId, macAddress = mac, session = sessionRef)
                        currentKey = canonicalId
                    }

                    onPacketReceived(currentKey, mac, btName, packet)
                }
            } catch (e: Exception) {
                Log.d(TAG, "BT Control socket closed for $currentKey ($mac): ${e.message}")
            } finally {
                removeControlSession(currentKey, mac)
            }
        }

        val session = BtControlSession(
            peerKey = initialKey,
            macAddress = mac,
            deviceName = btName,
            socket = socket,
            writer = writer,
            readerJob = readerJob
        )
        sessionRef = session
        macToPeerKey[mac] = initialKey
        peerKeyToMac[initialKey] = mac
        controlSessions.put(initialKey, session)?.close()
    }

    private fun rekeySession(
        oldKey: String,
        newKey: String,
        macAddress: String,
        session: BtControlSession
    ) {
        session.peerKey = newKey
        controlSessions.remove(oldKey)
        val displaced = controlSessions.put(newKey, session)
        if (displaced != null && displaced !== session) {
            displaced.close()
        }
        peerKeyToMac.remove(oldKey)
        peerKeyToMac[newKey] = macAddress
        macToPeerKey[macAddress] = newKey
        signalMonitor?.bindPeerAlias(newKey, macAddress)

        audioSockets.remove(oldKey)?.let { audioSock ->
            audioSockets[newKey] = audioSock
        }
    }

    private fun handleAudioSocket(socket: BluetoothSocket, fallbackKey: String?) {
        val mac = (socket.remoteDevice?.address ?: "UNKNOWN").uppercase()
        val peerKey = macToPeerKey[mac] ?: fallbackKey ?: "bt-$mac"
        audioSockets.put(peerKey, socket)?.let { runCatching { it.close() } }
        runCatching {
            onAudioStreamConnected(peerKey, socket.inputStream, socket.outputStream)
        }.onFailure {
            audioSockets.remove(peerKey)
            runCatching { socket.close() }
        }
    }

    private fun removeControlSession(peerKey: String, macAddress: String? = null) {
        val removed = controlSessions.remove(peerKey)
        removed?.close()
        val mac = (macAddress ?: removed?.macAddress ?: peerKeyToMac.remove(peerKey))?.uppercase()
        if (mac != null) {
            macToPeerKey.remove(mac, peerKey)
            updateDeviceConnectionStatus(mac, BtConnectionStatus.DISCONNECTED)
            signalMonitor?.clearPeerMetrics(mac)
        }
        signalMonitor?.clearPeerMetrics(peerKey)
        audioSockets.remove(peerKey)?.let { runCatching { it.close() } }
        onPeerDisconnected(peerKey)
    }

    private fun upsertDiscoveredBtDevice(
        device: BluetoothDevice,
        rssi: Int,
        forceSupportsUuid: Boolean = false
    ) {
        val mac = device.address?.uppercase() ?: return
        val name = runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: mac
        val btClass = runCatching { device.bluetoothClass }.getOrNull()
        val iconType = classifyBtDevice(
            majorClass = btClass?.majorDeviceClass,
            deviceClass = btClass?.deviceClass
        )
        val hasUuid = forceSupportsUuid || runCatching {
            device.uuids?.any { it.uuid == CONTROL_UUID || it.uuid == AUDIO_UUID } == true
        }.getOrDefault(false)
        val currentStatus = when {
            hasMacConnected(mac) -> BtConnectionStatus.CONNECTED
            discoveredMap[mac]?.connectionStatus == BtConnectionStatus.CONNECTING -> BtConnectionStatus.CONNECTING
            else -> BtConnectionStatus.DISCONNECTED
        }
        val isPaired = runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)

        discoveredMap[mac] = DiscoveredBtDevice(
            name = name,
            macAddress = mac,
            rssi = rssi,
            deviceClass = iconType,
            connectionStatus = currentStatus,
            isPaired = isPaired,
            supportsSyncBridgeUuid = hasUuid
        )
        publishDiscoveredList()
    }

    private fun updateDeviceConnectionStatus(macAddress: String, status: BtConnectionStatus) {
        val normalized = macAddress.uppercase()
        discoveredMap.computeIfPresent(normalized) { _, current ->
            current.copy(connectionStatus = status)
        }
        publishDiscoveredList()
    }

    private fun refreshPairedDevicesInList() {
        if (!hasConnectPermission()) return
        val bonded = runCatching { bluetoothAdapter?.bondedDevices.orEmpty() }.getOrDefault(emptySet())
        bonded.forEach { device ->
            upsertDiscoveredBtDevice(device, rssi = discoveredMap[device.address.uppercase()]?.rssi ?: -55)
        }
    }

    private fun publishDiscoveredList() {
        _discoveredDevices.value = discoveredMap.values
            .sortedWith(
                compareByDescending<DiscoveredBtDevice> { it.connectionStatus == BtConnectionStatus.CONNECTED }
                    .thenByDescending { it.isPaired }
                    .thenBy { it.deviceClass == BtDeviceClassIcon.AUDIO }
                    .thenBy { it.name }
            )
    }

    private fun closeAllServers() {
        controlAcceptJob?.cancel()
        audioAcceptJob?.cancel()
        controlAcceptJob = null
        audioAcceptJob = null
        runCatching { controlServerSocket?.close() }
        runCatching { audioServerSocket?.close() }
        controlServerSocket = null
        audioServerSocket = null
    }

    private fun registerStateReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothDevice.ACTION_UUID)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(btReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(btReceiver, filter)
        }
        receiverRegistered = true
    }

    private fun unregisterStateReceiver() {
        if (!receiverRegistered) return
        runCatching { context.unregisterReceiver(btReceiver) }
        receiverRegistered = false
    }

    companion object {
        private const val TAG = "BtRfcommTransport"
        private const val SERVICE_NAME_CONTROL = "OmniSyncBridgeControl"
        private const val SERVICE_NAME_AUDIO = "OmniSyncBridgeAudio"

        val CONTROL_UUID: UUID = UUID.fromString("8c6e4b20-7f1a-4b1e-9d2a-010203040501")
        val AUDIO_UUID: UUID = UUID.fromString("8c6e4b20-7f1a-4b1e-9d2a-010203040502")

        /**
         * Classifies a Bluetooth device into Phone, Tablet/Computer, or Audio/Wearable icon type.
         */
        fun classifyBtDevice(majorClass: Int?, deviceClass: Int? = null): BtDeviceClassIcon {
            return when (majorClass) {
                BluetoothClass.Device.Major.AUDIO_VIDEO,
                BluetoothClass.Device.Major.WEARABLE,
                BluetoothClass.Device.Major.PERIPHERAL,
                BluetoothClass.Device.Major.HEALTH,
                BluetoothClass.Device.Major.TOY,
                BluetoothClass.Device.Major.IMAGING -> BtDeviceClassIcon.AUDIO

                BluetoothClass.Device.Major.COMPUTER -> BtDeviceClassIcon.TABLET

                BluetoothClass.Device.Major.PHONE -> BtDeviceClassIcon.PHONE

                else -> {
                    if (deviceClass == BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET ||
                        deviceClass == BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES ||
                        deviceClass == BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER ||
                        deviceClass == BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE
                    ) {
                        BtDeviceClassIcon.AUDIO
                    } else {
                        BtDeviceClassIcon.PHONE
                    }
                }
            }
        }

        /**
         * Determines whether a Bluetooth peer is eligible for automatic RFCOMM Control/Audio connection.
         * Explicitly rejects Bluetooth headphones, speakers, wearables, and peripherals unless
         * [manuallySelected] is true or the peer advertises [CONTROL_UUID] / [AUDIO_UUID].
         */
        fun isRfcommEligiblePeer(
            majorClass: Int?,
            sdpUuids: List<UUID>? = null,
            manuallySelected: Boolean = false
        ): Boolean {
            if (manuallySelected) return true
            if (sdpUuids?.any { it == CONTROL_UUID || it == AUDIO_UUID } == true) {
                return true
            }
            return when (majorClass) {
                BluetoothClass.Device.Major.PHONE,
                BluetoothClass.Device.Major.COMPUTER -> true
                BluetoothClass.Device.Major.AUDIO_VIDEO,
                BluetoothClass.Device.Major.WEARABLE,
                BluetoothClass.Device.Major.PERIPHERAL,
                BluetoothClass.Device.Major.HEALTH,
                BluetoothClass.Device.Major.TOY,
                BluetoothClass.Device.Major.IMAGING -> false
                else -> false
            }
        }
    }
}
