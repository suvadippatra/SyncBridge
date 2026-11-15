package com.omni.syncbridge.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.projection.MediaProjection
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.view.TextureView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.exoplayer.ExoPlayer
import com.omni.syncbridge.*
import com.omni.syncbridge.data.*
import com.omni.syncbridge.security.BankingAppPauseGuard
import com.omni.syncbridge.transport.TransportRouter
import com.omni.syncbridge.ui.onboarding.MissingRequirementItem
import com.omni.syncbridge.ui.onboarding.PermissionRequirementChecker
import com.omni.syncbridge.ui.onboarding.PreConnectScope
import com.omni.syncbridge.ui.theme.AppFontPreset
import com.omni.syncbridge.ui.theme.AppThemeMode
import com.omni.syncbridge.ui.viewmodel.CommsSourceTarget
import com.omni.syncbridge.ui.viewmodel.ConnectionController
import com.omni.syncbridge.ui.viewmodel.DualPersonaDialerController
import com.omni.syncbridge.ui.viewmodel.PeerWorkspaceUiState
import com.omni.syncbridge.ui.viewmodel.PerPeerWorkspaceController
import com.omni.syncbridge.ui.viewmodel.StudioController
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File

enum class PacketSampleKind(val label: String) {
    CLOCK_PING_PONG("NTP Clock Ping"), HEARTBEAT_BURST("Heartbeat Burst"),
    DIAL_COMMAND("Dial Command"), CALL_EVENT("Call Event"), SMS_SEND_REQUEST("SMS Send"),
    AUDIO_BROADCAST_METADATA("Audio Metadata"), HOTSPOT_WAKE_COMMAND("Hotspot Wake"),
    POWER_SAVER_COMMAND("Power Saver Command")
}

data class CapabilityStatus(
    val id: String = "",
    val title: String,
    val detail: String,
    val isAvailable: Boolean = true,
    val isGranted: Boolean = isAvailable,
    val isSystemSetting: Boolean = false
)
enum class BackpackScopeMode(val label: String) { LOCAL("This Device"), REMOTE("Remote Peer"), OFF("Off") }
data class PacketTrafficEntry(val timestampMs: Long, val direction: String, val packetType: String, val transport: String, val summary: String, val json: String = "")

data class SyncBridgeUiState(
    val localNode: PeerDeviceState, val isBridgeServiceActive: Boolean = false,
    val isHubRole: Boolean = true, val topologyMode: TopologyMode = TopologyMode.SIMULTANEOUS,
    val deviceFormFactor: DeviceFormFactor = DeviceFormFactor.PHONE,
    val connectionPriority: ConnectionPriority = ConnectionPriority.WIFI_HOTSPOT_FIRST,
    val selectedHotspotBand: HotspotBand = HotspotBand.BAND_5GHZ,
    val hotspotAutoWakeEnabled: Boolean = true, val allowHotspotPasswordSharing: Boolean = false,
    val savedPeers: List<SavedPeerRecord> = emptyList(), val defaultPeerId: String = "",
    val mirrorAllNotifications: Boolean = false, val notificationFilterMode: NotificationFilterMode = NotificationFilterMode.CHOOSE_APPS,
    val installedApps: List<InstalledAppEntry> = emptyList(), val isLoadingInstalledApps: Boolean = false,
    val allowedNotificationPackages: Set<String> = emptySet(), val hiddenNotificationPackages: Set<String> = emptySet(),
    val mirroredNotifications: List<ControlPacket.MirroredNotificationPacket> = emptyList(),
    val isNotificationListenerConnected: Boolean = false, val backpackSpeakerFirewallEnabled: Boolean = true,
    val dismissedPreFlightBanner: Boolean = false, val dismissedCommsCapabilityNotice: Boolean = false,
    val developerDiagnosticsEnabled: Boolean = false, val selectedWorkspacePeerId: String? = null,
    val backpackScopeMode: BackpackScopeMode = BackpackScopeMode.OFF, val themeMode: AppThemeMode = AppThemeMode.NIGHT,
    val fontPreset: AppFontPreset = AppFontPreset.PREMIUM, val dynamicColor: Boolean = true,
    val isCallOverlayDismissed: Boolean = false, val isQrCameraScanning: Boolean = false,
    val qrScanStatus: String = "Ready to scan SyncBridge QR code",
    val transportHealth: TransportHealthState = TransportHealthState(),
    val backpackFirewall: BackpackFirewallState = BackpackFirewallState(),
    val audioEngine: AudioEngineState = AudioEngineState(), val callBridge: CallBridgeState = CallBridgeState(),
    val headphoneHandoff: HeadphoneHandoffState = HeadphoneHandoffState(),
    val personalData: PersonalDataUiState = PersonalDataUiState(),
    val fileExplorer: FileExplorerUiState = FileExplorerUiState(),
    val discoveredBtDevices: List<DiscoveredBtDevice> = emptyList(),
    val selectedPacketKind: PacketSampleKind = PacketSampleKind.CLOCK_PING_PONG,
    val serializedPacketJson: String = "", val roundTripVerified: Boolean = true,
    val recentTraffic: List<PacketTrafficEntry> = emptyList(), val capabilities: List<CapabilityStatus> = emptyList(),
    val hasCompletedPermissionOnboarding: Boolean = false, val pauseForBankingAppsEnabled: Boolean = true,
    val isBankingCapturePaused: Boolean = false, val activeBankingAppLabel: String? = null,
    val missingPreConnectItems: List<MissingRequirementItem> = emptyList(),
    val preConnectScope: PreConnectScope? = null
)

