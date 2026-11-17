package com.omni.syncbridge

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.provider.Settings
import com.omni.syncbridge.data.ConnectionPriority
import com.omni.syncbridge.data.DeviceFormFactor
import com.omni.syncbridge.data.SyncBridgeSettingsStore
import com.omni.syncbridge.transport.*
import com.omni.syncbridge.ui.onboarding.PermissionRequirementChecker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * V4 Multi-Transport Router orchestrating:
 * - [HeartbeatAndSignalMonitor] (512-byte timed probe burst over Bluetooth RFCOMM + 3-sample EMA).
 * - [WifiDirectQrPairingManager] (QR code dedicated to Wi-Fi Direct autonomous group + live Camera2 preview).
 * - [LanDiscoveryAndTcpTransport] (multi-peer TCP mesh + <1s shared Hotspot auto-link).
 * - Lazy [fileAndStreamServer] startup with [com.omni.syncbridge.files.OfflineFileTransferQueue] auto-drain.
 */
class TransportRouter(
    private val context: Context
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val settingsStore: SyncBridgeSettingsStore = SyncBridgeSettingsStore(context.applicationContext)
    val localDeviceId: String = resolveLocalDeviceId()
    val localDeviceName: String = resolveLocalDeviceName()

    val signalMonitor: HeartbeatAndSignalMonitor = HeartbeatAndSignalMonitor(context.applicationContext)
    val qrPairingManager: WifiDirectQrPairingManager = WifiDirectQrPairingManager(context.applicationContext)
    val internetProxyServer: com.omni.syncbridge.network.InternetShareProxyServer =
        com.omni.syncbridge.network.InternetShareProxyServer(context.applicationContext)
    val notificationFilterManager: AppNotificationFilterManager =
        AppNotificationFilterManager(context.applicationContext, settingsStore)
    val powerTaskGateMonitor: com.omni.syncbridge.power.PowerTaskGateMonitor =
        com.omni.syncbridge.power.PowerTaskGateMonitor(context.applicationContext)
    val clipboardAndQuickShareManager: com.omni.syncbridge.clipboard.ClipboardAndQuickShareManager by lazy {
        com.omni.syncbridge.clipboard.ClipboardAndQuickShareManager(
            context = context.applicationContext,
            scope = scope,
            localDeviceIdProvider = { localDeviceId },
            localDeviceNameProvider = { localDeviceName },
            localIpv4Provider = { lanTransport.getPrimaryLocalIpv4() },
            httpPortProvider = { fileAndStreamServer.getListeningPort() },
            isLowBatteryGatedProvider = { powerTaskGateMonitor.shouldPauseNonCriticalSync() },
            onSendPacket = { pkt -> sendPacket(pkt) },
            onEnsureHttpServerStarted = { ensureFileServerStarted() }
        )
    }
    val universalCastEngine: com.omni.syncbridge.cast.UniversalCastEngine by lazy {
        com.omni.syncbridge.cast.UniversalCastEngine(
            context = context.applicationContext,
            scope = scope,
            isLowBatteryGatedProvider = { powerTaskGateMonitor.shouldPauseNonCriticalSync() }
        )
    }

    private val txPacketCounter = AtomicLong(0L)
    private val rxPacketCounter = AtomicLong(0L)
    private val peerMap = ConcurrentHashMap<String, PeerDeviceState>()

    @Volatile
    private var cachedCapabilities: PeerCapabilityMatrix? = null

    @Volatile
    private var lastCapabilitiesRefreshEpochMs: Long = 0L

    private val _peers = MutableStateFlow<List<PeerDeviceState>>(emptyList())
    val peers: StateFlow<List<PeerDeviceState>> = _peers.asStateFlow()

    private val _packets = MutableSharedFlow<ControlPacket>(replay = 0, extraBufferCapacity = 64)
    val packets: SharedFlow<ControlPacket> = _packets.asSharedFlow()

    private val _audioStreams = MutableSharedFlow<Triple<String, InputStream, OutputStream>>(replay = 0, extraBufferCapacity = 8)
    val audioStreams: SharedFlow<Triple<String, InputStream, OutputStream>> = _audioStreams.asSharedFlow()

    private val _incomingPongs = MutableSharedFlow<Pair<String, ControlPacket.ClockPingPong>>(replay = 0, extraBufferCapacity = 64)
    val incomingPongs: SharedFlow<Pair<String, ControlPacket.ClockPingPong>> = _incomingPongs.asSharedFlow()

    private val activeBtAudioStreams = ConcurrentHashMap<String, Pair<InputStream, OutputStream>>()
    private val _health = MutableStateFlow(TransportHealthState(localDeviceId = localDeviceId))
    val health: StateFlow<TransportHealthState> = _health.asStateFlow()

    private val packetCoordinator = TransportPacketCoordinator(context, this, peerMap)

    private fun getOrRefreshLocalCapabilities(hasSim: Boolean, forceRefresh: Boolean = false): PeerCapabilityMatrix {
        val now = System.currentTimeMillis()
        val existing = cachedCapabilities
        if (!forceRefresh && existing != null && (now - lastCapabilitiesRefreshEpochMs) < 60_000L) {
            return existing.copy(
                hasSimCard = hasSim,
                allowReceiverStudioBroadcast = settingsStore.allowReceiverStudioBroadcast.value
            )
        }
        val fresh = PermissionRequirementChecker.readLocalCapabilities(
            context = context,
            hasSimCard = hasSim,
            sessionAuthToken = qrPairingManager.getOrCreateSessionAuthToken()
        )
        cachedCapabilities = fresh
        lastCapabilitiesRefreshEpochMs = now
        return fresh
    }

    private val localHandshakeFactory: () -> ControlPacket.HandshakeHelloPacket = {
        val (hasSim, _) = signalMonitor.readLocalCellularTelemetry()
        val caps = getOrRefreshLocalCapabilities(hasSim = hasSim, forceRefresh = true)
        val effectiveRole = when (val mode = settingsStore.topologyMode.value) {
            TopologyMode.SIMULTANEOUS -> if (_health.value.isHubRole) TopologyMode.HOST else TopologyMode.RECEIVER
            else -> mode
        }
        ControlPacket.HandshakeHelloPacket(
            deviceId = localDeviceId,
            deviceName = localDeviceName,
            isTablet = settingsStore.deviceFormFactor.value == DeviceFormFactor.TABLET,
            topologyMode = effectiveRole,
            capabilities = caps
        )
    }

    val hotspotWakeController: HotspotWakeController = HotspotWakeController(context) { ssid, passphrase ->
        val includePassphrase = settingsStore.allowHotspotPasswordSharing.value
        val response = ControlPacket.HotspotWakeCommand(
            enableHotspot = true,
            preferredBand = hotspotWakeController.state.value.activeBand,
            preferredSsid = ssid,
            preferredPassphrase = if (includePassphrase) passphrase else null,
            targetIp = lanTransport.getPrimaryLocalIpv4() ?: "192.168.43.1"
        )
        bluetoothTransport.sendPacket(null, response)
        refreshHealthInternal("Hotspot active: $ssid (${hotspotWakeController.state.value.activeBand.label})")
    }

    private val lanTransport: LanDiscoveryAndTcpTransport = LanDiscoveryAndTcpTransport(
        context = context,
        scope = scope,
        localDeviceId = localDeviceId,
        localDeviceName = localDeviceName,
        localHandshakeProvider = localHandshakeFactory,
        peerAuthVerifier = { peerId, token -> packetCoordinator.verifyPeerAuth(peerId, token) },
        isLowBatteryGatedProvider = { powerTaskGateMonitor.shouldPauseNonCriticalSync() },
        onPeerEndpointDiscovered = { peerId, host, tcpPort, transport ->
            packetCoordinator.upsertDiscoveredPeer(peerId, host, tcpPort, transport)
        },
        onPacketReceived = { peerId, packet, transport ->
            handleIncomingPacket(peerId, null, null, packet, transport)
        },
        onPeerDisconnected = { peerId, transport ->
            handleTransportDrop(peerId, transport)
        }
    )

    private val wifiDirectTransport: WifiDirectTransport = WifiDirectTransport(
        context = context,
        onGroupReady = { isGroupOwner, groupOwnerIp ->
            if (!lanTransport.isRunning) lanTransport.start(_health.value.isHubRole)
            ensureFileServerStarted()
            internetProxyServer.start()
            if (!isGroupOwner && groupOwnerIp.isNotBlank()) {
                lanTransport.connectToHost(groupOwnerIp, LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT)
                com.omni.syncbridge.network.CompanionInternetVpnService.startOrPrepare(
                    context.applicationContext,
                    groupOwnerIp,
                    internetProxyServer.listenPort
                )
            }
            refreshHealthInternal(if (isGroupOwner) "Wi-Fi Direct Group Owner ($groupOwnerIp)" else "Wi-Fi Direct Client -> $groupOwnerIp")
            if (fileAndStreamServer.state.value.isTransportElevating) {
                fileAndStreamServer.onFileExplorerOpened(_peers.value, _health.value)
            }
        },
        onPeersUpdated = { devices ->
            refreshHealthInternal("Wi-Fi Direct peers: ${devices.size}")
        }
    )

    val bluetoothTransport: BluetoothRfcommTransport = BluetoothRfcommTransport(
        context = context,
        scope = scope,
        localHandshakeProvider = localHandshakeFactory,
        signalMonitor = signalMonitor,
        onPacketReceived = { peerKey, btAddress, btName, packet ->
            handleIncomingPacket(peerKey, btAddress, btName, packet, TransportType.BLUETOOTH_RFCOMM)
        },
        onAudioStreamConnected = { peerKey, input, output ->
            activeBtAudioStreams[peerKey] = input to output
            _audioStreams.tryEmit(Triple(peerKey, input, output))
            refreshHealthInternal("BT Audio RFCOMM linked: $peerKey")
        },
        onPeerDisconnected = { peerKey ->
            activeBtAudioStreams.remove(peerKey)
            handleTransportDrop(peerKey, TransportType.BLUETOOTH_RFCOMM)
        },
        onBluetoothStateChanged = { enabled ->
            refreshHealthInternal(if (enabled) "Bluetooth adapter ON" else "Bluetooth adapter OFF")
            if (enabled && _health.value.isStarted && !_health.value.isBluetoothPausedOnHotspot) {
                triggerSelfHealNow("Bluetooth restored")
            } else if (!enabled && _health.value.isStarted && !_health.value.isBluetoothPausedOnHotspot) {
                scheduleBackoffHeal("Bluetooth dropped")
            }
        }
    )

    val discoveredBtDevices: StateFlow<List<DiscoveredBtDevice>> = bluetoothTransport.discoveredDevices
    val discoveredLanPeers: StateFlow<List<DiscoveredLanPeer>> = lanTransport.discoveredLanPeers

    val idlePowerController: IdlePowerStateController by lazy {
        IdlePowerStateController(
            onAlertTriggered = { alert ->
                sendPacket(alert.copy(deviceId = localDeviceId), targetDeviceId = null, preferLowPowerBt = true)
            }
        )
    }

    val watchdogHealer: TransportWatchdogHealer by lazy {
        TransportWatchdogHealer(
            scope = scope,
            settingsStore = settingsStore,
            backpackManager = backpackManager,
            bluetoothTransport = bluetoothTransport,
            lanTransport = lanTransport,
            wifiDirectTransport = wifiDirectTransport,
            signalMonitor = signalMonitor,
            healthStateReader = { _health.value },
            healthStateUpdater = { updater -> _health.value = _health.value.updater() },
            snapshotProvider = {
                val base = getLocalPeerSnapshot()
                val isBusy = audioEngine.state.value.isPlayingLocalMedia ||
                    audioEngine.state.value.isStreamingRemoteFile ||
                    fileAndStreamServer.state.value.activeTransfers.isNotEmpty()
                idlePowerController.evaluatePowerState(
                    batteryPct = base.batteryPct,
                    tempCelsius = base.tempCelsius,
                    isBackpackMode = _health.value.isBackpackMode,
                    hasActiveTransfersOrStreams = isBusy
                )
                base
            },
            reconnectSavedBtPeers = { reconnectSavedBluetoothPeers() },
            pruneStalePeersAction = { pruneStalePeers() },
            refreshHealthAction = { note -> refreshHealthInternal(note) },
            txCounterIncrement = { txPacketCounter.incrementAndGet() },
            meshPeersProvider = { peers.value },
            heartbeatIntervalProvider = { idlePowerController.powerState.value.heartbeatIntervalMs },
            wifiThrottledProvider = { idlePowerController.powerState.value.isWifiRadioThrottled },
            isIdleEcoProvider = { idlePowerController.powerState.value.isIdleEcoMode }
        )
    }

    val hotspotCoordinator: HotspotConnectionCoordinator by lazy {
        HotspotConnectionCoordinator(
            scope = scope,
            hotspotWakeController = hotspotWakeController,
            lanTransport = lanTransport,
            healthStateReader = { _health.value },
            healthStateUpdater = { updater -> _health.value = _health.value.updater() },
            packetCoordinatorProvider = { packetCoordinator },
            sendPacketAction = { pkt, target, preferBt -> sendPacket(pkt, target, preferBt) },
            refreshHealthAction = { note -> refreshHealthInternal(note) }
        )
    }
    private var stateCollectorsJob: Job? = null

    @Volatile
    private var isBackpackMode: Boolean = false

    val audioEngine: MultiSpeakerAudioEngine by lazy {
        MultiSpeakerAudioEngine(context = context, localDeviceId = localDeviceId, routerProvider = { this })
    }
    val headphoneController: HeadphoneMultipointController by lazy {
        HeadphoneMultipointController(context = context, onSendPacket = { sendPacket(it) })
    }
    val personalDataSyncManager: PersonalDataSyncManager by lazy {
        PersonalDataSyncManager(
            context = context,
            localDeviceIdProvider = { localDeviceId },
            autoCopyOtpProvider = { settingsStore.autoCopyIncomingOtp.value },
            onSendPacket = { sendPacket(it) }
        )
    }
    val telecomBridge: TelecomAndTruecallerBridge by lazy {
        TelecomAndTruecallerBridge(
            context = context,
            headphoneController = headphoneController,
            onSendPacket = { sendPacket(it) },
            onCallEnded = { personalDataSyncManager.onCallEnded() }
        )
    }
    /**
     * Fixes FILE-1: Wires `sessionTokenProvider = { qrPairingManager.getOrCreateSessionAuthToken() }`
     * and expands `authorizedPeerIpsProvider` to include both live and saved peer IPs so HTTP
     * `/api/list`, `/api/stream`, and `/api/upload` never fail with `403 Forbidden`!
     */
    val fileAndStreamServer: RemoteFileAndStreamServer by lazy {
        RemoteFileAndStreamServer(
            context = context,
            port = RemoteFileAndStreamServer.HTTP_PORT,
            onRequestHighBandwidthElevation = { requestHighBandwidthLink() },
            sessionTokenProvider = { qrPairingManager.getOrCreateSessionAuthToken() },
            authorizedPeerIpsProvider = {
                val liveIps = peerMap.values.mapNotNull { it.ipAddress }
                val savedIps = settingsStore.savedPeers.value.mapNotNull { it.lastIp }
                val activeTcpIps = lanTransport.connectedRemoteIps()
                (liveIps + savedIps + activeTcpIps).toSet()
            },
            requireUserApprovalProvider = { settingsStore.requireFileAcceptConfirmation.value }
        ).apply {
            quickShareResolver = { token -> clipboardAndQuickShareManager.resolveQuickShareToken(token) }
            peerTokenResolver = { targetIp ->
                peerMap.values.firstOrNull { it.ipAddress == targetIp }?.capabilities?.sessionAuthToken?.takeIf { it.isNotBlank() }
                    ?: settingsStore.savedPeers.value.firstOrNull { it.lastIp == targetIp }?.sessionAuthToken?.takeIf { it.isNotBlank() }
                    ?: peerMap.values.firstOrNull { it.capabilities.sessionAuthToken.isNotBlank() }?.capabilities?.sessionAuthToken
                    ?: settingsStore.savedPeers.value.firstOrNull { it.sessionAuthToken.isNotBlank() }?.sessionAuthToken
            }
        }
    }

    val backpackManager: BackpackAndPowerManager = BackpackAndPowerManager(
        context = context,
        localDeviceId = localDeviceId,
        onSendPacket = { packet -> sendPacket(packet, preferLowPowerBt = true) },
        onBackpackChanged = { enabled ->
            isBackpackMode = enabled
            _health.value = _health.value.copy(isBackpackMode = enabled)
        },
        moduleController = object : ModuleLifecycleController {
            override fun onAudioEngineToggled(enabled: Boolean) = audioEngine.setEngineEnabled(enabled)
            override fun onFileServerToggled(enabled: Boolean) {
                fileAndStreamServer.setModuleEnabled(enabled)
                if (enabled && settingsStore.connectionPriority.value != ConnectionPriority.BLUETOOTH_LOW_POWER) {
                    ensureFileServerStarted()
                }
            }
            override fun onSmsSyncToggled(enabled: Boolean) = personalDataSyncManager.setSmsSyncEnabled(enabled)
            override fun onTruecallerScraperToggled(enabled: Boolean) = telecomBridge.setTruecallerHarvesterEnabled(enabled)
            override fun onSingleHeadphoneBypassToggled(enabled: Boolean) {
                headphoneController.setRoutingMode(if (enabled) HeadphoneRoutingMode.SINGLE_POINT_BYPASS else HeadphoneRoutingMode.MULTIPOINT)
            }
            override fun onHeartbeatAutoHealToggled(enabled: Boolean) {
                if (enabled && _health.value.isStarted && !watchdogHealer.isWatchdogActive) startWatchdogLoop()
            }
        }
    )

    fun start(hubMode: Boolean = settingsStore.resolveIsHubRole(), backpackMode: Boolean = false) {
        isBackpackMode = backpackMode
        val priority = settingsStore.connectionPriority.value
        val btLowPowerOnlyOnStartup = priority == ConnectionPriority.BLUETOOTH_LOW_POWER

        _health.value = _health.value.copy(
            isStarted = true,
            isHubRole = hubMode,
            isBackpackMode = backpackMode,
            isBluetoothPausedOnHotspot = false,
            localIpv4 = lanTransport.getPrimaryLocalIpv4(),
            isBluetoothEnabled = bluetoothTransport.isBluetoothEnabled()
        )

        val savedModules = settingsStore.powerModules.value
        val savedCalibration = settingsStore.audioCalibration.value
        val savedRoutingMode = settingsStore.headphoneRoutingMode.value
        val savedMac = settingsStore.savedHeadphoneMac.value

        powerTaskGateMonitor.start()
        clipboardAndQuickShareManager.start()
        bluetoothTransport.start()

        if (!btLowPowerOnlyOnStartup) {
            lanTransport.start(hubMode, settingsStore.topologyMode.value)
            wifiDirectTransport.start()
            internetProxyServer.start()
        }

        backpackManager.startWatchdogs()
        backpackManager.initializeModules(savedModules)
        backpackManager.setSpeakerFirewallEnabled(settingsStore.backpackSpeakerFirewallEnabled.value)
        backpackManager.setBackpackMode(backpackMode, broadcastToPeers = false)
        audioEngine.attachToRouter()
        audioEngine.applyCalibrationSettings(
            actionDelayMs = savedCalibration.actionDelayMs,
            masterSpeakerDelayMs = savedCalibration.masterSpeakerDelayMs,
            perDeviceOffsetMap = savedCalibration.perDeviceOffsetMap
        )
        audioEngine.setLocalSpeakerMonitorEnabled(settingsStore.localSpeakerMonitorEnabled.value)
        audioEngine.setAudioQualityPreset(settingsStore.audioQualityPreset.value)
        audioEngine.setAudioEqPreset(settingsStore.audioEqPreset.value)
        audioEngine.setEngineEnabled(savedModules.isAudioEngineEnabled)
        headphoneController.start()
        headphoneController.setRoutingMode(savedRoutingMode)
        if (savedMac.isNotBlank()) headphoneController.selectTargetHeadphone(savedMac)
        telecomBridge.start()
        telecomBridge.setTruecallerHarvesterEnabled(savedModules.isTruecallerScraperEnabled)
        telecomBridge.setSelectedSimSlotIndex(settingsStore.preferredOutgoingSimSlot.value)
        personalDataSyncManager.start()
        personalDataSyncManager.setSmsSyncEnabled(savedModules.isSmsSyncEnabled)
        personalDataSyncManager.setSelectedSimSlotIndex(settingsStore.preferredOutgoingSimSlot.value)
        CallNotificationListener.onNotificationCallback = { pkt ->
            if (_health.value.isHubRole && notificationFilterManager.shouldForwardNotification(pkt.packageName)) {
                sendPacket(pkt.copy(sourceDeviceId = localDeviceId))
            }
        }
        fileAndStreamServer.setModuleEnabled(savedModules.isFileServerEnabled)
        fileAndStreamServer.setRequireFileAcceptConfirmation(settingsStore.requireFileAcceptConfirmation.value)
        if (!btLowPowerOnlyOnStartup && savedModules.isFileServerEnabled) {
            fileAndStreamServer.startServer(lanTransport.getPrimaryLocalIpv4())
        }

        observeSubStates()
        startHeartbeatLoop()
        startWatchdogLoop()
        refreshHealthInternal(
            if (btLowPowerOnlyOnStartup) "Bluetooth Low-Power Mode active (Wi-Fi & HTTP port 45457 dormant)"
            else "Hybrid transports active"
        )
    }

    fun ensureFileServerStarted() {
        if (settingsStore.powerModules.value.isFileServerEnabled) {
            fileAndStreamServer.startServer(lanTransport.getPrimaryLocalIpv4())
        }
    }

    fun stop() {
        watchdogHealer.cancelAll()
        stateCollectorsJob?.cancel()
        stateCollectorsJob = null
        CallNotificationListener.onNotificationCallback = null
        qrPairingManager.stopCameraQrScanner()
        universalCastEngine.stopAll()
        clipboardAndQuickShareManager.stop()
        powerTaskGateMonitor.stop()
        internetProxyServer.stop()
        fileAndStreamServer.stopServer()
        personalDataSyncManager.stop()
        telecomBridge.stop()
        headphoneController.stop()
        backpackManager.stopWatchdogs()
        hotspotWakeController.stopLocalHotspot()
        hotspotWakeController.disconnectRemoteHotspot()
        lanTransport.stop()
        wifiDirectTransport.stop()
        bluetoothTransport.stop()
        peerMap.clear()
        _peers.value = emptyList()
        _health.value = TransportHealthState(isStarted = false, localDeviceId = localDeviceId, lastWatchdogNote = "Stopped")
    }

    fun destroy() {
        CallNotificationListener.onNotificationCallback = null
        qrPairingManager.stopCameraQrScanner()
        notificationFilterManager.destroy()
        fileAndStreamServer.destroy()
        personalDataSyncManager.destroy()
        telecomBridge.destroy()
        headphoneController.destroy()
        audioEngine.release()
        stop()
        scope.cancel()
    }

    fun setRole(hubMode: Boolean) {
        lanTransport.updateRoleFilter(hubMode, settingsStore.topologyMode.value)
        cachedCapabilities = null
        _health.value = _health.value.copy(isHubRole = hubMode)
        refreshHealthInternal(if (hubMode) "Switched to Host role" else "Switched to Receiver role")
    }

    fun connectLanPeer(peer: DiscoveredLanPeer) {
        if (!lanTransport.isRunning) {
            lanTransport.start(_health.value.isHubRole, settingsStore.topologyMode.value)
        }
        ensureFileServerStarted()
        lanTransport.connectToHost(peer.host, peer.tcpPort, expectedPeerId = peer.deviceId)
        refreshHealthInternal("Connecting to ${peer.deviceName} (${peer.host})...")
    }

    fun setBackpackMode(enabled: Boolean) {
        backpackManager.setBackpackMode(enabled, broadcastToPeers = true)
        refreshHealthInternal(if (enabled) "Backpack Mode armed" else "Backpack Mode disarmed")
    }

    fun getActiveBtAudioStreams(): Map<String, Pair<InputStream, OutputStream>> = activeBtAudioStreams.toMap()

    fun sendBtAudioFrame(framedPayload: ByteArray, allowedPeerIds: Set<String>? = null): Boolean {
        if (activeBtAudioStreams.isEmpty()) return false
        var sentAny = false
        activeBtAudioStreams.forEach { (peerKey, pair) ->
            if (allowedPeerIds != null && allowedPeerIds.isNotEmpty() && !allowedPeerIds.contains(peerKey)) return@forEach
            val ok = runCatching {
                synchronized(pair.second) {
                    pair.second.write(framedPayload)
                    pair.second.flush()
                }
                true
            }.getOrDefault(false)
            if (ok) sentAny = true else activeBtAudioStreams.remove(peerKey)
        }
        return sentAny
    }

    fun sendPacket(packet: ControlPacket, targetDeviceId: String? = null, preferLowPowerBt: Boolean = false): Boolean {
        if (packet !is ControlPacket.HeartbeatPacket && packet !is ControlPacket.HeartbeatBurstPing && packet !is ControlPacket.ClockPingPong) {
            idlePowerController.notifyUserActivity()
        }
        val forceBt = preferLowPowerBt ||
            packet is ControlPacket.HeartbeatBurstPing ||
            packet is ControlPacket.HotspotWakeCommand ||
            packet is ControlPacket.HotspotPasswordRequestPacket ||
            packet is ControlPacket.HotspotPasswordResponsePacket
        var sent = if (forceBt) {
            bluetoothTransport.sendPacket(targetDeviceId, packet) || lanTransport.sendPacket(targetDeviceId, packet)
        } else {
            lanTransport.sendPacket(targetDeviceId, packet) || bluetoothTransport.sendPacket(targetDeviceId, packet)
        }
        if (!sent && !targetDeviceId.isNullOrBlank()) {
            sent = if (forceBt) {
                bluetoothTransport.sendPacket(null, packet) || lanTransport.sendPacket(null, packet)
            } else {
                lanTransport.sendPacket(null, packet) || bluetoothTransport.sendPacket(null, packet)
            }
        }
        if (sent) txPacketCounter.incrementAndGet()
        return sent
    }

    fun escalateToWifiDirect() {
        if (!lanTransport.isRunning) lanTransport.start(_health.value.isHubRole)
        ensureFileServerStarted()
        internetProxyServer.start()
        wifiDirectTransport.start()
        if (_health.value.isHubRole) wifiDirectTransport.createGroupOnDemand() else wifiDirectTransport.discoverPeers()
        refreshHealthInternal("Escalating link to Wi-Fi Direct P2P...")
    }

    fun escalateToSystemHotspot(preferredBand: HotspotBand = HotspotBand.BAND_5GHZ, targetPeerKey: String? = null) {
        scope.launch {
            refreshHealthInternal("Activating Remote Hotspot & Internet Sharing Proxy...")
            if (!lanTransport.isRunning) lanTransport.start(_health.value.isHubRole)
            ensureFileServerStarted()
            internetProxyServer.start()
            if (!targetPeerKey.isNullOrBlank()) {
                val sent = requestRemoteHotspotOverBt(targetPeerKey = targetPeerKey, enableHotspot = true, preferredBand = preferredBand)
                val localIp = lanTransport.getPrimaryLocalIpv4() ?: "192.168.43.1"
                sendPacket(
                    ControlPacket.HotspotStatusPacket(
                        isActive = true,
                        ssid = hotspotWakeController.state.value.ssid,
                        internetSharedNatively = hotspotWakeController.state.value.isSystemTetheredHotspot,
                        isProxyRunning = internetProxyServer.isRunning,
                        proxyPort = internetProxyServer.listenPort,
                        hostIp = localIp,
                        statusMessage = if (sent) "Remote Hotspot & Internet Proxy (:45458) active" else "Internet Proxy (:45458) active"
                    ),
                    targetDeviceId = targetPeerKey
                )
                if (!sent && _health.value.isHubRole) {
                    hotspotWakeController.startSystemTetheredHotspot(preferredBand)
                }
            } else if (_health.value.isHubRole) {
                hotspotWakeController.startSystemTetheredHotspot(preferredBand)
            } else {
                requestRemoteHotspotOverBt(targetPeerKey = null, enableHotspot = true, preferredBand = preferredBand)
            }
        }
    }

    fun setBluetoothEnabledWhileOnHotspot(enabled: Boolean, peerId: String? = null) {
        if (!enabled) {
            _health.value = _health.value.copy(isBluetoothPausedOnHotspot = true)
            if (peerId != null) {
                val savedMac = settingsStore.getSavedPeer(peerId)?.btMac ?: bluetoothTransport.getPeerMacAddress(peerId)
                if (!savedMac.isNullOrBlank()) bluetoothTransport.disconnectDevice(savedMac)
            } else {
                bluetoothTransport.stop()
            }
            refreshHealthInternal("Bluetooth RFCOMM paused (Hotspot TCP link active)")
        } else {
            _health.value = _health.value.copy(isBluetoothPausedOnHotspot = false)
            if (!bluetoothTransport.isRunning) bluetoothTransport.start()
            val savedMac = peerId?.let { settingsStore.getSavedPeer(it)?.btMac }
            if (!savedMac.isNullOrBlank()) {
                bluetoothTransport.connectToDevice(savedMac)
            } else {
                reconnectSavedBluetoothPeers()
                bluetoothTransport.connectToPairedDevices()
            }
            refreshHealthInternal("Bluetooth RFCOMM re-enabled via saved MAC")
        }
    }

    fun requestHotspotPasswordFromHost(targetPeerId: String? = null): Boolean {
        val packet = ControlPacket.HotspotPasswordRequestPacket(localDeviceId, localDeviceName)
        val sent = sendPacket(packet, targetDeviceId = targetPeerId, preferLowPowerBt = true)
        refreshHealthInternal(if (sent) "Requested Hotspot password from Host over Bluetooth..." else "Unable to send Hotspot password request")
        return sent
    }

    fun buildLocalQrPairingPayload(): ControlPacket.QrPairingPayload {
        val activeGroup = qrPairingManager.activeGroupPayload.value
        val wfStatus = _health.value.wifiDirectStatus
        val (hasSim, _) = signalMonitor.readLocalCellularTelemetry()
        val currentLanIp = lanTransport.getPrimaryLocalIpv4()
        return ControlPacket.QrPairingPayload(
            deviceId = localDeviceId,
            deviceName = localDeviceName,
            btMac = "",
            wifiDirectMac = "",
            topologyMode = settingsStore.topologyMode.value,
            lastKnownIp = currentLanIp,
            lanIpv4 = currentLanIp.orEmpty(),
            lanPrefixLength = 24,
            wifiDirectSsid = activeGroup?.wifiDirectSsid?.ifBlank { wfStatus.groupNetworkName.orEmpty() } ?: wfStatus.groupNetworkName.orEmpty(),
            wifiDirectPassphrase = activeGroup?.wifiDirectPassphrase.orEmpty(),
            groupOwnerIp = wfStatus.groupOwnerIp ?: WifiDirectQrPairingManager.DEFAULT_GROUP_OWNER_IP,
            controlPort = LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT,
            sessionAuthToken = qrPairingManager.getOrCreateSessionAuthToken(),
            hasSimCard = hasSim
        )
    }

    fun prepareWifiDirectQrGroup(onUpdated: (ControlPacket.QrPairingPayload) -> Unit = {}) {
        if (!lanTransport.isRunning) lanTransport.start(_health.value.isHubRole)
        ensureFileServerStarted()
        lanTransport.broadcastDiscoveryBeaconOnce()
        internetProxyServer.start()
        wifiDirectTransport.start()
        qrPairingManager.prepareWifiDirectGroupForQr(buildLocalQrPairingPayload(), onUpdated)
    }

    fun connectFromQrPayload(payload: ControlPacket.QrPairingPayload) {
        val existingSaved = settingsStore.getSavedPeer(payload.deviceId)
        val fastLanIp = payload.lanIpv4.ifBlank { payload.lastKnownIp.orEmpty() }
        val targetIp = fastLanIp.ifBlank {
            payload.groupOwnerIp.ifBlank { WifiDirectQrPairingManager.DEFAULT_GROUP_OWNER_IP }
        }
        val targetPort = if (payload.controlPort > 0) payload.controlPort else LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT
        settingsStore.upsertSavedPeer(
            SavedPeerRecord(
                deviceId = payload.deviceId,
                customName = existingSaved?.customName ?: payload.deviceName,
                btMac = existingSaved?.btMac.orEmpty(),
                wifiDirectMac = payload.wifiDirectMac.ifBlank { existingSaved?.wifiDirectMac.orEmpty() },
                lastIp = targetIp,
                isDefault = existingSaved?.isDefault ?: settingsStore.savedPeers.value.isEmpty(),
                savedHotspotSsid = payload.wifiDirectSsid.ifBlank { existingSaved?.savedHotspotSsid },
                savedHotspotPassword = payload.wifiDirectPassphrase.ifBlank { existingSaved?.savedHotspotPassword },
                hasSimCard = payload.hasSimCard || (existingSaved?.hasSimCard == true),
                topologyMode = payload.topologyMode,
                sessionAuthToken = payload.sessionAuthToken.ifBlank { existingSaved?.sessionAuthToken.orEmpty() }
            )
        )
        if (!lanTransport.isRunning) lanTransport.start(_health.value.isHubRole)
        ensureFileServerStarted()
        internetProxyServer.start()

        scope.launch {
            if (fastLanIp.isNotBlank() && fastLanIp != WifiDirectQrPairingManager.DEFAULT_GROUP_OWNER_IP) {
                refreshHealthInternal("Checking shared Wi-Fi / Hotspot fast link to $fastLanIp...")
                val fastConnected = lanTransport.tryFastConnectToHost(
                    host = fastLanIp,
                    port = targetPort,
                    expectedPeerId = payload.deviceId,
                    timeoutMs = 450
                )
                if (fastConnected) {
                    packetCoordinator.upsertDiscoveredPeer(
                        peerId = payload.deviceId,
                        host = fastLanIp,
                        tcpPort = targetPort,
                        transport = TransportType.LAN_MDNS
                    )
                    refreshHealthInternal("Fast QR paired over shared Wi-Fi/Hotspot -> ${payload.deviceName} ($fastLanIp)")
                    return@launch
                }
            }
            qrPairingManager.joinScannedWifiDirectGroup(payload) { groupOwnerIp, port ->
                lanTransport.connectToHost(host = groupOwnerIp, port = port, expectedPeerId = payload.deviceId)
                refreshHealthInternal("QR Wi-Fi Direct paired -> ${payload.deviceName} ($groupOwnerIp:$port)")
            }
        }
    }

    fun connectSavedPeerByIp(peerId: String, ipAddress: String) {
        if (!lanTransport.isRunning) lanTransport.start(_health.value.isHubRole)
        ensureFileServerStarted()
        lanTransport.broadcastDiscoveryBeaconOnce()
        lanTransport.connectToHost(
            host = ipAddress,
            port = LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT,
            expectedPeerId = peerId
        )
        refreshHealthInternal("Connecting over Wi-Fi TCP -> $ipAddress")
    }

    fun reconnectSavedBluetoothPeers() {
        settingsStore.savedPeers.value
            .sortedByDescending { it.isDefault }
            .forEach { record ->
                if (record.btMac.isNotBlank()) {
                    bluetoothTransport.connectToDevice(record.btMac)
                }
            }
    }

    fun requestHighBandwidthLink() {
        ensureFileServerStarted()
        if (lanTransport.connectedPeerIds().isNotEmpty()) {
            refreshHealthInternal("High-bandwidth TCP link already active")
            return
        }
        if (!lanTransport.isRunning) lanTransport.start(_health.value.isHubRole)
        lanTransport.broadcastDiscoveryBeaconOnce()
        wifiDirectTransport.start()
        when (settingsStore.connectionPriority.value) {
            ConnectionPriority.WIFI_HOTSPOT_FIRST -> escalateToSystemHotspot(HotspotBand.BAND_5GHZ)
            ConnectionPriority.WIFI_DIRECT_FIRST, ConnectionPriority.BLUETOOTH_LOW_POWER -> escalateToWifiDirect()
        }
    }

    fun triggerBluetoothReconnect() {
        reconnectSavedBluetoothPeers()
        bluetoothTransport.connectToPairedDevices()
        refreshHealthInternal("Bluetooth RFCOMM scan/connect triggered")
    }

    fun startBtDiscoveryScan(): Boolean {
        if (lanTransport.isRunning) lanTransport.broadcastDiscoveryBeaconOnce()
        val started = bluetoothTransport.startDiscoveryScan()
        refreshHealthInternal(if (started) "Bluetooth & LAN discovery scan active" else "Bluetooth scan unavailable")
        return started
    }

    fun stopBtDiscoveryScan() {
        bluetoothTransport.stopDiscoveryScan()
        refreshHealthInternal("Bluetooth discovery scan stopped")
    }

    fun connectBtDevice(macAddress: String) {
        bluetoothTransport.connectToDevice(macAddress)
        refreshHealthInternal("Connecting Bluetooth RFCOMM -> $macAddress")
    }

    fun disconnectBtDevice(macAddress: String) {
        bluetoothTransport.disconnectDevice(macAddress)
        refreshHealthInternal("Disconnected Bluetooth RFCOMM -> $macAddress")
    }

    fun disconnectPeerKeepSaved(peerId: String) {
        peerMap[peerId]?.let { packetCoordinator.autoPersistConnectedPeer(it, btAddress = null) }
        settingsStore.disconnectPeerKeepSaved(peerId)
        val btMac = settingsStore.getSavedPeer(peerId)?.btMac ?: bluetoothTransport.getPeerMacAddress(peerId)
        if (!btMac.isNullOrBlank()) bluetoothTransport.disconnectDevice(btMac) else bluetoothTransport.disconnectDevice(peerId)
        lanTransport.disconnectPeer(peerId)
        peerMap.remove(peerId)
        publishPeersInternal()
        refreshHealthInternal("Disconnected $peerId (kept in saved devices)")
    }

    fun sendNotificationAction(notifKey: String, dismiss: Boolean = false, replyText: String? = null, targetDeviceId: String? = null): Boolean {
        val sent = sendPacket(ControlPacket.NotificationActionCommand(notifKey, dismiss, replyText), targetDeviceId = targetDeviceId)
        if (dismiss && sent) notificationFilterManager.removeLocalNotification(notifKey)
        return sent
    }

    fun requestRemoteHotspotOverBt(targetPeerKey: String? = null, enableHotspot: Boolean = true, preferredBand: HotspotBand = HotspotBand.BAND_5GHZ): Boolean {
        val sent = bluetoothTransport.sendHotspotWake(targetPeerKey = targetPeerKey, enableHotspot = enableHotspot, preferredBand = preferredBand)
        refreshHealthInternal(if (sent) "Sent Hotspot wake (${preferredBand.label}) over Bluetooth RFCOMM" else "No Bluetooth peer for HotspotWakeCommand")
        return sent
    }

    fun connectToWifiP2pPeer(deviceAddress: String, groupOwnerIntent: Int = if (_health.value.isHubRole) WifiDirectTransport.HUB_GROUP_OWNER_INTENT else WifiDirectTransport.COMPANION_GROUP_OWNER_INTENT) {
        if (!lanTransport.isRunning) lanTransport.start(_health.value.isHubRole)
        wifiDirectTransport.start()
        wifiDirectTransport.connectToWifiP2pPeer(deviceAddress, groupOwnerIntent)
    }

    fun handleIncomingSystemAlert(peerKey: String, alert: ControlPacket.SystemAlertPacket) {
        val note = "Alert from ${alert.deviceId}: ${alert.title} - ${alert.message}"
        _health.value = _health.value.copy(lastWatchdogNote = note)
    }

    fun getLocalPeerSnapshot(): PeerDeviceState {
        val fwState = backpackManager.state.value
        val audioState = audioEngine.state.value
        val activeTransport = when {
            _health.value.wifiDirectStatus.isGroupFormed -> TransportType.WIFI_DIRECT
            _health.value.hotspotWakeState.isActive || _health.value.hotspotWakeState.isClientBoundToRemoteHotspot -> TransportType.HOTSPOT_AP
            lanTransport.connectedPeerIds().isNotEmpty() -> TransportType.LAN_MDNS
            bluetoothTransport.connectedControlPeers().isNotEmpty() -> TransportType.BLUETOOTH_RFCOMM
            else -> TransportType.NONE
        }
        val firstBtPeer = bluetoothTransport.connectedControlPeers().firstOrNull()
        val sig = signalMonitor.readLocalSignalSnapshot(firstBtPeer)
        val caps = getOrRefreshLocalCapabilities(hasSim = sig.hasSimCard)
        val effectiveRole = when (val mode = settingsStore.topologyMode.value) {
            TopologyMode.SIMULTANEOUS -> if (_health.value.isHubRole) TopologyMode.HOST else TopologyMode.RECEIVER
            else -> mode
        }
        return PeerDeviceState(
            deviceId = localDeviceId,
            deviceName = localDeviceName,
            batteryPct = fwState.batteryThermal.batteryPct,
            tempCelsius = fwState.batteryThermal.tempCelsius,
            isCharging = fwState.batteryThermal.isCharging,
            isBackpackMode = fwState.isBackpackMode,
            activeTransport = activeTransport,
            connectedHeadsetName = fwState.connectedHeadsetName ?: headphoneController.state.value.targetHeadphoneName,
            isMultipointEnabled = headphoneController.state.value.routingMode == HeadphoneRoutingMode.MULTIPOINT,
            ipAddress = lanTransport.getPrimaryLocalIpv4(),
            httpStreamPort = fileAndStreamServer.getListeningPort(),
            lastSeenEpochMs = System.currentTimeMillis(),
            isTablet = settingsStore.deviceFormFactor.value == DeviceFormFactor.TABLET,
            isAudioPlaying = audioState.isCapturing || audioState.isReceiving || audioState.isPlayingLocalMedia,
            hasSimCard = sig.hasSimCard,
            cellularSignalBars = sig.cellularSignalBars,
            wifiSignalPercent = sig.wifiSignalPercent,
            btSignalPercent = sig.btSignalPercent,
            topologyMode = effectiveRole,
            capabilities = caps
        )
    }

    private fun observeSubStates() {
        stateCollectorsJob?.cancel()
        stateCollectorsJob = scope.launch {
            launch { wifiDirectTransport.status.collect { _health.value = _health.value.copy(wifiDirectStatus = it) } }
            launch { hotspotWakeController.state.collect { _health.value = _health.value.copy(hotspotWakeState = it) } }
            launch { settingsStore.savedPeers.collect { refreshPeersSavedMetadata() } }
            launch { settingsStore.defaultPeerId.collect { refreshPeersSavedMetadata() } }
            launch {
                var prevWifiThrottled = false
                idlePowerController.powerState.collect { power ->
                    if (power.isWifiRadioThrottled && !prevWifiThrottled) {
                        prevWifiThrottled = true
                        stepDownWifiRadiosForEco(power.statusNote)
                    } else if (!power.isWifiRadioThrottled && prevWifiThrottled) {
                        prevWifiThrottled = false
                        refreshHealthInternal("Active performance tier restored")
                    }
                }
            }
        }
    }

    fun stepDownWifiRadiosForEco(reason: String) {
        val isThermalEmergency = idlePowerController.powerState.value.isThermalThrottled
        // Never step down intentional Hotspot/LAN during normal Backpack Mode unless overheating
        if (!isThermalEmergency && (isBackpackMode || hotspotWakeController.state.value.isActive || lanTransport.connectedPeerIds().isNotEmpty())) {
            return
        }
        runCatching {
            if (_health.value.wifiDirectStatus.isGroupFormed) {
                wifiDirectTransport.teardownGroup()
            }
            hotspotWakeController.disconnectRemoteHotspot()
            val cm = context.getSystemService(ConnectivityManager::class.java)
            cm?.bindProcessToNetwork(null)
            refreshHealthInternal("Eco step-down: $reason")
        }
    }

    private fun refreshPeersSavedMetadata() {
        var changed = false
        peerMap.keys.toList().forEach { peerId ->
            peerMap.computeIfPresent(peerId) { _, existing ->
                val enriched = packetCoordinator.enrichPeerWithSavedRecord(existing, btAddress = null)
                if (enriched != existing) changed = true
                enriched
            }
        }
        if (changed) publishPeersInternal()
    }

    private fun startHeartbeatLoop() = watchdogHealer.startHeartbeatLoop()

    private fun startWatchdogLoop() = watchdogHealer.startWatchdogLoop()

    private fun triggerSelfHealNow(reason: String) = watchdogHealer.triggerSelfHealNow(reason)

    private fun scheduleBackoffHeal(reason: String) = watchdogHealer.scheduleBackoffHeal(reason)

    internal fun processIncomingPacketForTest(
        peerKey: String,
        btAddress: String? = null,
        fallbackName: String? = null,
        rawPacket: ControlPacket,
        transport: TransportType
    ) {
        handleIncomingPacket(peerKey, btAddress, fallbackName, rawPacket, transport)
    }

    private fun handleIncomingPacket(
        peerKey: String,
        btAddress: String?,
        fallbackName: String?,
        rawPacket: ControlPacket,
        transport: TransportType
    ) {
        rxPacketCounter.incrementAndGet()
        val effective = packetCoordinator.handleIncomingPacket(peerKey, btAddress, fallbackName, rawPacket, transport)
        _packets.tryEmit(effective)
    }

    internal fun joinHostHotspotAndConnectTcpInternal(
        ssid: String,
        passphrase: String,
        targetIp: String?,
        preferredBand: HotspotBand,
        expectedPeerId: String?
    ) = hotspotCoordinator.joinHostHotspotAndConnectTcp(ssid, passphrase, targetIp, preferredBand, expectedPeerId)

    internal fun connectTcpOverJoinedHotspotInternal(
        boundTargetIp: String?,
        fallbackTargetIp: String?,
        ssid: String,
        preferredBand: HotspotBand,
        expectedPeerId: String?
    ) = hotspotCoordinator.connectTcpOverJoinedHotspot(boundTargetIp, fallbackTargetIp, ssid, preferredBand, expectedPeerId)

    private fun handleTransportDrop(peerId: String, droppedTransport: TransportType) {
        val stillOnTcp = lanTransport.hasPeer(peerId)
        val stillOnBt = bluetoothTransport.hasPeer(peerId)
        if (!stillOnTcp && !stillOnBt) {
            peerMap.remove(peerId)
            publishPeersInternal()
            if (isBackpackMode) scheduleBackoffHeal("Peer $peerId dropped ($droppedTransport)")
        } else {
            val fallback = if (stillOnTcp) TransportType.LAN_MDNS else TransportType.BLUETOOTH_RFCOMM
            peerMap[peerId]?.let {
                peerMap[peerId] = it.copy(activeTransport = fallback)
                publishPeersInternal()
            }
        }
        refreshHealthInternal()
    }

    private fun pruneStalePeers() {
        val cutoff = System.currentTimeMillis() - PEER_STALE_TIMEOUT_MS
        var changed = false
        peerMap.entries.removeIf { (id, state) ->
            val stale = state.lastSeenEpochMs < cutoff && !lanTransport.hasPeer(id) && !bluetoothTransport.hasPeer(id)
            if (stale) changed = true
            stale
        }
        if (changed) publishPeersInternal()
    }

    internal fun publishPeersInternal() {
        _peers.value = peerMap.values
            .sortedWith(compareByDescending<PeerDeviceState> { it.isDefaultPeer }.thenByDescending { it.isSavedPeer }.thenBy { it.customAliasName ?: it.deviceName })
    }

    internal fun emitIncomingPongInternal(pair: Pair<String, ControlPacket.ClockPingPong>) {
        _incomingPongs.tryEmit(pair)
    }

    internal fun getPrimaryLocalIpv4Internal(): String? = lanTransport.getPrimaryLocalIpv4()

    internal fun refreshHealthInternal(note: String? = null) {
        val current = _health.value
        val power = idlePowerController.powerState.value
        _health.value = current.copy(
            localIpv4 = lanTransport.getPrimaryLocalIpv4(),
            isBluetoothEnabled = bluetoothTransport.isBluetoothEnabled(),
            bluetoothConnectedCount = bluetoothTransport.connectedControlPeers().size,
            tcpConnectedCount = lanTransport.connectedPeerIds().size,
            txPacketCount = txPacketCounter.get(),
            rxPacketCount = rxPacketCounter.get(),
            lastWatchdogNote = note ?: current.lastWatchdogNote,
            powerTier = power.tier,
            heartbeatIntervalMs = power.heartbeatIntervalMs,
            powerStatusNote = power.statusNote
        )
    }

    @SuppressLint("HardwareIds")
    private fun resolveLocalDeviceId(): String {
        val androidId = runCatching { Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) }.getOrNull()?.take(8)
        return "node-${androidId ?: "local01"}"
    }

    private fun resolveLocalDeviceName(): String {
        return listOfNotNull(Build.MANUFACTURER, Build.MODEL).joinToString(" ").replaceFirstChar { it.uppercase() }.ifBlank { "Android Node" }
    }

    companion object {
        private const val HEARTBEAT_INTERVAL_MS = 5_000L
        private const val PEER_STALE_TIMEOUT_MS = 20_000L
        val BACKOFF_STEPS_MS = longArrayOf(3_000L, 6_000L, 15_000L, 30_000L)
    }
}
