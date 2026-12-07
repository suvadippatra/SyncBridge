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
    val isBleVerifiedSyncBridge: Boolean = false,
    val l2capPsm: Int = 0
) {
    val btSignalPercent: Int
        get() = if (hasLiveRssi) computeBtSignalPercent(rssi) else 0
}

/**
 * Layer 3 Transport: Dedicated Bluetooth Classic RFCOMM + BLE L2CAP CoC Management Module.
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
    private val savedAppPeerMacsProvider: () -> Set<String> = { emptySet() },
    private val onControlL2capPsmChanged: (Int) -> Unit = {},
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
    private var secureControlAcceptJob: Job? = null
    private var l2capControlAcceptJob: Job? = null
    private var audioAcceptJob: Job? = null

    private var controlServerSocket: BluetoothServerSocket? = null
    private var secureControlServerSocket: BluetoothServerSocket? = null
    private var l2capControlServerSocket: BluetoothServerSocket? = null
    private var audioServerSocket: BluetoothServerSocket? = null

    @Volatile
    var listeningControlL2capPsm: Int = 0
        private set

    private val controlSessions = ConcurrentHashMap<String, BtControlSession>()
    private val audioSockets = ConcurrentHashMap<String, BluetoothSocket>()
    private val macToPeerKey = ConcurrentHashMap<String, String>()
    private val peerKeyToMac = ConcurrentHashMap<String, String>()
    private val manuallySelectedMacs = ConcurrentHashMap.newKeySet<String>()
    private val connectingMacs = ConcurrentHashMap.newKeySet<String>()
    private val liveDeviceHandles = ConcurrentHashMap<String, BluetoothDevice>()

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
        val isInitiator: Boolean = false,
        val legacyWriter: BufferedWriter? = null,
        val muxChannel: RfcommSessionChannel.MultiplexedEncrypted? = null,
        @Volatile var readerJob: Job? = null,
        @Volatile var lastRxAtMs: Long = System.currentTimeMillis()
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
        liveDeviceHandles.clear()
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
        if (!adapter.isEnabled || !hasConnectPermission()) return false
        isRunning = true
        registerStateReceiver()
        startAcceptLoops()
        refreshPairedDevicesInList()
        if (!hasScanPermission()) return false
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

    fun connectToDevice(macAddress: String, l2capPsmOverride: Int = 0) {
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
        isRunning = true
        registerStateReceiver()
        startAcceptLoops()
        if (l2capPsmOverride > 0) {
            discoveredMap.compute(normalizedMac) { _, existing ->
                (existing ?: DiscoveredBtDevice(
                    name = "SyncBridge Peer",
                    macAddress = normalizedMac,
                    supportsSyncBridgeUuid = true,
                    isBleVerifiedSyncBridge = true
                )).copy(l2capPsm = l2capPsmOverride)
            }
        }
        val device = liveDeviceHandles[normalizedMac]
            ?: runCatching { adapter.getRemoteDevice(normalizedMac) }.getOrNull()
            ?: run {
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

    private fun hasMacConnected(macAddress: String, maxIdleMs: Long = Long.MAX_VALUE): Boolean {
        val normalized = macAddress.uppercase()
        val now = System.currentTimeMillis()
        val peerKey = macToPeerKey[normalized]
        if (peerKey != null) {
            val session = controlSessions[peerKey]
            if (session != null && session.socket.isConnected && (now - session.lastRxAtMs) <= maxIdleMs) return true
        }
        return controlSessions.values.any {
            it.macAddress.equals(normalized, ignoreCase = true) &&
                it.socket.isConnected &&
                (now - it.lastRxAtMs) <= maxIdleMs
        }
    }

    fun findMacByDeviceIdOrName(targetDeviceId: String, targetName: String): String? {
        val cleanId = targetDeviceId.trim()
        val shortId = if (cleanId.startsWith("node-")) "node-${cleanId.removePrefix("node-").take(6)}" else cleanId.take(6)
        val cleanName = targetName.trim()
        val discoveredMatch = discoveredMap.values.firstOrNull { entry ->
            (cleanId.isNotEmpty() && entry.peerDeviceId.isNotEmpty() && (
                entry.peerDeviceId.equals(cleanId, ignoreCase = true) ||
                    entry.peerDeviceId.equals(shortId, ignoreCase = true) ||
                    cleanId.startsWith(entry.peerDeviceId, ignoreCase = true) ||
                    entry.peerDeviceId.startsWith(shortId, ignoreCase = true)
                )) ||
                (cleanName.isNotEmpty() && entry.name.isNotEmpty() && (
                    entry.name.equals(cleanName, ignoreCase = true) ||
                        cleanName.startsWith(entry.name, ignoreCase = true) ||
                        entry.name.startsWith(cleanName, ignoreCase = true)
                    ))
        }
        if (discoveredMatch != null) return discoveredMatch.macAddress
        if (cleanName.isNotEmpty() && hasConnectPermission()) {
            val bondedMatch = runCatching {
                bluetoothAdapter?.bondedDevices?.firstOrNull { dev ->
                    val n = runCatching { dev.name }.getOrNull()?.trim().orEmpty()
                    n.isNotEmpty() && (n.equals(cleanName, ignoreCase = true) || cleanName.startsWith(n, ignoreCase = true))
                }
            }.getOrNull()
            if (bondedMatch?.address != null) {
                return bondedMatch.address.uppercase()
            }
        }
        return null
    }

    private fun tryConnectSocketWithTimeout(
        createSocket: () -> BluetoothSocket?,
        timeoutMs: Long = 5_000L
    ): BluetoothSocket? {
        val sock = runCatching { createSocket() }.getOrNull() ?: return null
        val watchdog = runCatching {
            socketConnectWatchdog.schedule(
                { runCatching { if (!sock.isConnected) sock.close() } },
                timeoutMs,
                java.util.concurrent.TimeUnit.MILLISECONDS
            )
        }.getOrNull()
        return try {
            sock.connect()
            if (sock.isConnected) sock else {
                runCatching { sock.close() }
                null
            }
        } catch (_: Exception) {
            runCatching { sock.close() }
            null
        } finally {
            runCatching { watchdog?.cancel(false) }
        }
    }

    private val socketConnectWatchdog = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "BtSocketConnectWatchdog").apply { isDaemon = true }
    }

    private fun openRfcommSocketsToDevice(device: BluetoothDevice, manualSelection: Boolean) {
        val mac = device.address.uppercase()
        if (!manualSelection) return
        if (hasMacConnected(mac, maxIdleMs = 10_000L)) return
        if (!connectingMacs.add(mac)) return

        updateDeviceConnectionStatus(mac, BtConnectionStatus.CONNECTING)
        val initialPeerKey = macToPeerKey[mac] ?: "bt-$mac"

        scope.launch {
            try {
                stopDiscoveryScan()
                var connectedCtrlSocket: BluetoothSocket? = null
                val entry = discoveredMap[mac]
                val knownL2capPsm = entry?.l2capPsm ?: 0
                val isBleRpaEntry = entry?.isBleVerifiedSyncBridge == true && knownL2capPsm > 0
                val liveHandle = liveDeviceHandles[mac] ?: device

                // Attempt 0: BLE Insecure L2CAP CoC using live ScanResult.device handle (preserves ADDRESS_TYPE_RANDOM)
                if (knownL2capPsm > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    connectedCtrlSocket = tryConnectSocketWithTimeout(
                        createSocket = { liveHandle.createInsecureL2capChannel(knownL2capPsm) },
                        timeoutMs = 5_000L
                    )
                }

                // Attempt 1: Insecure RFCOMM on Classic BR/EDR addresses (skip directly on rotating BLE RPA MACs)
                if (connectedCtrlSocket == null && !isBleRpaEntry) {
                    connectedCtrlSocket = tryConnectSocketWithTimeout(
                        createSocket = { liveHandle.createInsecureRfcommSocketToServiceRecord(CONTROL_UUID) },
                        timeoutMs = 5_000L
                    )
                }

                // Attempt 1B: If mac was a BLE RPA address, check if Classic BT or bondedDevices knows the peer's Classic BR/EDR MAC by deviceId or name
                val peerFriendlyName = entry?.name?.trim()?.takeIf {
                    it.isNotEmpty() && !it.startsWith("SyncBridge ", ignoreCase = true) && !isRawMacAddress(it)
                }.orEmpty()
                val peerDeviceId = entry?.peerDeviceId?.trim().orEmpty()
                if (connectedCtrlSocket == null && (peerFriendlyName.isNotEmpty() || peerDeviceId.isNotEmpty())) {
                    val alternateMac = discoveredMap.values.firstOrNull { other ->
                        !other.macAddress.equals(mac, ignoreCase = true) &&
                            !other.isBleVerifiedSyncBridge &&
                            ((peerDeviceId.isNotEmpty() && other.peerDeviceId.isNotEmpty() &&
                                (other.peerDeviceId.equals(peerDeviceId, ignoreCase = true) ||
                                    other.peerDeviceId.startsWith(peerDeviceId, ignoreCase = true) ||
                                    peerDeviceId.startsWith(other.peerDeviceId, ignoreCase = true))) ||
                                (peerFriendlyName.isNotEmpty() && other.name.isNotEmpty() &&
                                    (other.name.equals(peerFriendlyName, ignoreCase = true) ||
                                        other.name.startsWith(peerFriendlyName, ignoreCase = true) ||
                                        peerFriendlyName.startsWith(other.name, ignoreCase = true))))
                    }?.macAddress ?: runCatching {
                        if (peerFriendlyName.isNotEmpty()) {
                            bluetoothAdapter?.bondedDevices?.firstOrNull { bonded ->
                                val bn = runCatching { bonded.name }.getOrNull()?.trim().orEmpty()
                                !bonded.address.equals(mac, ignoreCase = true) &&
                                    bn.isNotEmpty() &&
                                    (bn.equals(peerFriendlyName, ignoreCase = true) ||
                                        bn.startsWith(peerFriendlyName, ignoreCase = true) ||
                                        peerFriendlyName.startsWith(bn, ignoreCase = true))
                            }?.address?.uppercase()
                        } else {
                            null
                        }
                    }.getOrNull()

                    if (!alternateMac.isNullOrBlank()) {
                        val altDevice = liveDeviceHandles[alternateMac]
                            ?: runCatching { bluetoothAdapter?.getRemoteDevice(alternateMac) }.getOrNull()
                        if (altDevice != null) {
                            connectedCtrlSocket = tryConnectSocketWithTimeout(
                                createSocket = { altDevice.createInsecureRfcommSocketToServiceRecord(CONTROL_UUID) },
                                timeoutMs = 5_000L
                            ) ?: tryConnectSocketWithTimeout(
                                createSocket = { altDevice.createRfcommSocketToServiceRecord(SECURE_CONTROL_UUID) },
                                timeoutMs = 5_000L
                            )
                        }
                    }
                }

                // Attempt 2: For Classic BR/EDR peers only (never rotating BLE RPAs), try Secure RFCOMM or native bonding
                if (connectedCtrlSocket == null && !isBleRpaEntry) {
                    val isBonded = runCatching { liveHandle.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)
                    if (isBonded) {
                        connectedCtrlSocket = tryConnectSocketWithTimeout(
                            createSocket = { liveHandle.createRfcommSocketToServiceRecord(SECURE_CONTROL_UUID) },
                            timeoutMs = 5_000L
                        ) ?: tryConnectSocketWithTimeout(
                            createSocket = { liveHandle.createRfcommSocketToServiceRecord(CONTROL_UUID) },
                            timeoutMs = 5_000L
                        )
                    } else if (runCatching { liveHandle.bondState == BluetoothDevice.BOND_NONE }.getOrDefault(false)) {
                        runCatching { liveHandle.createBond() }
                        var waitedMs = 0L
                        while (waitedMs < 8_000L && runCatching { liveHandle.bondState != BluetoothDevice.BOND_BONDED }.getOrDefault(true)) {
                            kotlinx.coroutines.delay(300L)
                            waitedMs += 300L
                            if (runCatching { liveHandle.bondState == BluetoothDevice.BOND_NONE }.getOrDefault(false) && waitedMs >= 2_400L) {
                                break
                            }
                        }
                        if (runCatching { liveHandle.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)) {
                            connectedCtrlSocket = tryConnectSocketWithTimeout(
                                createSocket = { liveHandle.createInsecureRfcommSocketToServiceRecord(CONTROL_UUID) },
                                timeoutMs = 5_000L
                            ) ?: tryConnectSocketWithTimeout(
                                createSocket = { liveHandle.createRfcommSocketToServiceRecord(SECURE_CONTROL_UUID) },
                                timeoutMs = 5_000L
                            )
                        }
                    }
                }

                val ctrlSocket = connectedCtrlSocket
                if (ctrlSocket != null && ctrlSocket.isConnected) {
                    updateDeviceConnectionStatus(mac, BtConnectionStatus.CONNECTED)
                    handleControlSocket(ctrlSocket, fallbackKey = initialPeerKey, isInitiator = true)
                } else {
                    Log.d(TAG, "BT Control connect failed for $mac (L2CAP & RFCOMM)")
                    if (!hasMacConnected(mac)) {
                        updateDeviceConnectionStatus(mac, BtConnectionStatus.DISCONNECTED)
                        onSocketConnectFailed(mac, "Bluetooth connection failed — ensure SyncBridge is open on peer")
                    }
                }

                val resolvedPeerKey = macToPeerKey[mac] ?: initialPeerKey
                if (hasMacConnected(mac) && !audioSockets.containsKey(resolvedPeerKey) && !isBleRpaEntry) {
                    runCatching {
                        val audioSocket = tryConnectSocketWithTimeout(
                            createSocket = { liveHandle.createInsecureRfcommSocketToServiceRecord(AUDIO_UUID) },
                            timeoutMs = 3_500L
                        ) ?: tryConnectSocketWithTimeout(
                            createSocket = { liveHandle.createRfcommSocketToServiceRecord(AUDIO_UUID) },
                            timeoutMs = 3_500L
                        )
                        if (audioSocket != null) {
                            handleAudioSocket(audioSocket, fallbackKey = resolvedPeerKey)
                        }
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
                        Log.d(TAG, "BT Insecure Control accept loop interrupted: ${e.message}")
                        kotlinx.coroutines.delay(2_000L)
                    }
                }
            }
        }

        if (secureControlAcceptJob?.isActive != true) {
            secureControlAcceptJob = scope.launch {
                while (isActive && isRunning && isBluetoothEnabled() && hasConnectPermission()) {
                    try {
                        val server = bluetoothAdapter?.listenUsingRfcommWithServiceRecord(
                            "${SERVICE_NAME_CONTROL}Secure",
                            SECURE_CONTROL_UUID
                        ) ?: break
                        secureControlServerSocket = server
                        while (isActive && isRunning) {
                            val socket = server.accept() ?: break
                            handleControlSocket(socket, fallbackKey = null, isInitiator = false)
                        }
                    } catch (e: Exception) {
                        Log.d(TAG, "BT Secure Control accept loop interrupted: ${e.message}")
                        kotlinx.coroutines.delay(2_000L)
                    }
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && l2capControlAcceptJob?.isActive != true) {
            l2capControlAcceptJob = scope.launch {
                while (isActive && isRunning && isBluetoothEnabled() && hasConnectPermission()) {
                    try {
                        val server = bluetoothAdapter?.listenUsingInsecureL2capChannel() ?: break
                        l2capControlServerSocket = server
                        listeningControlL2capPsm = server.psm
                        onControlL2capPsmChanged(listeningControlL2capPsm)
                        while (isActive && isRunning) {
                            val socket = server.accept() ?: break
                            handleControlSocket(socket, fallbackKey = null, isInitiator = false)
                        }
                    } catch (e: Exception) {
                        Log.d(TAG, "BT L2CAP Control accept loop interrupted: ${e.message}")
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

        val btName = runCatching { remoteDevice?.name }.getOrNull()
        val initialKey = if (!isInitiator) {
            "bt-in-$mac-${System.nanoTime() and 0xFFFF}"
        } else {
            macToPeerKey[mac] ?: fallbackKey ?: "bt-$mac"
        }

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
                    isInitiator = isInitiator,
                    negotiationTimeoutMs = 4_000L,
                    onTimeoutClose = { runCatching { socket.close() } }
                )

                val created = when (negotiated) {
                    is RfcommSessionChannel.MultiplexedEncrypted -> BtControlSession(
                        peerKey = initialKey,
                        macAddress = mac,
                        deviceName = btName,
                        socket = socket,
                        isInitiator = isInitiator,
                        legacyWriter = null,
                        muxChannel = negotiated,
                        readerJob = coroutineContext[Job]
                    )
                    is RfcommSessionChannel.LegacyPlaintext -> BtControlSession(
                        peerKey = initialKey,
                        macAddress = mac,
                        deviceName = btName,
                        socket = socket,
                        isInitiator = isInitiator,
                        legacyWriter = BufferedWriter(OutputStreamWriter(negotiated.output, StandardCharsets.UTF_8)),
                        muxChannel = null,
                        readerJob = coroutineContext[Job]
                    )
                }
                session = created
                if (isInitiator || !macToPeerKey.containsKey(mac)) {
                    macToPeerKey[mac] = initialKey
                }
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
                            created.lastRxAtMs = System.currentTimeMillis()
                            if (frame.channelUuid == CONTROL_UUID) {
                                val line = String(frame.payload, StandardCharsets.UTF_8)
                                if (line.isBlank()) continue
                                currentKey = handleDecodedControlLine(line, currentKey, mac, btName, created)
                                if (!socket.isConnected) break
                            } else {
                                onMultiplexedChannelPayload?.invoke(currentKey, frame.channelUuid, frame.payload)
                            }
                        }
                    }
                    is RfcommSessionChannel.LegacyPlaintext -> {
                        val reader = BufferedReader(InputStreamReader(negotiated.input, StandardCharsets.UTF_8))
                        while (isActive && socket.isConnected) {
                            val line = reader.readLine() ?: break
                            created.lastRxAtMs = System.currentTimeMillis()
                            if (line.isBlank()) continue
                            currentKey = handleDecodedControlLine(line, currentKey, mac, btName, created)
                            if (!socket.isConnected) break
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
            val kept = rekeySession(oldKey = resolvedKey, newKey = canonicalId, macAddress = mac, session = session)
            resolvedKey = canonicalId
            if (!kept) return resolvedKey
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
    ): Boolean {
        session.peerKey = newKey
        controlSessions.remove(oldKey, session)
        peerKeyToMac.remove(oldKey, macAddress)

        val existing = controlSessions[newKey]
        if (existing != null && existing !== session && existing.socket.isConnected) {
            val now = System.currentTimeMillis()
            val isSimultaneousCrossConnect =
                existing.isInitiator != session.isInitiator && (now - existing.lastRxAtMs) < 5_000L
            if (isSimultaneousCrossConnect) {
                val localId = localHandshakeProvider?.invoke()?.deviceId.orEmpty()
                val shouldKeepInitiator = localId < newKey
                if (session.isInitiator != shouldKeepInitiator) {
                    session.close()
                    return false
                }
            }
        }

        val displaced = controlSessions.put(newKey, session)
        if (displaced != null && displaced !== session) {
            displaced.close()
        }
        peerKeyToMac[newKey] = macAddress
        macToPeerKey[macAddress] = newKey
        signalMonitor?.bindPeerAlias(newKey, macAddress)

        audioSockets.remove(oldKey)?.let { audioSock ->
            audioSockets[newKey] = audioSock
        }
        return true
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
        liveDeviceHandles[mac] = device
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
            isBleVerifiedSyncBridge = isBleVerified,
            l2capPsm = existing?.l2capPsm ?: 0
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
        isTablet: Boolean = false,
        l2capPsm: Int = 0,
        bluetoothDevice: BluetoothDevice? = null
    ) {
        val mac = macAddress.uppercase()
        if (bluetoothDevice != null) {
            liveDeviceHandles[mac] = bluetoothDevice
        }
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
            isBleVerifiedSyncBridge = true,
            l2capPsm = if (l2capPsm > 0) l2capPsm else (existing?.l2capPsm ?: 0)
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

    /**
     * Populates ONLY devices that were previously connected through SyncBridge ([savedAppPeerMacsProvider])
     * or are currently live/advertising SyncBridge UUIDs — never dumps arbitrary historical Android OS
     * bonded Bluetooth devices into the discovery list.
     */
    private fun refreshPairedDevicesInList() {
        val appSavedMacs = savedAppPeerMacsProvider()
            .mapNotNull { it.trim().uppercase().takeIf { m -> m.isNotEmpty() } }
            .toSet()

        // Prune any non-live entries that are not saved in SyncBridge and not actively connected
        discoveredMap.entries.removeIf { (mac, entry) ->
            !entry.hasLiveRssi &&
                !entry.isBleVerifiedSyncBridge &&
                !entry.supportsSyncBridgeUuid &&
                !hasMacConnected(mac) &&
                !appSavedMacs.contains(mac.uppercase())
        }

        if (!hasConnectPermission()) {
            publishDiscoveredList()
            return
        }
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
            val wasConnectedInApp = appSavedMacs.contains(mac)
            val isEligiblePhoneOrTablet = iconType != BtDeviceClassIcon.AUDIO
            if ( isEligiblePhoneOrTablet && (wasConnectedInApp || hasUuid || hasMacConnected(mac) || existing?.hasLiveRssi == true || existing?.isBleVerifiedSyncBridge == true)) {
                upsertDiscoveredBtDevice(
                    device = device,
                    rssi = existing?.rssi ?: -65,
                    forceSupportsUuid = hasUuid || wasConnectedInApp,
                    hasLiveRssi = existing?.hasLiveRssi == true
                )
            }
        }
        publishDiscoveredList()
    }

    private fun publishDiscoveredList() {
        _discoveredDevices.value = discoveredMap.values
            .filter { !it.name.equals(it.macAddress, ignoreCase = true) }
            .sortedWith(
                compareByDescending<DiscoveredBtDevice> { it.connectionStatus == BtConnectionStatus.CONNECTED }
                    .thenByDescending { it.hasLiveRssi }
                    .thenByDescending { it.isBleVerifiedSyncBridge || it.supportsSyncBridgeUuid }
                    .thenByDescending { it.isPaired }
                    .thenBy { it.deviceClass == BtDeviceClassIcon.AUDIO }
                    .thenByDescending { it.rssi }
                    .thenBy { it.name }
            )
    }

    private fun closeAllServers() {
        controlAcceptJob?.cancel()
        secureControlAcceptJob?.cancel()
        l2capControlAcceptJob?.cancel()
        audioAcceptJob?.cancel()
        controlAcceptJob = null
        secureControlAcceptJob = null
        l2capControlAcceptJob = null
        audioAcceptJob = null
        listeningControlL2capPsm = 0
        runCatching { controlServerSocket?.close() }
        runCatching { secureControlServerSocket?.close() }
        runCatching { l2capControlServerSocket?.close() }
        runCatching { audioServerSocket?.close() }
        controlServerSocket = null
        secureControlServerSocket = null
        l2capControlServerSocket = null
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
        val SECURE_CONTROL_UUID: UUID = UUID.fromString("8c6e4b20-7f1a-4b1e-9d2a-010203040504")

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
            if (sdpUuids?.any { it == CONTROL_UUID || it == SECURE_CONTROL_UUID || it == AUDIO_UUID } == true) {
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
