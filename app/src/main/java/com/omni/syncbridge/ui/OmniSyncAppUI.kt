package com.omni.syncbridge.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backpack
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TabletMac
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omni.syncbridge.AudioEngineState
import com.omni.syncbridge.CallActionType
import com.omni.syncbridge.CallSyncState
import com.omni.syncbridge.HotspotBand
import com.omni.syncbridge.MediaSyncAction
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.R
import com.omni.syncbridge.SavedPeerRecord
import com.omni.syncbridge.TopologyMode
import com.omni.syncbridge.TransportType
import com.omni.syncbridge.network.CompanionInternetVpnService
import com.omni.syncbridge.security.BankingAppPauseGuard
import com.omni.syncbridge.service.AudioCaptureForegroundService
import com.omni.syncbridge.transport.NetworkTelemetryDashboardState
import com.omni.syncbridge.ui.cast.CastReceiverFullScreen
import com.omni.syncbridge.ui.components.RechartsConnectionDashboardCard
import com.omni.syncbridge.ui.components.ResizableSplitPane
import com.omni.syncbridge.ui.onboarding.PermissionOnboardingScreen
import com.omni.syncbridge.ui.onboarding.PreConnectPermissionSheet
import com.omni.syncbridge.ui.onboarding.PreConnectScope
import androidx.compose.material3.Switch
import kotlinx.coroutines.delay
import java.util.Locale

enum class PrimaryTab(val titleRes: Int, val tag: String) {
    DEVICES(R.string.nav_connect, "nav_connect"),
    STUDIO(R.string.nav_studio, "nav_studio"),
    COMMS(R.string.nav_comms, "nav_comms"),
    FILES(R.string.nav_files, "nav_files"),
    SETTINGS(R.string.nav_settings, "nav_settings")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OmniSyncAppUI(
    windowSizeClass: WindowSizeClass? = null,
    viewModel: SyncBridgeViewModel
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val activeErrorBanner by viewModel.activeErrorBanner.collectAsStateWithLifecycle()
    val pendingVpnIntent by CompanionInternetVpnService.pendingPrepareIntent.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val isLocalDefaultDialerOrSms by viewModel.isLocalDefaultDialerOrSms.collectAsStateWithLifecycle()
    val activeCommsSource by viewModel.activeCommsSource.collectAsStateWithLifecycle()
    var currentTab by remember {
        mutableStateOf(PrimaryTab.DEVICES)
    }
    var showPeerQuickSheet by remember { mutableStateOf(false) }
    var showBackpackQuickSheet by remember { mutableStateOf(false) }
    var showQrPairingModal by remember { mutableStateOf(false) }
    var showNotificationAppFilterModal by remember { mutableStateOf(false) }
    var qrModalTransportMode by remember { mutableStateOf(com.omni.syncbridge.QrTransportMode.WIFI) }
    var previousConnectedCount by remember { mutableIntStateOf(connectedPeers.size) }
    var offlineToastMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(offlineToastMessage) {
        if (offlineToastMessage != null) {
            delay(2200L)
            offlineToastMessage = null
        }
    }

    // Auto-dismiss QR pairing modal when a new peer connects, and auto-close Backpack sheet on disconnect
    LaunchedEffect(connectedPeers.size) {
        if (showQrPairingModal && connectedPeers.size > previousConnectedCount) {
            showQrPairingModal = false
        }
        if (connectedPeers.isEmpty() && showBackpackQuickSheet) {
            showBackpackQuickSheet = false
        }
        previousConnectedCount = connectedPeers.size
    }

    val vpnConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        CompanionInternetVpnService.onVpnConsentResult(
            context = context,
            granted = result.resultCode == Activity.RESULT_OK
        )
    }

    LaunchedEffect(pendingVpnIntent) {
        val intent = pendingVpnIntent
        if (intent != null) {
            runCatching { vpnConsentLauncher.launch(intent) }
        }
    }

    val activeTargetPeer: PeerDeviceState? = connectedPeers.singleOrNull()
        ?: connectedPeers.find { it.deviceId == uiState.defaultPeerId || it.isDefaultPeer }
        ?: connectedPeers.firstOrNull()

    val hasConnectedPeers = connectedPeers.isNotEmpty()
    val visibleTabs = remember(hasConnectedPeers) {
        if (hasConnectedPeers) {
            listOf(
                PrimaryTab.DEVICES,
                PrimaryTab.STUDIO,
                PrimaryTab.COMMS,
                PrimaryTab.FILES,
                PrimaryTab.SETTINGS
            )
        } else {
            listOf(
                PrimaryTab.DEVICES,
                PrimaryTab.SETTINGS
            )
        }
    }

    LaunchedEffect(visibleTabs, currentTab) {
        if (!visibleTabs.contains(currentTab)) {
            currentTab = PrimaryTab.DEVICES
        }
    }

