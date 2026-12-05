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
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.omni.syncbridge.transport.RfcommFrameMux
import com.omni.syncbridge.transport.RfcommSessionChannel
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
    val hasLiveRssi: Boolean = false,
    val deviceClass: BtDeviceClassIcon = BtDeviceClassIcon.PHONE,
    val connectionStatus: BtConnectionStatus = BtConnectionStatus.DISCONNECTED,
    val isPaired: Boolean = false,
    val supportsSyncBridgeUuid: Boolean = false,
    val peerDeviceId: String = "",
    val advertisedRole: TopologyMode? = null,
    val isBleVerifiedSyncBridge: Boolean = false
) {
    val btSignalPercent: Int
        get() = if (hasLiveRssi) computeBtSignalPercent(rssi) else 0
}

/**
 * Layer 3 Transport: Dedicated Bluetooth Classic RFCOMM Management Module.
 *
 * - Strictly Quick Share / Mi Share style: NEVER auto-connects on discovery, SDP, or startup;
 *   connections happen only on explicit single-tap user selection or incoming peer accept.
 * - Negotiates 16-byte Channel UUID multiplexed framing with directional `LinkSeal` AEAD encryption
 *   via [RfcommFrameMux], falling back cleanly to legacy newline JSON when talking to older peers.
 * - Eliminates connection flickering by guarding [removeControlSession] with identity checks
 *   (`controlSessions[peerKey] === expectedSession`) and deduplicating concurrent connect attempts
 *   per MAC address via [connectingMacs].
 */
