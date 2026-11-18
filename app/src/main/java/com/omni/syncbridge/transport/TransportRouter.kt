package com.omni.syncbridge

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.provider.Settings
import com.omni.syncbridge.data.ActivityLogCategory
import com.omni.syncbridge.data.ActivityLogStore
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
    val activityLogStore: ActivityLogStore = ActivityLogStore(context.applicationContext)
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
    val walkieTalkieController: com.omni.syncbridge.audio.WalkieTalkieController by lazy {
        com.omni.syncbridge.audio.WalkieTalkieController(
            scope = scope,
            localDeviceIdProvider = { localDeviceId },
            onSendPacket = { pkt, targetId, preferBt -> sendPacket(pkt, targetDeviceId = targetId, preferLowPowerBt = preferBt) },
            onActivityLog = { title, detail, isErr ->
                activityLogStore.log(ActivityLogCategory.CALLS, title, detail, isError = isErr)
            }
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

    @Volatile
    private var isScanningActive: Boolean = false

    @Volatile
    private var activePendingPairing: PendingPairingSession? = null

    val bleRoleBeaconManager: BleRoleBeaconAndHandoverManager = BleRoleBeaconAndHandoverManager(
        context = context.applicationContext,
        onBeaconPeerDiscovered = { beacon ->
            bluetoothTransport.upsertBleBeaconPeer(
                macAddress = beacon.macAddress,
                deviceName = beacon.deviceName,
                rssi = beacon.rssi,
                peerDeviceId = beacon.peerDeviceId,
                advertisedRole = beacon.role,
                isTablet = beacon.isTablet
            )
        }
    )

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
            capabilities = caps,
            initialTelemetry = runCatching { getLocalPeerSnapshot() }.getOrNull()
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
    val wifiDirectDnsSdRoles: StateFlow<Map<String, TopologyMode>> = wifiDirectTransport.dnsSdRolesByAddress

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
            isIdleEcoProvider = { idlePowerController.powerState.value.isIdleEcoMode },
            onHealEvent = { title, detail, isErr ->
                activityLogStore.log(ActivityLogCategory.HEALS, title, detail, isError = isErr)
            }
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
            isBluetoothOnlyProvider = {
                val list = _peers.value
                list.isNotEmpty() && list.all {
                    it.ipAddress.isNullOrBlank() && it.activeTransport == TransportType.BLUETOOTH_RFCOMM
                }
            },
            onSendPacket = { pkt ->
                val targetPeerId = personalDataSyncManager.state.value.activePeerId.takeIf { it.isNotBlank() }
                sendPacket(pkt, targetDeviceId = targetPeerId)
            }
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
            onRequestBtFileList = { path ->
                sendPacket(ControlPacket.BtFileListPacket(requestPath = path), preferLowPowerBt = true)
            }
            activityLogger = { title, detail, isErr ->
                activityLogStore.log(ActivityLogCategory.FILES, title, detail, isError = isErr)
            }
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
            override fun onTruecallerScraperToggled(enabled: Boolean) = telecomBridge.setTruecallerHarvesterEnabled(enabled)
            override fun onSingleHeadphoneBypassToggled(enabled: Boolean) {
                headphoneController.setRoutingMode(if (enabled) HeadphoneRoutingMode.SINGLE_POINT_BYPASS else HeadphoneRoutingMode.MULTIPOINT)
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
        val effectiveRole = if (hubMode) TopologyMode.HOST else TopologyMode.RECEIVER
        bleRoleBeaconManager.startAdvertisingRole(
            localDeviceId = localDeviceId,
            localDeviceName = localDeviceName,
            role = effectiveRole,
            isTablet = settingsStore.deviceFormFactor.value == DeviceFormFactor.TABLET
        )

        if (!btLowPowerOnlyOnStartup) {
            lanTransport.start(hubMode, settingsStore.topologyMode.value)
            wifiDirectTransport.start()
            wifiDirectTransport.registerDnsSdRoleService(localDeviceId, localDeviceName, effectiveRole)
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
        audioEngine.setEngineEnabled(true)
        headphoneController.start()
        headphoneController.setRoutingMode(savedRoutingMode)
        if (savedMac.isNotBlank()) headphoneController.selectTargetHeadphone(savedMac)
        telecomBridge.start()
        telecomBridge.setTruecallerHarvesterEnabled(savedModules.isTruecallerScraperEnabled)
        telecomBridge.setSelectedSimSlotIndex(settingsStore.preferredOutgoingSimSlot.value)
        personalDataSyncManager.start()
        personalDataSyncManager.setSmsSyncEnabled(true)
        personalDataSyncManager.setSelectedSimSlotIndex(settingsStore.preferredOutgoingSimSlot.value)
        CallNotificationListener.onNotificationCallback = { pkt ->
            if (_health.value.isHubRole && notificationFilterManager.shouldForwardNotification(pkt.packageName)) {
                sendPacket(pkt.copy(sourceDeviceId = localDeviceId))
            }
        }
        fileAndStreamServer.setModuleEnabled(true)
        fileAndStreamServer.setRequireFileAcceptConfirmation(settingsStore.requireFileAcceptConfirmation.value)
        if (!btLowPowerOnlyOnStartup) {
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
        fileAndStreamServer.startServer(lanTransport.getPrimaryLocalIpv4())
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
        bleRoleBeaconManager.stopAll()
        bluetoothTransport.stop()
        isScanningActive = false
        activePendingPairing = null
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
        walkieTalkieController.destroy()
        audioEngine.release()
        stop()
        scope.cancel()
    }

    fun setRole(hubMode: Boolean) {
        val effectiveRole = if (hubMode) TopologyMode.HOST else TopologyMode.RECEIVER
        lanTransport.updateRoleFilter(hubMode, settingsStore.topologyMode.value)
        bleRoleBeaconManager.startAdvertisingRole(
            localDeviceId = localDeviceId,
            localDeviceName = localDeviceName,
            role = effectiveRole,
            isTablet = settingsStore.deviceFormFactor.value == DeviceFormFactor.TABLET
        )
        wifiDirectTransport.registerDnsSdRoleService(localDeviceId, localDeviceName, effectiveRole)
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

    private data class QueuedWakeCommand(
        val packet: ControlPacket,
        val targetDeviceId: String?,
        val preferLowPowerBt: Boolean,
        val enqueuedAtMs: Long = System.currentTimeMillis()
    )

    private val pendingWakeCommandQueue = ArrayDeque<QueuedWakeCommand>()
    private val wakeQueueLock = Any()

    private fun isWakeEligibleCommand(packet: ControlPacket): Boolean = when (packet) {
        is ControlPacket.CallActionCommand,
        is ControlPacket.SendSmsCommand,
        is ControlPacket.DataSyncRequest,
        is ControlPacket.DeltaSyncRequestPacket,
        is ControlPacket.NotificationActionCommand,
        is ControlPacket.NotificationDismissCommand -> true
        is ControlPacket.BtFileListPacket -> packet.listing == null
        is ControlPacket.BtSmallFileTransferPacket -> packet.isDownloadRequest
        else -> false
    }

    fun wakeAndReconnectDefaultPeer(preferredPeerId: String? = null): Boolean {
        val savedList = settingsStore.savedPeers.value
        if (savedList.isEmpty()) return false
        val targetRecord = preferredPeerId?.takeIf { it.isNotBlank() }?.let { id ->
            savedList.firstOrNull { it.deviceId == id }
        } ?: settingsStore.resolveDefaultSavedPeer() ?: return false

        var wokeAny = false
        if (targetRecord.btMac.isNotBlank() && !_health.value.isBluetoothPausedOnHotspot) {
            if (!bluetoothTransport.isRunning) bluetoothTransport.start()
            bluetoothTransport.connectToDevice(targetRecord.btMac)
            wokeAny = true
        }
        val savedIp = targetRecord.lastIp
        if (!savedIp.isNullOrBlank()) {
            if (!lanTransport.isRunning) {
                lanTransport.start(_health.value.isHubRole, settingsStore.topologyMode.value)
            }
            ensureFileServerStarted()
            lanTransport.connectToHost(
                host = savedIp,
                port = LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT,
                expectedPeerId = targetRecord.deviceId
            )
            wokeAny = true
        }
        if (wokeAny) {
            refreshHealthInternal("Waking ${targetRecord.customName ?: targetRecord.deviceId}...")
        }
        return wokeAny
    }

    fun sendHeartbeatPulseNow(preferredPeerId: String? = null): Boolean {
        val pulseSent = sendPacket(
            ControlPacket.HeartbeatPacket(
                state = getLocalPeerSnapshot(),
                sentAtEpochMs = System.currentTimeMillis()
            ),
            targetDeviceId = preferredPeerId?.takeIf { it.isNotBlank() }
        )
        val woke = if (!pulseSent) {
            wakeAndReconnectDefaultPeer(preferredPeerId)
        } else {
            false
        }
        if (pulseSent) {
            refreshHealthInternal("Heartbeat keep-alive pulse sent")
        }
        return pulseSent || woke
    }

    fun flushPendingWakeCommands(connectedPeerId: String? = null) {
        val now = System.currentTimeMillis()
        val toSend = mutableListOf<QueuedWakeCommand>()
        val remainingCount: Int
        synchronized(wakeQueueLock) {
            val iterator = pendingWakeCommandQueue.iterator()
            while (iterator.hasNext()) {
                val item = iterator.next()
                if (now - item.enqueuedAtMs > WAKE_COMMAND_TTL_MS) {
                    iterator.remove()
                } else if (connectedPeerId == null || item.targetDeviceId.isNullOrBlank() || item.targetDeviceId == connectedPeerId) {
                    toSend.add(item)
                    iterator.remove()
                }
            }
            remainingCount = pendingWakeCommandQueue.size
        }
        if (toSend.isNotEmpty()) {
            var delivered = 0
            for (cmd in toSend) {
                if (sendPacketDirectInternal(cmd.packet, cmd.targetDeviceId ?: connectedPeerId, cmd.preferLowPowerBt)) {
                    delivered++
                }
            }
            activityLogStore.log(
                ActivityLogCategory.HEALS,
                "Queue flushed",
                "Dispatched $delivered/${toSend.size} queued task(s) after wake",
                isError = delivered == 0
            )
        }
        _health.value = _health.value.copy(pendingWakeCommandCount = remainingCount)
    }

    fun pendingWakeCommandCountForTest(): Int = synchronized(wakeQueueLock) { pendingWakeCommandQueue.size }

    private fun sendPacketDirectInternal(packet: ControlPacket, targetDeviceId: String? = null, preferLowPowerBt: Boolean = false): Boolean {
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

    fun sendPacket(packet: ControlPacket, targetDeviceId: String? = null, preferLowPowerBt: Boolean = false): Boolean {
        if (packet !is ControlPacket.HeartbeatPacket && packet !is ControlPacket.HeartbeatBurstPing && packet !is ControlPacket.ClockPingPong) {
            idlePowerController.notifyUserActivity()
        }
        val sent = sendPacketDirectInternal(packet, targetDeviceId, preferLowPowerBt)
        if (!sent &&
            settingsStore.wakeOnDemandCommandsEnabled.value &&
            isWakeEligibleCommand(packet) &&
            settingsStore.savedPeers.value.isNotEmpty()
        ) {
            val now = System.currentTimeMillis()
            val queueSize: Int
            synchronized(wakeQueueLock) {
                pendingWakeCommandQueue.removeAll { now - it.enqueuedAtMs > WAKE_COMMAND_TTL_MS }
                if (pendingWakeCommandQueue.size >= MAX_WAKE_QUEUE_SIZE) {
                    pendingWakeCommandQueue.removeFirst()
                }
                pendingWakeCommandQueue.addLast(QueuedWakeCommand(packet, targetDeviceId, preferLowPowerBt, now))
                queueSize = pendingWakeCommandQueue.size
            }
            _health.value = _health.value.copy(pendingWakeCommandCount = queueSize)
            activityLogStore.log(
                ActivityLogCategory.HEALS,
                "Queued task for wake",
                "Queued ${packet::class.simpleName} ($queueSize pending)"
            )
            wakeAndReconnectDefaultPeer(targetDeviceId)
            return true
        }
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

    fun buildLocalQrPairingPayload(mode: QrTransportMode = QrTransportMode.WIFI): ControlPacket.QrPairingPayload {
        val activeGroup = qrPairingManager.activeGroupPayload.value
        val wfStatus = _health.value.wifiDirectStatus
        val (hasSim, _) = signalMonitor.readLocalCellularTelemetry()
        val currentLanIp = lanTransport.getPrimaryLocalIpv4()
        val token = qrPairingManager.getOrCreateSessionAuthToken()
        val pin6 = PacketCodec.computeSixDigitVerificationCode(
            deviceIdA = localDeviceId,
            deviceIdB = "QR",
            nonceA = token,
            nonceB = mode.name,
            transport = if (mode == QrTransportMode.BLUETOOTH) TransportType.BLUETOOTH_RFCOMM else TransportType.WIFI_DIRECT
        )
        val cachedBtMac = settingsStore.savedPeers.value.firstOrNull()?.btMac.orEmpty()
        return ControlPacket.QrPairingPayload(
            deviceId = localDeviceId,
            deviceName = localDeviceName,
            btMac = if (mode == QrTransportMode.BLUETOOTH) cachedBtMac else "",
            wifiDirectMac = "",
            topologyMode = settingsStore.topologyMode.value,
            lastKnownIp = currentLanIp,
            lanIpv4 = currentLanIp.orEmpty(),
            lanPrefixLength = 24,
            wifiDirectSsid = activeGroup?.wifiDirectSsid?.ifBlank { wfStatus.groupNetworkName.orEmpty() } ?: wfStatus.groupNetworkName.orEmpty(),
            wifiDirectPassphrase = activeGroup?.wifiDirectPassphrase.orEmpty(),
            groupOwnerIp = wfStatus.groupOwnerIp ?: WifiDirectQrPairingManager.DEFAULT_GROUP_OWNER_IP,
            controlPort = LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT,
            sessionAuthToken = token,
            hasSimCard = hasSim,
            qrTransportMode = mode,
            verificationCode6Digit = pin6
        )
    }

    fun prepareWifiDirectQrGroup(onUpdated: (ControlPacket.QrPairingPayload) -> Unit = {}) {
        if (!lanTransport.isRunning) lanTransport.start(_health.value.isHubRole)
        ensureFileServerStarted()
        lanTransport.broadcastDiscoveryBeaconOnce()
        internetProxyServer.start()
        wifiDirectTransport.start()
        qrPairingManager.prepareWifiDirectGroupForQr(buildLocalQrPairingPayload(QrTransportMode.WIFI), onUpdated)
    }

    fun connectFromQrPayload(payload: ControlPacket.QrPairingPayload) {
        val existingSaved = settingsStore.getSavedPeer(payload.deviceId)
        val fastLanIp = payload.lanIpv4.ifBlank { payload.lastKnownIp.orEmpty() }
        val targetIp = fastLanIp.ifBlank {
            payload.groupOwnerIp.ifBlank { WifiDirectQrPairingManager.DEFAULT_GROUP_OWNER_IP }
        }
        val targetPort = if (payload.controlPort > 0) payload.controlPort else LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT
        val effectiveBtMac = if (payload.qrTransportMode == QrTransportMode.BLUETOOTH) {
            payload.btMac.ifBlank {
                discoveredBtDevices.value.firstOrNull {
                    it.peerDeviceId == payload.deviceId || it.name.equals(payload.deviceName, ignoreCase = true)
                }?.macAddress ?: existingSaved?.btMac.orEmpty()
            }
        } else {
            existingSaved?.btMac.orEmpty()
        }

        settingsStore.upsertSavedPeer(
            SavedPeerRecord(
                deviceId = payload.deviceId,
                customName = existingSaved?.customName ?: payload.deviceName,
                btMac = effectiveBtMac,
                wifiDirectMac = payload.wifiDirectMac.ifBlank { existingSaved?.wifiDirectMac.orEmpty() },
                lastIp = if (payload.qrTransportMode == QrTransportMode.BLUETOOTH && fastLanIp.isBlank()) existingSaved?.lastIp else targetIp,
                isDefault = existingSaved?.isDefault ?: settingsStore.savedPeers.value.isEmpty(),
                savedHotspotSsid = payload.wifiDirectSsid.ifBlank { existingSaved?.savedHotspotSsid },
                savedHotspotPassword = payload.wifiDirectPassphrase.ifBlank { existingSaved?.savedHotspotPassword },
                hasSimCard = payload.hasSimCard || (existingSaved?.hasSimCard == true),
                topologyMode = payload.topologyMode,
                sessionAuthToken = payload.sessionAuthToken.ifBlank { existingSaved?.sessionAuthToken.orEmpty() }
            )
        )

        if (payload.qrTransportMode == QrTransportMode.BLUETOOTH) {
            if (!bluetoothTransport.isRunning) bluetoothTransport.start()
            bleRoleBeaconManager.startRoleFilteredScan()
            if (effectiveBtMac.isNotBlank()) {
                connectBtDevice(effectiveBtMac)
            } else {
                startBtDiscoveryScan()
            }
            refreshHealthInternal("Bluetooth QR paired -> ${payload.deviceName}")
            return
        }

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

    /**
     * Initiates a 6-digit mutual verification handshake with a discovered Bluetooth or Wi-Fi peer.
     * If the peer is already in `savedPeers` with a valid `sessionAuthToken`, includes an HMAC proof
     * so reconnect completes without showing the 6-digit dialog again.
     */
    fun initiatePairingWithPeer(
        peerDeviceId: String,
        peerDeviceName: String,
        peerRole: TopologyMode,
        transport: TransportType,
        btMac: String = "",
        ipAddress: String? = null
    ) {
        val sessionId = "pair-${System.currentTimeMillis()}"
        val initiatorNonce = WifiDirectQrPairingManager.generateSessionAuthToken(8)
        val saved = settingsStore.getSavedPeer(peerDeviceId)
            ?: btMac.takeIf { it.isNotBlank() }?.let { mac ->
                settingsStore.savedPeers.value.firstOrNull { it.btMac.equals(mac, ignoreCase = true) }
            }
        val provisionalCode = PacketCodec.computeSixDigitVerificationCode(
            deviceIdA = localDeviceId,
            deviceIdB = peerDeviceId.ifBlank { btMac.ifBlank { ipAddress.orEmpty() } },
            nonceA = initiatorNonce,
            nonceB = "INIT",
            transport = transport
        )

        if (saved == null) {
            activePendingPairing = PendingPairingSession(
                sessionId = sessionId,
                peerDeviceId = peerDeviceId.ifBlank { btMac.ifBlank { ipAddress.orEmpty() } },
                peerDeviceName = peerDeviceName,
                peerRole = peerRole,
                transport = transport,
                verificationCode = provisionalCode,
                isIncoming = false,
                peerBtMac = btMac,
                peerIpAddress = ipAddress
            )
            refreshHealthInternal("Verifying 6-digit code with $peerDeviceName...")
        }

        if (btMac.isNotBlank() && (transport == TransportType.BLUETOOTH_RFCOMM || transport == TransportType.BLE_GATT)) {
            connectBtDevice(btMac)
        } else if (!ipAddress.isNullOrBlank()) {
            connectSavedPeerByIp(peerDeviceId, ipAddress)
        }

        val effectiveRole = if (_health.value.isHubRole) TopologyMode.HOST else TopologyMode.RECEIVER
        val req = ControlPacket.PairRequestPacket(
            sessionId = sessionId,
            initiatorDeviceId = localDeviceId,
            initiatorDeviceName = localDeviceName,
            initiatorRole = effectiveRole,
            initiatorNonce = initiatorNonce,
            transport = transport,
            savedTokenHmac = saved?.sessionAuthToken.orEmpty()
        )
        scope.launch {
            kotlinx.coroutines.delay(250L)
            sendPacket(req, targetDeviceId = peerDeviceId.takeIf { it.isNotBlank() }, preferLowPowerBt = btMac.isNotBlank())
        }
    }

    fun acceptIncomingPairing() {
        val pending = activePendingPairing ?: return
        val token = qrPairingManager.getOrCreateSessionAuthToken()
        val effectiveRole = if (_health.value.isHubRole) TopologyMode.HOST else TopologyMode.RECEIVER
        val confirm = ControlPacket.PairConfirmPacket(
            sessionId = pending.sessionId,
            senderDeviceId = localDeviceId,
            senderDeviceName = localDeviceName,
            senderRole = effectiveRole,
            accepted = true,
            verificationCode = pending.verificationCode,
            sessionAuthToken = token
        )
        sendPacket(
            confirm,
            targetDeviceId = pending.peerDeviceId.takeIf { it.isNotBlank() },
            preferLowPowerBt = pending.transport == TransportType.BLUETOOTH_RFCOMM
        )
        val existing = settingsStore.getSavedPeer(pending.peerDeviceId)
        settingsStore.upsertSavedPeer(
            SavedPeerRecord(
                deviceId = pending.peerDeviceId,
                customName = existing?.customName ?: pending.peerDeviceName,
                btMac = pending.peerBtMac.ifBlank { existing?.btMac.orEmpty() },
                lastIp = pending.peerIpAddress ?: existing?.lastIp,
                isDefault = existing?.isDefault ?: settingsStore.savedPeers.value.isEmpty(),
                topologyMode = pending.peerRole,
                sessionAuthToken = token
            )
        )
        peerMap.computeIfPresent(pending.peerDeviceId) { _, state ->
            state.copy(
                isSavedPeer = true,
                connectionLifecycleState = ConnectionLifecycleState.CONNECTED
            )
        }
        activePendingPairing = null
        sendPacket(
            ControlPacket.HeartbeatPacket(
                state = getLocalPeerSnapshot(),
                sentAtEpochMs = System.currentTimeMillis()
            ),
            targetDeviceId = pending.peerDeviceId.takeIf { it.isNotBlank() }
        )
        publishPeersInternal()
        refreshHealthInternal("Paired & verified with ${pending.peerDeviceName}")
        replayActiveNotificationsToPeer(pending.peerDeviceId)
    }

    fun declineIncomingPairing() {
        val pending = activePendingPairing ?: return
        val effectiveRole = if (_health.value.isHubRole) TopologyMode.HOST else TopologyMode.RECEIVER
        val confirm = ControlPacket.PairConfirmPacket(
            sessionId = pending.sessionId,
            senderDeviceId = localDeviceId,
            senderDeviceName = localDeviceName,
            senderRole = effectiveRole,
            accepted = false,
            verificationCode = pending.verificationCode,
            sessionAuthToken = ""
        )
        sendPacket(
            confirm,
            targetDeviceId = pending.peerDeviceId.takeIf { it.isNotBlank() },
            preferLowPowerBt = pending.transport == TransportType.BLUETOOTH_RFCOMM
        )
        activePendingPairing = null
        refreshHealthInternal("Declined pairing with ${pending.peerDeviceName}")
    }

    internal fun handleIncomingPairRequestInternal(
        peerKey: String,
        btAddress: String?,
        transport: TransportType,
        packet: ControlPacket.PairRequestPacket
    ) {
        val saved = settingsStore.getSavedPeer(packet.initiatorDeviceId)
        val autoAccept = saved != null &&
            saved.sessionAuthToken.isNotBlank() &&
            saved.sessionAuthToken == packet.savedTokenHmac

        val responderNonce = WifiDirectQrPairingManager.generateSessionAuthToken(8)
        val code = PacketCodec.computeSixDigitVerificationCode(
            deviceIdA = packet.initiatorDeviceId,
            deviceIdB = localDeviceId,
            nonceA = packet.initiatorNonce,
            nonceB = responderNonce,
            transport = transport
        )
        val effectiveRole = if (_health.value.isHubRole) TopologyMode.HOST else TopologyMode.RECEIVER
        val token = qrPairingManager.getOrCreateSessionAuthToken()

        if (!autoAccept) {
            activePendingPairing = PendingPairingSession(
                sessionId = packet.sessionId,
                peerDeviceId = packet.initiatorDeviceId,
                peerDeviceName = packet.initiatorDeviceName,
                peerRole = packet.initiatorRole,
                transport = transport,
                verificationCode = code,
                isIncoming = true,
                peerBtMac = btAddress.orEmpty(),
                peerIpAddress = peerMap[packet.initiatorDeviceId]?.ipAddress
            )
        }

        val challenge = ControlPacket.PairChallengeResponsePacket(
            sessionId = packet.sessionId,
            responderDeviceId = localDeviceId,
            responderDeviceName = localDeviceName,
            responderRole = effectiveRole,
            initiatorNonce = packet.initiatorNonce,
            responderNonce = responderNonce,
            verificationCode = code,
            autoAcceptedSavedPeer = autoAccept,
            sessionAuthToken = if (autoAccept) token else ""
        )
        sendPacket(
            challenge,
            targetDeviceId = packet.initiatorDeviceId.ifBlank { peerKey },
            preferLowPowerBt = transport == TransportType.BLUETOOTH_RFCOMM
        )
        refreshHealthInternal(
            if (autoAccept) "Reconnected saved device ${packet.initiatorDeviceName}"
            else "Incoming connection request from ${packet.initiatorDeviceName} (Code: ${PacketCodec.formatSixDigitCode(code)})"
        )
    }

    internal fun handleIncomingPairChallengeResponseInternal(
        peerKey: String,
        btAddress: String?,
        transport: TransportType,
        packet: ControlPacket.PairChallengeResponsePacket
    ) {
        if (packet.autoAcceptedSavedPeer) {
            activePendingPairing = null
            sendPacket(
                ControlPacket.HeartbeatPacket(
                    state = getLocalPeerSnapshot(),
                    sentAtEpochMs = System.currentTimeMillis()
                ),
                targetDeviceId = packet.responderDeviceId.ifBlank { peerKey }
            )
            refreshHealthInternal("Connected to saved peer ${packet.responderDeviceName}")
            replayActiveNotificationsToPeer(packet.responderDeviceId.ifBlank { peerKey })
            return
        }
        val code = PacketCodec.computeSixDigitVerificationCode(
            deviceIdA = localDeviceId,
            deviceIdB = packet.responderDeviceId,
            nonceA = packet.initiatorNonce,
            nonceB = packet.responderNonce,
            transport = transport
        )
        activePendingPairing = PendingPairingSession(
            sessionId = packet.sessionId,
            peerDeviceId = packet.responderDeviceId,
            peerDeviceName = packet.responderDeviceName,
            peerRole = packet.responderRole,
            transport = transport,
            verificationCode = code,
            isIncoming = false,
            peerBtMac = btAddress ?: activePendingPairing?.peerBtMac.orEmpty(),
            peerIpAddress = peerMap[packet.responderDeviceId]?.ipAddress ?: activePendingPairing?.peerIpAddress
        )
        refreshHealthInternal("Confirm 6-digit code ${PacketCodec.formatSixDigitCode(code)} on ${packet.responderDeviceName}")
    }

    internal fun handleIncomingPairConfirmInternal(
        peerKey: String,
        btAddress: String?,
        transport: TransportType,
        packet: ControlPacket.PairConfirmPacket
    ) {
        if (!packet.accepted) {
            activePendingPairing = null
            refreshHealthInternal("${packet.senderDeviceName} declined the connection")
            return
        }
        val existing = settingsStore.getSavedPeer(packet.senderDeviceId)
        val token = packet.sessionAuthToken.ifBlank { qrPairingManager.getOrCreateSessionAuthToken() }
        settingsStore.upsertSavedPeer(
            SavedPeerRecord(
                deviceId = packet.senderDeviceId,
                customName = existing?.customName ?: packet.senderDeviceName,
                btMac = btAddress ?: activePendingPairing?.peerBtMac ?: existing?.btMac.orEmpty(),
                lastIp = peerMap[packet.senderDeviceId]?.ipAddress ?: activePendingPairing?.peerIpAddress ?: existing?.lastIp,
                isDefault = existing?.isDefault ?: settingsStore.savedPeers.value.isEmpty(),
                topologyMode = packet.senderRole,
                sessionAuthToken = token
            )
        )
        peerMap.computeIfPresent(packet.senderDeviceId) { _, state ->
            state.copy(
                isSavedPeer = true,
                connectionLifecycleState = ConnectionLifecycleState.CONNECTED
            )
        }
        activePendingPairing = null
        sendPacket(
            ControlPacket.HeartbeatPacket(
                state = getLocalPeerSnapshot(),
                sentAtEpochMs = System.currentTimeMillis()
            ),
            targetDeviceId = packet.senderDeviceId.ifBlank { peerKey }
        )
        publishPeersInternal()
        refreshHealthInternal("Connected & verified with ${packet.senderDeviceName}")
        replayActiveNotificationsToPeer(packet.senderDeviceId.ifBlank { peerKey })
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
        isScanningActive = true
        val effectiveRole = if (_health.value.isHubRole) TopologyMode.HOST else TopologyMode.RECEIVER
        bleRoleBeaconManager.startAdvertisingRole(
            localDeviceId = localDeviceId,
            localDeviceName = localDeviceName,
            role = effectiveRole,
            isTablet = settingsStore.deviceFormFactor.value == DeviceFormFactor.TABLET
        )
        bleRoleBeaconManager.startRoleFilteredScan()
        if (lanTransport.isRunning) lanTransport.broadcastDiscoveryBeaconOnce()
        wifiDirectTransport.registerDnsSdRoleService(localDeviceId, localDeviceName, effectiveRole)
        wifiDirectTransport.discoverPeers()
        val started = bluetoothTransport.startDiscoveryScan()
        refreshHealthInternal(if (started) "Searching for opposite-role SyncBridge peers..." else "BLE & Wi-Fi discovery scan active")
        return true
    }

    fun stopBtDiscoveryScan() {
        isScanningActive = false
        bleRoleBeaconManager.stopScanning()
        bluetoothTransport.stopDiscoveryScan()
        refreshHealthInternal("Discovery scan stopped")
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
            cellularNetworkType = sig.cellularNetworkType,
            wifiSignalPercent = sig.wifiSignalPercent,
            btSignalPercent = sig.btSignalPercent,
            topologyMode = effectiveRole,
            capabilities = caps,
            hasLiveTelemetry = true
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
            val shouldHeal = isBackpackMode ||
                (settingsStore.backgroundAutoReconnectDefault.value && settingsStore.savedPeers.value.isNotEmpty())
            if (shouldHeal) scheduleBackoffHeal("Peer $peerId dropped ($droppedTransport)")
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
        val btConnected = bluetoothTransport.connectedControlPeers().size
        val tcpConnected = lanTransport.connectedPeerIds().size
        val lifecycleState = when {
            activePendingPairing != null -> ConnectionLifecycleState.VERIFYING
            peerMap.isNotEmpty() || btConnected > 0 || tcpConnected > 0 -> ConnectionLifecycleState.CONNECTED
            isScanningActive -> ConnectionLifecycleState.SEARCHING
            else -> ConnectionLifecycleState.IDLE
        }
        val pendingCount = synchronized(wakeQueueLock) { pendingWakeCommandQueue.size }
        _health.value = current.copy(
            localIpv4 = lanTransport.getPrimaryLocalIpv4(),
            isBluetoothEnabled = bluetoothTransport.isBluetoothEnabled(),
            bluetoothConnectedCount = btConnected,
            tcpConnectedCount = tcpConnected,
            txPacketCount = txPacketCounter.get(),
            rxPacketCount = rxPacketCounter.get(),
            lastWatchdogNote = note ?: current.lastWatchdogNote,
            powerTier = power.tier,
            heartbeatIntervalMs = power.heartbeatIntervalMs,
            powerStatusNote = power.statusNote,
            connectionLifecycleState = lifecycleState,
            pendingPairingSession = activePendingPairing,
            pendingWakeCommandCount = pendingCount
        )
    }

    internal fun replayActiveNotificationsToPeer(peerId: String) {
        if (!_health.value.isHubRole || peerId.isBlank()) return
        scope.launch {
            val activePackets = CallNotificationListener.collectActiveMirroredNotifications(
                context = context.applicationContext,
                settingsStore = settingsStore
            )
            activePackets.forEach { pkt ->
                sendPacket(pkt.copy(sourceDeviceId = localDeviceId), targetDeviceId = peerId)
            }
        }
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
        private const val WAKE_COMMAND_TTL_MS = 60_000L
        private const val MAX_WAKE_QUEUE_SIZE = 32
        val BACKOFF_STEPS_MS = longArrayOf(3_000L, 6_000L, 15_000L, 30_000L)
    }
}