    LaunchedEffect(uiState.pendingOpenStudioTab, visibleTabs) {
        if (uiState.pendingOpenStudioTab && visibleTabs.contains(PrimaryTab.STUDIO)) {
            currentTab = PrimaryTab.STUDIO
            viewModel.consumeOpenStudioTabRequest()
        }
    }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            AudioCaptureForegroundService.start(context)
            val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            val projection = mgr?.getMediaProjection(result.resultCode, result.data!!)
            if (projection != null) {
                viewModel.startSystemAudioCapture(projection)
            }
        }
    }

    var pendingCastTargetIp by remember { mutableStateOf("") }
    val castMediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            AudioCaptureForegroundService.start(context)
            val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            val projection = mgr?.getMediaProjection(result.resultCode, result.data!!)
            viewModel.startCastSenderSession(
                targetIp = pendingCastTargetIp,
                protocol = uiState.universalCast.selectedProtocol,
                enableDesktopMode = false,
                mediaProjection = projection
            )
        }
    }

    val remoteHostMediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            AudioCaptureForegroundService.start(context)
            val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            val projection = mgr?.getMediaProjection(result.resultCode, result.data!!)
            viewModel.startRemoteScreenHost(projection)
        } else {
            viewModel.startRemoteScreenHost(null)
        }
    }

    val localMediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            viewModel.prepareLocalMedia(uri)
        }
    }

    val fileUploadPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.uploadLocalUriToPeer(uri)
        }
    }

    val runtimePermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshSystemStatus()
    }

    val liveMicPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            AudioCaptureForegroundService.startMicrophone(context)
            viewModel.startLiveMicCapture()
        }
    }

    var btDiscoverableStateTick by remember { mutableIntStateOf(0) }
    val isBtDiscoverable = remember(btDiscoverableStateTick, uiState.transportHealth.isBluetoothEnabled) {
        viewModel.isBluetoothDiscoverable()
    }
    val btDiscoverableLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        btDiscoverableStateTick++
    }
    val requestBtDiscoverable: () -> Unit = {
        viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_BLUETOOTH) {
            runCatching {
                val intent = Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                    putExtra(android.bluetooth.BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
                }
                btDiscoverableLauncher.launch(intent)
            }
        }
    }

    if (currentTab != PrimaryTab.DEVICES) {
        BackHandler {
            currentTab = PrimaryTab.DEVICES
        }
    }

    val activeCall = uiState.callBridge.activeCall
    val isCallActive = activeCall != null &&
        activeCall.state != CallSyncState.IDLE &&
        activeCall.state != CallSyncState.DISCONNECTED

    val isMediaActive = uiState.audioEngine.isPlayingLocalMedia ||
        uiState.audioEngine.isCapturing ||
        uiState.audioEngine.isReceiving

    val activeTransport = connectedPeers.firstOrNull()?.activeTransport
        ?: uiState.localNode.activeTransport

    if (!uiState.hasCompletedPermissionOnboarding) {
        PermissionOnboardingScreen(
            onPermissionsUpdated = { viewModel.refreshSystemStatus() },
            onCompleteOnboarding = { viewModel.completePermissionOnboarding() }
        )
        return
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val configuration = LocalConfiguration.current
        val isTablet = configuration.smallestScreenWidthDp >= 600
        // Activate persistent 2-pane Link-to-Windows shell only on wide landscape tablets / desktops (>= 900.dp).
        // Portrait tablets (600..899.dp) use the spacious single-pane layout with bottom navigation.
        val isExpanded = isTablet && maxWidth >= 900.dp
        val isInnerTabExpanded = false
        val isCompact = !isExpanded && (windowSizeClass?.widthSizeClass == WindowWidthSizeClass.Compact || maxWidth < 600.dp)
        val selectedWorkspacePeerId = uiState.selectedWorkspacePeerId
        val selectedAudioAccessoryMac = uiState.audioAccessoryHub.selectedAccessoryMac
        val isWorkspaceOpen = currentTab == PrimaryTab.DEVICES &&
            (selectedWorkspacePeerId != null || selectedAudioAccessoryMac != null)
        val isPhoneWorkspaceOpen = !isExpanded && isWorkspaceOpen

        val hideTopBar = isExpanded ||
            currentTab == PrimaryTab.SETTINGS ||
            isWorkspaceOpen ||
            uiState.isCastReceiverFullScreenOpen

        // Compact Floating SMS Popup Banner state hoisted so Scaffold topBar stays truly empty when nothing is shown
        var dismissedSmsPopupTimestamp by remember { mutableStateOf(System.currentTimeMillis() - 2_000L) }
        val latestMirroredSmsThread = remember(
            uiState.isHubRole,
            uiState.personalData.smsThreads,
            dismissedSmsPopupTimestamp
        ) {
            if (uiState.isHubRole) {
                null
            } else {
                uiState.personalData.smsThreads
                    .maxByOrNull { it.lastTimestampMs }
                    ?.takeIf { it.lastTimestampMs > dismissedSmsPopupTimestamp && it.snippet.isNotBlank() }
            }
        }
        val showBottomNavBar = !isExpanded && !isPhoneWorkspaceOpen && !uiState.isCastReceiverFullScreenOpen
        val showMiniPlayerBar = isMediaActive && !isPhoneWorkspaceOpen && !uiState.isCastReceiverFullScreenOpen
        val hasTopBarContent = !hideTopBar ||
            uiState.isBankingCapturePaused ||
            activeErrorBanner != null ||
            isCallActive ||
            latestMirroredSmsThread != null
        val hasBottomBarContent = showMiniPlayerBar || showBottomNavBar

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing.union(WindowInsets.captionBar),
            topBar = {
                if (hasTopBarContent) {
                    val topBarModifier = if (hideTopBar) {
                        Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(
                                WindowInsets.safeDrawing
                                    .union(WindowInsets.captionBar)
                                    .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                            )
                    } else {
                        Modifier.fillMaxWidth()
                    }
                    Column(modifier = topBarModifier) {
                        if (!hideTopBar) {
                            UltraSlimTopAppBar(
                                currentTabTitle = stringResource(currentTab.titleRes),
                                activeTransport = activeTransport,
                                defaultPeerId = uiState.defaultPeerId,
                                peers = connectedPeers,
                                savedPeers = uiState.savedPeers,
                                backpackScopeMode = uiState.backpackScopeMode,
                                onOpenPeerQuickSheet = { showPeerQuickSheet = true },
                                onOpenQuickShare = { viewModel.openQuickShareSheet() },
                                onQuickBackpackToggle = {
                                    if (connectedPeers.isNotEmpty()) {
                                        showBackpackQuickSheet = true
                                    } else if (uiState.backpackScopeMode != BackpackScopeMode.OFF) {
                                        viewModel.setBackpackScopeMode(BackpackScopeMode.OFF)
                                    }
                                }
                            )
                        }

                        if (uiState.isBankingCapturePaused) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                    modifier = Modifier.testTag("banking_pause_status_pill")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Shield,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp),
                                            tint = MaterialTheme.colorScheme.onTertiaryContainer
                                        )
                                        Text(
                                            text = BankingAppPauseGuard.STATUS_PILL_TEXT,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }

                        if (activeErrorBanner != null) {
                            val err = activeErrorBanner!!
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .testTag("recoverable_error_banner")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = err.title,
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (err.detail.isNotBlank()) {
                                            Text(
                                                text = err.detail,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onErrorContainer,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        if (err.recoveryAction != com.omni.syncbridge.AppErrorRecoveryAction.NONE) {
                                            FilledTonalButton(
                                                onClick = {
                                                    when (err.recoveryAction) {
                                                        com.omni.syncbridge.AppErrorRecoveryAction.SWITCH_TO_WIFI -> {
                                                            viewModel.requestHighBandwidthP2p()
                                                        }
                                                        com.omni.syncbridge.AppErrorRecoveryAction.RECONNECT -> {
                                                            viewModel.startBluetoothDiscoveryScan()
                                                        }
                                                        com.omni.syncbridge.AppErrorRecoveryAction.RETRY_SYNC -> {
                                                            viewModel.syncContactsNow()
                                                        }
                                                        com.omni.syncbridge.AppErrorRecoveryAction.GRANT_PERMISSION -> {
                                                            currentTab = PrimaryTab.SETTINGS
                                                        }
                                                        com.omni.syncbridge.AppErrorRecoveryAction.OPEN_WEB_DROP -> {
                                                            viewModel.ensureQuickDropWebAndFtpStarted()
                                                            viewModel.openQuickShareSheet()
                                                        }
                                                        com.omni.syncbridge.AppErrorRecoveryAction.NONE -> Unit
                                                    }
                                                    viewModel.dismissErrorBanner()
                                                },
                                                modifier = Modifier.testTag("error_banner_action_button")
                                            ) {
                                                Text(err.recoveryAction.buttonLabel, maxLines = 1, softWrap = false)
                                            }
                                        }
                                        IconButton(
                                            onClick = { viewModel.dismissErrorBanner() },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Dismiss error notice",
                                                tint = MaterialTheme.colorScheme.onErrorContainer
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (isCallActive) {
                            FloatingCallBannerAndSheet(
                                callState = uiState.callBridge,
                                onAnswer = { viewModel.sendCallAction(CallActionType.ANSWER) },
                                onRejectOrHangup = {
                                    val cmd = if (activeCall?.state == CallSyncState.RINGING) {
                                        CallActionType.REJECT
                                    } else {
                                        CallActionType.HANGUP
                                    }
                                    viewModel.sendCallAction(cmd)
                                },
                                onToggleMute = {
                                    val cmd = if (uiState.callBridge.isMuted) CallActionType.UNMUTE else CallActionType.MUTE
                                    viewModel.sendCallAction(cmd)
                                },
                                onToggleHold = { viewModel.toggleCallHold() },
                                onSwapCalls = { viewModel.sendCallAction(CallActionType.SWAP_CALL) },
                                onMergeConference = { viewModel.sendCallAction(CallActionType.MERGE_CONFERENCE) },
                                onAddCall = { number -> viewModel.dialFromCompanion(number) },
                                onSelectAudioRoute = { route ->
                                    viewModel.sendCallAction(CallActionType.SWITCH_AUDIO_ROUTE, route)
                                },
                                onSendDtmf = { digit -> viewModel.sendCallDtmf(digit) },
                                onOpenFullOverlay = if (uiState.isHubRole && !uiState.callBridge.isRemoteMirroredCall) {
                                    { viewModel.reopenCallOverlay() }
                                } else {
                                    null
                                }
                            )
                        }

                        if (latestMirroredSmsThread != null) {
                            FloatingIncomingSmsPopupBanner(
                                thread = latestMirroredSmsThread,
                                onQuickReply = { addr, body, threadId ->
                                    viewModel.sendSmsReply(addr, body, threadId)
                                    dismissedSmsPopupTimestamp = latestMirroredSmsThread.lastTimestampMs
                                },
                                onDismiss = {
                                    dismissedSmsPopupTimestamp = latestMirroredSmsThread.lastTimestampMs
                                }
                            )
                        }
                    }
                }
            },
            bottomBar = {
                if (hasBottomBarContent) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    ) {
                        AnimatedVisibility(
                            visible = showMiniPlayerBar,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut()
                        ) {
                            MiniPlayerBar(
                                audioState = uiState.audioEngine,
                                onTogglePlayPause = {
                                    val action = if (uiState.audioEngine.isPlayingLocalMedia) {
                                        MediaSyncAction.PAUSE
                                    } else {
                                        MediaSyncAction.PLAY
                                    }
                                    viewModel.dispatchMediaSyncAction(action)
                                },
                                onStop = {
                                    when {
                                        uiState.audioEngine.isLiveMicCapturing -> viewModel.stopLiveMicCapture()
                                        uiState.audioEngine.isCapturing -> viewModel.stopSystemAudioCapture()
                                        uiState.audioEngine.isReceiving -> viewModel.toggleSecondaryReceiver()
                                        else -> viewModel.dispatchMediaSyncAction(MediaSyncAction.STOP)
                                    }
                                },
                                onOpenStudio = { currentTab = PrimaryTab.STUDIO }
                            )
                        }

                        if (showBottomNavBar) {
                            NavigationBar(
                                windowInsets = WindowInsets(0, 0, 0, 0),
                                modifier = Modifier.testTag("bottom_navigation_bar")
                            ) {
                                visibleTabs.forEach { tab ->
                                    NavigationBarItem(
                                        selected = currentTab == tab,
                                        onClick = {
                                            when (tab) {
                                                PrimaryTab.DEVICES -> {
                                                    viewModel.closeDeviceWorkspace()
                                                    viewModel.closeAudioAccessoryWorkspace()
                                                    currentTab = tab
                                                }
                                                PrimaryTab.COMMS -> {
                                                    val openCommsAction: () -> Unit = {
                                                        currentTab = tab
                                                        viewModel.ensureDefaultWorkspacePeerSelected()
                                                    }
                                                    if (connectedPeers.isEmpty() && activeCommsSource is com.omni.syncbridge.ui.viewmodel.CommsSourceTarget.ThisDeviceLocalSim) {
                                                        viewModel.checkPermissionsOrRun(PreConnectScope.CALLS, openCommsAction)
                                                    } else {
                                                        openCommsAction()
                                                    }
                                                }
                                                PrimaryTab.FILES -> {
                                                    val openFilesAction = {
                                                        currentTab = tab
                                                        viewModel.ensureDefaultWorkspacePeerSelected()
                                                        viewModel.openFileExplorer()
                                                    }
                                                    if (connectedPeers.isEmpty() && uiState.isHubRole) {
                                                        viewModel.checkPermissionsOrRun(PreConnectScope.FILES, openFilesAction)
                                                    } else {
                                                        openFilesAction()
                                                    }
                                                }
                                                else -> currentTab = tab
                                            }
                                        },
                                        icon = {
                                            Icon(
                                                imageVector = tabIcon(tab),
                                                contentDescription = stringResource(tab.titleRes)
                                            )
                                        },
                                        label = {
                                            Text(
                                                text = stringResource(tab.titleRes),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        modifier = Modifier.testTag(tab.tag)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            val selectTabWithPermissions: (PrimaryTab) -> Unit = { tab ->
                when (tab) {
                    PrimaryTab.DEVICES -> {
                        viewModel.closeDeviceWorkspace()
                        viewModel.closeAudioAccessoryWorkspace()
                        currentTab = tab
                    }
                    PrimaryTab.COMMS -> {
                        val openCommsAction: () -> Unit = {
                            currentTab = tab
                            viewModel.ensureDefaultWorkspacePeerSelected()
                        }
                        if (connectedPeers.isEmpty() && activeCommsSource is com.omni.syncbridge.ui.viewmodel.CommsSourceTarget.ThisDeviceLocalSim) {
                            viewModel.checkPermissionsOrRun(PreConnectScope.CALLS, openCommsAction)
                        } else {
                            openCommsAction()
                        }
                    }
                    PrimaryTab.FILES -> {
                        val openFilesAction = {
                            currentTab = tab
                            viewModel.ensureDefaultWorkspacePeerSelected()
                            viewModel.openFileExplorer()
                        }
                        if (connectedPeers.isEmpty() && uiState.isHubRole) {
                            viewModel.checkPermissionsOrRun(PreConnectScope.FILES, openFilesAction)
                        } else {
                            openFilesAction()
                        }
                    }
                    else -> currentTab = tab
                }
            }

            val renderCurrentTabContent: @Composable () -> Unit = {
                when (currentTab) {
                    PrimaryTab.DEVICES -> {
                        val openQr: () -> Unit = { showQrPairingModal = true }
                        val openBattery: () -> Unit = {
                            runCatching {
                                context.startActivity(
                                    viewModel.buildBatteryOptimizationIntent().apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                )
                            }
                        }
                        val openHotspot: () -> Unit = {
                            runCatching {
                                context.startActivity(
                                    viewModel.buildHotspotSettingsIntent().apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                )
                            }
                        }

                        if (selectedAudioAccessoryMac != null) {
                                    val activeAudioLive = uiState.audioAccessoryHub.liveStatesByMac[selectedAudioAccessoryMac.uppercase()]
                                    if (activeAudioLive != null) {
                                        com.omni.syncbridge.ui.audioaccessory.AudioAccessoryWorkspaceScreen(
                                            liveState = activeAudioLive,
                                            showBackButton = true,
                                            onBack = { viewModel.closeAudioAccessoryWorkspace() },
                                            onConnect = { viewModel.connectAudioAccessory(activeAudioLive.macAddress) },
                                            onDisconnect = { viewModel.disconnectAudioAccessory(activeAudioLive.macAddress) },
                                            onRefresh = { viewModel.refreshAudioAccessory(activeAudioLive.macAddress) },
                                            onSetAncMode = { viewModel.setAccessoryAncMode(activeAudioLive.macAddress, it) },
                                            onToggleWindNoise = { viewModel.setAccessoryWindNoise(activeAudioLive.macAddress, it) },
                                            onToggleVocalBoost = { viewModel.setAccessoryVocalBoost(activeAudioLive.macAddress, it) },
                                            onSelectEqPreset = { viewModel.setAccessoryEqPreset(activeAudioLive.macAddress, it) },
                                            onApplyCustom10BandEq = { viewModel.setAccessoryCustom10BandEq(activeAudioLive.macAddress, it) },
                                            onToggleSpatialAudio = { viewModel.setAccessorySpatialAudio(activeAudioLive.macAddress, it) },
                                            onSetDynamicBass = { en, lv -> viewModel.setAccessoryDynamicBass(activeAudioLive.macAddress, en, lv) },
                                            onToggleVolumeEnhancer = { viewModel.setAccessoryVolumeEnhancer(activeAudioLive.macAddress, it) },
                                            onToggleDualConnection = { viewModel.setAccessoryDualConnection(activeAudioLive.macAddress, it) },
                                            onRefreshPairedHosts = { viewModel.refreshAccessoryPairedHosts(activeAudioLive.macAddress) },
                                            onConnectSecondaryHost = { viewModel.connectAccessorySecondaryHost(activeAudioLive.macAddress, it) },
                                            onDisconnectSecondaryHost = { viewModel.disconnectAccessorySecondaryHost(activeAudioLive.macAddress, it) },
                                            onSwapSecondaryHost = { cur, tgt -> viewModel.swapAccessorySecondaryHost(activeAudioLive.macAddress, cur, tgt) },
                                            onUpdateControlMapping = { viewModel.setAccessoryControlMapping(activeAudioLive.macAddress, it) },
                                            onToggleDualTouchGameMode = { viewModel.setAccessoryDualTouchGameMode(activeAudioLive.macAddress, it) },
                                            onToggleGameMode = { viewModel.setAccessoryGameMode(activeAudioLive.macAddress, it) },
                                            onToggleAutoAnswer = { viewModel.setAccessoryAutoAnswer(activeAudioLive.macAddress, it) },
                                            onToggleFindMyPhone = { viewModel.setAccessoryFindMyPhone(activeAudioLive.macAddress, it) },
                                            onToggleInEarDetection = { viewModel.setAccessoryInEarDetection(activeAudioLive.macAddress, it) },
                                            onStartFitTest = { viewModel.startAccessoryFitTest(activeAudioLive.macAddress) },
                                            onToggleFindEarbuds = { viewModel.setAccessoryFindEarbuds(activeAudioLive.macAddress, it) },
                                            onDismissFindMyPhone = { viewModel.dismissAccessoryFindMyPhone() },
                                            onOpenSystemMediaOutput = { viewModel.openSystemMediaOutputSwitcher() },
                                            onRenameAccessory = { newName -> viewModel.renameAudioAccessory(activeAudioLive.macAddress, newName) }
                                        )
                                    } else {
                                        viewModel.closeAudioAccessoryWorkspace()
                                    }
                                } else if (selectedWorkspacePeerId != null) {
                                    WorkspacePaneForPeer(
                                        peerId = selectedWorkspacePeerId,
                                        uiState = uiState,
                                        connectedPeers = connectedPeers,
                                        viewModel = viewModel,
                                        showBackButton = true,
                                        onBack = { viewModel.closeDeviceWorkspace() },
                                        onRequestUploadFile = { fileUploadPickerLauncher.launch("*/*") },
                                        onCastEntryToStudio = { entry ->
                                            viewModel.castFileEntryToStudio(entry)
                                            currentTab = PrimaryTab.STUDIO
                                        },
                                        onOpenSettingsForNotifApps = {
                                            viewModel.loadInstalledAppsForNotifications()
                                            showNotificationAppFilterModal = true
                                        }
                                    )
                                } else {
                                    OverviewScreen(
                                        uiState = uiState,
                                        connectedPeers = connectedPeers,
                                        onTriggerPeerScan = {
                                            viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_BLUETOOTH) {
                                                viewModel.startBluetoothDiscoveryScan()
                                            }
                                        },
                                        onTriggerWifiScan = {
                                            viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_WIFI) {
                                                viewModel.startWifiDiscoveryScan()
                                            }
                                        },
                                        onConnectBluetoothDevice = { mac ->
                                            viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_BLUETOOTH) {
                                                viewModel.connectBluetoothDevice(mac)
                                            }
                                        },
                                        onDisconnectBluetoothDevice = { viewModel.disconnectBluetoothDevice(it) },
                                        onConnectLanPeer = { lanPeer ->
                                            viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_WIFI) {
                                                viewModel.connectLanPeer(lanPeer)
                                            }
                                        },
                                        onTriggerHotspotWake = { viewModel.openQuickShareSheet() },
                                        onDismissPreFlightBanner = { viewModel.setDismissedPreFlightBanner(true) },
                                        onOpenBatteryOptimizationSettings = openBattery,
                                        onOpenHotspotSettings = openHotspot,
                                        onSetTopologyMode = { viewModel.setTopologyMode(it) },
                                        onOpenQrPairing = openQr,
                                        onOpenDeviceWorkspace = { viewModel.openDeviceWorkspace(it) },
                                        onMakeDefaultPeer = { viewModel.setDefaultSavedPeer(it) },
                                        onRenamePeer = { id, name -> viewModel.renameSavedPeer(id, name) },
                                        onDisconnectPeerKeepSaved = { viewModel.disconnectPeerKeepSaved(it) },
                                        onRemoveSavedPeer = { viewModel.removeSavedPeer(it) },
                                        onReconnectSavedPeer = { id ->
                                            val saved = uiState.savedPeers.firstOrNull { it.deviceId == id }
                                            val scope = if (saved?.btMac.isNullOrBlank() && !saved?.lastIp.isNullOrBlank()) {
                                                PreConnectScope.CONNECT_WIFI
                                            } else {
                                                PreConnectScope.CONNECT_BLUETOOTH
                                            }
                                            viewModel.checkPermissionsOrRun(scope) {
                                                viewModel.connectSavedOrScannedPeer(id)
                                            }
                                        },
                                        onInitiateBtPairing = { btDev ->
                                            viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_BLUETOOTH) {
                                                viewModel.initiatePairingWithBtPeer(btDev)
                                            }
                                        },
                                        onInitiateLanPairing = { lanPeer ->
                                            viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_WIFI) {
                                                viewModel.initiatePairingWithLanPeer(lanPeer)
                                            }
                                        },
                                        onConnectWifiDirectPeer = { p2pPeer ->
                                            viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_WIFI) {
                                                viewModel.connectWifiDirectPeer(p2pPeer)
                                            }
                                        },
                                        onAcceptPairing = { viewModel.acceptIncomingPairing() },
                                        onDeclinePairing = { viewModel.declineIncomingPairing() },
                                        onOpenQrWithMode = { mode ->
                                            val scope = if (mode == com.omni.syncbridge.QrTransportMode.BLUETOOTH) {
                                                PreConnectScope.CONNECT_BLUETOOTH
                                            } else {
                                                PreConnectScope.CONNECT_WIFI
                                            }
                                            viewModel.checkPermissionsOrRun(scope) {
                                                qrModalTransportMode = mode
                                                openQr()
                                            }
                                        },
                                        activityLogEntries = uiState.activityLogEntries,
                                        onClearActivityLog = { viewModel.clearActivityLog() },
                                        onStartAudioAccessoryScan = {
                                            viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_BLUETOOTH) {
                                                viewModel.startBluetoothAudioAccessoryScan()
                                            }
                                        },
                                        onAddAudioAccessory = { candidate ->
                                            viewModel.addBluetoothAudioAccessory(candidate)
                                        },
                                        onOpenAudioAccessoryWorkspace = { mac ->
                                            viewModel.openAudioAccessoryWorkspace(mac)
                                        },
                                        onRemoveAudioAccessory = { mac ->
                                            viewModel.removeAudioAccessory(mac)
                                        },
                                        onEnableQuickDropWebAndFtp = {
                                            viewModel.ensureQuickDropWebAndFtpStarted()
                                        },
                                        onRefreshRemoteApps = {
                                            viewModel.requestRemoteAppCatalog()
                                        },
                                        onLaunchRemoteApp = { app ->
                                            viewModel.launchRemoteAppOnPeer(app)
                                        },
                                        isBluetoothDiscoverable = isBtDiscoverable,
                                        onRequestBtDiscoverable = requestBtDiscoverable,
                                        onSwitchPeerTransport = { peerId, transport ->
                                            when (transport) {
                                                TransportType.BLUETOOTH_RFCOMM -> {
                                                    viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_BLUETOOTH) {
                                                        viewModel.connectSavedOrScannedPeer(peerId)
                                                    }
                                                }
                                                TransportType.WIFI_DIRECT -> {
                                                    viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_WIFI) {
                                                        viewModel.escalateToWifiDirect()
                                                    }
                                                }
                                                TransportType.HOTSPOT_AP -> {
                                                    viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_WIFI) {
                                                        viewModel.escalateToSystemHotspot(
                                                            band = uiState.selectedHotspotBand,
                                                            targetPeerKey = peerId
                                                        )
                                                    }
                                                }
                                                else -> {
                                                    viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_WIFI) {
                                                        viewModel.connectSavedOrScannedPeer(peerId)
                                                    }
                                                }
                                            }
                                        }
                                    )
                                }
                            }

                            PrimaryTab.STUDIO -> AudioSyncScreen(
                                audioState = uiState.audioEngine,
                                peers = connectedPeers,
                                localDeviceId = uiState.localNode.deviceId,
                                localDeviceName = uiState.localNode.deviceName,
                                isHubRole = uiState.isHubRole,
                                topologyMode = uiState.topologyMode,
                                allowReceiverStudioBroadcast = uiState.allowReceiverStudioBroadcast,
                                localSpeakerMonitorEnabled = uiState.localSpeakerMonitorEnabled,
                                autoPlayOpenGroupAudio = uiState.autoPlayOpenGroupAudio,
                                isExpanded = isInnerTabExpanded,
                                exoPlayer = viewModel.getExoPlayerOrNull(),
                                onRequestMediaProjection = {
                                    val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                                    if (mgr != null) {
                                        mediaProjectionLauncher.launch(mgr.createScreenCaptureIntent())
                                    }
                                },
                                onStopCapture = {
                                    viewModel.stopSystemAudioCapture()
                                    if (!uiState.walkieTalkie.isActive && !uiState.audioEngine.isLiveMicCapturing) {
                                        runCatching { AudioCaptureForegroundService.stop(context) }
                                    }
                                },
                                onToggleLiveMic = {
                                    if (uiState.audioEngine.isLiveMicCapturing) {
                                        viewModel.stopLiveMicCapture()
                                        if (!uiState.walkieTalkie.isActive && !uiState.audioEngine.isCapturing) {
                                            runCatching { AudioCaptureForegroundService.stop(context) }
                                        }
                                    } else {
                                        val hasMicPerm = androidx.core.content.ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.RECORD_AUDIO
                                        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                                        if (hasMicPerm) {
                                            AudioCaptureForegroundService.startMicrophone(context)
                                            viewModel.startLiveMicCapture()
                                        } else {
                                            liveMicPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    }
                                },
                                onToggleReceiver = { viewModel.toggleSecondaryReceiver() },
                                onRunNtpClockSync = { viewModel.syncAudioClocks() },
                                onPickLocalMedia = {
                                    localMediaPickerLauncher.launch(arrayOf("audio/*", "video/*"))
                                },
                                onCreateBroadcastGroup = { streamType ->
                                    viewModel.createStudioBroadcastGroup(streamType)
                                },
                                onCreateBroadcastGroupWithPeers = { streamType, peerIds ->
                                    viewModel.createStudioBroadcastGroup(
                                        streamType = streamType,
                                        targetPeerIds = peerIds
                                    )
                                },
                                onCreatePasswordBroadcastGroup = { streamType, peerIds, isLocked, password ->
                                    viewModel.createStudioBroadcastGroup(
                                        streamType = streamType,
                                        targetPeerIds = peerIds,
                                        isPasswordProtected = isLocked,
                                        groupPassword = password
                                    )
                                },
                                onCreateNamedBroadcastGroup = { streamType, peerIds, isLocked, password, groupName ->
                                    viewModel.createStudioBroadcastGroup(
                                        streamType = streamType,
                                        targetPeerIds = peerIds,
                                        isPasswordProtected = isLocked,
                                        groupPassword = password,
                                        customGroupName = groupName
                                    )
                                },
                                onRenameBroadcastGroup = { newName ->
                                    viewModel.renameStudioBroadcastGroup(newName)
                                },
                                onLeaveOrCloseGroup = {
                                    viewModel.leaveOrCloseBroadcastGroup()
                                },
                                onRespondToGroupInvite = { accepted ->
                                    viewModel.respondToStudioGroupInvite(accepted)
                                },
                                onRespondToGroupInviteWithPassword = { accepted, password ->
                                    viewModel.respondToStudioGroupInvite(accepted, password)
                                },
                                onToggleSpeakerMember = { peerId, enabled ->
                                    viewModel.toggleGroupMemberAudio(peerId, enabled)
                                },
                                onSetSpeakerVolume = { peerId, volume ->
                                    viewModel.setGroupMemberVolume(peerId, volume)
                                },
                                onSetSpeakerPosition = { peerId, position ->
                                    viewModel.setGroupMemberPosition(peerId, position)
                                },
                                onApplyAutoSurround = {
                                    viewModel.applyAutoSurroundLayout()
                                },
                                onUpdateSpatialStagePosition = { x, y ->
                                    viewModel.setSpatialSourcePosition(x, y)
                                },
                                onToggle8dOrbit = { enabled ->
                                    viewModel.set8dOrbitEnabled(enabled)
                                },
                                onDispatchMediaAction = { viewModel.dispatchMediaSyncAction(it) },
                                onSeekToPositionMs = { viewModel.seekToPositionMs(it) },
                                onSeekDeltaMs = { viewModel.seekLocalMediaDelta(it) },
                                onToggleAudioTrack = { viewModel.cycleAudioTrack() },
                                onToggleSubtitles = { viewModel.toggleSubtitles() },
                                onCloseMediaPlayer = { viewModel.closeMediaPlayer() },
                                onSetActionDelayMs = { viewModel.setActionDelayMs(it) },
                                onSetSpeakerDelayMs = { viewModel.setMasterSpeakerDelayMs(it) },
                                onSetPeerSpeakerDelayMs = { peerId, delayMs ->
                                    viewModel.setPerDeviceAcousticOffsetMs(peerId, delayMs)
                                },
                                onSetLocalSpeakerMonitor = { viewModel.setLocalSpeakerMonitorEnabled(it) },
                                onSetAudioQualityPreset = { viewModel.setAudioQualityPreset(it) },
                                onSetAudioEqPreset = { viewModel.setAudioEqPreset(it) },
                                onSetCustomEqBandDb = { idx, db -> viewModel.setCustomEqBandDb(idx, db) },
                                onResetCustomEqBands = { viewModel.resetCustomEqBands() },
                                onSetPlaybackSpeed = { viewModel.setPlaybackSpeed(it) },
                                onSetPlaybackPitch = { viewModel.setPlaybackPitch(it) },
                                onSetMicGainBoostDb = { viewModel.setMicGainBoostDb(it) },
                                onSetAllowReceiverBroadcast = { viewModel.setAllowReceiverStudioBroadcast(it) },
                                onSetAutoPlayOpenGroupAudio = { viewModel.setAutoPlayOpenGroupAudio(it) },
                                castState = uiState.universalCast,
                                onSelectCastProtocol = { viewModel.setCastProtocol(it) },
                                onSelectCastContentMode = { viewModel.setCastContentMode(it) },
                                onToggleCastReceiverMode = { enabled -> viewModel.setCastReceiverEnabled(enabled) },
                                onOpenCastReceiverFullScreen = { viewModel.openCastReceiverFullScreen(true) },
                                onAttachCastReceiverSurface = { viewModel.attachCastReceiverSurface(it) },
                                onStartCastDiscovery = { viewModel.startCastDiscovery() },
                                onStartCastSender = { ip, desktop ->
                                    pendingCastTargetIp = ip
                                    viewModel.startCastSenderSession(
                                        targetIp = ip,
                                        protocol = uiState.universalCast.selectedProtocol,
                                        enableDesktopMode = desktop
                                    )
                                    if (!desktop) {
                                        val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                                        if (mgr != null) {
                                            runCatching { castMediaProjectionLauncher.launch(mgr.createScreenCaptureIntent()) }
                                        }
                                    }
                                },
                                onStartAudioCast = { viewModel.startAudioCastToPeers() },
                                onStartCameraMicCast = { ip ->
                                    viewModel.startCameraAndMicCast(ip, enableLocalMonitor = uiState.localSpeakerMonitorEnabled)
                                },
                                onStopCastSender = { viewModel.stopCastSenderSession() },
                                onOpenRemoteScreenDialog = { viewModel.setRemoteHostDialogVisible(true) },
                                onShowOfflineToast = { msg -> offlineToastMessage = msg }
                            )

                            PrimaryTab.COMMS -> {
                                val activePeer = activeTargetPeer
                                    ?: connectedPeers.firstOrNull { it.isDefaultPeer }
                                    ?: connectedPeers.firstOrNull()
                                val savedDefaultPeer = uiState.savedPeers.firstOrNull { it.isDefault }
                                    ?: uiState.savedPeers.firstOrNull()
                                val peerLabel = activePeer?.customAliasName?.takeIf { it.isNotBlank() }
                                    ?: activePeer?.deviceName
                                    ?: savedDefaultPeer?.customName
                                    ?: "SIM Host"
                                val simSlotLabels = activePeer?.capabilities?.simSlotLabels?.takeIf { it.isNotEmpty() }
                                    ?: savedDefaultPeer?.capabilities?.simSlotLabels?.takeIf { it.isNotEmpty() }
                                    ?: uiState.localNode.capabilities.simSlotLabels
                                CommsHubScreen(
                                    callState = uiState.callBridge,
                                    personalData = uiState.personalData,
                                    peerName = peerLabel,
                                    isExpanded = isInnerTabExpanded,
                                    dismissedCapabilityNotice = uiState.dismissedCommsCapabilityNotice,
                                    onDismissCapabilityNotice = { viewModel.dismissCommsCapabilityNotice() },
                                    onDialNumber = { number, simSlot ->
                                        viewModel.dialNumberWithSim(number, simSlot)
                                    },
                                    onSendSms = { addr, body, threadId, simSlot ->
                                        viewModel.sendSmsReply(addr, body, threadId, simSlot)
                                    },
                                    onSelectSmsThread = { threadId, address ->
                                        viewModel.loadSmsThreadMessages(threadId, address)
                                    },
                                    onSyncContacts = { viewModel.syncContactsNow() },
                                    onSyncCallHistory = { viewModel.syncCallHistoryNow() },
                                    onSyncSmsThreads = { viewModel.syncSmsThreadsNow() },
                                    onLoadOlderPage = { scope -> viewModel.loadOlderCommsPage(scope) },
                                    onCopyOtp = { viewModel.copyOtpToClipboard(it) },
                                    activeCommsSource = activeCommsSource,
                                    isLocalDefaultDialerOrSms = isLocalDefaultDialerOrSms,
                                    topologyMode = uiState.topologyMode,
                                    onSelectCommsSource = { targetSource ->
                                        if (targetSource is com.omni.syncbridge.ui.viewmodel.CommsSourceTarget.ThisDeviceLocalSim) {
                                            viewModel.checkPermissionsOrRun(PreConnectScope.CALLS) {
                                                viewModel.setActiveCommsSource(targetSource)
                                            }
                                        } else {
                                            viewModel.setActiveCommsSource(targetSource)
                                        }
                                    },
                                    simSlotLabels = simSlotLabels,
                                    preferredSimSlot = uiState.preferredOutgoingSimSlot,
                                    onSelectPreferredSimSlot = { viewModel.setPreferredOutgoingSimSlot(it) },
                                    onSendDtmf = { digit -> viewModel.sendCallDtmf(digit) },
                                    activeSpeakingSmsMessageId = uiState.activeSpeakingSmsMessageId,
                                    onSpeakSmsMessage = { msgId, sender, body ->
                                        viewModel.toggleSpeakSmsMessage(msgId, sender, body)
                                    },
                                    onStopSpeakingSms = { viewModel.stopVoiceAnnouncement() }
                                )
                            }

                            PrimaryTab.FILES -> FileExplorerScreen(
                                fileState = uiState.fileExplorer.copy(
                                    requireFileAcceptConfirmation = uiState.requireFileAcceptConfirmation
                                ),
                                peers = connectedPeers,
                                isExpanded = isInnerTabExpanded,
                                exoPlayer = viewModel.getRemoteStreamExoPlayer(),
                                playbackProgressFraction = uiState.audioEngine.playbackProgressFraction,
                                onToggleRequireFileAcceptConfirmation = { viewModel.setRequireFileAcceptConfirmation(it) },
                                onApproveIncomingTransfer = { viewModel.approveIncomingFileTransfer(it) },
                                onCancelOrRemoveTransfer = { viewModel.cancelOrRemoveFileTransfer(it) },
                                onClearCompletedTransfers = { viewModel.clearCompletedFileTransfers() },
                                onRefreshDirectory = {
                                    viewModel.navigateRemotePath(uiState.fileExplorer.currentPath)
                                },
                                onOpenDirectory = { viewModel.navigateRemotePath(it) },
                                onNavigateUp = {
                                    val parent = uiState.fileExplorer.parentPath
                                    if (parent != null) {
                                        viewModel.navigateRemotePath(parent)
                                    }
                                },
                                onSelectBucketFilter = { filter -> viewModel.selectRemoteBucketFilter(filter) },
                                onPlayStreamEntry = { viewModel.streamRemoteMedia(it) },
                                onCloseStreamEntry = { viewModel.clearRemoteMediaStream() },
                                onDownloadEntry = { viewModel.downloadRemoteFile(it) },
                                onRequestUploadFile = { fileUploadPickerLauncher.launch("*/*") },
                                onTriggerTransportElevation = {
                                    val wokeViaBt = viewModel.wakeRemoteHotspotViaBluetooth()
                                    if (!wokeViaBt) {
                                        viewModel.requestHighBandwidthP2p()
                                    }
                                },
                                onGoToDevicesTab = { currentTab = PrimaryTab.DEVICES },
                                onCastEntryToStudio = { entry ->
                                    viewModel.castFileEntryToStudio(entry)
                                    currentTab = PrimaryTab.STUDIO
                                },
                                onRequestHostStorageAccess = { viewModel.requestHostStoragePermission() }
                            )

                            PrimaryTab.SETTINGS -> SettingsAndHelpScreen(
                                uiState = uiState,
                                hotspotWarning = viewModel.hotspotWarningText(),
                                batteryOptimizationIntent = viewModel.buildBatteryOptimizationIntent(),
                                hotspotSettingsIntent = viewModel.buildHotspotSettingsIntent(),
                                dndPolicyIntent = viewModel.buildDndPolicyIntent(),
                                isCompact = isCompact,
                                isExpanded = isInnerTabExpanded,
                                onThemeModeChange = { viewModel.setThemeMode(it) },
                                onFontPresetChange = { viewModel.setFontPreset(it) },
                                onDynamicColorChange = { viewModel.setDynamicColor(it) },
                                onMaterialPaletteChange = { viewModel.setMaterialPalette(it) },
                                onTopologyModeChange = { viewModel.setTopologyMode(it) },
                                onConnectionPriorityChange = { viewModel.setConnectionPriority(it) },
                                onHotspotAutoWakeChange = { viewModel.setHotspotAutoWakeEnabled(it) },
                                onAllowHotspotPasswordSharingChange = { viewModel.setAllowHotspotPasswordSharing(it) },
                                onBackpackFirewallChange = { viewModel.setBackpackSpeakerFirewallEnabled(it) },
                                onRoutingModeChange = { viewModel.setHeadphoneRoutingMode(it) },
                                onSelectHeadphone = { mac, name -> viewModel.selectTargetHeadphone(mac, name) },
                                onRefreshHeadphones = { viewModel.refreshBondedHeadphones() },
                                onToggleModule = { mod, enabled -> viewModel.togglePowerModule(mod, enabled) },
                                onMasterDelayChange = { viewModel.setMasterSpeakerDelayMs(it) },
                                onActionDelayChange = { viewModel.setActionDelayMs(it) },
                                onDismissPreFlightChange = { viewModel.setDismissedPreFlightBanner(it) },
                                onDeveloperDiagnosticsChange = { viewModel.setDeveloperDiagnosticsEnabled(it) },
                                onSelectPacketKind = { viewModel.inspectPacket(it) },
                                onRequestRuntimePermissions = {
                                    val missing = viewModel.runtimePermissionsToRequest()
                                    if (missing.isNotEmpty()) {
                                        runtimePermissionsLauncher.launch(missing)
                                    } else {
                                        viewModel.refreshSystemStatus()
                                    }
                                },
                                onRequestCapabilityPermissions = { capId ->
                                    val perms = viewModel.permissionsForCapability(capId)
                                    if (perms.isNotEmpty()) {
                                        runtimePermissionsLauncher.launch(perms)
                                    } else {
                                        viewModel.refreshSystemStatus()
                                    }
                                },
                                onRefreshReadiness = { viewModel.sendHeartbeatPulseAndRefreshStatus() },
                                onLoadNotificationApps = { viewModel.loadInstalledAppsForNotifications() },
                                onSelectNotifFilterMode = { viewModel.setNotificationFilterMode(it) },
                                onSetNotifAppAllowed = { pkg, allowed ->
                                    viewModel.setAppNotificationAllowed(pkg, allowed)
                                },
                                onSetNotifAppExcluded = { pkg, excluded ->
                                    viewModel.setAppNotificationExcluded(pkg, excluded)
                                },
                                onPauseForBankingAppsChange = { enabled ->
                                    viewModel.setPauseForBankingAppsEnabled(enabled)
                                },
                                onAllowReceiverStudioBroadcastChange = { allowed ->
                                    viewModel.setAllowReceiverStudioBroadcast(allowed)
                                },
                                onAutoCopyIncomingOtpChange = { enabled ->
                                    viewModel.setAutoCopyIncomingOtp(enabled)
                                },
                                onTwoWayNotificationDismissSyncChange = { enabled ->
                                    viewModel.setTwoWayNotificationDismissSync(enabled)
                                },
                                onRequireFileAcceptConfirmationChange = { required ->
                                    viewModel.setRequireFileAcceptConfirmation(required)
                                },
                                onAutoPlayOpenGroupAudioChange = { enabled ->
                                    viewModel.setAutoPlayOpenGroupAudio(enabled)
                                },
                                onLowBatteryGateChange = { enabled ->
                                    viewModel.setLowBatteryAutoGateEnabled(enabled)
                                },
                                onBackgroundAutoReconnectChange = { enabled ->
                                    viewModel.setBackgroundAutoReconnectDefault(enabled)
                                },
                                onWakeOnDemandCommandsChange = { enabled ->
                                    viewModel.setWakeOnDemandCommandsEnabled(enabled)
                                },
                                onShowDeviceLatencyTelemetryChange = { enabled ->
                                    viewModel.setShowDeviceLatencyTelemetry(enabled)
                                },
                                onAnnounceCallerIdOnReceiverChange = { enabled ->
                                    viewModel.setAnnounceCallerIdOnReceiver(enabled)
                                },
                                onAnnounceCallerIdOnHostAccessoriesChange = { enabled ->
                                    viewModel.setAnnounceCallerIdOnHostAccessories(enabled)
                                },
                                onAutoReadIncomingSmsAloudChange = { enabled ->
                                    viewModel.setAutoReadIncomingSmsAloud(enabled)
                                }
                            )
                        }
                    }

            if (isExpanded) {
                LinkToWindowsTabletShell(
                    uiState = uiState,
                    connectedPeers = connectedPeers,
                    visibleTabs = visibleTabs,
                    currentTab = currentTab,
                    onSelectTab = selectTabWithPermissions,
                    onSelectPeerWorkspace = { peerId ->
                        viewModel.closeAudioAccessoryWorkspace()
                        viewModel.openDeviceWorkspace(peerId)
                    },
                    onReconnectSavedPeer = { id ->
                        val saved = uiState.savedPeers.firstOrNull { it.deviceId == id }
                        val scope = if (saved?.btMac.isNullOrBlank() && !saved?.lastIp.isNullOrBlank()) {
                            PreConnectScope.CONNECT_WIFI
                        } else {
                            PreConnectScope.CONNECT_BLUETOOTH
                        }
                        viewModel.checkPermissionsOrRun(scope) {
                            viewModel.connectSavedOrScannedPeer(id)
                        }
                    },
                    onMakeDefaultPeer = { viewModel.setDefaultSavedPeer(it) },
                    onStartBluetoothScan = {
                        viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_BLUETOOTH) {
                            viewModel.startBluetoothDiscoveryScan()
                        }
                    },
                    onInitiateStandaloneWifiDirect = {
                        viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_WIFI) {
                            viewModel.initiateStandaloneWifiDirectConnect()
                        }
                    },
                    onWakeRemoteHotspot = {
                        val wokeViaBt = viewModel.wakeRemoteHotspotViaBluetooth()
                        if (!wokeViaBt) {
                            viewModel.requestHighBandwidthP2p()
                        }
                    },
                    onOpenQrPairing = { showQrPairingModal = true },
                    onOpenQuickShare = { viewModel.openQuickShareSheet() },
                    onSyncClipboardNow = { viewModel.sendClipboardNow() },
                    onOpenBackpackSheet = {
                        if (connectedPeers.isNotEmpty()) {
                            showBackpackQuickSheet = true
                        }
                    },
                    onRefreshDataSync = {
                        viewModel.syncAllPersonalDataAndNotificationsNow()
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding)
                ) {
                    renderCurrentTabContent()
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 640.dp)
                    ) {
                        renderCurrentTabContent()
                    }
                }
            }
        }

        if (uiState.showQuickShareSheet) {
            com.omni.syncbridge.ui.modals.QuickShareAndClipboardSheet(
                state = uiState.clipboardQuickShare,
                isLowBatteryGated = uiState.powerTaskGate.isLowBatteryGated,
                hasConnectedPeers = connectedPeers.isNotEmpty(),
                localIpv4 = uiState.localNode.ipAddress,
                webDropUrl = uiState.fileExplorer.webDropUrl,
                onDismiss = { viewModel.closeQuickShareSheet() },
                onPickQuickShareFiles = { uris -> viewModel.shareQuickFiles(uris) },
                onClearHostedQuickShare = { viewModel.clearQuickShareHosting() },
                onToggleFtpServer = { viewModel.toggleStandaloneFtpServer() },
                onShareViaBluetoothOpp = { uris -> viewModel.shareFilesViaBluetoothOpp(uris) },
                onShareViaSystemApp = { uris, text -> viewModel.shareViaSystemAppChooser(uris, text) },
                onSendClipboardNow = { text -> viewModel.sendClipboardNow(text) },
                onToggleAutoClipboardSync = { enabled -> viewModel.setAutoSyncClipboard(enabled) },
                onCopyHistoryItem = { text -> viewModel.copyClipboardHistoryEntry(text) }
            )
        }

        if (showQrPairingModal) {
            val initialConnectedCount = remember { connectedPeers.size }
            LaunchedEffect(connectedPeers.size) {
                if (connectedPeers.size > initialConnectedCount) {
                    viewModel.stopCameraQrScanner()
                    showQrPairingModal = false
                }
            }
            val activeQrPayload = uiState.localQrPairingPayload
                ?.takeIf { it.qrTransportMode == qrModalTransportMode }
                ?: viewModel.buildLocalQrPairingPayload(qrModalTransportMode)
            QrPairingModal(
                localPayload = activeQrPayload,
                isScanningCamera = uiState.isQrCameraScanning,
                scanStatus = uiState.qrScanStatus,
                onStartCameraScan = {
                    viewModel.startCameraQrScanner { payload ->
                        viewModel.stopCameraQrScanner()
                        viewModel.connectFromQrPayload(payload)
                        showQrPairingModal = false
                    }
                },
                onStopCameraScan = { viewModel.stopCameraQrScanner() },
                onConnectFromQrPayload = { payload ->
                    viewModel.stopCameraQrScanner()
                    viewModel.connectFromQrPayload(payload)
                    showQrPairingModal = false
                },
                onDismiss = { showQrPairingModal = false },
                onPrepareWifiDirectQrGroup = { viewModel.prepareWifiDirectQrGroup() },
                onPrepareBluetoothQrHost = { viewModel.prepareBluetoothQrHost() },
                onBindPreviewTextureView = { viewModel.bindQrPreviewTextureView(it) },
                onRotateCameraPreview = { viewModel.rotateQrCameraPreview() },
                previewFrameBitmap = uiState.qrPreviewFrameBitmap,
                initialTransportMode = qrModalTransportMode,
                selectedRole = uiState.topologyMode
            )
        }

        if (showNotificationAppFilterModal) {
            Dialog(
                onDismissRequest = { showNotificationAppFilterModal = false },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 6.dp,
                    modifier = Modifier
                        .padding(16.dp)
                        .fillMaxSize()
                        .widthIn(max = 720.dp)
                ) {
                    NotificationMirroringDedicatedPage(
                        filterMode = uiState.notificationFilterMode,
                        installedApps = uiState.installedApps,
                        allowedPackages = uiState.allowedNotificationPackages,
                        hiddenPackages = uiState.hiddenNotificationPackages,
                        isListenerConnected = uiState.isNotificationListenerConnected,
                        isLoadingApps = uiState.isLoadingInstalledApps,
                        isHubRole = uiState.isHubRole,
                        onLoadApps = { viewModel.loadInstalledAppsForNotifications() },
                        onSelectFilterMode = { viewModel.setNotificationFilterMode(it) },
                        onSetAppAllowed = { pkg, allowed -> viewModel.setAppNotificationAllowed(pkg, allowed) },
                        onSetAppExcluded = { pkg, excluded -> viewModel.setAppNotificationExcluded(pkg, excluded) },
                        onBack = { showNotificationAppFilterModal = false }
                    )
                }
            }
        }

        if (showPeerQuickSheet) {
            Dialog(
                onDismissRequest = { showPeerQuickSheet = false },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 6.dp,
                    modifier = Modifier
                        .padding(16.dp)
                        .fillMaxWidth()
                        .widthIn(max = 460.dp)
                ) {
                    PeerAndBackpackQuickSheet(
                        localNode = uiState.localNode,
                        peers = connectedPeers,
                        savedPeers = uiState.savedPeers,
                        defaultPeerId = uiState.defaultPeerId,
                        activeTransport = activeTransport,
                        backpackScopeMode = uiState.backpackScopeMode,
                        selectedHotspotBand = uiState.selectedHotspotBand,
                        networkTelemetry = uiState.networkTelemetry,
                        onClose = { showPeerQuickSheet = false },
                        onSelectDefaultPeer = { peerId ->
                            viewModel.setDefaultSavedPeer(peerId)
                        },
                        onWakeOrReconnectPeer = { peerId ->
                            viewModel.wakeDefaultPeerNow(peerId)
                            showPeerQuickSheet = false
                        },
                        onOpenQuickShare = {
                            showPeerQuickSheet = false
                            viewModel.openQuickShareSheet()
                        },
                        onOpenQrPairing = {
                            showPeerQuickSheet = false
                            showQrPairingModal = true
                        },
                        onScanNearbyDevices = {
                            showPeerQuickSheet = false
                            viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_BLUETOOTH) {
                                viewModel.startBluetoothDiscoveryScan()
                            }
                            viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_WIFI) {
                                viewModel.startWifiDiscoveryScan()
                            }
                        },
                        onSelectHotspotBand = { viewModel.setHotspotBand(it) },
                        onSelectBackpackScope = { mode ->
                            if (mode == BackpackScopeMode.REMOTE && connectedPeers.isEmpty()) {
                                offlineToastMessage = "Connect a device first"
                            } else {
                                viewModel.setBackpackScopeMode(mode)
                                showPeerQuickSheet = false
                            }
                        },
                        onWakeHotspot = {
                            if (connectedPeers.isEmpty()) {
                                offlineToastMessage = "Connect a device first"
                            } else {
                                val wokeViaBt = viewModel.controlRemoteHotspotViaBluetooth(
                                    enable = true,
                                    band = uiState.selectedHotspotBand
                                )
                                if (!wokeViaBt) {
                                    viewModel.requestHighBandwidthP2p()
                                }
                                showPeerQuickSheet = false
                            }
                        },
                        onStopHotspot = {
                            if (connectedPeers.isEmpty()) {
                                offlineToastMessage = "Connect a device first"
                            } else {
                                viewModel.controlRemoteHotspotViaBluetooth(
                                    enable = false,
                                    band = uiState.selectedHotspotBand
                                )
                                showPeerQuickSheet = false
                            }
                        }
                    )
                }
            }
        }

        if (showBackpackQuickSheet && connectedPeers.isNotEmpty()) {
            Dialog(
                onDismissRequest = { showBackpackQuickSheet = false },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 6.dp,
                    modifier = Modifier
                        .padding(16.dp)
                        .fillMaxWidth()
                        .widthIn(max = 440.dp)
                        .testTag("backpack_mode_quick_sheet")
                ) {
                    BackpackModeQuickSheet(
                        peers = connectedPeers,
                        defaultPeerId = uiState.defaultPeerId,
                        backpackScopeMode = uiState.backpackScopeMode,
                        speakerFirewallEnabled = uiState.backpackSpeakerFirewallEnabled,
                        onSelectBackpackScope = { mode ->
                            viewModel.setBackpackScopeMode(mode)
                            showBackpackQuickSheet = false
                        },
                        onToggleSpeakerFirewall = { enabled ->
                            viewModel.setBackpackSpeakerFirewallEnabled(enabled)
                        },
                        onClose = { showBackpackQuickSheet = false }
                    )
                }
            }
        }

        val shouldShowFullScreenCallOverlay = isCallActive &&
            !uiState.isCallOverlayDismissed &&
            uiState.isHubRole &&
            !uiState.callBridge.isRemoteMirroredCall
        if (shouldShowFullScreenCallOverlay) {
            FullScreenCallOverlay(
                callState = uiState.callBridge,
                onAnswer = { viewModel.sendCallAction(CallActionType.ANSWER) },
                onRejectOrHangup = {
                    val cmd = if (activeCall?.state == CallSyncState.RINGING) {
                        CallActionType.REJECT
                    } else {
                        CallActionType.HANGUP
                    }
                    viewModel.sendCallAction(cmd)
                },
                onSelectAudioRoute = { route ->
                    viewModel.sendCallAction(CallActionType.SWITCH_AUDIO_ROUTE, route)
                },
                onToggleMute = {
                    val cmd = if (uiState.callBridge.isMuted) CallActionType.UNMUTE else CallActionType.MUTE
                    viewModel.sendCallAction(cmd)
                },
                onMinimize = { viewModel.dismissCallOverlay() },
                onToggleHold = { viewModel.toggleCallHold() },
                onSendDtmf = { digit -> viewModel.sendCallDtmf(digit) }
            )
        }

        val preConnectScope = uiState.preConnectScope
        if (uiState.missingPreConnectItems.isNotEmpty() && preConnectScope != null) {
            PreConnectPermissionSheet(
                scopeTitle = preConnectScope.title,
                missingItems = uiState.missingPreConnectItems,
                onRecheckRequirements = { viewModel.recheckPreConnectRequirements() },
                onContinueAnyway = { viewModel.dismissPreConnectSheet(proceedAnyway = true) },
                onDismiss = { viewModel.dismissPreConnectSheet(proceedAnyway = false) }
            )
        }

        if (uiState.backpackScopeMode == BackpackScopeMode.LOCAL || uiState.localNode.isBackpackMode) {
            val liveTelemetryPeer = activeTargetPeer?.takeIf { it.hasLiveTelemetry }
            BackpackLockOverlay(
                batteryPercent = liveTelemetryPeer?.batteryPct,
                temperatureCelsius = liveTelemetryPeer?.tempCelsius,
                peerName = activeTargetPeer?.customAliasName?.takeIf { it.isNotBlank() }
                    ?: activeTargetPeer?.deviceName,
                onExitBackpackMode = {
                    viewModel.setBackpackScopeMode(BackpackScopeMode.OFF)
                }
            )
        }

        if (uiState.isCastReceiverFullScreenOpen) {
            CastReceiverFullScreen(
                castState = uiState.universalCast,
                onAttachReceiverSurface = { surface ->
                    viewModel.attachCastReceiverSurface(surface)
                },
                onClose = {
                    viewModel.openCastReceiverFullScreen(false)
                }
            )
        }

        if (uiState.showRemoteHostDialog) {
            val defaultPeerIp = activeTargetPeer?.ipAddress
                ?: connectedPeers.firstOrNull { !it.ipAddress.isNullOrBlank() }?.ipAddress
                ?: uiState.savedPeers.firstOrNull { !it.lastIp.isNullOrBlank() }?.lastIp
                ?: ""
            com.omni.syncbridge.ui.remote.RemoteHostAndConnectDialog(
                hostState = uiState.remoteScreenHost,
                defaultPeerIp = defaultPeerIp,
                onStartHost = {
                    val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                    if (mgr != null) {
                        runCatching { remoteHostMediaProjectionLauncher.launch(mgr.createScreenCaptureIntent()) }
                            .onFailure { viewModel.startRemoteScreenHost(null) }
                    } else {
                        viewModel.startRemoteScreenHost(null)
                    }
                },
                onStopHost = { viewModel.stopRemoteScreenHost() },
                onConnectToPeer = { ip, code ->
                    viewModel.connectNativeRemoteViewer(ip, code, activeTargetPeer?.deviceName ?: ip)
                },
                onDismiss = { viewModel.setRemoteHostDialogVisible(false) }
            )
        }

        if (uiState.remoteScreenViewer.isOpen) {
            com.omni.syncbridge.ui.remote.RemoteScreenViewerScreen(
                viewerState = uiState.remoteScreenViewer,
                onAttachSurface = { viewModel.attachRemoteViewerSurface(it) },
                onTap = { x, y -> viewModel.sendRemoteViewerTap(x, y) },
                onTouch = { act, x, y -> viewModel.sendRemoteViewerTouch(act, x, y) },
                onKey = { viewModel.sendRemoteViewerKey(it) },
                onSendText = { viewModel.sendRemoteViewerText(it) },
                onRequestKeyframe = { viewModel.requestRemoteViewerKeyframe() },
                onToggleMute = { viewModel.toggleRemoteViewerMute(it) },
                onClose = { viewModel.closeNativeRemoteViewer() }
            )
        }

        if (uiState.deviceChatHub.forwardCandidateItem != null || uiState.deviceChatHub.pendingExternalShare != null) {
            val forwardSourcePeerId = uiState.deviceChatHub.forwardCandidateItem?.peerDeviceId.orEmpty()
            val forwardSourceName = connectedPeers.firstOrNull { it.deviceId == forwardSourcePeerId }
                ?.let { it.customAliasName?.takeIf { n -> n.isNotBlank() } ?: it.deviceName }
                ?: uiState.savedPeers.firstOrNull { it.deviceId == forwardSourcePeerId }?.customName
                ?: "Device"
            com.omni.syncbridge.ui.comms.DeviceChatForwardAndExternalShareSheet(
                forwardCandidate = uiState.deviceChatHub.forwardCandidateItem,
                pendingExternalShare = uiState.deviceChatHub.pendingExternalShare,
                connectedPeers = connectedPeers,
                savedPeers = uiState.savedPeers,
                discoveredBtDevices = uiState.discoveredBtDevices,
                discoveredLanPeers = uiState.discoveredLanPeers,
                discoveredWifiDirectPeers = uiState.discoveredWifiDirectPeers,
                onConfirmForwardToPeer = { targetPeerId, targetDisplayName ->
                    viewModel.confirmForwardDeviceChatItem(
                        targetPeerId = targetPeerId,
                        targetDisplayName = targetDisplayName,
                        sourceDisplayName = forwardSourceName
                    )
                },
                onConfirmExternalShareToPeers = { targets ->
                    viewModel.confirmExternalShareToPeers(targets)
                },
                onDismiss = {
                    viewModel.dismissExternalShareAndForwardSheet()
                }
            )
        }

        val securityTargetPeerId = uiState.securityTrust.mitmAlertPeerId ?: uiState.securityDialogPeerId
        if (securityTargetPeerId != null) {
            val pinnedRec = uiState.securityTrust.pinnedPeers[securityTargetPeerId]
            val peerDisplay = uiState.securityTrust.mitmAlertPeerName
                ?: connectedPeers.firstOrNull { it.deviceId == securityTargetPeerId }?.deviceName
                ?: uiState.savedPeers.firstOrNull { it.deviceId == securityTargetPeerId }?.customName
                ?: pinnedRec?.peerName
                ?: securityTargetPeerId
            val mitmObserved = uiState.securityTrust.mitmAlertObservedFp.takeIf {
                uiState.securityTrust.mitmAlertPeerId != null && it.isNotBlank()
            }
            com.omni.syncbridge.ui.modals.SecurityVerificationDialog(
                peerName = peerDisplay,
                localCertFingerprint = uiState.securityTrust.localCertFingerprintSha256,
                peerRecord = pinnedRec,
                isHardwareBacked = uiState.securityTrust.isHardwareKeystoreBacked,
                mitmObservedFingerprint = mitmObserved,
                onToggleVerified = { verified ->
                    viewModel.togglePeerManuallyVerified(securityTargetPeerId, verified)
                },
                onAcceptNewKey = if (mitmObserved != null) {
                    {
                        viewModel.acceptChangedPeerCertificate(
                            peerId = securityTargetPeerId,
                            peerName = peerDisplay,
                            newFingerprint = mitmObserved
                        )
                    }
                } else null,
                onDismiss = { viewModel.dismissMitmSecurityAlert() }
            )
        }

        AnimatedVisibility(
            visible = offlineToastMessage != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(bottom = 88.dp, start = 20.dp, end = 20.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.inverseSurface,
                tonalElevation = 6.dp,
                shadowElevation = 6.dp,
                modifier = Modifier.testTag("offline_toast_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.inverseOnSurface,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = offlineToastMessage.orEmpty(),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UltraSlimTopAppBar(
    currentTabTitle: String,
    activeTransport: TransportType,
    defaultPeerId: String,
    peers: List<PeerDeviceState>,
    savedPeers: List<SavedPeerRecord>,
    backpackScopeMode: BackpackScopeMode,
    onOpenPeerQuickSheet: () -> Unit,
    onOpenQuickShare: () -> Unit,
    onQuickBackpackToggle: () -> Unit
) {
    val singleOrDefaultPeer: PeerDeviceState? = remember(peers, defaultPeerId) {
        peers.singleOrNull()
            ?: peers.find { it.deviceId == defaultPeerId || it.isDefaultPeer }
    }
    val savedDefaultPeer: SavedPeerRecord? = remember(savedPeers, defaultPeerId) {
        savedPeers.firstOrNull { it.isDefault || (defaultPeerId.isNotBlank() && it.deviceId == defaultPeerId) }
            ?: savedPeers.firstOrNull()
    }
    val statusDotColor = when {
        peers.isNotEmpty() && (
            activeTransport == TransportType.HOTSPOT_AP ||
                activeTransport == TransportType.WIFI_DIRECT ||
                activeTransport == TransportType.LAN_MDNS
            ) -> Color(0xFF22C55E)
        peers.isNotEmpty() ||
            activeTransport == TransportType.BLUETOOTH_RFCOMM ||
            activeTransport == TransportType.BLE_GATT -> Color(0xFF3B82F6)
        savedDefaultPeer != null -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.outline
    }

    TopAppBar(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("persistent_status_bar"),
        windowInsets = TopAppBarDefaults.windowInsets.union(WindowInsets.captionBar),
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(statusDotColor)
                        .testTag("top_bar_status_dot")
                )
                Text(
                    text = currentTabTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        actions = {
            if (singleOrDefaultPeer != null) {
                val isTablet = singleOrDefaultPeer.isTablet
                val displayName = singleOrDefaultPeer.customAliasName?.takeIf { it.isNotBlank() }
                    ?: singleOrDefaultPeer.deviceName
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .widthIn(max = 148.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onOpenPeerQuickSheet() }
                        .testTag("connected_peer_chip")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = if (isTablet) Icons.Default.TabletMac else Icons.Default.PhoneAndroid,
                            contentDescription = if (isTablet) "Tablet" else "Phone",
                            modifier = Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = displayName,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            } else if (peers.size > 1) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .widthIn(max = 148.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onOpenPeerQuickSheet() }
                        .testTag("connected_peer_chip")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Hub,
                            contentDescription = "Multiple Devices",
                            modifier = Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = "${peers.size} Linked",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            } else if (savedDefaultPeer != null) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .widthIn(max = 148.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onOpenPeerQuickSheet() }
                        .testTag("standby_peer_chip")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Bolt,
                            contentDescription = "Wake Default Device",
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        val defaultPeerLabel = savedDefaultPeer.customName?.takeIf { it.isNotBlank() }
                            ?: savedDefaultPeer.deviceId
                        Text(
                            text = defaultPeerLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .widthIn(max = 148.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onOpenPeerQuickSheet() }
                        .testTag("standby_peer_chip")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Hub,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Standby",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            IconButton(
                onClick = onOpenQuickShare,
                modifier = Modifier.testTag("top_bar_quick_share_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = "Quick Share & Clipboard Sync",
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            if (peers.isNotEmpty()) {
                IconButton(
                    onClick = onQuickBackpackToggle,
                    modifier = Modifier.testTag("top_bar_backpack_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Backpack,
                        contentDescription = "Backpack Mode (Pocket & Bag Screen Guard)",
                        tint = if (backpackScopeMode != BackpackScopeMode.OFF) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
        }
    )
}

@Composable
private fun MiniPlayerBar(
    audioState: AudioEngineState,
    onTogglePlayPause: () -> Unit,
    onStop: () -> Unit,
    onOpenStudio: () -> Unit
) {
    val title = when {
        audioState.isCapturing -> "Live App Audio (${audioState.activeAudioTransportLabel})"
        audioState.isReceiving -> "Receiving Multi-Speaker Stream"
        !audioState.currentMediaTitle.isNullOrBlank() -> audioState.currentMediaTitle
        else -> "Multi-Speaker Audio Active"
    }

    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        tonalElevation = 4.dp,
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clickable { onOpenStudio() }
            .testTag("floating_mini_player_bar")
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(34.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Offset ${audioState.syncedClockOffsetMs}ms · Tap to open Studio",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f),
                        maxLines = 1
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (!audioState.isCapturing && !audioState.isReceiving) {
                    IconButton(
                        onClick = onTogglePlayPause,
                        modifier = Modifier.testTag("mini_player_play_pause_button")
                    ) {
                        Icon(
                            imageVector = if (audioState.isPlayingLocalMedia) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (audioState.isPlayingLocalMedia) "Pause" else "Play"
                        )
                    }
                }
                IconButton(
                    onClick = onStop,
                    modifier = Modifier.testTag("mini_player_stop_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = "Stop"
                    )
                }
            }
        }
    }
}

@Composable
private fun PeerAndBackpackQuickSheet(
    localNode: PeerDeviceState,
    peers: List<PeerDeviceState>,
    savedPeers: List<SavedPeerRecord>,
    defaultPeerId: String,
    activeTransport: TransportType,
    backpackScopeMode: BackpackScopeMode,
    selectedHotspotBand: HotspotBand,
    networkTelemetry: NetworkTelemetryDashboardState = NetworkTelemetryDashboardState(),
    onClose: () -> Unit,
    onSelectDefaultPeer: (String) -> Unit,
    onWakeOrReconnectPeer: (String?) -> Unit,
    onOpenQuickShare: () -> Unit,
    onOpenQrPairing: () -> Unit = {},
    onScanNearbyDevices: () -> Unit = {},
    onSelectHotspotBand: (HotspotBand) -> Unit,
    onSelectBackpackScope: (BackpackScopeMode) -> Unit,
    onWakeHotspot: () -> Unit,
    onStopHotspot: () -> Unit
) {
    val primaryPeer = peers.firstOrNull { it.deviceId == defaultPeerId || it.isDefaultPeer } ?: peers.firstOrNull()
    val savedDefaultPeer = savedPeers.firstOrNull { it.isDefault || (defaultPeerId.isNotBlank() && it.deviceId == defaultPeerId) }
        ?: savedPeers.firstOrNull()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp)
            .testTag("peer_and_backpack_quick_sheet"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = primaryPeer?.customAliasName?.takeIf { it.isNotBlank() }
                        ?: primaryPeer?.deviceName
                        ?: savedDefaultPeer?.customName?.takeIf { it.isNotBlank() }
                        ?: savedDefaultPeer?.deviceId
                        ?: localNode.deviceName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = when {
                        primaryPeer != null -> "Connected · ${transportLabel(activeTransport)}"
                        savedDefaultPeer != null -> "Offline · Saved Default"
                        else -> "Standby · Ready to Pair"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (primaryPeer != null && primaryPeer.hasLiveTelemetry) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("quick_sheet_live_telemetry")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.BatteryChargingFull,
                            contentDescription = "Peer Battery",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "${primaryPeer.batteryPct}%",
                            style = MaterialTheme.typography.labelLarge,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Thermostat,
                            contentDescription = "Peer Temperature",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.secondary
                        )
                        Text(
                            text = String.format(Locale.US, "%.1f°C", primaryPeer.tempCelsius),
                            style = MaterialTheme.typography.labelLarge,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.testTag("quick_sheet_close_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close"
                )
            }
        }

        // Embedded Recharts-inspired Live Throughput & Latency Chart (only when connected or WebSocket active)
        if (peers.isNotEmpty() || networkTelemetry.isWebSocketSessionActive) {
            RechartsConnectionDashboardCard(
                telemetry = networkTelemetry,
                compactMode = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Primary Quick Actions Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = { onWakeOrReconnectPeer(savedDefaultPeer?.deviceId) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("quick_sheet_wake_default_peer_button"),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Bolt,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (primaryPeer != null) "Refresh Link" else "Wake Default",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            FilledTonalButton(
                onClick = onOpenQuickShare,
                modifier = Modifier
                    .weight(1f)
                    .testTag("quick_sheet_open_quick_share_button"),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Quick Share",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (peers.isEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onOpenQrPairing,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quick_sheet_pair_qr_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.QrCode2,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Pair via QR",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = onScanNearbyDevices,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quick_sheet_scan_nearby_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Hub,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Scan Nearby",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (savedPeers.isNotEmpty()) {
            HorizontalDivider()
            Text(
                text = "Default Device Switcher",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                savedPeers.forEach { saved ->
                    val isDefault = saved.isDefault || (defaultPeerId.isNotBlank() && saved.deviceId == defaultPeerId)
                    val isConnected = peers.any { it.deviceId == saved.deviceId }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (isDefault) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                onSelectDefaultPeer(saved.deviceId)
                                if (!isConnected) {
                                    onWakeOrReconnectPeer(saved.deviceId)
                                }
                            }
                            .testTag("quick_sheet_default_peer_${saved.deviceId}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = if (isDefault) Icons.Default.Star else Icons.Default.PhoneAndroid,
                                    contentDescription = null,
                                    tint = if (isDefault) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = saved.customName?.takeIf { it.isNotBlank() } ?: saved.deviceId,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isDefault) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = when {
                                    isConnected && isDefault -> "Default · Active"
                                    isConnected -> "Active"
                                    isDefault -> "Default · Tap to Wake"
                                    else -> "Set Default"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (isConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        if (peers.isNotEmpty()) {
            HorizontalDivider()

            Text(
                text = "Remote Hotspot Control & Network Band (via Bluetooth)",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HotspotBand.entries.forEach { band ->
                    val selected = selectedHotspotBand == band
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectHotspotBand(band) },
                        label = {
                            Text(
                                text = band.label,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("quick_sheet_band_${band.name.lowercase()}")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onWakeHotspot,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quick_sheet_wake_hotspot_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.WifiTethering,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Turn On (${selectedHotspotBand.label})",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                OutlinedButton(
                    onClick = onStopHotspot,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quick_sheet_stop_hotspot_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = "Turn Off Hotspot",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun BackpackModeQuickSheet(
    peers: List<PeerDeviceState>,
    defaultPeerId: String,
    backpackScopeMode: BackpackScopeMode,
    speakerFirewallEnabled: Boolean,
    onSelectBackpackScope: (BackpackScopeMode) -> Unit,
    onToggleSpeakerFirewall: (Boolean) -> Unit,
    onClose: () -> Unit
) {
    val primaryPeer = peers.firstOrNull { it.deviceId == defaultPeerId || it.isDefaultPeer } ?: peers.firstOrNull()
    val peerDisplayName = primaryPeer?.customAliasName?.takeIf { it.isNotBlank() }
        ?: primaryPeer?.deviceName
        ?: "Connected Peer"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.Backpack,
                    contentDescription = "Backpack Mode",
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Backpack & Thermal Guard",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.testTag("backpack_sheet_close_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close Backpack Sheet"
                )
            }
        }

        if (primaryPeer != null) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = peerDisplayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.BatteryChargingFull,
                                contentDescription = "Battery",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "${primaryPeer.batteryPct}%",
                                style = MaterialTheme.typography.labelLarge,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Thermostat,
                                contentDescription = "Thermal",
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = String.format(Locale.US, "%.1f°C", primaryPeer.tempCelsius),
                                style = MaterialTheme.typography.labelLarge,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BackpackScopeMode.entries.forEach { mode ->
                val selected = backpackScopeMode == mode
                val label = when (mode) {
                    BackpackScopeMode.LOCAL -> "Local Bag Lock"
                    BackpackScopeMode.REMOTE -> "Remote Bag"
                    BackpackScopeMode.OFF -> "Off"
                }
                FilledTonalButton(
                    onClick = { onSelectBackpackScope(mode) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("backpack_scope_${mode.name.lowercase()}"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (selected) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Silent Speaker Firewall",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = speakerFirewallEnabled,
                    onCheckedChange = onToggleSpeakerFirewall,
                    modifier = Modifier.testTag("backpack_firewall_switch")
                )
            }
        }
    }
}

private fun transportLabel(transport: TransportType): String = when (transport) {
    TransportType.HOTSPOT_AP -> "Wi-Fi Hotspot 5GHz"
    TransportType.WIFI_DIRECT -> "Wi-Fi Direct P2P"
    TransportType.LAN_MDNS -> "Wi-Fi LAN"
    TransportType.BLUETOOTH_RFCOMM -> "Bluetooth RFCOMM"
    TransportType.BLE_GATT -> "Bluetooth LE"
    TransportType.NONE -> "Standby"
}

private fun tabIcon(tab: PrimaryTab) = when (tab) {
    PrimaryTab.DEVICES -> Icons.Default.Hub
    PrimaryTab.STUDIO -> Icons.Default.GraphicEq
    PrimaryTab.COMMS -> Icons.Default.Call
    PrimaryTab.FILES -> Icons.Default.Folder
    PrimaryTab.SETTINGS -> Icons.Default.Settings
}

@Composable
private fun WorkspacePaneForPeer(
    peerId: String,
    uiState: SyncBridgeUiState,
    connectedPeers: List<PeerDeviceState>,
    viewModel: SyncBridgeViewModel,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onRequestUploadFile: () -> Unit,
    onCastEntryToStudio: (com.omni.syncbridge.RemoteFileEntry) -> Unit,
    onOpenSettingsForNotifApps: () -> Unit
) {
    val peer = connectedPeers.firstOrNull { it.deviceId == peerId }
    val savedPeer = uiState.savedPeers.firstOrNull { it.deviceId == peerId }
    val workspaces by viewModel.workspacesByPeerId.collectAsStateWithLifecycle()
    val workspace = workspaces[peerId] ?: viewModel.workspaceController.getWorkspace(peerId)
    val combinedNotifications = remember(workspace.mirroredNotifications, uiState.mirroredNotifications, peerId) {
        (workspace.mirroredNotifications + uiState.mirroredNotifications)
            .filter { !it.isRemoved && (it.sourceDeviceId.isBlank() || it.sourceDeviceId == peerId) }
            .distinctBy { it.notifKey }
            .sortedByDescending { it.timestamp }
    }
    val peerNotifications = combinedNotifications.filter { notif ->
        when (uiState.notificationFilterMode) {
            com.omni.syncbridge.data.NotificationFilterMode.ALL_APPS -> true
            com.omni.syncbridge.data.NotificationFilterMode.CHOOSE_APPS ->
                uiState.allowedNotificationPackages.isEmpty() ||
                    uiState.allowedNotificationPackages.contains(notif.packageName)
            com.omni.syncbridge.data.NotificationFilterMode.EXCLUDE_FROM_CHOSEN ->
                !uiState.hiddenNotificationPackages.contains(notif.packageName)
            com.omni.syncbridge.data.NotificationFilterMode.DISABLED -> false
        }
    }
    val peerTransfers = uiState.fileExplorer.transferRecords.filter {
        it.peerId == peerId || it.peerId.isBlank() || it.peerId == "remote"
    }
    val workspaceContext = LocalContext.current
    val walkieMicLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            runCatching { AudioCaptureForegroundService.startMicrophone(workspaceContext) }
            viewModel.toggleWalkieTalkieForPeer(peerId, hasMicPermission = true)
        }
    }

    DeviceWorkspaceScreen(
        peerId = peerId,
        peer = peer,
        savedPeer = savedPeer,
        isHubRole = uiState.isHubRole,
        topologyMode = uiState.topologyMode,
        health = uiState.transportHealth,
        hotspotState = uiState.transportHealth.hotspotWakeState,
        allowHotspotPasswordSharing = uiState.allowHotspotPasswordSharing,
        allowReceiverStudioBroadcast = uiState.allowReceiverStudioBroadcast,
        selectedSimSlotIndex = uiState.preferredOutgoingSimSlot,
        callState = uiState.callBridge,
        personalData = workspace.personalData,
        dismissedCommsCapabilityNotice = uiState.dismissedCommsCapabilityNotice,
        fileState = workspace.fileState.copy(
            transferRecords = peerTransfers,
            requireFileAcceptConfirmation = uiState.requireFileAcceptConfirmation
        ),
        peers = connectedPeers,
        exoPlayer = viewModel.getRemoteStreamExoPlayer(),
        playbackProgressFraction = uiState.audioEngine.playbackProgressFraction,
        mirroredNotifications = peerNotifications,
        hostFilterMode = uiState.notificationFilterMode,
        showBackButton = showBackButton,
        onBack = onBack,
        onDismissCommsNotice = { viewModel.dismissCommsCapabilityNotice() },
        onDialNumber = { num, simSlot -> viewModel.dialNumberForPeer(peerId, num, simSlot) },
        onSendSms = { addr, body, threadId, simSlot -> viewModel.sendSmsForPeer(peerId, addr, body, threadId, simSlot) },
        onSelectSmsThread = { threadId, addr -> viewModel.selectSmsThreadForPeer(peerId, threadId, addr) },
        onSyncContacts = { viewModel.syncContactsForPeer(peerId) },
        onSyncCallHistory = { viewModel.syncCallHistoryForPeer(peerId) },
        onSyncSmsThreads = { viewModel.syncSmsThreadsForPeer(peerId) },
        onLoadOlderCommsPage = { scope -> viewModel.loadOlderCommsPage(scope) },
        onCopyOtp = { viewModel.copyOtpToClipboard(it) },
        onMutateContact = { cmd -> viewModel.mutateContactForPeer(peerId, cmd) },
        onDeleteCallLog = { id -> viewModel.deleteCallLogForPeer(peerId, id) },
        onSelectSimSlotIndex = { viewModel.setPreferredOutgoingSimSlot(it) },
        onRefreshDirectory = { viewModel.openDirectoryForPeer(peerId, workspace.currentDirectoryPath) },
        onOpenDirectory = { path -> viewModel.openDirectoryForPeer(peerId, path) },
        onNavigateUp = {
            val parent = workspace.parentDirectoryPath
            if (!parent.isNullOrBlank()) {
                viewModel.openDirectoryForPeer(peerId, parent)
            }
        },
        onSelectBucketFilter = { filter -> viewModel.selectBucketFilterForPeer(peerId, filter) },
        onPlayStreamEntry = { viewModel.streamRemoteMedia(it) },
        onCloseStreamEntry = { viewModel.clearRemoteMediaStream() },
        onDownloadEntry = { entry -> viewModel.downloadEntryForPeer(peerId, entry) },
        onRequestUploadFile = onRequestUploadFile,
        onToggleRequireFileAcceptConfirmation = { viewModel.setRequireFileAcceptConfirmation(it) },
        onApproveIncomingTransfer = { viewModel.approveIncomingFileTransfer(it) },
        onCancelOrRemoveTransfer = { viewModel.cancelOrRemoveFileTransfer(it) },
        onClearCompletedTransfers = { viewModel.clearCompletedFileTransfers() },
        onTriggerTransportElevation = {
            val wokeViaBt = viewModel.wakeRemoteHotspotViaBluetooth(targetPeerKey = peerId)
            if (!wokeViaBt) {
                viewModel.requestHighBandwidthP2p()
            }
        },
        onCastEntryToStudio = onCastEntryToStudio,
        onDismissNotification = { notifKey ->
            viewModel.dismissMirroredNotification(notifKey, peerId)
        },
        onReplyNotification = { notifKey, replyText ->
            viewModel.replyMirroredNotification(notifKey, replyText, peerId)
        },
        onClearAllNotifications = {
            viewModel.clearMirroredNotificationsForPeer(peerId)
        },
        onConnectBluetooth = {
            viewModel.checkPermissionsOrRun(PreConnectScope.CONNECT_BLUETOOTH) {
                viewModel.connectSavedOrScannedPeer(peerId)
            }
        },
        onEscalateWifiDirect = { viewModel.escalateToWifiDirect() },
        onEscalateHotspot = { band -> viewModel.escalateToSystemHotspot(band, peerId) },
        onAskHostHotspotPassword = { viewModel.requestHotspotPasswordFromHost(peerId) },
        onToggleBtOnHotspot = { enabled -> viewModel.setBluetoothEnabledWhileOnHotspot(enabled, peerId) },
        onToggleRemoteBackpackMode = { enabled -> viewModel.toggleRemoteBackpackMode(peerId, enabled) },
        onSetAllowHotspotPasswordSharing = { allowed -> viewModel.setAllowHotspotPasswordSharing(allowed) },
        onSetAllowReceiverStudioBroadcast = { allowed -> viewModel.setAllowReceiverStudioBroadcast(allowed) },
        onMakeDefaultPeer = { viewModel.setDefaultSavedPeer(peerId) },
        onRenamePeer = { alias -> viewModel.renameSavedPeer(peerId, alias) },
        onDisconnectKeepSaved = { viewModel.disconnectPeerKeepSaved(peerId) },
        onRemovePeerPermanently = { viewModel.removeSavedPeer(peerId) },
        onSetTopologyMode = { mode -> viewModel.setTopologyMode(mode) },
        onOpenSettingsForNotifApps = onOpenSettingsForNotifApps,
        onCheckScopePermissions = { scope, action ->
            if (scope == PreConnectScope.FILES && !uiState.isHubRole) {
                action()
            } else {
                viewModel.checkPermissionsOrRun(scope, action)
            }
        },
        walkieTalkieState = uiState.walkieTalkie,
        onToggleWalkieTalkie = {
            val isStopping = uiState.walkieTalkie.isActive && uiState.walkieTalkie.activePeerId == peerId
            if (isStopping) {
                viewModel.toggleWalkieTalkieForPeer(peerId, hasMicPermission = true)
                if (!uiState.audioEngine.isCapturing && !uiState.audioEngine.isLiveMicCapturing) {
                    runCatching { AudioCaptureForegroundService.stop(workspaceContext) }
                }
            } else {
                val hasMicPerm = androidx.core.content.ContextCompat.checkSelfPermission(
                    workspaceContext,
                    Manifest.permission.RECORD_AUDIO
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                if (hasMicPerm) {
                    runCatching { AudioCaptureForegroundService.startMicrophone(workspaceContext) }
                    viewModel.toggleWalkieTalkieForPeer(peerId, hasMicPermission = true)
                } else {
                    walkieMicLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        },
        isPeerSecurityVerified = uiState.securityTrust.pinnedPeers[peerId]?.isManuallyVerified == true,
        onOpenSecurityVerification = { viewModel.openSecurityVerificationDialog(peerId) },
        onOpenRemoteScreenDialog = { viewModel.setRemoteHostDialogVisible(true) },
        onSendRemoteInputJson = { json -> viewModel.sendRemoteInputJsonForPeer(peerId, json) },
        onSendDtmf = { digit -> viewModel.sendCallDtmf(digit) },
        onRequestHostStorageAccess = { viewModel.requestHostStoragePermission(peerId) },
        showDeviceLatencyTelemetry = uiState.showDeviceLatencyTelemetry,
        networkTelemetry = uiState.networkTelemetry,
        activeSpeakingSmsMessageId = uiState.activeSpeakingSmsMessageId,
        onSpeakSmsMessage = { msgId, sender, body ->
            viewModel.toggleSpeakSmsMessage(msgId, sender, body)
        },
        onStopSpeakingSms = { viewModel.stopVoiceAnnouncement() },
        chatHubState = uiState.deviceChatHub,
        onSelectChatFilter = { filter -> viewModel.setDeviceChatFilter(filter) },
        onReadClipboardForChat = { viewModel.readClipboardForDeviceChat() },
        onCopyChatText = { text -> viewModel.copyDeviceChatText(text) },
        onSendChatText = { text -> viewModel.sendDeviceChatText(peerId, text) },
        onSendChatMediaUris = { uris ->
            val peerName = peer?.customAliasName?.takeIf { it.isNotBlank() }
                ?: savedPeer?.customName?.takeIf { it.isNotBlank() }
                ?: peer?.deviceName
                ?: "Device"
            viewModel.sendDeviceChatMediaUris(peerId, peerName, uris)
        },
        onStartChatVoiceRecording = { viewModel.startDeviceChatVoiceRecording(peerId) },
        onStopChatVoiceRecording = { sendToPeer ->
            val peerName = peer?.customAliasName?.takeIf { it.isNotBlank() }
                ?: savedPeer?.customName?.takeIf { it.isNotBlank() }
                ?: peer?.deviceName
                ?: "Device"
            viewModel.stopDeviceChatVoiceRecording(sendToPeer, peerName)
        },
        onPlayOrPauseChatAudio = { item -> viewModel.togglePlayDeviceChatAudio(item) },
        onSaveChatItemToDownloads = { item -> viewModel.saveDeviceChatItemToDownloads(item) },
        onOpenChatForwardSheet = { item -> viewModel.requestForwardDeviceChatItem(item) },
        onDeleteChatItem = { msgId -> viewModel.deleteDeviceChatItem(peerId, msgId) },
        onDismissChatStatusBanner = { viewModel.clearDeviceChatBanner() },
        onPulseConnectionNow = { viewModel.sendHeartbeatPulseAndRefreshStatus() },
        onSyncNotificationsNow = { viewModel.requestInstantNotificationSync(peerId) }
    )
}

@Composable
private fun EmptyWorkspaceDetailPane(
    onOpenQrPairing: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .testTag("empty_workspace_detail_pane"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 380.dp)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Hub,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(36.dp)
                )
                Text(
                    text = "Device Workspace",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Select a connected or saved device on the left, or pair one using QR.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Button(onClick = onOpenQrPairing) {
                    Icon(
                        imageVector = Icons.Default.QrCode2,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Pair via QR")
                }
            }
        }
    }
}
