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
    @Volatile
    private var cachedPreferredLocalDeviceName: String? = null
    val localDeviceName: String
        get() = cachedPreferredLocalDeviceName ?: resolveLocalDeviceName()

    val signalMonitor: HeartbeatAndSignalMonitor = HeartbeatAndSignalMonitor(context.applicationContext)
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
            onEnsureHttpServerStarted = { ensureFileServerStarted() },
            onLocalClipboardPushed = { clipText ->
                if (remoteScreenHost.state.value.isHosting) {
                    remoteScreenHost.pushClipboardToConnectedClients(clipText)
                }
            }
        )
    }
    val universalCastEngine: com.omni.syncbridge.cast.UniversalCastEngine by lazy {
        com.omni.syncbridge.cast.UniversalCastEngine(
            context = context.applicationContext,
            scope = scope,
            isLowBatteryGatedProvider = { powerTaskGateMonitor.shouldPauseNonCriticalSync() }
        )
    }
    val deviceTlsKeystore: com.omni.syncbridge.security.DeviceTlsKeystore by lazy {
        com.omni.syncbridge.security.DeviceTlsKeystore(
            context = context.applicationContext,
            localDeviceIdProvider = { localDeviceId }
        )
    }
    val offlineMeshCoordinator: com.omni.syncbridge.mesh.OfflineMeshCoordinator by lazy {
        com.omni.syncbridge.mesh.OfflineMeshCoordinator(
            context = context.applicationContext,
            scope = scope,
            localDeviceIdProvider = { localDeviceId },
            localDeviceNameProvider = { localDeviceName },
            sharedMeshSecretProvider = { ByteArray(0) },
            onSendViaBridgeTransports = { pkt -> sendPacket(pkt) },
            onL2capPsmChanged = { bleRoleBeaconManager.refreshAdvertisingIfActive() },
            onIncomingVoiceClipReady = { adpcm -> walkieTalkieController.playOfflineMeshVoiceClip(adpcm) }
        )
    }
    val networkTelemetrySampler: NetworkTelemetrySampler by lazy {
        NetworkTelemetrySampler(scope = scope)
    }
    val remoteScreenHost: com.omni.syncbridge.remote.RemoteScreenWebSocketServer by lazy {
        com.omni.syncbridge.remote.RemoteScreenWebSocketServer(
            context = context.applicationContext,
            localIpProvider = { lanTransport.getPrimaryLocalIpv4() },
            clipboardManager = clipboardAndQuickShareManager,
            tlsContextProvider = { deviceTlsKeystore.buildMutualTlsContext() },
            localCertFingerprintProvider = { deviceTlsKeystore.getLocalCertFingerprintHex() },
            onTrafficRecorded = { tx, rx ->
                networkTelemetrySampler.recordWebSocketFrameBytes(txDeltaBytes = tx, rxDeltaBytes = rx)
            }
        )
    }
    val nativeRemoteViewer: com.omni.syncbridge.remote.NativeRemoteViewerClient by lazy {
        com.omni.syncbridge.remote.NativeRemoteViewerClient(
            tlsContextProvider = { deviceTlsKeystore.buildMutualTlsContext() },
            localCertFingerprintProvider = { deviceTlsKeystore.getLocalCertFingerprintHex() },
            onRemoteClipboardReceived = { clipText ->
                clipboardAndQuickShareManager.onExternalTextClipboardReceived(clipText, "Remote Host")
            },
            onTrafficRecorded = { tx, rx, rttMs ->
                networkTelemetrySampler.recordWebSocketFrameBytes(txDeltaBytes = tx, rxDeltaBytes = rx)
                if (rttMs > 0f) networkTelemetrySampler.recordLatencySampleMs(rttMs)
            }
        )
    }
    val desktopPresentationManager: com.omni.syncbridge.desktop.DesktopPresentationManager by lazy {
        com.omni.syncbridge.desktop.DesktopPresentationManager(context.applicationContext)
    }
    val arGlassesTracker: com.omni.syncbridge.desktop.ArGlassesImuTracker by lazy {
        com.omni.syncbridge.desktop.ArGlassesImuTracker(context.applicationContext)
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

    private val _connectingPeerId = MutableStateFlow<String?>(null)
    val connectingPeerId: StateFlow<String?> = _connectingPeerId.asStateFlow()

    private val _packets = MutableSharedFlow<ControlPacket>(replay = 0, extraBufferCapacity = 64)
    val packets: SharedFlow<ControlPacket> = _packets.asSharedFlow()

    private val _audioStreams = MutableSharedFlow<Triple<String, InputStream, OutputStream>>(replay = 0, extraBufferCapacity = 8)
    val audioStreams: SharedFlow<Triple<String, InputStream, OutputStream>> = _audioStreams.asSharedFlow()

    private val _incomingPongs = MutableSharedFlow<Pair<String, ControlPacket.ClockPingPong>>(replay = 0, extraBufferCapacity = 64)
    val incomingPongs: SharedFlow<Pair<String, ControlPacket.ClockPingPong>> = _incomingPongs.asSharedFlow()

    private val _remoteAppCatalog = MutableStateFlow<List<RemoteAppEntry>>(emptyList())
    val remoteAppCatalog: StateFlow<List<RemoteAppEntry>> = _remoteAppCatalog.asStateFlow()

    private val activeBtAudioStreams = ConcurrentHashMap<String, Pair<InputStream, OutputStream>>()
    private val _health = MutableStateFlow(TransportHealthState(localDeviceId = localDeviceId))
    val health: StateFlow<TransportHealthState> = _health.asStateFlow()

    private val packetCoordinator = TransportPacketCoordinator(context, this, peerMap)

    private fun getOrRefreshLocalCapabilities(hasSim: Boolean, forceRefresh: Boolean = false): PeerCapabilityMatrix {
        val now = System.currentTimeMillis()
        val existing = cachedCapabilities
        val localFp = deviceTlsKeystore.getLocalCertFingerprintHex()
        if (!forceRefresh && existing != null && (now - lastCapabilitiesRefreshEpochMs) < 60_000L) {
            return existing.copy(
                hasSimCard = hasSim,
                allowReceiverStudioBroadcast = settingsStore.allowReceiverStudioBroadcast.value,
                certFingerprintSha256 = localFp
            )
        }
        val fresh = PermissionRequirementChecker.readLocalCapabilities(
            context = context,
            hasSimCard = hasSim,
            sessionAuthToken = qrPairingManager.getOrCreateSessionAuthToken()
        ).copy(certFingerprintSha256 = localFp)
        cachedCapabilities = fresh
        lastCapabilitiesRefreshEpochMs = now
        return fresh
    }

    @Volatile
    private var isScanningActive: Boolean = false

    @Volatile
    private var activePendingPairing: PendingPairingSession? = null

    private val _localL2capPsm = MutableStateFlow(0)
    val localL2capPsm: StateFlow<Int> = _localL2capPsm.asStateFlow()

    @Volatile
    private var pendingQrBtTargetDeviceId: String? = null

    @Volatile
    private var pendingQrBtTargetName: String? = null

    @Volatile
    private var pendingQrBtTargetPsm: Int = 0

    @Volatile
    private var pendingQrBtRequiresClassic: Boolean = false

    private var pendingQrBtTimeoutJob: Job? = null

    val bleRoleBeaconManager: BleRoleBeaconAndHandoverManager = BleRoleBeaconAndHandoverManager(
        context = context.applicationContext,
        onBeaconPeerDiscovered = { beacon ->
            bluetoothTransport.upsertBleBeaconPeer(
                macAddress = beacon.macAddress,
                deviceName = beacon.deviceName,
                rssi = beacon.rssi,
                peerDeviceId = beacon.peerDeviceId,
                advertisedRole = beacon.role,
                isTablet = beacon.isTablet,
                l2capPsm = beacon.l2capPsm,
                bluetoothDevice = beacon.bluetoothDevice
            )
            val qrTargetId = pendingQrBtTargetDeviceId
            val qrTargetName = pendingQrBtTargetName
            val matchesQrTarget = BluetoothRfcommTransport.deviceIdsMatch(qrTargetId.orEmpty(), beacon.peerDeviceId) ||
                BluetoothRfcommTransport.namesLikelySameDevice(qrTargetName.orEmpty(), beacon.deviceName)
            if (matchesQrTarget) {
                val effectivePsm = if (beacon.l2capPsm > 0) beacon.l2capPsm else pendingQrBtTargetPsm
                val canDialL2cap = effectivePsm > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                val knownClassicMac = bluetoothTransport.findMacByDeviceIdOrName(
                    targetDeviceId = qrTargetId.orEmpty(),
                    targetName = qrTargetName.orEmpty(),
                    preferClassicOnly = true
                )
                if (!knownClassicMac.isNullOrBlank()) {
                    pendingQrBtTimeoutJob?.cancel()
                    pendingQrBtTimeoutJob = null
                    pendingQrBtTargetDeviceId = null
                    pendingQrBtTargetName = null
                    pendingQrBtTargetPsm = 0
                    pendingQrBtRequiresClassic = false
                    qrTargetId?.let { tid ->
                        pendingOutboundPairIntents[tid]?.let { intent ->
                            pendingOutboundPairIntents[knownClassicMac.uppercase()] = intent.copy(btMac = knownClassicMac)
                        }
                    }
                    connectBtDevice(knownClassicMac, l2capPsmOverride = effectivePsm)
                } else if (canDialL2cap) {
                    pendingQrBtTimeoutJob?.cancel()
                    pendingQrBtTimeoutJob = null
                    pendingQrBtTargetDeviceId = null
                    pendingQrBtTargetName = null
                    pendingQrBtTargetPsm = 0
                    pendingQrBtRequiresClassic = false
                    qrTargetId?.let { tid ->
                        pendingOutboundPairIntents[tid]?.let { intent ->
                            pendingOutboundPairIntents[beacon.macAddress.uppercase()] = intent.copy(btMac = beacon.macAddress)
                        }
                    }
                    connectBtDevice(beacon.macAddress, l2capPsmOverride = effectivePsm)
                } else {
                    // Android 8/9 Host has no L2CAP CoC — keep waiting for Classic Bluetooth
                    // ACTION_FOUND (onClassicPeerDiscovered) so we dial its real Classic BR/EDR MAC.
                    refreshHealthInternal("Found ${beacon.deviceName} — resolving Classic Bluetooth address...")
                }
            }
        },
        l2capPsmProvider = {
            bluetoothTransport.listeningControlL2capPsm
        },
        blindTagSecretProvider = {
            com.omni.syncbridge.mesh.OfflineMeshCoordinator.PUBLIC_OFFLINE_MESH_CHANNEL_KEY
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
        val candidateIp = lanTransport.getPrimaryLocalIpv4()
            ?.takeIf { it.startsWith("192.168.43.") || it.startsWith("192.168.49.") }
        val response = ControlPacket.HotspotWakeCommand(
            enableHotspot = true,
            preferredBand = hotspotWakeController.state.value.activeBand,
            preferredSsid = ssid,
            preferredPassphrase = if (includePassphrase) passphrase else null,
            targetIp = candidateIp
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
        tlsContextProvider = { deviceTlsKeystore.buildMutualTlsContext() },
        blindTagSecretProvider = { com.omni.syncbridge.mesh.OfflineMeshCoordinator.PUBLIC_OFFLINE_MESH_CHANNEL_KEY },
        localCertFingerprintProvider = { deviceTlsKeystore.getLocalCertFingerprintHex() },
        pairingSecretProvider = { String(com.omni.syncbridge.mesh.OfflineMeshCoordinator.PUBLIC_OFFLINE_MESH_CHANNEL_KEY, Charsets.UTF_8) },
        onPeerEndpointDiscovered = { peerId, host, tcpPort, transport ->
            packetCoordinator.upsertDiscoveredPeer(peerId, host, tcpPort, transport)
        },
        onPacketReceived = { peerId, packet, transport ->
            handleIncomingPacket(peerId, null, null, packet, transport)
        },
        onPeerDisconnected = { peerId, transport ->
            handleTransportDrop(peerId, transport)
        },
        onSocketConnected = { peerId, remoteIp ->
            val cleanId = peerId.takeUnless { it.startsWith("lan-") }.orEmpty()
            if (cleanId.isNotBlank() && settingsStore.getSavedPeer(cleanId) != null) {
                clearConnectingPeerIfMatches(cleanId, remoteIp)
            }
        },
        onSocketConnectFailed = { peerIdOrHost, reason ->
            clearConnectingPeerIfMatches(peerIdOrHost)
            removePendingOutboundPairIntent(peerIdOrHost, null, peerIdOrHost)
            refreshHealthInternal("Wi-Fi connection failed ($reason)")
        },
        localDeviceNameProvider = { localDeviceName },
        preferredNetworkProvider = { host ->
            if (host.startsWith("192.168.49.")) qrPairingManager.activeWifiDirectNetwork else null
        }
    )

    private val wifiDirectTransport: WifiDirectTransport = WifiDirectTransport(
        context = context,
        onGroupReady = { isGroupOwner, groupOwnerIp ->
            val effectiveRole = if (_health.value.isHubRole) TopologyMode.HOST else TopologyMode.RECEIVER
            if (!lanTransport.isRunning) lanTransport.start(_health.value.isHubRole, effectiveRole)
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

    val qrPairingManager: WifiDirectQrPairingManager = WifiDirectQrPairingManager(
        context = context.applicationContext,
        wifiDirectTransport = wifiDirectTransport
    )

    val bluetoothTransport: BluetoothRfcommTransport = BluetoothRfcommTransport(
        context = context,
        scope = scope,
        localHandshakeProvider = localHandshakeFactory,
        signalMonitor = signalMonitor,
        linkKeyProvider = { qrPairingManager.getOrCreateSessionAuthToken().toByteArray(Charsets.UTF_8) },
        savedAppPeerMacsProvider = {
            settingsStore.savedPeers.value.mapNotNull {
                it.btMac.trim().uppercase().takeIf { mac -> mac.isNotEmpty() }
            }.toSet()
        },
        onControlL2capPsmChanged = {
            _localL2capPsm.value = bluetoothTransport.listeningControlL2capPsm
            bleRoleBeaconManager.refreshAdvertisingIfActive()
        },
        onMultiplexedChannelPayload = { _, channelUuid, payload ->
            if (channelUuid == RfcommFrameMux.MESH_CHANNEL_UUID) {
                val raw = runCatching { payload.toString(Charsets.UTF_8) }.getOrNull()
                if (!raw.isNullOrBlank()) {
                    when (val meshPkt = PacketCodec.decodePacket(raw)) {
                        is ControlPacket.MeshEnvelopePacket -> offlineMeshCoordinator.onIncomingMeshEnvelope(meshPkt)
                        is ControlPacket.MeshStoreDigestPacket -> offlineMeshCoordinator.onIncomingStoreDigest(meshPkt)
                        is ControlPacket.TypingIndicatorPacket -> offlineMeshCoordinator.onIncomingTypingIndicator(meshPkt)
                        else -> Unit
                    }
                }
            }
        },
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
        },
        onSocketConnected = { peerKey, macAddress ->
            val cleanId = peerKey.takeUnless { it.startsWith("bt-") }.orEmpty()
            val isSaved = (cleanId.isNotBlank() && settingsStore.getSavedPeer(cleanId) != null) ||
                settingsStore.savedPeers.value.any { it.btMac.equals(macAddress, ignoreCase = true) }
            if (isSaved) {
                clearConnectingPeerIfMatches(cleanId, macAddress)
            }
        },
        onSocketConnectFailed = { macAddress, reason ->
            clearConnectingPeerIfMatches(macAddress)
            removePendingOutboundPairIntent(null, macAddress, null)
            refreshHealthInternal("Bluetooth connection failed ($reason)")
        },
        onClassicPeerDiscovered = { classicDev ->
            val qrTargetId = pendingQrBtTargetDeviceId
            val qrTargetName = pendingQrBtTargetName
            if (!qrTargetId.isNullOrBlank() || !qrTargetName.isNullOrBlank()) {
                val matched = BluetoothRfcommTransport.deviceIdsMatch(qrTargetId.orEmpty(), classicDev.peerDeviceId) ||
                    BluetoothRfcommTransport.namesLikelySameDevice(qrTargetName.orEmpty(), classicDev.name) ||
                    classicDev.supportsSyncBridgeUuid
                if (matched) {
                    val dialMac = classicDev.classicMacAddress.ifBlank { classicDev.macAddress }
                    val psmOverride = if (classicDev.l2capPsm > 0) classicDev.l2capPsm else pendingQrBtTargetPsm
                    pendingQrBtTimeoutJob?.cancel()
                    pendingQrBtTimeoutJob = null
                    pendingQrBtTargetDeviceId = null
                    pendingQrBtTargetName = null
                    pendingQrBtTargetPsm = 0
                    pendingQrBtRequiresClassic = false
                    qrTargetId?.let { tid ->
                        pendingOutboundPairIntents[tid]?.let { intent ->
                            pendingOutboundPairIntents[dialMac.uppercase()] = intent.copy(btMac = dialMac)
                        }
                    }
                    connectBtDevice(dialMac, l2capPsmOverride = psmOverride)
                }
            }
        }
    )

    val discoveredBtDevices: StateFlow<List<DiscoveredBtDevice>> = bluetoothTransport.discoveredDevices
    val discoveredLanPeers: StateFlow<List<DiscoveredLanPeer>> = lanTransport.discoveredLanPeers
    val discoveredWifiDirectPeers: StateFlow<List<WifiDirectPeerInfo>> = wifiDirectTransport.discoveredSyncBridgePeers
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
                val isScreenOn = runCatching {
                    context.applicationContext.getSystemService(android.os.PowerManager::class.java)?.isInteractive ?: true
                }.getOrDefault(true)
                idlePowerController.evaluatePowerState(
                    batteryPct = base.batteryPct,
                    tempCelsius = base.tempCelsius,
                    isBackpackMode = _health.value.isBackpackMode,
                    hasActiveTransfersOrStreams = isBusy,
                    isScreenInteractive = isScreenOn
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
        HeadphoneMultipointController(
            context = context,
            onSendPacket = { sendPacket(it) }
        ).apply {
            onHardwareMultipointAction = { mac, isClaimingForCall ->
                audioAccessoryCoordinator.coordinateHardwareMultipointSwitch(mac, isClaimingForCall)
            }
        }
    }
    val audioAccessoryCoordinator: com.omni.syncbridge.audioaccessory.AudioAccessoryCoordinator by lazy {
        com.omni.syncbridge.audioaccessory.AudioAccessoryCoordinator(
            context = context.applicationContext,
            scope = scope,
            settingsStore = settingsStore,
            headphoneControllerProvider = { headphoneController }
        )
    }
    val voiceAnnouncementEngine: com.omni.syncbridge.audio.VoiceAnnouncementEngine by lazy {
        com.omni.syncbridge.audio.VoiceAnnouncementEngine(context.applicationContext)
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
            onIncomingSmsForVoiceAnnouncement = { senderName, body, ts ->
                voiceAnnouncementEngine.announceIncomingSmsIfEligible(
                    senderDisplayName = senderName,
                    body = body,
                    timestampMs = ts,
                    autoReadEnabled = settingsStore.autoReadIncomingSmsAloud.value
                )
            },
            onSendPacket = { pkt ->
                val candidatePeerId = personalDataSyncManager.state.value.activePeerId.takeIf { it.isNotBlank() }
                val liveTargetPeerId = candidatePeerId?.takeIf { peerMap.containsKey(it) }
                sendPacket(pkt, targetDeviceId = liveTargetPeerId)
            }
        )
    }
    val telecomBridge: TelecomAndTruecallerBridge by lazy {
        TelecomAndTruecallerBridge(
            context = context,
            headphoneController = headphoneController,
            onSendPacket = { sendPacket(it) },
            onCallEnded = { personalDataSyncManager.onCallEnded() },
            onHostIncomingCallHook = { packet ->
                val hasActiveAccessory = voiceAnnouncementEngine.isHostAudioAccessoryConnected(
                    extraBondedConnectedCheck = audioAccessoryCoordinator.uiState.value.liveStatesByMac.values.any {
                        it.connectionState == com.omni.syncbridge.audioaccessory.AudioAccessoryConnectionState.CONNECTED
                    } || headphoneController.state.value.bondedHeadphones.any { it.isConnected }
                )
                voiceAnnouncementEngine.announceIncomingCallIfEligible(
                    callId = packet.callId,
                    callerDisplayName = TelecomAndTruecallerBridge.resolveBestDisplayName(packet),
                    phoneNumber = packet.phoneNumber,
                    isSpam = packet.isSpam,
                    isReceiverDevice = false,
                    enabledOnReceiver = settingsStore.announceCallerIdOnReceiver.value,
                    enabledOnHostAccessories = settingsStore.announceCallerIdOnHostAccessories.value,
                    isHostAccessoryConnected = hasActiveAccessory
                )
            },
            onRemoteIncomingCallHook = { packet ->
                voiceAnnouncementEngine.announceIncomingCallIfEligible(
                    callId = packet.callId,
                    callerDisplayName = TelecomAndTruecallerBridge.resolveBestDisplayName(packet),
                    phoneNumber = packet.phoneNumber,
                    isSpam = packet.isSpam,
                    isReceiverDevice = true,
                    enabledOnReceiver = settingsStore.announceCallerIdOnReceiver.value,
                    enabledOnHostAccessories = settingsStore.announceCallerIdOnHostAccessories.value
                )
            },
            onCallTerminatedHook = { callId ->
                voiceAnnouncementEngine.stopSpeaking()
                voiceAnnouncementEngine.clearCallAnnouncementHistory(callId)
            }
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

    val deviceChatHubStore: com.omni.syncbridge.data.DeviceChatAndMediaHubStore by lazy {
        com.omni.syncbridge.data.DeviceChatAndMediaHubStore(
            context = context.applicationContext,
            scope = scope,
            localDeviceIdProvider = { localDeviceId },
            localDeviceNameProvider = { localDeviceName },
            connectedPeerResolver = { peerId -> peerMap[peerId] },
            fileServerProvider = { fileAndStreamServer },
            onSendPacket = { pkt, targetId ->
                sendPacket(pkt, targetDeviceId = targetId, preferLowPowerBt = true)
            },
            onTriggerContinuousDiscoveryForOfflineTarget = { targetPeerId ->
                wakeAndReconnectDefaultPeer(targetPeerId)
            }
        )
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
            if (pkt.isRemoved || notificationFilterManager.shouldForwardNotification(pkt.packageName)) {
                sendPacket(pkt.copy(sourceDeviceId = localDeviceId))
            }
        }
        fileAndStreamServer.setModuleEnabled(true)
        fileAndStreamServer.setRequireFileAcceptConfirmation(settingsStore.requireFileAcceptConfirmation.value)
        scope.launch(Dispatchers.IO) {
            audioAccessoryCoordinator.start()
            desktopPresentationManager.startMonitoring()
            offlineMeshCoordinator.start()
        }

        observeSubStates()
        startHeartbeatLoop()
        startWatchdogLoop()
        networkTelemetrySampler.start(
            peersProvider = { _peers.value },
            wsHostActiveProvider = { remoteScreenHost.state.value.isHosting },
            wsHostClientsProvider = { remoteScreenHost.state.value.connectedClients },
            wsViewerConnectedProvider = { nativeRemoteViewer.state.value.isConnected },
            txPacketsProvider = { txPacketCounter.get() },
            rxPacketsProvider = { rxPacketCounter.get() },
            activeFileTransferBytesProvider = {
                fileAndStreamServer.state.value.transferRecords.sumOf { it.bytesTransferred.coerceAtLeast(0L) }
            }
        )
        refreshHealthInternal(
            if (btLowPowerOnlyOnStartup) "Bluetooth Low-Power Mode active (Wi-Fi & HTTP port 45457 dormant)"
            else "Hybrid transports active"
        )
    }

    fun ensureFileServerStarted() {
        fileAndStreamServer.startServer(lanTransport.getPrimaryLocalIpv4())
    }

    fun stop() {
        networkTelemetrySampler.stop()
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
        audioAccessoryCoordinator.stop()
        remoteScreenHost.stopHosting()
        nativeRemoteViewer.disconnect(keepViewerOpen = false)
        desktopPresentationManager.stopMonitoring()
        arGlassesTracker.stopTracking()
        offlineMeshCoordinator.stop()
        backpackManager.stopWatchdogs()
        hotspotWakeController.stopLocalHotspot()
        hotspotWakeController.disconnectRemoteHotspot()
        lanTransport.stop()
        wifiDirectTransport.stop()
        bleRoleBeaconManager.stopAll()
        bluetoothTransport.stop()
        isScanningActive = false
        activePendingPairing = null
        pendingQrBtTargetDeviceId = null
        pendingQrBtTargetName = null
        pendingQrBtTargetPsm = 0
        pendingOutboundPairIntents.clear()
        _connectingPeerId.value = null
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
        voiceAnnouncementEngine.destroy()
        headphoneController.destroy()
        walkieTalkieController.destroy()
        audioEngine.release()
        stop()
        scope.cancel()
    }

    fun setRole(hubMode: Boolean) {
        val effectiveRole = if (hubMode) TopologyMode.HOST else TopologyMode.RECEIVER
        val isBluetoothOnlyPriority = settingsStore.connectionPriority.value == ConnectionPriority.BLUETOOTH_LOW_POWER
        if (lanTransport.isRunning) {
            lanTransport.updateRoleFilter(hubMode, effectiveRole)
        } else if (!isBluetoothOnlyPriority) {
            lanTransport.start(hubMode, effectiveRole)
        }
        bleRoleBeaconManager.startAdvertisingRole(
            localDeviceId = localDeviceId,
            localDeviceName = localDeviceName,
            role = effectiveRole,
            isTablet = settingsStore.deviceFormFactor.value == DeviceFormFactor.TABLET
        )
        if (!isBluetoothOnlyPriority) {
            wifiDirectTransport.registerDnsSdRoleService(localDeviceId, localDeviceName, effectiveRole)
        }
        cachedCapabilities = null
        _health.value = _health.value.copy(isHubRole = hubMode)
        refreshHealthInternal(if (hubMode) "Switched to Host role" else "Switched to Receiver role")
    }

    fun connectLanPeer(peer: DiscoveredLanPeer) {
        _connectingPeerId.value = peer.deviceId.ifBlank { peer.host }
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
            if (ok) {
                sentAny = true
                networkTelemetrySampler.recordTransportBytes(txDeltaBytes = framedPayload.size.toLong())
            } else {
                activeBtAudioStreams.remove(peerKey)
            }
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
        val sent = if (forceBt) {
            bluetoothTransport.sendPacket(targetDeviceId, packet) || lanTransport.sendPacket(targetDeviceId, packet)
        } else {
            lanTransport.sendPacket(targetDeviceId, packet) || bluetoothTransport.sendPacket(targetDeviceId, packet)
        }
        if (sent) txPacketCounter.incrementAndGet()
        return sent
    }

    fun sendPacket(packet: ControlPacket, targetDeviceId: String? = null, preferLowPowerBt: Boolean = false): Boolean {
        if (isExpressPriorityPacket(packet)) {
            lastExpressPacketEpochMs.set(System.currentTimeMillis())
        }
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
        val connectedBtPeers = bluetoothTransport.connectedControlPeers()
        if (connectedBtPeers.isNotEmpty()) {
            autoBootstrapWifiDirectOverBt(connectedBtPeers.first())
        } else if (_health.value.isHubRole) {
            wifiDirectTransport.createGroupOnDemand()
        } else {
            wifiDirectTransport.discoverPeers()
        }
        refreshHealthInternal("Escalating link to Wi-Fi Direct P2P...")
    }

    /**
     * Automatically bootstraps a high-speed Wi-Fi Direct P2P link over an active Bluetooth connection:
     * - First tries a fast LAN/Hotspot TCP probe if the peer already advertised an IP.
     * - Deterministically elects one side (Hub role or lexicographically higher `localDeviceId`) as
     *   the autonomous Wi-Fi Direct Group Owner, creates the 5GHz/Auto P2P group, and sends the
     *   encrypted [ControlPacket.P2pGroupCredentialPacket] over Bluetooth so the companion joins
     *   without any user prompt.
     */
    fun autoBootstrapWifiDirectOverBt(peerId: String) {
        if (peerId.isBlank()) return
        val existingPeer = peerMap[peerId]
        if (existingPeer != null && !existingPeer.ipAddress.isNullOrBlank() && lanTransport.hasPeer(peerId)) {
            return
        }
        if (!lanTransport.isRunning) {
            lanTransport.start(_health.value.isHubRole, settingsStore.topologyMode.value)
        }
        ensureFileServerStarted()
        internetProxyServer.start()
        wifiDirectTransport.start()

        val shouldBeGroupOwner = when {
            _health.value.isHubRole && existingPeer?.topologyMode == TopologyMode.RECEIVER -> true
            !_health.value.isHubRole && existingPeer?.topologyMode == TopologyMode.HOST -> false
            else -> localDeviceId >= peerId
        }

        if (shouldBeGroupOwner) {
            wifiDirectTransport.createGroupWithCredentials { ssid, passphrase, ownerIp ->
                val token = qrPairingManager.getOrCreateSessionAuthToken()
                val credPacket = ControlPacket.P2pGroupCredentialPacket(
                    hostDeviceId = localDeviceId,
                    hostDeviceName = localDeviceName,
                    ssid = ssid,
                    passphrase = passphrase,
                    groupOwnerIp = ownerIp.ifBlank { WifiDirectQrPairingManager.DEFAULT_GROUP_OWNER_IP },
                    controlPort = LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT,
                    httpPort = fileAndStreamServer.getListeningPort(),
                    sessionAuthToken = token
                )
                sendPacket(credPacket, targetDeviceId = peerId, preferLowPowerBt = true)
                refreshHealthInternal("Sent Wi-Fi Direct P2P credentials ($ssid) over Bluetooth")
            }
        } else {
            wifiDirectTransport.discoverPeers()
            scope.launch {
                kotlinx.coroutines.delay(3_500L)
                val peerNow = peerMap[peerId]
                val hasTcpLink = lanTransport.hasPeer(peerId) || (!peerNow?.ipAddress.isNullOrBlank() && _health.value.tcpConnectedCount > 0)
                if (!hasTcpLink && bluetoothTransport.hasPeer(peerId)) {
                    wifiDirectTransport.createGroupWithCredentials { ssid, passphrase, ownerIp ->
                        val token = qrPairingManager.getOrCreateSessionAuthToken()
                        val credPacket = ControlPacket.P2pGroupCredentialPacket(
                            hostDeviceId = localDeviceId,
                            hostDeviceName = localDeviceName,
                            ssid = ssid,
                            passphrase = passphrase,
                            groupOwnerIp = ownerIp.ifBlank { WifiDirectQrPairingManager.DEFAULT_GROUP_OWNER_IP },
                            controlPort = LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT,
                            httpPort = fileAndStreamServer.getListeningPort(),
                            sessionAuthToken = token
                        )
                        sendPacket(credPacket, targetDeviceId = peerId, preferLowPowerBt = true)
                        refreshHealthInternal("Fallback: Sent Wi-Fi Direct P2P credentials ($ssid) over Bluetooth")
                    }
                }
            }
        }
    }

    /**
     * Joins an autonomous Wi-Fi Direct P2P group whose credentials arrived over Bluetooth,
     * then opens the encrypted TCP control channel and HTTP file server link automatically.
     */
    internal fun handleIncomingP2pGroupCredential(
        peerKey: String,
        btAddress: String?,
        packet: ControlPacket.P2pGroupCredentialPacket
    ) {
        val canonicalId = packet.hostDeviceId.ifBlank { peerKey }
        if (packet.ssid.isBlank() || packet.passphrase.isBlank()) return
        if (!lanTransport.isRunning) {
            lanTransport.start(_health.value.isHubRole, settingsStore.topologyMode.value)
        }
        ensureFileServerStarted()
        internetProxyServer.start()

        val qrCompatPayload = ControlPacket.QrPairingPayload(
            deviceId = canonicalId,
            deviceName = packet.hostDeviceName.ifBlank { peerMap[canonicalId]?.deviceName ?: canonicalId },
            wifiDirectSsid = packet.ssid,
            wifiDirectPassphrase = packet.passphrase,
            groupOwnerIp = packet.groupOwnerIp.ifBlank { WifiDirectQrPairingManager.DEFAULT_GROUP_OWNER_IP },
            controlPort = if (packet.controlPort > 0) packet.controlPort else LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT,
            sessionAuthToken = packet.sessionAuthToken
        )

        qrPairingManager.joinScannedWifiDirectGroup(qrCompatPayload) { ownerIp, port ->
            lanTransport.connectToHost(host = ownerIp, port = port, expectedPeerId = canonicalId)
            packetCoordinator.upsertDiscoveredPeer(
                peerId = canonicalId,
                host = ownerIp,
                tcpPort = port,
                transport = TransportType.WIFI_DIRECT
            )
            refreshHealthInternal("Auto-elevated Bluetooth to Wi-Fi Direct P2P ($ownerIp)")
        }
    }

    /**
     * Standalone Wi-Fi Direct P2P connection initiator when Bluetooth is not used.
     * Starts P2P DNS-SD advertisement, peer discovery, and autonomous group negotiation.
     */
    fun initiateStandaloneWifiDirectConnect(): Boolean {
        startWifiDiscoveryScan()
        val discoveredP2p = wifiDirectTransport.discoveredPeers.value
        if (discoveredP2p.isNotEmpty()) {
            val firstPeer = discoveredP2p.first()
            val intent = if (_health.value.isHubRole) {
                WifiDirectTransport.HUB_GROUP_OWNER_INTENT
            } else {
                WifiDirectTransport.COMPANION_GROUP_OWNER_INTENT
            }
            wifiDirectTransport.connectToWifiP2pPeer(firstPeer.deviceAddress, intent)
            refreshHealthInternal("Connecting standalone Wi-Fi Direct to ${firstPeer.deviceName}...")
        } else {
            wifiDirectTransport.createGroupWithCredentials { ssid, passphrase, ownerIp ->
                val token = qrPairingManager.getOrCreateSessionAuthToken()
                val credPacket = ControlPacket.P2pGroupCredentialPacket(
                    hostDeviceId = localDeviceId,
                    hostDeviceName = localDeviceName,
                    ssid = ssid,
                    passphrase = passphrase,
                    groupOwnerIp = ownerIp.ifBlank { WifiDirectQrPairingManager.DEFAULT_GROUP_OWNER_IP },
                    controlPort = LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT,
                    httpPort = fileAndStreamServer.getListeningPort(),
                    sessionAuthToken = token
                )
                bluetoothTransport.connectedControlPeers().forEach { btPeer ->
                    sendPacket(credPacket, targetDeviceId = btPeer, preferLowPowerBt = true)
                }
                refreshHealthInternal("Standalone Wi-Fi Direct Group ready ($ssid @ $ownerIp)")
            }
        }
        return true
    }

    private val lastExpressPacketEpochMs = AtomicLong(0L)

    fun isExpressPriorityPacket(packet: ControlPacket): Boolean = when (packet) {
        is ControlPacket.CallEventPacket,
        is ControlPacket.CallActionCommand,
        is ControlPacket.MirroredNotificationPacket,
        is ControlPacket.NotificationActionCommand,
        is ControlPacket.NotificationDismissCommand,
        is ControlPacket.SendSmsCommand,
        is ControlPacket.SmsDeliveryUpdatePacket,
        is ControlPacket.ClipboardSyncPacket -> true
        else -> false
    }

    /**
     * Automatically synchronizes SMS conversations, Call History, Contacts, and active Notifications
     * as soon as a peer connection is verified so all tabs are populated immediately, while
     * staggering bulk sync payloads so Express-Lane packets (Calls, Notifications, Live SMS)
     * never experience head-of-line blocking on Bluetooth RFCOMM.
     */
    internal fun triggerAutoPersonalDataSyncOnConnect(peerId: String) {
        if (peerId.isBlank() || peerId.startsWith("bt-") || peerId.startsWith("lan-")) return
        personalDataSyncManager.setActivePeerId(peerId)
        replayActiveNotificationsToPeer(peerId)
        scope.launch {
            kotlinx.coroutines.delay(150L)
            if (System.currentTimeMillis() - lastExpressPacketEpochMs.get() < 400L) {
                kotlinx.coroutines.delay(250L)
            }
            personalDataSyncManager.syncSmsThreadsToPeers()
            kotlinx.coroutines.delay(120L)
            if (System.currentTimeMillis() - lastExpressPacketEpochMs.get() < 400L) {
                kotlinx.coroutines.delay(250L)
            }
            personalDataSyncManager.syncCallHistoryToPeers()
            kotlinx.coroutines.delay(120L)
            personalDataSyncManager.syncContactsToPeers()
            kotlinx.coroutines.delay(80L)
            personalDataSyncManager.requestAllDataFromHost(DataSyncScope.ALL)
            sendPacket(
                ControlPacket.RemoteAppCatalogRequestPacket(requesterDeviceId = localDeviceId),
                targetDeviceId = peerId
            )
        }
    }

    internal fun handleRemotePermissionRequest(
        peerKey: String,
        packet: ControlPacket.RemotePermissionRequestPacket
    ) {
        cachedCapabilities = null
        sendHeartbeatPulseNow(peerKey)
        refreshHealthInternal("${packet.requesterName.ifBlank { "Companion" }} requested ${packet.permissionScope} access on this device")
    }

    fun queryLocalLaunchableApps(): List<RemoteAppEntry> = runCatching {
        val pm = context.packageManager
        val mainIntent = android.content.Intent(android.content.Intent.ACTION_MAIN, null).apply {
            addCategory(android.content.Intent.CATEGORY_LAUNCHER)
        }
        val resolved = pm.queryIntentActivities(mainIntent, 0)
        resolved.asSequence()
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName?.takeIf { it.isNotBlank() && it != context.packageName } ?: return@mapNotNull null
                val label = runCatching { info.loadLabel(pm).toString().trim() }.getOrDefault(pkg).ifBlank { pkg }
                val isSys = ((info.activityInfo?.applicationInfo?.flags ?: 0) and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                RemoteAppEntry(
                    packageName = pkg,
                    label = label,
                    category = if (isSys) "System" else "App",
                    isSystemApp = isSys
                )
            }
            .distinctBy { it.packageName }
            .sortedWith(compareBy<RemoteAppEntry> { it.isSystemApp }.thenBy { it.label.lowercase() })
            .take(80)
            .toList()
    }.getOrDefault(emptyList())

    internal fun handleRemoteAppCatalogRequest(peerKey: String) {
        scope.launch {
            val apps = queryLocalLaunchableApps()
            val target = peerKey.takeUnless { it.startsWith("bt-") || it.startsWith("lan-") }
            sendPacket(
                ControlPacket.RemoteAppCatalogResponsePacket(
                    hostDeviceId = localDeviceId,
                    apps = apps
                ),
                targetDeviceId = target
            )
        }
    }

    internal fun onRemoteAppCatalogReceived(apps: List<RemoteAppEntry>) {
        if (apps.isNotEmpty()) {
            _remoteAppCatalog.value = apps
        }
    }

    internal fun handleLaunchRemoteAppCommand(cmd: ControlPacket.LaunchRemoteAppCommand) {
        runCatching {
            val launchedOnVirtual = if (cmd.preferVirtualDisplay && desktopPresentationManager.state.value.isPresentationActive) {
                desktopPresentationManager.launchAppOnExternalDisplay(cmd.packageName)
            } else {
                false
            }
            if (!launchedOnVirtual) {
                val launchIntent = context.packageManager.getLaunchIntentForPackage(cmd.packageName)?.apply {
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (launchIntent != null) {
                    context.startActivity(launchIntent)
                }
            }
            refreshHealthInternal("Streaming app: ${cmd.appLabel.ifBlank { cmd.packageName }}")
        }.onFailure { err ->
            AppErrorReporter.reportException(
                category = AppErrorCategory.AUDIO_STREAM,
                userTitle = "Unable to launch ${cmd.appLabel.ifBlank { cmd.packageName }}",
                throwable = err
            )
        }
    }

    fun requestRemoteAppCatalog(targetPeerId: String? = null): Boolean {
        return sendPacket(
            ControlPacket.RemoteAppCatalogRequestPacket(requesterDeviceId = localDeviceId),
            targetDeviceId = targetPeerId
        )
    }

    fun launchRemoteAppOnPeer(app: RemoteAppEntry, targetPeerId: String? = null): Boolean {
        val sent = sendPacket(
            ControlPacket.LaunchRemoteAppCommand(
                packageName = app.packageName,
                appLabel = app.label,
                preferVirtualDisplay = true
            ),
            targetDeviceId = targetPeerId
        )
        if (sent) {
            val peerIp = targetPeerId?.let { peerMap[it]?.ipAddress }
                ?: _peers.value.firstOrNull { !it.ipAddress.isNullOrBlank() }?.ipAddress
            if (!peerIp.isNullOrBlank() && !nativeRemoteViewer.state.value.isConnected) {
                val token = qrPairingManager.getOrCreateSessionAuthToken()
                nativeRemoteViewer.openAndConnect(
                    hostIp = peerIp,
                    port = com.omni.syncbridge.remote.RemoteScreenWebSocketServer.WS_PORT,
                    pairingCode = token
                )
            } else if (peerIp.isNullOrBlank()) {
                requestHighBandwidthLink()
            }
            refreshHealthInternal("Launching ${app.label} on connected device...")
        }
        return sent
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
        val localBtMac = bluetoothTransport.getLocalMacAddressOrFallback()
        return ControlPacket.QrPairingPayload(
            deviceId = localDeviceId,
            deviceName = localDeviceName,
            btMac = if (mode == QrTransportMode.BLUETOOTH) localBtMac else "",
            wifiDirectMac = "",
            topologyMode = settingsStore.topologyMode.value,
            lastKnownIp = if (mode == QrTransportMode.BLUETOOTH) null else currentLanIp,
            lanIpv4 = if (mode == QrTransportMode.BLUETOOTH) "" else currentLanIp.orEmpty(),
            lanPrefixLength = 24,
            wifiDirectSsid = if (mode == QrTransportMode.BLUETOOTH) "" else (activeGroup?.wifiDirectSsid?.ifBlank { wfStatus.groupNetworkName.orEmpty() } ?: wfStatus.groupNetworkName.orEmpty()),
            wifiDirectPassphrase = if (mode == QrTransportMode.BLUETOOTH) "" else activeGroup?.wifiDirectPassphrase.orEmpty(),
            groupOwnerIp = wfStatus.groupOwnerIp ?: WifiDirectQrPairingManager.DEFAULT_GROUP_OWNER_IP,
            controlPort = LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT,
            sessionAuthToken = token,
            hasSimCard = hasSim,
            qrTransportMode = mode,
            verificationCode6Digit = pin6,
            l2capPsm = if (mode == QrTransportMode.BLUETOOTH) bluetoothTransport.listeningControlL2capPsm else 0
        )
    }

    fun prepareBluetoothQrHost() {
        settingsStore.setConnectionPriority(ConnectionPriority.BLUETOOTH_LOW_POWER)
        if (lanTransport.connectedPeerIds().isEmpty()) {
            lanTransport.stop()
        }
        val effectiveRole = if (_health.value.isHubRole) TopologyMode.HOST else TopologyMode.RECEIVER
        bluetoothTransport.start()
        bluetoothTransport.stopDiscoveryScan()
        bleRoleBeaconManager.startAdvertisingRole(
            localDeviceId = localDeviceId,
            localDeviceName = localDeviceName,
            role = effectiveRole,
            isTablet = settingsStore.deviceFormFactor.value == DeviceFormFactor.TABLET
        )
        refreshHealthInternal("Bluetooth QR host ready (RFCOMM & L2CAP listening)")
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
        val discoveredLanMatchIp = discoveredLanPeers.value.firstOrNull {
            it.deviceId.equals(payload.deviceId, ignoreCase = true) ||
                it.deviceName.equals(payload.deviceName, ignoreCase = true)
        }?.host.orEmpty()
        val fastLanIp = payload.lanIpv4
            .ifBlank { payload.lastKnownIp.orEmpty() }
            .ifBlank { discoveredLanMatchIp }
        val targetIp = fastLanIp.ifBlank {
            payload.groupOwnerIp.ifBlank { WifiDirectQrPairingManager.DEFAULT_GROUP_OWNER_IP }
        }
        val targetPort = if (payload.controlPort > 0) payload.controlPort else LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT
        val preferClassicOnly = payload.qrTransportMode == QrTransportMode.BLUETOOTH &&
            (payload.l2capPsm <= 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
        val effectiveBtMac = payload.btMac.ifBlank {
            bluetoothTransport.findMacByDeviceIdOrName(
                targetDeviceId = payload.deviceId,
                targetName = payload.deviceName,
                preferClassicOnly = preferClassicOnly
            ) ?: existingSaved?.btMac.orEmpty()
        }

        _connectingPeerId.value = payload.deviceId.ifBlank { effectiveBtMac.ifBlank { targetIp } }

        val qrToken = payload.sessionAuthToken.ifBlank { existingSaved?.sessionAuthToken.orEmpty() }
        val pendingRecord = SavedPeerRecord(
            deviceId = payload.deviceId,
            customName = existingSaved?.customName ?: payload.deviceName,
            btMac = effectiveBtMac,
            wifiDirectMac = payload.wifiDirectMac.ifBlank { existingSaved?.wifiDirectMac.orEmpty() },
            lastIp = if (payload.qrTransportMode == QrTransportMode.BLUETOOTH) existingSaved?.lastIp else targetIp,
            isDefault = existingSaved?.isDefault ?: settingsStore.savedPeers.value.isEmpty(),
            savedHotspotSsid = payload.wifiDirectSsid.ifBlank { existingSaved?.savedHotspotSsid },
            savedHotspotPassword = payload.wifiDirectPassphrase.ifBlank { existingSaved?.savedHotspotPassword },
            hasSimCard = payload.hasSimCard || (existingSaved?.hasSimCard == true),
            topologyMode = payload.topologyMode,
            sessionAuthToken = qrToken
        )
        if (payload.deviceId.isNotBlank()) {
            pendingQrPeerRecords[payload.deviceId] = pendingRecord
        }

        // Register an OutboundPairIntent carrying the QR sessionAuthToken so that as soon as the
        // Bluetooth or Wi-Fi socket connects and receives HandshakeHelloPacket, the scanner dispatches
        // PairRequestPacket(savedTokenHmac = qrToken) and the QR host immediately auto-verifies both peers!
        val qrPairIntent = OutboundPairIntent(
            sessionId = "qr-${System.currentTimeMillis()}",
            peerDeviceId = payload.deviceId.ifBlank { effectiveBtMac.ifBlank { targetIp } },
            peerDeviceName = payload.deviceName,
            peerRole = payload.topologyMode,
            transport = if (payload.qrTransportMode == QrTransportMode.BLUETOOTH) TransportType.BLUETOOTH_RFCOMM else TransportType.WIFI_DIRECT,
            initiatorNonce = WifiDirectQrPairingManager.generateSessionAuthToken(8),
            btMac = effectiveBtMac,
            ipAddress = if (payload.qrTransportMode == QrTransportMode.BLUETOOTH) null else targetIp.takeIf { it.isNotBlank() },
            savedTokenHmac = qrToken
        )
        if (payload.deviceId.isNotBlank()) pendingOutboundPairIntents[payload.deviceId] = qrPairIntent
        if (effectiveBtMac.isNotBlank()) pendingOutboundPairIntents[effectiveBtMac.uppercase()] = qrPairIntent
        if (payload.qrTransportMode != QrTransportMode.BLUETOOTH && targetIp.isNotBlank()) {
            pendingOutboundPairIntents[targetIp] = qrPairIntent
        }

        if (payload.qrTransportMode == QrTransportMode.BLUETOOTH) {
            settingsStore.setConnectionPriority(ConnectionPriority.BLUETOOTH_LOW_POWER)
            if (lanTransport.connectedPeerIds().isEmpty()) {
                lanTransport.stop()
            }
            bluetoothTransport.start()
            if (effectiveBtMac.isNotBlank()) {
                pendingQrBtTimeoutJob?.cancel()
                pendingQrBtTimeoutJob = null
                pendingQrBtTargetDeviceId = null
                pendingQrBtTargetName = null
                pendingQrBtTargetPsm = 0
                pendingQrBtRequiresClassic = false
                connectBtDevice(effectiveBtMac, l2capPsmOverride = payload.l2capPsm)
                refreshHealthInternal("Connecting Bluetooth QR -> ${payload.deviceName}")
            } else {
                pendingQrBtTimeoutJob?.cancel()
                pendingQrBtTargetDeviceId = payload.deviceId
                pendingQrBtTargetName = payload.deviceName
                pendingQrBtTargetPsm = payload.l2capPsm
                pendingQrBtRequiresClassic = preferClassicOnly
                startBtDiscoveryScan(forceActiveClassicInquiry = true)
                refreshHealthInternal("Searching Bluetooth for ${payload.deviceName}...")
                pendingQrBtTimeoutJob = scope.launch {
                    kotlinx.coroutines.delay(18_000L)
                    if (pendingQrBtTargetDeviceId == payload.deviceId &&
                        !bluetoothTransport.hasPeer(payload.deviceId)
                    ) {
                        pendingQrBtTargetDeviceId = null
                        pendingQrBtTargetName = null
                        pendingQrBtTargetPsm = 0
                        pendingQrBtRequiresClassic = false
                        clearConnectingPeerIfMatches(payload.deviceId, payload.deviceName)
                        removePendingOutboundPairIntent(payload.deviceId, null, null)
                        refreshHealthInternal("Host not found over Bluetooth — tap Make Visible on Host and retry")
                    }
                }
            }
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
                    timeoutMs = 1800
                )
                if (fastConnected) {
                    packetCoordinator.upsertDiscoveredPeer(
                        peerId = payload.deviceId,
                        host = fastLanIp,
                        tcpPort = targetPort,
                        transport = TransportType.LAN_MDNS
                    )
                    dispatchPairRequestOnLiveSocket(
                        canonicalId = payload.deviceId,
                        btAddress = null,
                        transport = TransportType.LAN_MDNS
                    )
                    clearConnectingPeerIfMatches(payload.deviceId, fastLanIp)
                    sendPacket(
                        ControlPacket.HeartbeatPacket(
                            state = getLocalPeerSnapshot(),
                            sentAtEpochMs = System.currentTimeMillis()
                        ),
                        targetDeviceId = payload.deviceId
                    )
                    refreshHealthInternal("Fast QR paired over shared Wi-Fi/Hotspot -> ${payload.deviceName} ($fastLanIp)")
                    return@launch
                }
            }
            if (payload.wifiDirectSsid.isNotBlank()) {
                refreshHealthInternal("Joining Wi-Fi Direct (${payload.wifiDirectSsid})...")
                val joinedFlag = java.util.concurrent.atomic.AtomicBoolean(false)
                val joinGuardJob = scope.launch {
                    kotlinx.coroutines.delay(38_000L)
                    if (!joinedFlag.get() && !lanTransport.hasPeer(payload.deviceId)) {
                        clearConnectingPeerIfMatches(payload.deviceId, targetIp)
                        removePendingOutboundPairIntent(payload.deviceId, null, targetIp)
                        refreshHealthInternal("Wi-Fi Direct join timed out — keep Host QR open and confirm Android Wi-Fi prompt")
                    }
                }
                qrPairingManager.joinScannedWifiDirectGroup(payload) { groupOwnerIp, port ->
                    joinedFlag.set(true)
                    joinGuardJob.cancel()
                    scope.launch {
                        var connected = false
                        for (attempt in 1..10) {
                            val ok = lanTransport.tryFastConnectToHost(
                                host = groupOwnerIp,
                                port = port,
                                expectedPeerId = payload.deviceId,
                                timeoutMs = 1800
                            )
                            if (ok) {
                                connected = true
                                packetCoordinator.upsertDiscoveredPeer(
                                    peerId = payload.deviceId,
                                    host = groupOwnerIp,
                                    tcpPort = port,
                                    transport = TransportType.WIFI_DIRECT
                                )
                                dispatchPairRequestOnLiveSocket(
                                    canonicalId = payload.deviceId,
                                    btAddress = null,
                                    transport = TransportType.WIFI_DIRECT
                                )
                                clearConnectingPeerIfMatches(payload.deviceId, groupOwnerIp)
                                break
                            }
                            kotlinx.coroutines.delay(650L)
                        }
                        if (!connected && !lanTransport.hasPeer(payload.deviceId)) {
                            lanTransport.connectToHost(host = groupOwnerIp, port = port, expectedPeerId = payload.deviceId)
                        }
                    }
                    refreshHealthInternal("QR Wi-Fi Direct connecting -> ${payload.deviceName} ($groupOwnerIp:$port)")
                }
            } else if (fastLanIp.isNotBlank()) {
                lanTransport.connectToHost(host = fastLanIp, port = targetPort, expectedPeerId = payload.deviceId)
                refreshHealthInternal("QR TCP connecting -> ${payload.deviceName} ($fastLanIp:$targetPort)")
            } else {
                startWifiDiscoveryScan()
                if (effectiveBtMac.isNotBlank()) {
                    if (!bluetoothTransport.isRunning) bluetoothTransport.start()
                    connectBtDevice(effectiveBtMac)
                } else {
                    clearConnectingPeerIfMatches(payload.deviceId, targetIp)
                    refreshHealthInternal("Host Wi-Fi QR had no address yet — reopen Host Wi-Fi QR and rescan")
                }
            }
        }
    }

    internal data class OutboundPairIntent(
        val sessionId: String,
        val peerDeviceId: String,
        val peerDeviceName: String,
        val peerRole: TopologyMode,
        val transport: TransportType,
        val initiatorNonce: String,
        val btMac: String,
        val ipAddress: String?,
        val savedTokenHmac: String,
        val createdAtMs: Long = System.currentTimeMillis()
    )

    private val pendingOutboundPairIntents = ConcurrentHashMap<String, OutboundPairIntent>()

    internal fun clearConnectingPeerIfMatches(vararg candidates: String?) {
        val current = _connectingPeerId.value ?: return
        val matched = candidates.filterNotNull().any { candidate ->
            candidate.isNotBlank() && current.equals(candidate, ignoreCase = true)
        }
        if (matched || candidates.isEmpty()) {
            _connectingPeerId.value = null
        }
    }

    private fun scheduleConnectingPeerWatchdog(targetKey: String, timeoutMs: Long = 25_000L) {
        if (targetKey.isBlank()) return
        scope.launch {
            kotlinx.coroutines.delay(timeoutMs)
            clearConnectingPeerIfMatches(targetKey)
        }
    }

    private fun removePendingOutboundPairIntent(peerId: String?, btMac: String?, ipAddress: String?) {
        pendingOutboundPairIntents.entries.removeIf { (key, intent) ->
            (!peerId.isNullOrBlank() && (key.equals(peerId, ignoreCase = true) || intent.peerDeviceId.equals(peerId, ignoreCase = true))) ||
                (!btMac.isNullOrBlank() && (key.equals(btMac, ignoreCase = true) || intent.btMac.equals(btMac, ignoreCase = true))) ||
                (!ipAddress.isNullOrBlank() && (key == ipAddress || intent.ipAddress == ipAddress))
        }
    }

    internal val pendingQrPeerRecords = ConcurrentHashMap<String, SavedPeerRecord>()

    private fun promoteVerifiedPeer(
        peerId: String,
        peerName: String,
        peerRole: TopologyMode,
        transport: TransportType,
        btMac: String?,
        ipAddress: String?,
        sessionAuthToken: String
    ) {
        if (peerId.isBlank()) return
        val pendingQr = pendingQrPeerRecords.remove(peerId)
            ?: pendingQrPeerRecords.entries.firstOrNull { (key, rec) ->
                peerId.startsWith(key, ignoreCase = true) ||
                    key.startsWith(peerId, ignoreCase = true) ||
                    (!btMac.isNullOrBlank() && rec.btMac.equals(btMac, ignoreCase = true))
            }?.let { (matchedKey, rec) ->
                pendingQrPeerRecords.remove(matchedKey)
                rec
            }
        val existingSaved = settingsStore.getSavedPeer(peerId) ?: pendingQr
        val resolvedMac = btMac?.takeIf { it.isNotBlank() }
            ?: bluetoothTransport.getPeerMacAddress(peerId)
            ?: existingSaved?.btMac.orEmpty()
        val resolvedIp = ipAddress?.takeIf { it.isNotBlank() }
            ?: peerMap[peerId]?.ipAddress
            ?: existingSaved?.lastIp
        val resolvedToken = sessionAuthToken.ifBlank {
            existingSaved?.sessionAuthToken?.takeIf { it.isNotBlank() }
                ?: qrPairingManager.getOrCreateSessionAuthToken()
        }
        settingsStore.upsertSavedPeer(
            SavedPeerRecord(
                deviceId = peerId,
                customName = existingSaved?.customName?.ifBlank { peerName } ?: peerName,
                btMac = resolvedMac,
                wifiDirectMac = existingSaved?.wifiDirectMac.orEmpty(),
                lastIp = resolvedIp,
                isDefault = existingSaved?.isDefault ?: settingsStore.savedPeers.value.isEmpty(),
                savedHotspotSsid = existingSaved?.savedHotspotSsid,
                savedHotspotPassword = existingSaved?.savedHotspotPassword,
                hasSimCard = (peerMap[peerId]?.hasSimCard == true) || (existingSaved?.hasSimCard == true),
                topologyMode = peerRole,
                androidSdkVersion = existingSaved?.androidSdkVersion ?: (peerMap[peerId]?.capabilities?.androidSdkVersion ?: 0),
                simSlotLabels = existingSaved?.simSlotLabels.orEmpty(),
                sessionAuthToken = resolvedToken
            )
        )
        val existingState = peerMap[peerId]
        val promoted = (existingState ?: PeerDeviceState(
            deviceId = peerId,
            deviceName = peerName.ifBlank { peerId },
            batteryPct = 0,
            tempCelsius = 0f,
            isCharging = false,
            isBackpackMode = false,
            activeTransport = transport,
            ipAddress = resolvedIp,
            topologyMode = peerRole,
            hasLiveTelemetry = false
        )).copy(
            deviceId = peerId,
            deviceName = existingState?.deviceName?.takeIf { it.isNotBlank() && it != peerId } ?: peerName.ifBlank { peerId },
            ipAddress = resolvedIp ?: existingState?.ipAddress,
            topologyMode = peerRole,
            activeTransport = packetCoordinator.pickHigherTransport(existingState?.activeTransport, transport),
            isSavedPeer = true,
            lastSeenEpochMs = System.currentTimeMillis(),
            connectionLifecycleState = ConnectionLifecycleState.CONNECTED
        )
        peerMap[peerId] = packetCoordinator.enrichPeerWithSavedRecord(promoted, resolvedMac.ifBlank { null })
        clearConnectingPeerIfMatches(peerId, resolvedMac, resolvedIp)
    }

    internal fun dispatchPairRequestOnLiveSocket(
        canonicalId: String,
        btAddress: String?,
        transport: TransportType
    ): Boolean {
        val now = System.currentTimeMillis()
        val peerShortId = if (canonicalId.startsWith("node-")) {
            "node-${canonicalId.removePrefix("node-").take(6)}"
        } else {
            canonicalId.take(6)
        }
        val peerIp = peerMap[canonicalId]?.ipAddress
        val intent = pendingOutboundPairIntents.remove(canonicalId)
            ?: (btAddress?.uppercase()?.let { pendingOutboundPairIntents.remove(it) })
            ?: pendingOutboundPairIntents.values.firstOrNull {
                (btAddress != null && it.btMac.equals(btAddress, ignoreCase = true)) ||
                    it.peerDeviceId.equals(canonicalId, ignoreCase = true) ||
                    (it.peerDeviceId.isNotBlank() && (
                        canonicalId.startsWith(it.peerDeviceId, ignoreCase = true) ||
                            it.peerDeviceId.equals(peerShortId, ignoreCase = true)
                        )) ||
                    (!peerIp.isNullOrBlank() && it.ipAddress == peerIp) ||
                    ((now - it.createdAtMs) < 30_000L && (
                        it.transport == transport ||
                            (it.transport == TransportType.BLE_GATT && transport == TransportType.BLUETOOTH_RFCOMM) ||
                            (it.transport == TransportType.WIFI_DIRECT && transport == TransportType.LAN_MDNS)
                        ))
            }?.also { found ->
                pendingOutboundPairIntents.entries.removeIf { it.value.sessionId == found.sessionId }
            }

        if (intent != null) {
            pendingOutboundPairIntents.entries.removeIf { it.value.sessionId == intent.sessionId }
            val effectiveRole = if (_health.value.isHubRole) TopologyMode.HOST else TopologyMode.RECEIVER
            val req = ControlPacket.PairRequestPacket(
                sessionId = intent.sessionId,
                initiatorDeviceId = localDeviceId,
                initiatorDeviceName = localDeviceName,
                initiatorRole = effectiveRole,
                initiatorNonce = intent.initiatorNonce,
                transport = transport,
                savedTokenHmac = intent.savedTokenHmac
            )
            val sent = sendPacketDirectInternal(
                packet = req,
                targetDeviceId = canonicalId.ifBlank { intent.peerDeviceId.takeIf { it.isNotBlank() } },
                preferLowPowerBt = intent.btMac.isNotBlank() || transport == TransportType.BLUETOOTH_RFCOMM
            )
            if (sent) {
                refreshHealthInternal("Socket connected to ${intent.peerDeviceName} — awaiting pairing confirmation...")
            }
            return sent
        }

        // If a saved peer (e.g., from QR scan or prior pairing) or user-initiated direct socket connects
        // without a queued OutboundPairIntent, dispatch PairRequestPacket so both sides synchronize their
        // pairing/saved state instead of leaving the remote peer stuck in VERIFYING.
        val savedRecord = settingsStore.findSavedPeerByIdOrMac(canonicalId, btAddress)
            ?: pendingQrPeerRecords[canonicalId]
        val userInitiatedConnection = _connectingPeerId.value != null
        val shouldAutoInitiateHandshake = savedRecord != null ||
            (activePendingPairing == null && userInitiatedConnection)
        if (!shouldAutoInitiateHandshake) return false

        val effectiveRole = if (_health.value.isHubRole) TopologyMode.HOST else TopologyMode.RECEIVER
        val autoReq = ControlPacket.PairRequestPacket(
            sessionId = "auto-pair-$now",
            initiatorDeviceId = localDeviceId,
            initiatorDeviceName = localDeviceName,
            initiatorRole = effectiveRole,
            initiatorNonce = WifiDirectQrPairingManager.generateSessionAuthToken(8),
            transport = transport,
            savedTokenHmac = savedRecord?.sessionAuthToken.orEmpty()
        )
        return sendPacketDirectInternal(
            packet = autoReq,
            targetDeviceId = canonicalId.takeIf { it.isNotBlank() },
            preferLowPowerBt = transport == TransportType.BLUETOOTH_RFCOMM
        )
    }

    /**
     * Initiates a 6-digit mutual verification handshake with a discovered Bluetooth or Wi-Fi peer.
     * Replicates Android's Bluetooth pairing flow: first connects the underlying RFCOMM or TCP socket,
     * and only displays the 6-digit PIN / Accept-Decline prompt once the live socket handshake succeeds.
     */
    fun initiatePairingWithPeer(
        peerDeviceId: String,
        peerDeviceName: String,
        peerRole: TopologyMode,
        transport: TransportType,
        btMac: String = "",
        ipAddress: String? = null
    ) {
        val targetConnectKey = peerDeviceId.ifBlank { btMac.ifBlank { ipAddress.orEmpty() } }
        if (targetConnectKey.isNotBlank()) {
            _connectingPeerId.value = targetConnectKey
            scheduleConnectingPeerWatchdog(targetConnectKey)
        }
        val sessionId = "pair-${System.currentTimeMillis()}"
        val initiatorNonce = WifiDirectQrPairingManager.generateSessionAuthToken(8)
        val saved = settingsStore.getSavedPeer(peerDeviceId)
            ?: btMac.takeIf { it.isNotBlank() }?.let { mac ->
                settingsStore.savedPeers.value.firstOrNull { it.btMac.equals(mac, ignoreCase = true) }
            }
        val intent = OutboundPairIntent(
            sessionId = sessionId,
            peerDeviceId = targetConnectKey,
            peerDeviceName = peerDeviceName,
            peerRole = peerRole,
            transport = transport,
            initiatorNonce = initiatorNonce,
            btMac = btMac,
            ipAddress = ipAddress,
            savedTokenHmac = saved?.sessionAuthToken.orEmpty()
        )
        if (peerDeviceId.isNotBlank()) pendingOutboundPairIntents[peerDeviceId] = intent
        if (btMac.isNotBlank()) pendingOutboundPairIntents[btMac.uppercase()] = intent
        if (!ipAddress.isNullOrBlank()) pendingOutboundPairIntents[ipAddress] = intent

        val alreadyConnectedOnSocket = (peerDeviceId.isNotBlank() && (bluetoothTransport.hasPeer(peerDeviceId) || lanTransport.hasPeer(peerDeviceId))) ||
            (btMac.isNotBlank() && bluetoothTransport.hasPeer(btMac))

        if (btMac.isNotBlank() && (transport == TransportType.BLUETOOTH_RFCOMM || transport == TransportType.BLE_GATT)) {
            connectBtDevice(btMac)
        } else if (!ipAddress.isNullOrBlank()) {
            connectSavedPeerByIp(peerDeviceId, ipAddress)
        }

        if (alreadyConnectedOnSocket) {
            dispatchPairRequestOnLiveSocket(
                canonicalId = peerDeviceId.ifBlank { btMac },
                btAddress = btMac.ifBlank { null },
                transport = transport
            )
        } else {
            refreshHealthInternal("Connecting socket to $peerDeviceName...")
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
        promoteVerifiedPeer(
            peerId = pending.peerDeviceId,
            peerName = pending.peerDeviceName,
            peerRole = pending.peerRole,
            transport = pending.transport,
            btMac = pending.peerBtMac.ifBlank { null },
            ipAddress = pending.peerIpAddress,
            sessionAuthToken = token
        )
        activePendingPairing = null
        sendPacket(
            ControlPacket.HeartbeatPacket(
                state = getLocalPeerSnapshot(),
                sentAtEpochMs = System.currentTimeMillis()
            ),
            targetDeviceId = pending.peerDeviceId.takeIf { it.isNotBlank() }
        )
        publishPeersInternal()
        flushPendingWakeCommands(pending.peerDeviceId)
        refreshHealthInternal("Paired & verified with ${pending.peerDeviceName}")
        triggerAutoPersonalDataSyncOnConnect(pending.peerDeviceId)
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
        if (peerMap[pending.peerDeviceId]?.connectionLifecycleState == ConnectionLifecycleState.VERIFYING) {
            peerMap.remove(pending.peerDeviceId)
        }
        activePendingPairing = null
        clearConnectingPeerIfMatches(pending.peerDeviceId, pending.peerBtMac, pending.peerIpAddress)
        publishPeersInternal()
        refreshHealthInternal("Declined pairing with ${pending.peerDeviceName}")
    }

    internal fun handleIncomingPairRequestInternal(
        peerKey: String,
        btAddress: String?,
        transport: TransportType,
        packet: ControlPacket.PairRequestPacket
    ) {
        val saved = settingsStore.findSavedPeerByIdOrMac(packet.initiatorDeviceId, btAddress)
        val localQrToken = qrPairingManager.getOrCreateSessionAuthToken()
        val hasValidQrToken = packet.savedTokenHmac.isNotBlank() &&
            packet.savedTokenHmac == localQrToken
        val autoAccept = saved != null || hasValidQrToken

        val responderNonce = WifiDirectQrPairingManager.generateSessionAuthToken(8)
        val code = PacketCodec.computeSixDigitVerificationCode(
            deviceIdA = packet.initiatorDeviceId,
            deviceIdB = localDeviceId,
            nonceA = packet.initiatorNonce,
            nonceB = responderNonce,
            transport = transport
        )
        val effectiveRole = if (_health.value.isHubRole) TopologyMode.HOST else TopologyMode.RECEIVER
        val token = localQrToken

        if (autoAccept) {
            val confirm = ControlPacket.PairConfirmPacket(
                sessionId = packet.sessionId,
                senderDeviceId = localDeviceId,
                senderDeviceName = localDeviceName,
                senderRole = effectiveRole,
                accepted = true,
                verificationCode = code,
                sessionAuthToken = token
            )
            sendPacket(
                confirm,
                targetDeviceId = packet.initiatorDeviceId.takeIf { it.isNotBlank() },
                preferLowPowerBt = transport == TransportType.BLUETOOTH_RFCOMM
            )
            promoteVerifiedPeer(
                peerId = packet.initiatorDeviceId,
                peerName = packet.initiatorDeviceName,
                peerRole = packet.initiatorRole,
                transport = transport,
                btMac = btAddress,
                ipAddress = peerMap[packet.initiatorDeviceId]?.ipAddress,
                sessionAuthToken = token
            )
            sendPacket(
                ControlPacket.HeartbeatPacket(
                    state = getLocalPeerSnapshot(),
                    sentAtEpochMs = System.currentTimeMillis()
                ),
                targetDeviceId = packet.initiatorDeviceId.takeIf { it.isNotBlank() }
            )
            publishPeersInternal()
            flushPendingWakeCommands(packet.initiatorDeviceId)
            replayActiveNotificationsToPeer(packet.initiatorDeviceId)
            triggerAutoPersonalDataSyncOnConnect(packet.initiatorDeviceId)
        } else {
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
        val responderId = packet.responderDeviceId.ifBlank { peerKey }
        val isSavedLocally = settingsStore.findSavedPeerByIdOrMac(responderId, btAddress) != null
        if (packet.autoAcceptedSavedPeer || isSavedLocally) {
            promoteVerifiedPeer(
                peerId = responderId,
                peerName = packet.responderDeviceName,
                peerRole = packet.responderRole,
                transport = transport,
                btMac = btAddress ?: activePendingPairing?.peerBtMac,
                ipAddress = peerMap[responderId]?.ipAddress ?: activePendingPairing?.peerIpAddress,
                sessionAuthToken = packet.sessionAuthToken
            )
            activePendingPairing = null
            publishPeersInternal()
            flushPendingWakeCommands(responderId)
            sendPacket(
                ControlPacket.HeartbeatPacket(
                    state = getLocalPeerSnapshot(),
                    sentAtEpochMs = System.currentTimeMillis()
                ),
                targetDeviceId = responderId
            )
            refreshHealthInternal("Connected to saved peer ${packet.responderDeviceName}")
            replayActiveNotificationsToPeer(responderId)
            triggerAutoPersonalDataSyncOnConnect(responderId)
            return
        }
        val code = PacketCodec.computeSixDigitVerificationCode(
            deviceIdA = localDeviceId,
            deviceIdB = responderId,
            nonceA = packet.initiatorNonce,
            nonceB = packet.responderNonce,
            transport = transport
        )
        clearConnectingPeerIfMatches(responderId, btAddress, peerMap[responderId]?.ipAddress)
        activePendingPairing = PendingPairingSession(
            sessionId = packet.sessionId,
            peerDeviceId = responderId,
            peerDeviceName = packet.responderDeviceName,
            peerRole = packet.responderRole,
            transport = transport,
            verificationCode = code,
            isIncoming = false,
            peerBtMac = btAddress ?: activePendingPairing?.peerBtMac.orEmpty(),
            peerIpAddress = peerMap[responderId]?.ipAddress ?: activePendingPairing?.peerIpAddress
        )
        refreshHealthInternal("Confirm 6-digit code ${PacketCodec.formatSixDigitCode(code)} on ${packet.responderDeviceName}")
    }

    internal fun handleIncomingPairConfirmInternal(
        peerKey: String,
        btAddress: String?,
        transport: TransportType,
        packet: ControlPacket.PairConfirmPacket
    ) {
        val senderId = packet.senderDeviceId.ifBlank { peerKey }
        if (!packet.accepted) {
            val pendingIp = activePendingPairing?.peerIpAddress
            if (peerMap[senderId]?.connectionLifecycleState == ConnectionLifecycleState.VERIFYING) {
                peerMap.remove(senderId)
            }
            activePendingPairing = null
            clearConnectingPeerIfMatches(senderId, btAddress, pendingIp)
            publishPeersInternal()
            refreshHealthInternal("${packet.senderDeviceName} declined the connection")
            return
        }
        promoteVerifiedPeer(
            peerId = senderId,
            peerName = packet.senderDeviceName,
            peerRole = packet.senderRole,
            transport = transport,
            btMac = btAddress ?: activePendingPairing?.peerBtMac,
            ipAddress = peerMap[senderId]?.ipAddress ?: activePendingPairing?.peerIpAddress,
            sessionAuthToken = packet.sessionAuthToken
        )
        activePendingPairing = null
        sendPacket(
            ControlPacket.HeartbeatPacket(
                state = getLocalPeerSnapshot(),
                sentAtEpochMs = System.currentTimeMillis()
            ),
            targetDeviceId = senderId
        )
        publishPeersInternal()
        flushPendingWakeCommands(senderId)
        refreshHealthInternal("Connected & verified with ${packet.senderDeviceName}")
        replayActiveNotificationsToPeer(senderId)
        triggerAutoPersonalDataSyncOnConnect(senderId)
    }

    fun connectSavedPeerByIp(peerId: String, ipAddress: String) {
        if (_connectingPeerId.value == null) {
            _connectingPeerId.value = peerId.ifBlank { ipAddress }
        }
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

    fun startBtDiscoveryScan(forceActiveClassicInquiry: Boolean = false): Boolean {
        isScanningActive = true
        settingsStore.setConnectionPriority(ConnectionPriority.BLUETOOTH_LOW_POWER)
        if (lanTransport.connectedPeerIds().isEmpty()) {
            lanTransport.stop()
        }
        val effectiveRole = if (_health.value.isHubRole) TopologyMode.HOST else TopologyMode.RECEIVER
        bluetoothTransport.start()
        bleRoleBeaconManager.startAdvertisingRole(
            localDeviceId = localDeviceId,
            localDeviceName = localDeviceName,
            role = effectiveRole,
            isTablet = settingsStore.deviceFormFactor.value == DeviceFormFactor.TABLET
        )
        bleRoleBeaconManager.startRoleFilteredScan()
        // Hosts keep RFCOMM/L2CAP accept sockets + BLE Role Beacon responsive without starving
        // the BT radio with continuous Classic BT inquiry; Receivers (and explicit QR scans) actively run Classic + BLE scan.
        val started = if (effectiveRole == TopologyMode.HOST && !forceActiveClassicInquiry) {
            bluetoothTransport.stopDiscoveryScan()
            bluetoothTransport.refreshPairedDevicesInList()
            true
        } else {
            bluetoothTransport.startDiscoveryScan()
        }
        refreshHealthInternal(
            if (effectiveRole == TopologyMode.HOST && !forceActiveClassicInquiry) {
                "Host advertising on Bluetooth & waiting for Receiver..."
            } else if (started) {
                "Searching nearby Bluetooth Hosts..."
            } else {
                "BLE discovery scan active"
            }
        )
        return true
    }

    fun startWifiDiscoveryScan(): Boolean {
        isScanningActive = true
        val effectiveRole = if (_health.value.isHubRole) TopologyMode.HOST else TopologyMode.RECEIVER
        if (!lanTransport.isRunning) {
            lanTransport.start(_health.value.isHubRole, effectiveRole)
        } else {
            lanTransport.updateRoleFilter(_health.value.isHubRole, effectiveRole)
        }
        ensureFileServerStarted()
        lanTransport.broadcastDiscoveryBeaconOnce()
        wifiDirectTransport.start()
        wifiDirectTransport.registerDnsSdRoleService(localDeviceId, localDeviceName, effectiveRole)
        wifiDirectTransport.discoverPeers()
        refreshHealthInternal("Searching Wi-Fi & Wi-Fi Direct for opposite-role SyncBridge peers...")
        return true
    }

    fun stopBtDiscoveryScan() {
        isScanningActive = false
        bleRoleBeaconManager.stopScanning()
        bluetoothTransport.stopDiscoveryScan()
        refreshHealthInternal("Discovery scan stopped")
    }

    fun connectBtDevice(macAddress: String, l2capPsmOverride: Int = 0) {
        val normalized = macAddress.trim().uppercase()
        settingsStore.setConnectionPriority(ConnectionPriority.BLUETOOTH_LOW_POWER)
        if (lanTransport.connectedPeerIds().isEmpty()) {
            lanTransport.stop()
        }
        if (normalized.isNotBlank()) {
            if (_connectingPeerId.value == null) {
                _connectingPeerId.value = normalized
                scheduleConnectingPeerWatchdog(normalized)
            }
            if (!pendingOutboundPairIntents.containsKey(normalized)) {
                val saved = settingsStore.findSavedPeerByIdOrMac(null, normalized)
                val peerRole = if (_health.value.isHubRole) TopologyMode.RECEIVER else TopologyMode.HOST
                pendingOutboundPairIntents[normalized] = OutboundPairIntent(
                    sessionId = "bt-pair-${System.currentTimeMillis()}",
                    peerDeviceId = saved?.deviceId?.ifBlank { normalized } ?: normalized,
                    peerDeviceName = saved?.customName ?: normalized,
                    peerRole = saved?.topologyMode ?: peerRole,
                    transport = TransportType.BLUETOOTH_RFCOMM,
                    initiatorNonce = WifiDirectQrPairingManager.generateSessionAuthToken(8),
                    btMac = normalized,
                    ipAddress = null,
                    savedTokenHmac = saved?.sessionAuthToken.orEmpty()
                )
            }
        }
        bluetoothTransport.connectToDevice(macAddress, l2capPsmOverride = l2capPsmOverride)
        refreshHealthInternal("Connecting Bluetooth -> $macAddress")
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
        if (lanTransport.connectedPeerIds().isEmpty()) {
            wifiDirectTransport.teardownGroup()
            qrPairingManager.releaseClientWifiDirectCallback()
            hotspotWakeController.disconnectRemoteHotspot()
        }
        publishPeersInternal()
        refreshHealthInternal("Disconnected $peerId (kept in saved devices)")
    }

    fun sendNotificationAction(
        notifKey: String,
        dismiss: Boolean = false,
        replyText: String? = null,
        targetDeviceId: String? = null,
        actionLabel: String? = null
    ): Boolean {
        val resolvedTarget = targetDeviceId?.takeIf { it.isNotBlank() && peerMap.containsKey(it) }
        val sent = sendPacket(
            ControlPacket.NotificationActionCommand(
                notifKey = notifKey,
                dismiss = dismiss,
                replyText = replyText,
                actionLabel = actionLabel
            ),
            targetDeviceId = resolvedTarget
        )
        if (dismiss) {
            notificationFilterManager.removeLocalNotification(notifKey)
            MirroredNotificationPoster.cancelMirroredNotification(context, notifKey)
        }
        return sent
    }

    fun requestRemoteHotspotOverBt(targetPeerKey: String? = null, enableHotspot: Boolean = true, preferredBand: HotspotBand = HotspotBand.BAND_5GHZ): Boolean {
        val sent = bluetoothTransport.sendHotspotWake(targetPeerKey = targetPeerKey, enableHotspot = enableHotspot, preferredBand = preferredBand)
        refreshHealthInternal(if (sent) "Sent Hotspot wake (${preferredBand.label}) over Bluetooth RFCOMM" else "No Bluetooth peer for HotspotWakeCommand")
        return sent
    }

    fun connectToWifiP2pPeer(deviceAddress: String, groupOwnerIntent: Int = if (_health.value.isHubRole) WifiDirectTransport.HUB_GROUP_OWNER_INTENT else WifiDirectTransport.COMPANION_GROUP_OWNER_INTENT) {
        val effectiveRole = if (_health.value.isHubRole) TopologyMode.HOST else TopologyMode.RECEIVER
        if (!lanTransport.isRunning) lanTransport.start(_health.value.isHubRole, effectiveRole)
        wifiDirectTransport.start()
        wifiDirectTransport.connectToWifiP2pPeer(deviceAddress, groupOwnerIntent)
    }

    fun initiateWifiDirectPairing(peer: WifiDirectPeerInfo) {
        val targetId = peer.peerDeviceId.ifBlank { peer.deviceAddress }
        _connectingPeerId.value = targetId
        scheduleConnectingPeerWatchdog(targetId, timeoutMs = 28_000L)
        val saved = settingsStore.getSavedPeer(targetId)
        val p2pIntent = OutboundPairIntent(
            sessionId = "p2p-pair-${System.currentTimeMillis()}",
            peerDeviceId = targetId,
            peerDeviceName = peer.deviceName,
            peerRole = peer.role ?: (if (_health.value.isHubRole) TopologyMode.RECEIVER else TopologyMode.HOST),
            transport = TransportType.WIFI_DIRECT,
            initiatorNonce = WifiDirectQrPairingManager.generateSessionAuthToken(8),
            btMac = "",
            ipAddress = WifiDirectQrPairingManager.DEFAULT_GROUP_OWNER_IP,
            savedTokenHmac = saved?.sessionAuthToken.orEmpty()
        )
        if (targetId.isNotBlank()) pendingOutboundPairIntents[targetId] = p2pIntent
        if (peer.deviceAddress.isNotBlank()) pendingOutboundPairIntents[peer.deviceAddress.uppercase()] = p2pIntent
        pendingOutboundPairIntents[WifiDirectQrPairingManager.DEFAULT_GROUP_OWNER_IP] = p2pIntent

        val intent = if (_health.value.isHubRole) {
            WifiDirectTransport.HUB_GROUP_OWNER_INTENT
        } else {
            WifiDirectTransport.COMPANION_GROUP_OWNER_INTENT
        }
        connectToWifiP2pPeer(peer.deviceAddress, intent)
        refreshHealthInternal("Connecting Wi-Fi Direct -> ${peer.deviceName}...")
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
                bluetoothTransport.discoveredDevices.collect {
                    val qrId = pendingQrBtTargetDeviceId
                    val qrName = pendingQrBtTargetName
                    if (!qrId.isNullOrBlank() || !qrName.isNullOrBlank()) {
                        val matchedMac = bluetoothTransport.findMacByDeviceIdOrName(qrId.orEmpty(), qrName.orEmpty())
                        if (!matchedMac.isNullOrBlank()) {
                            val psmOverride = pendingQrBtTargetPsm
                            pendingQrBtTargetDeviceId = null
                            pendingQrBtTargetName = null
                            pendingQrBtTargetPsm = 0
                            connectBtDevice(matchedMac, l2capPsmOverride = psmOverride)
                        }
                    }
                }
            }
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
            launch {
                var lastSavedPath: String? = null
                fileAndStreamServer.state.collect { f ->
                    val savedPath = f.lastDownloadedFilePath
                    if (!savedPath.isNullOrBlank() && savedPath != lastSavedPath) {
                        lastSavedPath = savedPath
                        val savedFile = java.io.File(savedPath)
                        if (savedFile.exists()) {
                            deviceChatHubStore.onFileSavedLocally(savedFile.name, savedFile)
                        }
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
        when (effective) {
            is ControlPacket.HandshakeHelloPacket -> {
                val peerFp = effective.capabilities.certFingerprintSha256
                if (peerFp.isNotBlank()) {
                    deviceTlsKeystore.verifyOrPinPeerFingerprint(
                        peerId = effective.deviceId,
                        peerName = effective.deviceName,
                        observedFingerprintSha256 = peerFp
                    )
                }
                offlineMeshCoordinator.onBridgePeerConnected(effective.deviceId, effective.deviceName)
            }
            is ControlPacket.SafetyNumberSyncPacket -> {
                if (effective.senderCertFingerprintSha256.isNotBlank()) {
                    deviceTlsKeystore.verifyOrPinPeerFingerprint(
                        peerId = effective.senderDeviceId,
                        peerName = fallbackName ?: effective.senderDeviceId,
                        observedFingerprintSha256 = effective.senderCertFingerprintSha256
                    )
                }
            }
            is ControlPacket.MeshEnvelopePacket -> {
                offlineMeshCoordinator.onIncomingMeshEnvelope(effective)
            }
            is ControlPacket.MeshStoreDigestPacket -> {
                offlineMeshCoordinator.onIncomingStoreDigest(effective)
            }
            is ControlPacket.TypingIndicatorPacket -> {
                offlineMeshCoordinator.onIncomingTypingIndicator(effective)
            }
            is ControlPacket.RemoteInputCommandPacket -> {
                AutoBypassAccessibilityService.executeRemoteInputCommand(effective.commandJson)
            }
            else -> Unit
        }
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
            .filter { it.connectionLifecycleState == ConnectionLifecycleState.CONNECTED || it.isSavedPeer }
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
        val hasVerifiedPeer = peerMap.values.any { it.connectionLifecycleState == ConnectionLifecycleState.CONNECTED || it.isSavedPeer }
        val lifecycleState = when {
            activePendingPairing != null -> ConnectionLifecycleState.VERIFYING
            hasVerifiedPeer -> ConnectionLifecycleState.CONNECTED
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
        val target = peerId.takeUnless { it.isBlank() }
        scope.launch {
            val activePackets = CallNotificationListener.collectActiveMirroredNotifications(
                context = context.applicationContext,
                settingsStore = settingsStore
            )
            activePackets.forEach { pkt ->
                sendPacket(pkt.copy(sourceDeviceId = localDeviceId), targetDeviceId = target)
            }
        }
    }

    fun requestInstantNotificationSync(targetPeerId: String? = null) {
        val cleanTarget = targetPeerId?.takeIf { it.isNotBlank() }
        sendPacket(
            ControlPacket.DataSyncRequest(scope = DataSyncScope.ALL),
            targetDeviceId = cleanTarget
        )
        replayActiveNotificationsToPeer(cleanTarget.orEmpty())
    }

    @SuppressLint("HardwareIds")
    private fun resolveLocalDeviceId(): String {
        val androidId = runCatching { Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) }.getOrNull()?.take(8)
        return "node-${androidId ?: "local01"}"
    }

    @SuppressLint("MissingPermission")
    private fun resolveLocalDeviceName(): String {
        val canReadBtName = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.BLUETOOTH_CONNECT
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val btAdapterName = if (canReadBtName) {
            runCatching {
                val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager
                mgr?.adapter?.name?.trim()
            }.getOrNull()
        } else null
        val globalDeviceName = runCatching {
            Settings.Global.getString(context.contentResolver, "device_name")?.trim()
        }.getOrNull()
        val btSecureName = runCatching {
            Settings.Secure.getString(context.contentResolver, "bluetooth_name")?.trim()
        }.getOrNull()
        val macRegex = Regex("^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}$")
        val preferred = listOfNotNull(btAdapterName, globalDeviceName, btSecureName)
            .firstOrNull { it.isNotBlank() && !macRegex.matches(it) }
        if (!preferred.isNullOrBlank()) {
            if (!btAdapterName.isNullOrBlank() && !macRegex.matches(btAdapterName)) {
                cachedPreferredLocalDeviceName = btAdapterName
            }
            return preferred
        }
        return listOfNotNull(Build.MANUFACTURER, Build.MODEL)
            .joinToString(" ")
            .replaceFirstChar { it.uppercase() }
            .ifBlank { "Android Node" }
    }

    companion object {
        private const val HEARTBEAT_INTERVAL_MS = 5_000L
        private const val PEER_STALE_TIMEOUT_MS = 20_000L
        private const val WAKE_COMMAND_TTL_MS = 60_000L
        private const val MAX_WAKE_QUEUE_SIZE = 32
        val BACKOFF_STEPS_MS = longArrayOf(3_000L, 6_000L, 15_000L, 30_000L)
    }
}