/**
 * Slim Facade ViewModel (<450 lines) delegating to domain controllers:
 * [PerPeerWorkspaceController], [DualPersonaDialerController], [StudioGroupCoordinator].
 */
class SyncBridgeViewModel(application: Application) : AndroidViewModel(application) {
    val settingsStore = SyncBridgeSettingsStore(application)
    private var boundRouter: TransportRouter? = null
    private var serviceBound = false
    private var routerJob: Job? = null
    private var pendingPreConnectAction: (() -> Unit)? = null

    private val fallbackPowerManager = BackpackAndPowerManager(application, "node-local", onSendPacket = { (boundRouter ?: HybridTransportService.activeRouter)?.sendPacket(it, preferLowPowerBt = true) })
    private val fallbackFileServer by lazy { RemoteFileAndStreamServer(application, RemoteFileAndStreamServer.HTTP_PORT, onRequestHighBandwidthElevation = { (boundRouter ?: HybridTransportService.activeRouter)?.requestHighBandwidthLink() }) }
    private val fallbackAudioEngine by lazy { MultiSpeakerAudioEngine(application, "node-local", { boundRouter ?: HybridTransportService.activeRouter }, { activeFileServer() }) }
    private val fallbackHeadphoneController by lazy { HeadphoneMultipointController(application) { (boundRouter ?: HybridTransportService.activeRouter)?.sendPacket(it) == true } }
    private val fallbackPersonalDataManager by lazy { PersonalDataSyncManager(application) { (boundRouter ?: HybridTransportService.activeRouter)?.sendPacket(it) == true } }
    private val fallbackTelecomBridge by lazy { TelecomAndTruecallerBridge(application, fallbackHeadphoneController, { (boundRouter ?: HybridTransportService.activeRouter)?.sendPacket(it) == true }, { fallbackPersonalDataManager.onCallEnded() }) }
    private val fallbackQrPairingManager by lazy { QrPairingManager(application) }
    private val fallbackNotificationFilterManager by lazy { AppNotificationFilterManager(application, settingsStore) }

    val workspaceController = PerPeerWorkspaceController(viewModelScope, { boundRouter ?: HybridTransportService.activeRouter }, { activePersonalDataManager() }, { activeFileServer() })
    val dualPersonaController = DualPersonaDialerController(application, viewModelScope)
    val connectionController = ConnectionController(viewModelScope, { boundRouter ?: HybridTransportService.activeRouter }, settingsStore)
    val studioController = StudioController(viewModelScope) { activeAudioEngine() }

    val workspacesByPeerId: StateFlow<Map<String, PeerWorkspaceUiState>> = workspaceController.workspacesByPeerId
    val activeWorkspace: StateFlow<PeerWorkspaceUiState?> = workspaceController.activeWorkspace
    val isLocalDefaultDialerOrSms: StateFlow<Boolean> = dualPersonaController.isLocalDefaultDialerOrSms
    val activeCommsSource: StateFlow<CommsSourceTarget> = dualPersonaController.activeCommsSource

    private val _connectedPeers = MutableStateFlow<List<PeerDeviceState>>(emptyList())
    val connectedPeers: StateFlow<List<PeerDeviceState>> = _connectedPeers.asStateFlow()

    private val _incomingPackets = MutableSharedFlow<ControlPacket>(extraBufferCapacity = 64)
    val incomingPackets: SharedFlow<ControlPacket> = _incomingPackets.asSharedFlow()

    private val _uiState = MutableStateFlow(
        SyncBridgeUiState(
            localNode = readLocalDeviceState(false),
            isHubRole = settingsStore.resolveIsHubRole(),
            topologyMode = settingsStore.topologyMode.value,
            deviceFormFactor = SyncBridgeSettingsStore.detectFormFactor(application.resources.configuration.smallestScreenWidthDp),
            connectionPriority = settingsStore.connectionPriority.value,
            hotspotAutoWakeEnabled = settingsStore.hotspotAutoWakeEnabled.value,
            allowHotspotPasswordSharing = settingsStore.allowHotspotPasswordSharing.value,
            savedPeers = settingsStore.savedPeers.value,
            defaultPeerId = settingsStore.defaultPeerId.value.orEmpty(),
            mirrorAllNotifications = settingsStore.mirrorAllNotifications.value,
            notificationFilterMode = settingsStore.notificationFilterMode.value,
            allowedNotificationPackages = settingsStore.allowedNotificationPackages.value,
            hiddenNotificationPackages = settingsStore.hiddenNotificationPackages.value,
            isNotificationListenerConnected = CallNotificationListener.isConnected.value,
            backpackSpeakerFirewallEnabled = settingsStore.backpackSpeakerFirewallEnabled.value,
            dismissedPreFlightBanner = settingsStore.dismissedPreFlightBanner.value,
            dismissedCommsCapabilityNotice = settingsStore.dismissedCommsCapabilityNotice.value,
            developerDiagnosticsEnabled = settingsStore.developerDiagnosticsEnabled.value,
            themeMode = settingsStore.themeMode.value, fontPreset = settingsStore.fontPreset.value,
            dynamicColor = settingsStore.dynamicColor.value, backpackFirewall = fallbackPowerManager.state.value
        )
    )
    val uiState: StateFlow<SyncBridgeUiState> = _uiState.asStateFlow()