@SuppressLint("MissingPermission")
class BluetoothRfcommTransport(
    private val context: Context,
    private val scope: CoroutineScope,
    private val localHandshakeProvider: (() -> ControlPacket.HandshakeHelloPacket)? = null,
    private val signalMonitor: HeartbeatAndSignalMonitor? = null,
    private val linkKeyProvider: (() -> ByteArray?)? = null,
    private val onMultiplexedChannelPayload: ((peerKey: String, channelUuid: UUID, payload: ByteArray) -> Unit)? = null,
    private val onPacketReceived: (peerKey: String, btAddress: String, btName: String?, packet: ControlPacket) -> Unit,
    private val onAudioStreamConnected: (peerKey: String, input: InputStream, output: OutputStream) -> Unit,
    private val onPeerDisconnected: (peerKey: String) -> Unit,
    private val onBluetoothStateChanged: (enabled: Boolean) -> Unit,
    private val onSocketConnected: (peerKey: String, macAddress: String) -> Unit = { _, _ -> },
    private val onSocketConnectFailed: (macAddress: String, reason: String) -> Unit = { _, _ -> }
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
    private val connectingMacs = ConcurrentHashMap.newKeySet<String>()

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
        val legacyWriter: BufferedWriter? = null,
        val muxChannel: RfcommSessionChannel.MultiplexedEncrypted? = null,
        @Volatile var readerJob: Job? = null
    ) {
        private val writeLock = Any()

        val isLinkSealed: Boolean get() = muxChannel != null

        fun sendChannelBytes(channelUuid: UUID, bytes: ByteArray): Boolean {
            return runCatching {
                synchronized(writeLock) {
                    val mux = muxChannel
                    if (mux != null) {
                        RfcommFrameMux.writeFrame(mux.output, channelUuid, bytes, mux.seal)
                    } else {
                        val writer = legacyWriter ?: return false
                        writer.write(String(bytes, StandardCharsets.UTF_8))
                        writer.newLine()
                        writer.flush()
                    }
                }
                true
            }.getOrDefault(false)
        }

        fun sendLine(line: String): Boolean =
            sendChannelBytes(CONTROL_UUID, line.toByteArray(StandardCharsets.UTF_8))

        fun close() {
            runCatching { readerJob?.cancel() }
            runCatching { legacyWriter?.close() }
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
                    val hasRssiExtra = intent.hasExtra(BluetoothDevice.EXTRA_RSSI)
                    val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, (-65).toShort()).toInt()
                    if (device != null) {
                        upsertDiscoveredBtDevice(device, rssi = rssi, hasLiveRssi = hasRssiExtra)
                    }
                }

                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    if (!hasConnectPermission()) return
                    val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    val bondState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                    if (device != null) {
                        val mac = device.address?.uppercase() ?: return
                        val existing = discoveredMap[mac]
                        upsertDiscoveredBtDevice(
                            device = device,
                            rssi = existing?.rssi ?: -65,
                            hasLiveRssi = existing?.hasLiveRssi == true
                        )
                        if (bondState == BluetoothDevice.BOND_BONDED && manuallySelectedMacs.contains(mac) && !hasMacConnected(mac)) {
                            openRfcommSocketsToDevice(device, manualSelection = true)
                        }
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
                            forceSupportsUuid = hasBridgeUuid,
                            hasLiveRssi = existing?.hasLiveRssi == true
                        )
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
        connectingMacs.clear()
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

    fun stopDiscoveryScan() {
        val adapter = bluetoothAdapter ?: return
        if (!hasScanPermission()) return
        runCatching {
            if (adapter.isDiscovering) {
                adapter.cancelDiscovery()
            }
        }
    }

    fun connectToDevice(macAddress: String) {
        val normalizedMac = macAddress.trim().uppercase()
        if (normalizedMac.isBlank()) return
        if (!isBluetoothEnabled() || !hasConnectPermission()) {
            onSocketConnectFailed(normalizedMac, "Bluetooth unavailable or permission missing")
            return
        }
        val adapter = bluetoothAdapter ?: run {
            onSocketConnectFailed(normalizedMac, "Bluetooth adapter unavailable")
            return
        }
        val device = runCatching { adapter.getRemoteDevice(normalizedMac) }.getOrNull() ?: run {
            onSocketConnectFailed(normalizedMac, "Invalid Bluetooth address")
            return
        }
        if (hasMacConnected(normalizedMac)) {
            onSocketConnected(macToPeerKey[normalizedMac] ?: "bt-$normalizedMac", normalizedMac)
            return
        }
        manuallySelectedMacs.add(normalizedMac)
        stopDiscoveryScan()
        openRfcommSocketsToDevice(device, manualSelection = true)
    }

    fun disconnectDevice(macAddress: String) {
        val normalized = macAddress.trim().uppercase()
        connectingMacs.remove(normalized)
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
     * Populates paired Phone/Tablet devices in [discoveredDevices] without auto-connecting.
     */
    fun connectToPairedDevices() {
        refreshPairedDevicesInList()
    }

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
            if (!ok) removeControlSession(session.peerKey, session.macAddress, expectedSession = session)
            return ok
        }
        if (controlSessions.isEmpty()) return false
        var sentAny = false
        controlSessions.values.toList().forEach { session ->
            if (session.sendLine(raw)) {
                sentAny = true
            } else {
                removeControlSession(session.peerKey, session.macAddress, expectedSession = session)
            }
        }
        return sentAny
    }

    /**
     * Sends a raw binary payload over a dedicated 16-byte Channel UUID on the multiplexed,
     * LinkSeal-encrypted RFCOMM transport (e.g., [RfcommFrameMux.MESH_CHANNEL_UUID]).
     */
    fun sendMultiplexedPayload(targetPeerKey: String?, channelUuid: UUID, payload: ByteArray): Boolean {
        if (targetPeerKey != null) {
            val session = controlSessions[targetPeerKey]
                ?: macToPeerKey[targetPeerKey.uppercase()]?.let { controlSessions[it] }
                ?: return false
            if (!session.isLinkSealed) return false
            val ok = session.sendChannelBytes(channelUuid, payload)
            if (!ok) removeControlSession(session.peerKey, session.macAddress, expectedSession = session)
            return ok
        }
        var sentAny = false
        controlSessions.values.toList().forEach { session ->
            if (session.isLinkSealed) {
                if (session.sendChannelBytes(channelUuid, payload)) {
                    sentAny = true
                } else {
                    removeControlSession(session.peerKey, session.macAddress, expectedSession = session)
                }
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
        if (peerKey != null) {
            val session = controlSessions[peerKey]
            if (session != null && session.socket.isConnected) return true
        }
        return controlSessions.values.any { it.macAddress.equals(normalized, ignoreCase = true) && it.socket.isConnected }
    }

    private fun openRfcommSocketsToDevice(device: BluetoothDevice, manualSelection: Boolean) {
        val mac = device.address.uppercase()
        if (!manualSelection) return
        if (hasMacConnected(mac)) return
        if (!connectingMacs.add(mac)) return

        updateDeviceConnectionStatus(mac, BtConnectionStatus.CONNECTING)
        val initialPeerKey = macToPeerKey[mac] ?: "bt-$mac"

        scope.launch {
            try {
                stopDiscoveryScan()
                var connectedCtrlSocket: BluetoothSocket? = null
                // Attempt 1: Insecure RFCOMM (works with or without OS pairing if remote server socket is listening)
                runCatching {
                    val s = device.createInsecureRfcommSocketToServiceRecord(CONTROL_UUID)
                    s.connect()
                    connectedCtrlSocket = s
                }

                // If unbonded and direct insecure RFCOMM did not immediately connect, trigger native Android system
                // Bluetooth pairing request (which sends a native OS pairing notification to the remote mobile device!)
                if (connectedCtrlSocket == null && runCatching { device.bondState == BluetoothDevice.BOND_NONE }.getOrDefault(false)) {
                    runCatching { device.createBond() }
                    var waitedMs = 0L
                    while (waitedMs < 15_000L && runCatching { device.bondState != BluetoothDevice.BOND_BONDED }.getOrDefault(true)) {
                        kotlinx.coroutines.delay(300L)
                        waitedMs += 300L
                        if (runCatching { device.bondState == BluetoothDevice.BOND_NONE }.getOrDefault(false) && waitedMs >= 2_400L) {
                            break
                        }
                    }
                    // Retry Insecure RFCOMM after bonding completes
                    if (connectedCtrlSocket == null) {
                        runCatching {
                            val s = device.createInsecureRfcommSocketToServiceRecord(CONTROL_UUID)
                            s.connect()
                            connectedCtrlSocket = s
                        }
                    }
                }

                // Attempt 2: Secure RFCOMM fallback for bonded Android 12–16 OEM devices
                if (connectedCtrlSocket == null) {
                    kotlinx.coroutines.delay(200L)
                    runCatching {
                        val s = device.createRfcommSocketToServiceRecord(CONTROL_UUID)
                        s.connect()
                        connectedCtrlSocket = s
                    }
                }

                // Attempt 3: Reflection RFCOMM channel fallback if SDP UUID cache was stale
                if (connectedCtrlSocket == null) {
                    runCatching { device.fetchUuidsWithSdp() }
                    for (channel in listOf(1, 2, 3, 4)) {
                        if (connectedCtrlSocket != null) break
                        runCatching {
                            val method = device.javaClass.getMethod("createInsecureRfcommSocket", Int::class.javaPrimitiveType)
                            val s = method.invoke(device, channel) as? BluetoothSocket
                            if (s != null) {
                                s.connect()
                                connectedCtrlSocket = s
                            }
                        }
                    }
                }

                val ctrlSocket = connectedCtrlSocket
                if (ctrlSocket != null && ctrlSocket.isConnected) {
                    handleControlSocket(ctrlSocket, fallbackKey = initialPeerKey, isInitiator = true)
                } else {
                    Log.d(TAG, "BT Control connect failed for $mac (insecure, secure & channel RFCOMM)")
                    if (!hasMacConnected(mac)) {
                        updateDeviceConnectionStatus(mac, BtConnectionStatus.DISCONNECTED)
                        onSocketConnectFailed(mac, "Bluetooth RFCOMM connection failed — ensure Bluetooth is on or accept pairing prompt on peer")
                    }
                }

                val resolvedPeerKey = macToPeerKey[mac] ?: initialPeerKey
                if (hasMacConnected(mac) && !audioSockets.containsKey(resolvedPeerKey)) {
                    runCatching {
                        val audioSocket = runCatching {
                            device.createInsecureRfcommSocketToServiceRecord(AUDIO_UUID).also { it.connect() }
                        }.getOrElse {
                            device.createRfcommSocketToServiceRecord(AUDIO_UUID).also { it.connect() }
                        }
                        handleAudioSocket(audioSocket, fallbackKey = resolvedPeerKey)
                    }.onFailure { e ->
                        Log.d(TAG, "BT Audio connect skipped for $mac: ${e.message}")
                    }
                }
            } finally {
                connectingMacs.remove(mac)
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
                            handleControlSocket(socket, fallbackKey = null, isInitiator = false)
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

    private fun handleControlSocket(socket: BluetoothSocket, fallbackKey: String?, isInitiator: Boolean) {
        val remoteDevice = socket.remoteDevice
        val mac = (remoteDevice?.address ?: "UNKNOWN").uppercase()

        val existingForMac = controlSessions.values.firstOrNull {
            it.macAddress.equals(mac, ignoreCase = true) && it.socket.isConnected
        }
        if (existingForMac != null && existingForMac.socket !== socket) {
            runCatching { socket.close() }
            return
        }

        val btName = runCatching { remoteDevice?.name }.getOrNull()
        val initialKey = macToPeerKey[mac] ?: fallbackKey ?: "bt-$mac"

        if (remoteDevice != null) {
            val prev = discoveredMap[mac]
            upsertDiscoveredBtDevice(
                device = remoteDevice,
                rssi = prev?.rssi ?: -50,
                hasLiveRssi = prev?.hasLiveRssi == true
            )
        }
        updateDeviceConnectionStatus(mac, BtConnectionStatus.CONNECTED)

        scope.launch {
            var session: BtControlSession? = null
            var currentKey = initialKey
            try {
                val negotiated = RfcommFrameMux.negotiate(
                    rawInput = socket.inputStream,
                    rawOutput = socket.outputStream,
                    linkKey = linkKeyProvider?.invoke(),
                    isInitiator = isInitiator
                )

                val created = when (negotiated) {
                    is RfcommSessionChannel.MultiplexedEncrypted -> BtControlSession(
                        peerKey = initialKey,
                        macAddress = mac,
                        deviceName = btName,
                        socket = socket,
                        legacyWriter = null,
                        muxChannel = negotiated,
                        readerJob = coroutineContext[Job]
                    )
                    is RfcommSessionChannel.LegacyPlaintext -> BtControlSession(
                        peerKey = initialKey,
                        macAddress = mac,
                        deviceName = btName,
                        socket = socket,
                        legacyWriter = BufferedWriter(OutputStreamWriter(negotiated.output, StandardCharsets.UTF_8)),
                        muxChannel = null,
                        readerJob = coroutineContext[Job]
                    )
                }
                session = created
                macToPeerKey[mac] = initialKey
                peerKeyToMac[initialKey] = mac
                val displaced = controlSessions.put(initialKey, created)
                if (displaced != null && displaced !== created) {
                    displaced.close()
                }

                localHandshakeProvider?.invoke()?.let { hello ->
                    created.sendLine(PacketCodec.encodePacket(hello))
                }
                signalMonitor?.createTimedBurstPing()?.let { initialBurst ->
                    created.sendLine(PacketCodec.encodePacket(initialBurst))
                }
                onSocketConnected(initialKey, mac)

                when (negotiated) {
                    is RfcommSessionChannel.MultiplexedEncrypted -> {
                        while (isActive && socket.isConnected) {
                            val frame = RfcommFrameMux.readFrame(negotiated.input, negotiated.seal) ?: break
                            if (frame.channelUuid == CONTROL_UUID) {
                                val line = String(frame.payload, StandardCharsets.UTF_8)
                                if (line.isBlank()) continue
                                currentKey = handleDecodedControlLine(line, currentKey, mac, btName, created)
                            } else {
                                onMultiplexedChannelPayload?.invoke(currentKey, frame.channelUuid, frame.payload)
                            }
                        }
                    }
                    is RfcommSessionChannel.LegacyPlaintext -> {
                        val reader = BufferedReader(InputStreamReader(negotiated.input, StandardCharsets.UTF_8))
                        while (isActive && socket.isConnected) {
                            val line = reader.readLine() ?: break
                            if (line.isBlank()) continue
                            currentKey = handleDecodedControlLine(line, currentKey, mac, btName, created)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "BT Control socket closed for $currentKey ($mac): ${e.message}")
            } finally {
                val active = session
                if (active != null) {
                    removeControlSession(currentKey, mac, expectedSession = active)
                } else {
                    updateDeviceConnectionStatus(mac, BtConnectionStatus.DISCONNECTED)
                    runCatching { socket.close() }
                }
            }
        }
    }

    private fun handleDecodedControlLine(
        line: String,
        currentKey: String,
        mac: String,
        btName: String?,
        session: BtControlSession
    ): String {
        val packet = runCatching { PacketCodec.decodePacket(line) }.getOrNull() ?: return currentKey
        var resolvedKey = currentKey
        val canonicalId = when (packet) {
            is ControlPacket.HandshakeHelloPacket -> packet.deviceId
            is ControlPacket.HeartbeatPacket -> packet.state.deviceId
            is ControlPacket.PairRequestPacket -> packet.initiatorDeviceId
            is ControlPacket.PairChallengeResponsePacket -> packet.responderDeviceId
            is ControlPacket.PairConfirmPacket -> packet.senderDeviceId
            else -> null
        }
        if (!canonicalId.isNullOrBlank() && canonicalId != resolvedKey) {
            rekeySession(oldKey = resolvedKey, newKey = canonicalId, macAddress = mac, session = session)
            resolvedKey = canonicalId
        }
        if (packet is ControlPacket.HandshakeHelloPacket && packet.deviceName.isNotBlank()) {
            updatePeerFriendlyName(mac, packet.deviceId, packet.deviceName)
        }
        val resolvedName = discoveredMap[mac]?.name
            ?.takeIf { !isRawMacAddress(it) }
            ?: btName?.takeIf { !isRawMacAddress(it) }
        onPacketReceived(resolvedKey, mac, resolvedName, packet)
        return resolvedKey
    }

    private fun rekeySession(
        oldKey: String,
        newKey: String,
        macAddress: String,
        session: BtControlSession
    ) {
        session.peerKey = newKey
        controlSessions.remove(oldKey, session)
        val displaced = controlSessions.put(newKey, session)
        if (displaced != null && displaced !== session) {
            displaced.close()
        }
        peerKeyToMac.remove(oldKey, macAddress)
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

    private fun removeControlSession(
        peerKey: String,
        macAddress: String? = null,
        expectedSession: BtControlSession? = null
    ) {
        if (expectedSession != null) {
            val removed = controlSessions.remove(peerKey, expectedSession)
            if (!removed) {
                // This socket was already displaced by a newer healthy session; do NOT drop the peer!
                return
            }
            expectedSession.close()
        } else {
            val removed = controlSessions.remove(peerKey) ?: return
            removed.close()
        }

        val mac = (macAddress ?: expectedSession?.macAddress ?: peerKeyToMac.remove(peerKey))?.uppercase()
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
        forceSupportsUuid: Boolean = false,
        hasLiveRssi: Boolean = false
    ) {
        val mac = device.address?.uppercase() ?: return
        val existing = discoveredMap[mac]
        val rawName = runCatching { device.name }.getOrNull()
            ?.trim()
            ?.takeIf { it.isNotBlank() && !isRawMacAddress(it) && !it.equals(mac, ignoreCase = true) }
            .orEmpty()
        val existingRealName = existing?.name
            ?.takeIf { !isRawMacAddress(it) && !it.equals(mac, ignoreCase = true) && !it.startsWith("SyncBridge ", ignoreCase = true) }
            .orEmpty()
        val resolvedName = pickRicherFriendlyName(existingRealName, rawName)

        val btClass = runCatching { device.bluetoothClass }.getOrNull()
        val iconType = classifyBtDevice(
            majorClass = btClass?.majorDeviceClass,
            deviceClass = btClass?.deviceClass
        )
        val hasUuid = forceSupportsUuid || runCatching {
            device.uuids?.any { it.uuid == CONTROL_UUID || it.uuid == AUDIO_UUID } == true
        }.getOrDefault(false)
        val isBleVerified = existing?.isBleVerifiedSyncBridge == true

        // Filter out non-phone/tablet audio accessories and unnamed raw-MAC BLE noise
        if (iconType == BtDeviceClassIcon.AUDIO && !hasUuid && !isBleVerified) {
            return
        }
        if (resolvedName.isBlank() && !hasUuid && !isBleVerified && !hasMacConnected(mac)) {
            return
        }

        val currentStatus = when {
            hasMacConnected(mac) -> BtConnectionStatus.CONNECTED
            connectingMacs.contains(mac) -> BtConnectionStatus.CONNECTING
            else -> BtConnectionStatus.DISCONNECTED
        }
        val isPaired = runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)
        val effectiveLiveRssi = hasLiveRssi || (existing?.hasLiveRssi == true)

        discoveredMap[mac] = DiscoveredBtDevice(
            name = resolvedName.ifBlank { existing?.name?.takeIf { !isRawMacAddress(it) } ?: "SyncBridge Device" },
            macAddress = mac,
            rssi = if (hasLiveRssi) rssi else (existing?.rssi ?: rssi),
            hasLiveRssi = effectiveLiveRssi,
            deviceClass = iconType,
            connectionStatus = currentStatus,
            isPaired = isPaired,
            supportsSyncBridgeUuid = hasUuid || (existing?.supportsSyncBridgeUuid == true),
            peerDeviceId = existing?.peerDeviceId.orEmpty(),
            advertisedRole = existing?.advertisedRole,
            isBleVerifiedSyncBridge = isBleVerified
        )
        publishDiscoveredList()
    }

    /**
     * Merges a BLE Role Beacon discovery result into the Bluetooth discovered devices map
     * so opposite-role SyncBridge peers appear immediately with live RSSI signal bars.
     */
    fun upsertBleBeaconPeer(
        macAddress: String,
        deviceName: String,
        rssi: Int,
        peerDeviceId: String,
        advertisedRole: TopologyMode,
        isTablet: Boolean = false
    ) {
        val mac = macAddress.uppercase()
        val existing = discoveredMap[mac]
        val currentStatus = when {
            hasMacConnected(mac) -> BtConnectionStatus.CONNECTED
            connectingMacs.contains(mac) -> BtConnectionStatus.CONNECTING
            else -> existing?.connectionStatus ?: BtConnectionStatus.DISCONNECTED
        }
        val incomingClean = deviceName.trim()
            .takeIf { it.isNotBlank() && !isRawMacAddress(it) && !it.equals(mac, ignoreCase = true) }
            .orEmpty()
        val existingClean = existing?.name
            ?.takeIf { !isRawMacAddress(it) && !it.equals(mac, ignoreCase = true) && !it.startsWith("SyncBridge ", ignoreCase = true) }
            .orEmpty()
        val cleanName = pickRicherFriendlyName(existingClean, incomingClean)
            .ifBlank { "SyncBridge ${advertisedRole.label}" }
        discoveredMap[mac] = DiscoveredBtDevice(
            name = cleanName,
            macAddress = mac,
            rssi = rssi,
            hasLiveRssi = true,
            deviceClass = if (isTablet) BtDeviceClassIcon.TABLET else (existing?.deviceClass ?: BtDeviceClassIcon.PHONE),
            connectionStatus = currentStatus,
            isPaired = existing?.isPaired ?: false,
            supportsSyncBridgeUuid = true,
            peerDeviceId = peerDeviceId.ifBlank { existing?.peerDeviceId.orEmpty() },
            advertisedRole = advertisedRole,
            isBleVerifiedSyncBridge = true
        )
        publishDiscoveredList()
    }

    /**
     * Updates a discovered Bluetooth peer's friendly name & canonical deviceId from
     * [ControlPacket.HandshakeHelloPacket] or [ControlPacket.HeartbeatPacket] without
     * ever reverting to a raw MAC address.
     */
    fun updatePeerFriendlyName(macAddress: String?, peerDeviceId: String, friendlyName: String) {
        val cleanName = friendlyName.trim()
            .takeIf { it.isNotBlank() && !isRawMacAddress(it) }
            ?: return
        val resolvedMac = (macAddress?.trim()?.uppercase()
            ?: peerKeyToMac[peerDeviceId]
            ?: controlSessions[peerDeviceId]?.macAddress)
            ?.takeIf { it.isNotBlank() }
            ?: return
        discoveredMap.computeIfPresent(resolvedMac) { _, existing ->
            existing.copy(
                name = cleanName,
                peerDeviceId = peerDeviceId.ifBlank { existing.peerDeviceId },
                supportsSyncBridgeUuid = true
            )
        }
        publishDiscoveredList()
    }

    private fun pickRicherFriendlyName(existing: String, incoming: String): String {
        val a = existing.trim().takeIf { it.isNotBlank() && !isRawMacAddress(it) }.orEmpty()
        val b = incoming.trim().takeIf { it.isNotBlank() && !isRawMacAddress(it) }.orEmpty()
        if (a.isBlank()) return b
        if (b.isBlank()) return a
        if (b.startsWith("SyncBridge ", ignoreCase = true) && !a.startsWith("SyncBridge ", ignoreCase = true)) return a
        if (a.startsWith("SyncBridge ", ignoreCase = true) && !b.startsWith("SyncBridge ", ignoreCase = true)) return b
        // Keep full BT/Handshake name when BLE short name is a truncated prefix of it
        if (a.length > b.length && a.startsWith(b, ignoreCase = true)) return a
        return b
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
            val mac = device.address?.uppercase() ?: return@forEach
            val btClass = runCatching { device.bluetoothClass }.getOrNull()
            val iconType = classifyBtDevice(
                majorClass = btClass?.majorDeviceClass,
                deviceClass = btClass?.deviceClass
            )
            val hasUuid = runCatching {
                device.uuids?.any { it.uuid == CONTROL_UUID || it.uuid == AUDIO_UUID } == true
            }.getOrDefault(false)
            val existing = discoveredMap[mac]
            val isEligiblePhoneOrTablet = iconType != BtDeviceClassIcon.AUDIO
            if (isEligiblePhoneOrTablet || hasUuid || hasMacConnected(mac) || existing?.isBleVerifiedSyncBridge == true) {
                upsertDiscoveredBtDevice(
                    device = device,
                    rssi = existing?.rssi ?: -65,
                    forceSupportsUuid = hasUuid,
                    hasLiveRssi = existing?.hasLiveRssi == true
                )
                if (!hasUuid && isEligiblePhoneOrTablet) {
                    runCatching { device.fetchUuidsWithSdp() }
                }
            }
        }
    }

    private fun publishDiscoveredList() {
        _discoveredDevices.value = discoveredMap.values
            .filter { !it.name.equals(it.macAddress, ignoreCase = true) }
            .sortedWith(
                compareByDescending<DiscoveredBtDevice> { it.connectionStatus == BtConnectionStatus.CONNECTED }
                    .thenByDescending { it.isBleVerifiedSyncBridge || it.supportsSyncBridgeUuid }
                    .thenByDescending { it.isPaired }
                    .thenBy { it.deviceClass == BtDeviceClassIcon.AUDIO }
                    .thenByDescending { it.rssi }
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
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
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
        private val MAC_REGEX = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")

        fun isRawMacAddress(value: String): Boolean {
            val trimmed = value.trim()
            return trimmed.isNotEmpty() && MAC_REGEX.matches(trimmed)
        }

        val CONTROL_UUID: UUID = UUID.fromString("8c6e4b20-7f1a-4b1e-9d2a-010203040501")
        val AUDIO_UUID: UUID = UUID.fromString("8c6e4b20-7f1a-4b1e-9d2a-010203040502")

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