    private val serviceConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val router = (service as? HybridTransportService.LocalBinder)?.getRouter() ?: return
            attachRouter(router)
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            boundRouter = null; routerJob?.cancel(); _connectedPeers.value = emptyList()
        }
    }

    init {
        BankingAppPauseGuard.setEnabled(settingsStore.pauseForBankingAppsEnabled.value)
        runCatching { application.bindService(Intent(application, HybridTransportService::class.java), serviceConn, Context.BIND_AUTO_CREATE).also { serviceBound = it } }
        viewModelScope.launch {
            combine(activePersonalDataManager().state, activeFileServer().state, activeAudioEngine().state, activeTelecomBridge().state) { p, f, a, c ->
                _uiState.update { it.copy(personalData = p, fileExplorer = f, audioEngine = a, callBridge = c) }
            }.collect()
        }
        viewModelScope.launch {
            combine(
                BankingAppPauseGuard.isPaused,
                BankingAppPauseGuard.activeBankingAppLabel,
                activeHeadphoneController().state,
                activePowerManager().state
            ) { paused, bankLabel, hp, pwr ->
                _uiState.update {
                    it.copy(
                        isBankingCapturePaused = paused,
                        activeBankingAppLabel = bankLabel,
                        headphoneHandoff = hp,
                        backpackFirewall = pwr
                    )
                }
            }.collect()
        }
    }

    fun attachRouter(router: TransportRouter) {
        boundRouter = router; routerJob?.cancel()
        routerJob = viewModelScope.launch {
            launch { router.peers.collect { p -> _connectedPeers.value = p; p.forEach { peer -> workspaceController.onPeerTelemetryUpdated(peer, _uiState.value.savedPeers.firstOrNull { it.deviceId == peer.deviceId }) } } }
            launch { router.health.collect { h -> _uiState.update { it.copy(transportHealth = h) } } }
            launch { router.packets.collect { pkt -> handleIncomingPacket(pkt) } }
            launch { router.headphoneController.state.collect { hp -> _uiState.update { it.copy(headphoneHandoff = hp) } } }
            launch { router.backpackManager.state.collect { pwr -> _uiState.update { it.copy(backpackFirewall = pwr) } } }
        }
    }

    private fun handleIncomingPacket(packet: ControlPacket) {
        _incomingPackets.tryEmit(packet)
        if (packet is ControlPacket.MirroredNotificationPacket && packet.sourceDeviceId.isNotBlank()) {
            workspaceController.onNotificationReceived(packet)
        }
        if (packet is ControlPacket.ContactsSyncPacket || packet is ControlPacket.CallHistorySyncPacket || packet is ControlPacket.SmsSyncPacket) {
            val peerId = _uiState.value.selectedWorkspacePeerId.orEmpty()
            if (peerId.isNotBlank()) workspaceController.onPersonalDataUpdated(peerId, activePersonalDataManager().state.value)
        }
    }

    private fun activeFileServer(): RemoteFileAndStreamServer = boundRouter?.fileAndStreamServer ?: HybridTransportService.activeRouter?.fileAndStreamServer ?: fallbackFileServer
    private fun activeAudioEngine(): MultiSpeakerAudioEngine = boundRouter?.audioEngine ?: HybridTransportService.activeRouter?.audioEngine ?: fallbackAudioEngine
    private fun activePersonalDataManager(): PersonalDataSyncManager = boundRouter?.personalDataSyncManager ?: HybridTransportService.activeRouter?.personalDataSyncManager ?: fallbackPersonalDataManager
    private fun activeTelecomBridge(): TelecomAndTruecallerBridge = boundRouter?.telecomBridge ?: HybridTransportService.activeRouter?.telecomBridge ?: fallbackTelecomBridge
    private fun activePowerManager(): BackpackAndPowerManager = boundRouter?.backpackManager ?: fallbackPowerManager
    private fun activeHeadphoneController(): HeadphoneMultipointController = boundRouter?.headphoneController ?: fallbackHeadphoneController

    fun openDeviceWorkspace(peerId: String) {
        val clean = peerId.trim().ifEmpty { return }
        val peer = _connectedPeers.value.firstOrNull { it.deviceId == clean }
        val saved = _uiState.value.savedPeers.firstOrNull { it.deviceId == clean }
        workspaceController.openDeviceWorkspace(clean, peer, saved)
        _uiState.update { it.copy(selectedWorkspacePeerId = clean) }
    }
    fun closeDeviceWorkspace() { workspaceController.closeDeviceWorkspace(); _uiState.update { it.copy(selectedWorkspacePeerId = null) } }

    fun ensureDefaultWorkspacePeerSelected(): String? {
        val current = _uiState.value.selectedWorkspacePeerId
        val fallback = _connectedPeers.value.firstOrNull { it.isDefaultPeer }?.deviceId ?: _connectedPeers.value.firstOrNull()?.deviceId ?: _uiState.value.savedPeers.firstOrNull { it.isDefault }?.deviceId ?: _uiState.value.savedPeers.firstOrNull()?.deviceId
        val resolved = current ?: fallback
        if (!resolved.isNullOrBlank()) openDeviceWorkspace(resolved)
        return resolved
    }

    // Per-Peer Isolated Workspace Actions
    fun dialNumberForPeer(peerId: String, number: String) = workspaceController.dialNumber(peerId, number)
    fun sendSmsForPeer(peerId: String, addr: String, body: String, threadId: Long? = null) = workspaceController.sendSms(peerId, addr, body, threadId)
    fun selectSmsThreadForPeer(peerId: String, threadId: Long, addr: String? = null) = workspaceController.selectSmsThread(peerId, threadId, addr)
    fun syncContactsForPeer(peerId: String) = workspaceController.requestSync(peerId, DataSyncScope.CONTACTS)
    fun syncCallHistoryForPeer(peerId: String) = workspaceController.requestSync(peerId, DataSyncScope.CALL_HISTORY)
    fun syncSmsThreadsForPeer(peerId: String) = workspaceController.requestSync(peerId, DataSyncScope.SMS_THREADS)
    fun openDirectoryForPeer(peerId: String, path: String) {
        val peer = _connectedPeers.value.firstOrNull { it.deviceId == peerId }
        val host = peer?.ipAddress ?: _uiState.value.fileExplorer.selectedPeerHost
        val port = if (peer != null && peer.httpStreamPort > 0) peer.httpStreamPort else activeFileServer().getListeningPort()
        workspaceController.openDirectory(peerId, host, port, path)
    }
    fun downloadEntryForPeer(peerId: String, entry: RemoteFileEntry, dest: File? = null) {
        val peer = _connectedPeers.value.firstOrNull { it.deviceId == peerId }
        val host = peer?.ipAddress ?: _uiState.value.fileExplorer.selectedPeerHost
        val port = if (peer != null && peer.httpStreamPort > 0) peer.httpStreamPort else activeFileServer().getListeningPort()
        workspaceController.downloadEntry(host, port, entry, dest ?: File(getApplication<Application>().cacheDir, entry.name))
    }

    // Comms / Dialer / SMS
    fun dialFromCompanion(phoneNumber: String) {
        val clean = phoneNumber.trim()
        if (clean.isEmpty()) return
        activeTelecomBridge().dialFromCompanion(clean)
        val peerId = _uiState.value.selectedWorkspacePeerId
        if (!peerId.isNullOrBlank()) {
            dialNumberForPeer(peerId, clean)
        }
    }
    fun sendSmsReply(recipientAddress: String, messageBody: String, threadId: Long? = null) {
        val cleanAddr = recipientAddress.trim()
        val cleanBody = messageBody.trim()
        if (cleanAddr.isEmpty() || cleanBody.isEmpty()) return
        activePersonalDataManager().sendReplyFromSecondary(cleanAddr, cleanBody, threadId)
        val peerId = _uiState.value.selectedWorkspacePeerId
        if (!peerId.isNullOrBlank()) {
            sendSmsForPeer(peerId, cleanAddr, cleanBody, threadId)
            workspaceController.onPersonalDataUpdated(peerId, activePersonalDataManager().state.value)
        }
    }
    fun loadSmsThreadMessages(threadId: Long, recipientAddress: String? = null) {
        _uiState.value.selectedWorkspacePeerId?.let { selectSmsThreadForPeer(it, threadId, recipientAddress) }
            ?: activePersonalDataManager().loadOrRequestThreadMessages(threadId, recipientAddress, _uiState.value.isHubRole)
    }
    fun syncContactsNow() { _uiState.value.selectedWorkspacePeerId?.let { syncContactsForPeer(it) } ?: activePersonalDataManager().syncOrRequestContacts(_uiState.value.isHubRole) }
    fun syncCallHistoryNow() { _uiState.value.selectedWorkspacePeerId?.let { syncCallHistoryForPeer(it) } ?: activePersonalDataManager().syncOrRequestCallHistory(_uiState.value.isHubRole) }
    fun syncSmsThreadsNow() { _uiState.value.selectedWorkspacePeerId?.let { syncSmsThreadsForPeer(it) } ?: activePersonalDataManager().syncOrRequestSmsThreads(_uiState.value.isHubRole) }
    fun loadOlderCommsPage(scope: DataSyncScope) { activePersonalDataManager().loadNextPage(scope, _uiState.value.isHubRole) }
    fun copyOtpToClipboard(otpCode: String) {
        val cm = getApplication<Application>().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("OTP", otpCode))
    }
    fun dismissMirroredNotification(key: String, peerId: String? = null) {
        val target = peerId ?: _uiState.value.selectedWorkspacePeerId
        if (target != null) workspaceController.onNotificationDismissed(target, key)
    }
    fun replyMirroredNotification(key: String, text: String, peerId: String? = null) {
        val target = peerId ?: _uiState.value.selectedWorkspacePeerId
        val pkt = ControlPacket.NotificationActionCommand(notifKey = key, replyText = text)
        (boundRouter ?: HybridTransportService.activeRouter)?.sendPacket(pkt, targetDeviceId = target)
    }
    fun clearMirroredNotificationsForPeer(peerId: String? = null) {
        val target = peerId ?: _uiState.value.selectedWorkspacePeerId ?: return
        workspaceController.onClearAllNotifications(target)
    }
    fun setActiveCommsSource(source: CommsSourceTarget) { dualPersonaController.setCommsSource(source) }
    fun sendCallAction(cmd: CallActionType, audioRoute: AudioRouteTarget = AudioRouteTarget.AUTO) { activeTelecomBridge().sendCallActionToHost(cmd, null, audioRoute) }
    fun sendCallDtmf(digit: Char) { activeTelecomBridge().sendDtmfDigit(digit) }
    fun toggleCallHold() { val onHold = _uiState.value.callBridge.isOnHold; sendCallAction(if (onHold) CallActionType.UNHOLD else CallActionType.HOLD) }
    fun dismissCallOverlay() { _uiState.update { it.copy(isCallOverlayDismissed = true) } }
    fun reopenCallOverlay() { _uiState.update { it.copy(isCallOverlayDismissed = false) } }
    fun dismissCommsCapabilityNotice() { settingsStore.setDismissedCommsCapabilityNotice(true); _uiState.update { it.copy(dismissedCommsCapabilityNotice = true) } }

    // Audio / Studio
    fun getExoPlayerOrNull(): ExoPlayer? = activeAudioEngine().getExoPlayerOrNull()
    fun getRemoteStreamExoPlayer(): ExoPlayer? = activeAudioEngine().getExoPlayerOrNull()
    fun createStudioBroadcastGroup(
        streamType: StudioStreamType = StudioStreamType.LOCAL_AUDIO,
        mediaTitle: String? = null,
        targetPeerIds: Set<String>? = null,
        isPasswordProtected: Boolean = false,
        groupPassword: String = ""
    ) {
        activeAudioEngine().createStudioBroadcastGroup(
            streamType = streamType,
            mediaTitle = mediaTitle,
            targetPeerIds = targetPeerIds,
            isPasswordProtected = isPasswordProtected,
            groupPassword = groupPassword
        )
    }
    fun leaveOrCloseBroadcastGroup() { activeAudioEngine().leaveOrCloseBroadcastGroup() }
    fun respondToStudioGroupInvite(accept: Boolean, enteredPassword: String = ""): Boolean =
        activeAudioEngine().respondToStudioGroupInvite(accept, enteredPassword)
    fun toggleGroupMemberAudio(peerId: String, enabled: Boolean? = null) {
        val shouldMute = if (enabled != null) !enabled else !activeAudioEngine().state.value.mutedGroupMemberIds.contains(peerId)
        activeAudioEngine().setGroupMemberMuted(peerId, shouldMute)
    }
    fun toggleSecondaryReceiver() {
        val engine = activeAudioEngine()
        if (engine.state.value.isReceiving) engine.stopReceiverPipeline() else engine.startSecondaryReceiver()
    }
    fun toggleSecondaryReceiver(peerId: String) { toggleGroupMemberAudio(peerId) }
    fun startSystemAudioCapture(projection: MediaProjection): Boolean = activeAudioEngine().startSystemAudioCapture(projection)
    fun stopSystemAudioCapture() { activeAudioEngine().stopSystemAudioCapture() }
    fun startLiveMicCapture(enableLocalMonitor: Boolean = true): Boolean = activeAudioEngine().startLiveMicCapture(enableLocalMonitor)
    fun stopLiveMicCapture() { activeAudioEngine().stopLiveMicCapture() }
    fun prepareLocalMedia(contentUri: Uri) { viewModelScope.launch { activeAudioEngine().prepareLocalMedia(contentUri) } }
    fun closeMediaPlayer() { activeAudioEngine().closeMediaPlayer() }
    fun toggleSubtitles() { activeAudioEngine().toggleSubtitles() }
    fun cycleAudioTrack() { activeAudioEngine().cycleAudioTrack() }
    fun castFileEntryToStudio(entry: RemoteFileEntry) {
        viewModelScope.launch {
            val isVideo = entry.mimeType.startsWith("video/")
            val localFile = File(entry.path)
            if (localFile.exists() && localFile.isFile) {
                activeAudioEngine().castFileToStudio(Uri.fromFile(localFile), entry.name, isVideo)
            } else {
                val streamUrl = activeFileServer().buildStreamUrl(_uiState.value.transportHealth.localIpv4 ?: "127.0.0.1", activeFileServer().getListeningPort(), entry.path)
                activeAudioEngine().playRemoteHttpStream(streamUrl, entry.name)
            }
        }
    }
    fun dispatchMediaSyncAction(action: MediaSyncAction, posMs: Long = 0L) { activeAudioEngine().dispatchMediaSyncCommand(action, posMs) }
    fun seekLocalMediaDelta(deltaMs: Long) { if (deltaMs >= 0) activeAudioEngine().skipForward10s() else activeAudioEngine().skipBackward10s() }
    fun seekToPositionMs(posMs: Long) { activeAudioEngine().seekToExactPositionMs(posMs) }
    fun syncAudioClocks() { viewModelScope.launch { activeAudioEngine().syncClocksWithPeers() } }
    fun setMasterSpeakerDelayMs(dMs: Long) { activeAudioEngine().setMasterSpeakerDelayMs(dMs) }
    fun setActionDelayMs(dMs: Long) { activeAudioEngine().setActionDelayMs(dMs) }
    fun setPerDeviceAcousticOffsetMs(peerId: String, offMs: Long) { activeAudioEngine().setPerDeviceAcousticOffsetMs(peerId, offMs) }

    // Files & Storage
    fun openFileExplorer() { activeFileServer().onFileExplorerOpened(_connectedPeers.value, _uiState.value.transportHealth) }
    fun navigateRemotePath(path: String) {
        val host = _uiState.value.fileExplorer.selectedPeerHost ?: _connectedPeers.value.firstOrNull { !it.ipAddress.isNullOrBlank() }?.ipAddress
        val port = activeFileServer().getListeningPort()
        viewModelScope.launch { activeFileServer().fetchRemoteDirectory(host, port, path) }
    }
    fun downloadRemoteFile(entry: RemoteFileEntry, dest: File? = null) {
        val host = _uiState.value.fileExplorer.selectedPeerHost ?: _connectedPeers.value.firstOrNull { !it.ipAddress.isNullOrBlank() }?.ipAddress
        val out = dest ?: File(getApplication<Application>().cacheDir, entry.name)
        viewModelScope.launch { activeFileServer().downloadFile(host, activeFileServer().getListeningPort(), entry.path, out) }
    }
    fun uploadLocalUriToPeer(sourceUri: Uri, destinationDir: String = "") {
        val host = _uiState.value.fileExplorer.selectedPeerHost ?: _connectedPeers.value.firstOrNull { !it.ipAddress.isNullOrBlank() }?.ipAddress ?: return
        val temp = File(getApplication<Application>().cacheDir, "upload_temp.bin").apply { getApplication<Application>().contentResolver.openInputStream(sourceUri)?.use { i -> outputStream().use { o -> i.copyTo(o) } } }
        viewModelScope.launch { activeFileServer().uploadFile(host, activeFileServer().getListeningPort(), destinationDir, temp); temp.delete() }
    }
    fun streamRemoteMedia(entry: RemoteFileEntry) { activeFileServer().setActiveStreamTarget(entry) }
    fun closeRemoteMediaStream() { activeFileServer().clearActiveStream() }
    fun clearRemoteMediaStream() { closeRemoteMediaStream() }
    fun requestHighBandwidthP2p() { (boundRouter ?: HybridTransportService.activeRouter)?.requestHighBandwidthLink() }

    // Transport & QR
    fun startBluetoothDiscoveryScan(): Boolean = (boundRouter ?: HybridTransportService.activeRouter)?.startBtDiscoveryScan() ?: false
    fun stopBluetoothDiscoveryScan() { (boundRouter ?: HybridTransportService.activeRouter)?.stopBtDiscoveryScan() }
    fun connectSavedOrScannedPeer(device: DiscoveredBtDevice) { (boundRouter ?: HybridTransportService.activeRouter)?.connectBtDevice(device.macAddress) }
    fun connectSavedOrScannedPeer(peerId: String) {
        val saved = _uiState.value.savedPeers.firstOrNull { it.deviceId == peerId }
        val mac = saved?.btMac.orEmpty()
        if (mac.isNotBlank()) (boundRouter ?: HybridTransportService.activeRouter)?.connectBtDevice(mac)
    }
    fun connectBluetoothDevice(macAddress: String) { (boundRouter ?: HybridTransportService.activeRouter)?.connectBtDevice(macAddress) }
    fun connectBluetoothDevice(device: DiscoveredBtDevice) { connectSavedOrScannedPeer(device) }
    fun disconnectBluetoothDevice(deviceId: String) { (boundRouter ?: HybridTransportService.activeRouter)?.disconnectBtDevice(deviceId) }
    fun removeSavedPeer(deviceId: String) { settingsStore.removeSavedPeer(deviceId); _uiState.update { it.copy(savedPeers = settingsStore.savedPeers.value) } }
    fun renameSavedPeer(deviceId: String, name: String) { settingsStore.renameSavedPeer(deviceId, name); _uiState.update { it.copy(savedPeers = settingsStore.savedPeers.value) } }
    fun setDefaultSavedPeer(deviceId: String) { settingsStore.setDefaultPeerId(deviceId); _uiState.update { it.copy(defaultPeerId = deviceId, savedPeers = settingsStore.savedPeers.value) } }
    fun disconnectPeerKeepSaved(deviceId: String) { (boundRouter ?: HybridTransportService.activeRouter)?.disconnectPeerKeepSaved(deviceId) }
    fun refreshSystemStatus() { _uiState.update { it.copy(localNode = readLocalDeviceState(it.backpackScopeMode == BackpackScopeMode.LOCAL)) } }
    fun prepareWifiDirectQrGroup() { fallbackQrPairingManager.prepareWifiDirectGroupForQr(buildLocalQrPairingPayload()) }
    fun bindQrPreviewTextureView(textureView: TextureView) { fallbackQrPairingManager.bindPreviewTextureView(textureView) }
    fun buildLocalQrPairingPayload(): ControlPacket.QrPairingPayload = ControlPacket.QrPairingPayload(
        deviceId = _uiState.value.localNode.deviceId,
        deviceName = _uiState.value.localNode.deviceName,
        btMac = "",
        topologyMode = _uiState.value.topologyMode,
        controlPort = LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT,
        sessionAuthToken = fallbackQrPairingManager.getOrCreateSessionAuthToken()
    )
    fun startCameraQrScanner(previewTextureView: TextureView? = null, onScanned: (ControlPacket.QrPairingPayload) -> Unit = { connectFromQrPayload(it) }) {
        _uiState.update { it.copy(isQrCameraScanning = true) }
        fallbackQrPairingManager.startCameraQrScanner(previewTextureView, onScanned)
    }
    fun stopCameraQrScanner() { fallbackQrPairingManager.stopCameraQrScanner(); _uiState.update { it.copy(isQrCameraScanning = false) } }
    fun connectFromQrPayload(payload: ControlPacket.QrPairingPayload) {
        val s = SavedPeerRecord(
            deviceId = payload.deviceId,
            customName = payload.deviceName,
            btMac = payload.btMac,
            isDefault = true
        )
        settingsStore.upsertSavedPeer(s)
        _uiState.update { it.copy(savedPeers = settingsStore.savedPeers.value, defaultPeerId = payload.deviceId) }
        (boundRouter ?: HybridTransportService.activeRouter)?.connectFromQrPayload(payload)
    }

    // Settings & Pre-Connect
    fun setTopologyMode(mode: TopologyMode) { settingsStore.setTopologyMode(mode); _uiState.update { it.copy(topologyMode = mode, isHubRole = mode != TopologyMode.RECEIVER) } }
    fun setConnectionPriority(p: ConnectionPriority) { settingsStore.setConnectionPriority(p); _uiState.update { it.copy(connectionPriority = p) } }
    fun setHotspotBand(b: HotspotBand) { _uiState.update { it.copy(selectedHotspotBand = b) } }
    fun setHotspotAutoWakeEnabled(e: Boolean) { settingsStore.setHotspotAutoWakeEnabled(e); _uiState.update { it.copy(hotspotAutoWakeEnabled = e) } }
    fun setAllowHotspotPasswordSharing(e: Boolean) { settingsStore.setAllowHotspotPasswordSharing(e); _uiState.update { it.copy(allowHotspotPasswordSharing = e) } }
    fun setThemeMode(m: AppThemeMode) { settingsStore.setThemeMode(m); _uiState.update { it.copy(themeMode = m) } }
    fun setFontPreset(p: AppFontPreset) { settingsStore.setFontPreset(p); _uiState.update { it.copy(fontPreset = p) } }
    fun setDynamicColor(e: Boolean) { settingsStore.setDynamicColor(e); _uiState.update { it.copy(dynamicColor = e) } }
    fun setNotificationFilterMode(m: NotificationFilterMode) { settingsStore.setNotificationFilterMode(m); _uiState.update { it.copy(notificationFilterMode = m) } }
    fun setAppNotificationAllowed(pkg: String, allowed: Boolean) { fallbackNotificationFilterManager.setAppAllowed(pkg, allowed); _uiState.update { it.copy(allowedNotificationPackages = settingsStore.allowedNotificationPackages.value) } }
    fun setAppNotificationExcluded(pkg: String, excluded: Boolean) { fallbackNotificationFilterManager.setAppExcluded(pkg, excluded); _uiState.update { it.copy(hiddenNotificationPackages = settingsStore.hiddenNotificationPackages.value) } }
    fun loadInstalledAppsForNotifications() { viewModelScope.launch { val apps = fallbackNotificationFilterManager.queryInstalledAppsSync(); _uiState.update { it.copy(installedApps = apps) } } }
    fun setBackpackSpeakerFirewallEnabled(e: Boolean) { settingsStore.setBackpackSpeakerFirewallEnabled(e); _uiState.update { it.copy(backpackSpeakerFirewallEnabled = e) } }
    fun setBackpackScopeMode(m: BackpackScopeMode) { _uiState.update { it.copy(backpackScopeMode = m, localNode = it.localNode.copy(isBackpackMode = m == BackpackScopeMode.LOCAL)) } }
    fun toggleRemoteBackpackMode(enable: Boolean) { (boundRouter ?: HybridTransportService.activeRouter)?.sendPacket(ControlPacket.ModeToggleCommand(targetDeviceId = "*", enableBackpackMode = enable)) }
    fun toggleRemoteBackpackMode(peerId: String, enable: Boolean) { (boundRouter ?: HybridTransportService.activeRouter)?.sendPacket(ControlPacket.ModeToggleCommand(targetDeviceId = peerId, enableBackpackMode = enable), targetDeviceId = peerId) }
    fun setPauseForBankingAppsEnabled(e: Boolean) { settingsStore.setPauseForBankingAppsEnabled(e); BankingAppPauseGuard.setEnabled(e); _uiState.update { it.copy(pauseForBankingAppsEnabled = e) } }
    fun setDeveloperDiagnosticsEnabled(e: Boolean) { settingsStore.setDeveloperDiagnosticsEnabled(e); _uiState.update { it.copy(developerDiagnosticsEnabled = e) } }
    fun setDismissedPreFlightBanner(d: Boolean) { settingsStore.setDismissedPreFlightBanner(d); _uiState.update { it.copy(dismissedPreFlightBanner = d) } }
    fun togglePowerModule(moduleKey: String, enabled: Boolean) {
        activePowerManager().updateModules(
            transform = { current ->
                when (moduleKey) {
                    BridgeModuleKeys.AUDIO_ENGINE -> current.copy(isAudioEngineEnabled = enabled)
                    BridgeModuleKeys.FILE_SERVER -> current.copy(isFileServerEnabled = enabled)
                    BridgeModuleKeys.TRUECALLER_SCRAPER -> current.copy(isTruecallerScraperEnabled = enabled)
                    BridgeModuleKeys.SMS_SYNC -> current.copy(isSmsSyncEnabled = enabled)
                    BridgeModuleKeys.HEARTBEAT_AUTO_HEAL -> current.copy(isHeartbeatAutoHealEnabled = enabled)
                    BridgeModuleKeys.SINGLE_HEADPHONE_BYPASS -> current.copy(isSingleHeadphoneBypassEnabled = enabled)
                    else -> current
                }
            },
            broadcastToPeers = true
        )
    }
    fun escalateToWifiDirect() { (boundRouter ?: HybridTransportService.activeRouter)?.escalateToWifiDirect() }
    fun escalateToSystemHotspot(band: HotspotBand = HotspotBand.BAND_5GHZ, targetPeerKey: String? = null) { (boundRouter ?: HybridTransportService.activeRouter)?.escalateToSystemHotspot(band, targetPeerKey) }
    fun controlRemoteHotspotViaBluetooth(enable: Boolean, band: HotspotBand = HotspotBand.BAND_5GHZ): Boolean = (boundRouter ?: HybridTransportService.activeRouter)?.sendPacket(ControlPacket.HotspotWakeCommand(enable, band), preferLowPowerBt = true) ?: false
    fun requestHotspotPasswordFromHost(targetPeerId: String? = null): Boolean {
        return (boundRouter ?: HybridTransportService.activeRouter)?.requestHotspotPasswordFromHost(targetPeerId) ?: false
    }
    fun wakeRemoteHotspotViaBluetooth(targetPeerKey: String? = null, band: HotspotBand = HotspotBand.BAND_5GHZ): Boolean { return controlRemoteHotspotViaBluetooth(true, band) }
    fun setBluetoothEnabledWhileOnHotspot(enabled: Boolean, peerId: String? = null) { (boundRouter ?: HybridTransportService.activeRouter)?.setBluetoothEnabledWhileOnHotspot(enabled, peerId) }
    fun hotspotWarningText(band: HotspotBand = HotspotBand.BAND_5GHZ): String = fallbackPowerManager.getHotspotAutoOffWarningText()
    fun buildBatteryOptimizationIntent(): Intent = fallbackPowerManager.buildIgnoreBatteryOptimizationsIntent()
    fun buildHotspotSettingsIntent(): Intent = fallbackPowerManager.buildHotspotSettingsIntent()
    fun buildDndPolicyIntent(): Intent = fallbackPowerManager.buildNotificationPolicySettingsIntent()
    fun completePermissionOnboarding() { settingsStore.setHasCompletedPermissionOnboarding(true); _uiState.update { it.copy(hasCompletedPermissionOnboarding = true) } }
    fun inspectPacket(k: PacketSampleKind) { _uiState.update { it.copy(selectedPacketKind = k, serializedPacketJson = "{\"packetKind\": \"${k.name}\"}") } }
    fun selectTargetHeadphone(mac: String, name: String? = null) { activeHeadphoneController().selectTargetHeadphone(mac, name) }
    fun refreshBondedHeadphones() { activeHeadphoneController().refreshBondedDevices() }
    fun setHeadphoneRoutingMode(m: HeadphoneRoutingMode) { activeHeadphoneController().setRoutingMode(m) }
    fun runtimePermissionsToRequest(scope: PreConnectScope = PreConnectScope.CONNECT): Array<String> = PermissionRequirementChecker.getMissingPermissions(getApplication(), scope).toTypedArray()
    fun checkPermissionsOrRun(scope: PreConnectScope, action: () -> Unit) {
        val missing = PermissionRequirementChecker.checkRequirements(getApplication(), scope)
        if (missing.isEmpty()) action()
        else { pendingPreConnectAction = action; _uiState.update { it.copy(preConnectScope = scope, missingPreConnectItems = missing) } }
    }
    fun recheckPreConnectRequirements(scope: PreConnectScope? = _uiState.value.preConnectScope, onGranted: () -> Unit = pendingPreConnectAction ?: {}) {
        val target = scope ?: return
        val missing = PermissionRequirementChecker.checkRequirements(getApplication(), target)
        if (missing.isEmpty()) { _uiState.update { it.copy(preConnectScope = null, missingPreConnectItems = emptyList()) }; onGranted(); pendingPreConnectAction = null }
        else { pendingPreConnectAction = onGranted; _uiState.update { it.copy(preConnectScope = target, missingPreConnectItems = missing) } }
    }
    fun dismissPreConnectSheet(proceedAnyway: Boolean = false) {
        val action = pendingPreConnectAction
        _uiState.update { it.copy(preConnectScope = null, missingPreConnectItems = emptyList()) }
        pendingPreConnectAction = null
        if (proceedAnyway) action?.invoke()
    }

    private fun readLocalDeviceState(isBackpack: Boolean) = PeerDeviceState("node-local", Build.MODEL ?: "This Device", 100, 30f, false, isBackpack, TransportType.NONE)

    override fun onCleared() {
        super.onCleared()
        if (serviceBound) runCatching { getApplication<Application>().unbindService(serviceConn) }
    }
}
