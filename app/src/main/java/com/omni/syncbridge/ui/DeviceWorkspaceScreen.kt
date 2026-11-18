package com.omni.syncbridge.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import com.omni.syncbridge.*
import com.omni.syncbridge.data.NotificationFilterMode
import com.omni.syncbridge.ui.comms.CommsWorkspaceMode
import com.omni.syncbridge.ui.onboarding.PreConnectScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DeviceWorkspaceScreen(
    peerId: String,
    peer: PeerDeviceState?,
    savedPeer: SavedPeerRecord?,
    isHubRole: Boolean,
    topologyMode: TopologyMode = TopologyMode.SIMULTANEOUS,
    isExpanded: Boolean = false,
    health: TransportHealthState,
    hotspotState: HotspotWakeState,
    allowHotspotPasswordSharing: Boolean,
    allowReceiverStudioBroadcast: Boolean = false,
    selectedSimSlotIndex: Int = -1,
    callState: CallBridgeState,
    personalData: PersonalDataUiState,
    dismissedCommsCapabilityNotice: Boolean,
    fileState: FileExplorerUiState,
    peers: List<PeerDeviceState>,
    exoPlayer: ExoPlayer?,
    playbackProgressFraction: Float,
    mirroredNotifications: List<ControlPacket.MirroredNotificationPacket>,
    hostFilterMode: NotificationFilterMode,
    showBackButton: Boolean = true,
    onBack: () -> Unit,
    onDismissCommsNotice: () -> Unit,
    onDialNumber: (String) -> Unit,
    onSendSms: (String, String, Long?) -> Unit,
    onSelectSmsThread: (Long, String?) -> Unit,
    onSyncContacts: () -> Unit,
    onSyncCallHistory: () -> Unit,
    onSyncSmsThreads: () -> Unit,
    onLoadOlderCommsPage: (DataSyncScope) -> Unit,
    onCopyOtp: (String) -> Unit,
    onSelectSimSlotIndex: (Int) -> Unit = {},
    onRefreshDirectory: () -> Unit,
    onOpenDirectory: (String) -> Unit,
    onNavigateUp: () -> Unit,
    onPlayStreamEntry: (RemoteFileEntry) -> Unit,
    onCloseStreamEntry: () -> Unit,
    onDownloadEntry: (RemoteFileEntry) -> Unit,
    onRequestUploadFile: () -> Unit,
    onTriggerTransportElevation: () -> Unit,
    onCastEntryToStudio: (RemoteFileEntry) -> Unit,
    onToggleRequireFileAcceptConfirmation: (Boolean) -> Unit = {},
    onApproveIncomingTransfer: (String) -> Unit = {},
    onCancelOrRemoveTransfer: (String) -> Unit = {},
    onClearCompletedTransfers: () -> Unit = {},
    onDismissNotification: (String) -> Unit,
    onReplyNotification: (String, String) -> Unit,
    onClearAllNotifications: () -> Unit = {},
    onConnectBluetooth: () -> Unit,
    onEscalateWifiDirect: () -> Unit,
    onEscalateHotspot: (HotspotBand) -> Unit,
    onAskHostHotspotPassword: () -> Unit,
    onToggleBtOnHotspot: (Boolean) -> Unit,
    onToggleRemoteBackpackMode: (Boolean) -> Unit,
    onSetAllowHotspotPasswordSharing: (Boolean) -> Unit,
    onSetAllowReceiverStudioBroadcast: (Boolean) -> Unit = {},
    onMakeDefaultPeer: () -> Unit = {},
    onRenamePeer: (String) -> Unit = {},
    onDisconnectKeepSaved: () -> Unit = {},
    onRemovePeerPermanently: () -> Unit = {},
    onSetTopologyMode: (TopologyMode) -> Unit = {},
    onOpenSettingsForNotifApps: () -> Unit,
    onCheckScopePermissions: (PreConnectScope, () -> Unit) -> Unit = { _, action -> action() },
    walkieTalkieState: com.omni.syncbridge.audio.WalkieTalkieUiState = com.omni.syncbridge.audio.WalkieTalkieUiState(),
    onToggleWalkieTalkie: () -> Unit = {}
) {
    // 0 = Notifications, 1 = Calls, 2 = SMS, 3 = Files
    var selectedSubTab by remember { mutableIntStateOf(0) }
    var showDeviceSettings by remember { mutableStateOf(false) }

    val hasSimCard = peer?.hasSimCard ?: savedPeer?.hasSimCard ?: true
    val peerSdkVersion = peer?.capabilities?.androidSdkVersion
        ?: savedPeer?.androidSdkVersion
        ?: 26
    val simSlotLabels = peer?.capabilities?.simSlotLabels?.ifEmpty { savedPeer?.simSlotLabels.orEmpty() }.orEmpty()
    val displayName = peer?.customAliasName?.takeIf { it.isNotBlank() }
        ?: savedPeer?.customName?.takeIf { it.isNotBlank() }
        ?: peer?.deviceName
        ?: "Companion Device"

    // Answer 2 (Smart Detect): When hasSimCard == false, completely hide Calls & SMS tabs!
    LaunchedEffect(hasSimCard) {
        if (!hasSimCard && (selectedSubTab == 1 || selectedSubTab == 2)) {
            selectedSubTab = 0
        }
    }

    if (showBackButton || showDeviceSettings) {
        BackHandler {
            if (showDeviceSettings) {
                showDeviceSettings = false
            } else {
                onBack()
            }
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .testTag("device_workspace_screen"),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            PersistentDeviceTopHeader(
                displayName = displayName,
                peer = peer,
                savedPeer = savedPeer,
                hasSimCard = hasSimCard,
                peerSdkVersion = peerSdkVersion,
                isHotspotActive = hotspotState.isActive || hotspotState.isClientBoundToRemoteHotspot || peer?.isHotspotOrProxySharingActive == true || peer?.activeTransport == TransportType.HOTSPOT_AP,
                showBackButton = showBackButton || showDeviceSettings,
                showDeviceSettings = showDeviceSettings,
                onBackClick = {
                    if (showDeviceSettings) {
                        showDeviceSettings = false
                    } else {
                        onBack()
                    }
                },
                onQuickToggleHotspot = { onEscalateHotspot(hotspotState.activeBand) },
                onToggleSettingsClick = { showDeviceSettings = !showDeviceSettings },
                peerId = peerId,
                walkieTalkieState = walkieTalkieState,
                onToggleWalkieTalkie = onToggleWalkieTalkie
            )
        },
        bottomBar = {
            if (!showDeviceSettings) {
                NavigationBar(
                    modifier = Modifier.testTag("workspace_subtab_bar"),
                    tonalElevation = 4.dp
                ) {
                    NavigationBarItem(
                        selected = selectedSubTab == 0,
                        onClick = { selectedSubTab = 0 },
                        icon = {
                            BadgedBox(
                                badge = {
                                    if (mirroredNotifications.isNotEmpty()) {
                                        Badge { Text("${mirroredNotifications.size}") }
                                    }
                                }
                            ) {
                                Icon(Icons.Default.Notifications, contentDescription = "Notifications")
                            }
                        },
                        label = { Text("Notifications", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.testTag("workspace_tab_notifs")
                    )

                    // Smart Detect (Answer 2): Hide Calls & SMS tabs completely when peer has no SIM card!
                    if (hasSimCard) {
                        NavigationBarItem(
                            selected = selectedSubTab == 1,
                            onClick = {
                                onCheckScopePermissions(PreConnectScope.CALLS) {
                                    selectedSubTab = 1
                                }
                            },
                            icon = { Icon(Icons.Default.Phone, contentDescription = "Calls") },
                            label = {
                                Text("Calls", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            modifier = Modifier.testTag("workspace_tab_calls")
                        )

                        NavigationBarItem(
                            selected = selectedSubTab == 2,
                            onClick = {
                                onCheckScopePermissions(PreConnectScope.SMS) {
                                    selectedSubTab = 2
                                }
                            },
                            icon = { Icon(Icons.Default.Sms, contentDescription = "SMS") },
                            label = {
                                Text("SMS & OTP", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            modifier = Modifier.testTag("workspace_tab_sms")
                        )
                    }

                    NavigationBarItem(
                        selected = selectedSubTab == 3,
                        onClick = {
                            onCheckScopePermissions(PreConnectScope.FILES) {
                                selectedSubTab = 3
                            }
                        },
                        icon = { Icon(Icons.Default.Folder, contentDescription = "Files") },
                        label = { Text("Files", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.testTag("workspace_tab_files")
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (showDeviceSettings) {
                PerDeviceSettingsPage(
                    displayName = displayName,
                    peer = peer,
                    savedPeer = savedPeer,
                    isHubRole = isHubRole,
                    topologyMode = topologyMode,
                    peerSdkVersion = peerSdkVersion,
                    health = health,
                    hotspotState = hotspotState,
                    allowHotspotPasswordSharing = allowHotspotPasswordSharing,
                    allowReceiverStudioBroadcast = allowReceiverStudioBroadcast,
                    onConnectBluetooth = onConnectBluetooth,
                    onEscalateWifiDirect = onEscalateWifiDirect,
                    onEscalateHotspot = onEscalateHotspot,
                    onAskHostHotspotPassword = onAskHostHotspotPassword,
                    onToggleBtOnHotspot = onToggleBtOnHotspot,
                    onToggleRemoteBackpackMode = onToggleRemoteBackpackMode,
                    onSetAllowHotspotPasswordSharing = onSetAllowHotspotPasswordSharing,
                    onSetAllowReceiverStudioBroadcast = onSetAllowReceiverStudioBroadcast,
                    onMakeDefaultPeer = onMakeDefaultPeer,
                    onRenamePeer = onRenamePeer,
                    onDisconnectKeepSaved = onDisconnectKeepSaved,
                    onRemovePeerPermanently = onRemovePeerPermanently,
                    onSetTopologyMode = onSetTopologyMode
                )
            } else {
                when (selectedSubTab) {
                    0 -> GatheredDeviceNotificationsView(
                        notifications = mirroredNotifications,
                        hostFilterMode = hostFilterMode,
                        onDismiss = onDismissNotification,
                        onReply = onReplyNotification,
                        onClearAll = onClearAllNotifications,
                        onOpenSettingsForNotifApps = onOpenSettingsForNotifApps
                    )
                    1 -> CommsHubScreen(
                        callState = callState,
                        personalData = personalData,
                        peerName = displayName,
                        isExpanded = isExpanded,
                        workspaceMode = CommsWorkspaceMode.CALLS_ONLY,
                        dismissedCapabilityNotice = dismissedCommsCapabilityNotice,
                        onDismissCapabilityNotice = onDismissCommsNotice,
                        onDialNumber = onDialNumber,
                        onSendSms = onSendSms,
                        onSelectSmsThread = onSelectSmsThread,
                        onSyncContacts = onSyncContacts,
                        onSyncCallHistory = onSyncCallHistory,
                        onSyncSmsThreads = onSyncSmsThreads,
                        onLoadOlderPage = onLoadOlderCommsPage,
                        onCopyOtp = onCopyOtp,
                        simSlotLabels = simSlotLabels,
                        selectedSimSlotIndex = selectedSimSlotIndex,
                        onSelectSimSlotIndex = onSelectSimSlotIndex,
                        onSwitchToSmsTab = {
                            if (hasSimCard) selectedSubTab = 2
                        }
                    )
                    2 -> CommsHubScreen(
                        callState = callState,
                        personalData = personalData,
                        peerName = displayName,
                        isExpanded = isExpanded,
                        workspaceMode = CommsWorkspaceMode.SMS_ONLY,
                        dismissedCapabilityNotice = dismissedCommsCapabilityNotice,
                        onDismissCapabilityNotice = onDismissCommsNotice,
                        onDialNumber = onDialNumber,
                        onSendSms = onSendSms,
                        onSelectSmsThread = onSelectSmsThread,
                        onSyncContacts = onSyncContacts,
                        onSyncCallHistory = onSyncCallHistory,
                        onSyncSmsThreads = onSyncSmsThreads,
                        onLoadOlderPage = onLoadOlderCommsPage,
                        onCopyOtp = onCopyOtp,
                        simSlotLabels = simSlotLabels,
                        selectedSimSlotIndex = selectedSimSlotIndex,
                        onSelectSimSlotIndex = onSelectSimSlotIndex
                    )
                    3 -> FileExplorerScreen(
                        fileState = fileState,
                        peers = if (peer != null) listOf(peer) else peers,
                        isExpanded = isExpanded,
                        exoPlayer = exoPlayer,
                        playbackProgressFraction = playbackProgressFraction,
                        onRefreshDirectory = onRefreshDirectory,
                        onOpenDirectory = onOpenDirectory,
                        onNavigateUp = onNavigateUp,
                        onPlayStreamEntry = onPlayStreamEntry,
                        onCloseStreamEntry = onCloseStreamEntry,
                        onDownloadEntry = onDownloadEntry,
                        onRequestUploadFile = onRequestUploadFile,
                        onTriggerTransportElevation = onTriggerTransportElevation,
                        onGoToDevicesTab = onBack,
                        onCastEntryToStudio = onCastEntryToStudio,
                        onToggleRequireFileAcceptConfirmation = onToggleRequireFileAcceptConfirmation,
                        onApproveIncomingTransfer = onApproveIncomingTransfer,
                        onCancelOrRemoveTransfer = onCancelOrRemoveTransfer,
                        onClearCompletedTransfers = onClearCompletedTransfers
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersistentDeviceTopHeader(
    displayName: String,
    peer: PeerDeviceState?,
    savedPeer: SavedPeerRecord? = null,
    hasSimCard: Boolean,
    peerSdkVersion: Int,
    isHotspotActive: Boolean = false,
    showBackButton: Boolean,
    showDeviceSettings: Boolean,
    onBackClick: () -> Unit,
    onQuickToggleHotspot: () -> Unit = {},
    onToggleSettingsClick: () -> Unit,
    peerId: String = "",
    walkieTalkieState: com.omni.syncbridge.audio.WalkieTalkieUiState = com.omni.syncbridge.audio.WalkieTalkieUiState(),
    onToggleWalkieTalkie: () -> Unit = {}
) {
    val isWalkieActiveHere = walkieTalkieState.isActive &&
        (walkieTalkieState.activePeerId.isNullOrBlank() || walkieTalkieState.activePeerId == peerId)
    val isPeerTalkingHere = walkieTalkieState.isPeerTransmitting &&
        (walkieTalkieState.activePeerId.isNullOrBlank() || walkieTalkieState.activePeerId == peerId)
    val activeTransport = peer?.activeTransport ?: TransportType.NONE
    val wifiPct = peer?.wifiSignalPercent ?: 0
    val cellBars = peer?.cellularSignalBars ?: 0
    val btPct = peer?.btSignalPercent ?: 0
    val batteryPct = peer?.batteryPct ?: 100
    val isLegacyAndroid8Or9 = peerSdkVersion in 24..28
    val peerRole = peer?.topologyMode ?: savedPeer?.topologyMode ?: if (hasSimCard) TopologyMode.HOST else TopologyMode.RECEIVER
    val peerRoleLabel = if (peerRole == TopologyMode.RECEIVER) "Receiver" else "Host"

    Surface(
        tonalElevation = 3.dp,
        shadowElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("workspace_persistent_header")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                if (showBackButton) {
                    IconButton(
                        onClick = onBackClick,
                        modifier = Modifier.testTag("workspace_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back to Devices"
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(8.dp))
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (showDeviceSettings) "$displayName · Settings" else displayName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (peer?.isDefaultPeer == true) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = "Default",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    // Responsive FlowRow so tablet split-pane and phone headers never clip!
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        TelemetryBadge(peerRoleLabel)

                        val linkLabel = when (activeTransport) {
                            TransportType.WIFI_DIRECT -> "Wi-Fi Direct"
                            TransportType.HOTSPOT_AP -> "Hotspot AP"
                            TransportType.LAN_MDNS -> "Wi-Fi $wifiPct%"
                            TransportType.BLUETOOTH_RFCOMM -> "BT $btPct%"
                            else -> "Saved Offline"
                        }
                        TelemetryBadge(linkLabel)

                        if (hasSimCard) {
                            TelemetryBadge("SIM ${cellBars}/4")
                        } else {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier.testTag("no_sim_device_badge")
                            ) {
                                Text(
                                    text = "Wi-Fi Only",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }

                        TelemetryBadge("🔋 $batteryPct%")
                        if (peer != null && peer.tempCelsius > 0f) {
                            TelemetryBadge(String.format(Locale.US, "🌡 %.0f°C", peer.tempCelsius))
                        }

                        if (isLegacyAndroid8Or9) {
                            TelemetryBadge("Android ${if (peerSdkVersion <= 27) "8" else "9"}")
                        }
                    }
                }

                IconButton(
                    onClick = onToggleWalkieTalkie,
                    modifier = Modifier.testTag("walkie_talkie_toggle_button")
                ) {
                    Icon(
                        imageVector = if (isWalkieActiveHere) Icons.Default.Mic else Icons.Default.RecordVoiceOver,
                        contentDescription = if (isWalkieActiveHere) "Stop Walkie-Talkie" else "Start Walkie-Talkie",
                        tint = when {
                            isWalkieActiveHere -> MaterialTheme.colorScheme.primary
                            isPeerTalkingHere -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }

                IconButton(
                    onClick = onQuickToggleHotspot,
                    modifier = Modifier.testTag("workspace_top_bar_hotspot_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.WifiTethering,
                        contentDescription = "Remote Hotspot & Internet Share",
                        tint = if (isHotspotActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                IconButton(
                    onClick = onToggleSettingsClick,
                    modifier = Modifier.testTag("workspace_device_settings_button")
                ) {
                    Icon(
                        imageVector = if (showDeviceSettings) Icons.Default.Close else Icons.Default.Settings,
                        contentDescription = "Device Settings",
                        tint = if (showDeviceSettings) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            AnimatedVisibility(visible = isWalkieActiveHere || isPeerTalkingHere || !walkieTalkieState.lastError.isNullOrBlank()) {
                val mins = walkieTalkieState.elapsedSeconds / 60L
                val secs = walkieTalkieState.elapsedSeconds % 60L
                val timerStr = String.format(Locale.US, "%02d:%02d", mins, secs)
                val bannerText = when {
                    !walkieTalkieState.lastError.isNullOrBlank() && !isWalkieActiveHere -> walkieTalkieState.lastError
                    isWalkieActiveHere && isPeerTalkingHere -> "Duplex Voice · ${walkieTalkieState.transportLabel} · $timerStr"
                    isWalkieActiveHere -> "Walkie-Talkie Live · ${walkieTalkieState.transportLabel} · $timerStr"
                    else -> "Peer Talking · ${walkieTalkieState.transportLabel} · $timerStr"
                }
                Surface(
                    color = if (isWalkieActiveHere) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.tertiaryContainer
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("walkie_talkie_status_banner"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.RecordVoiceOver,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = bannerText,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        FilledTonalButton(
                            onClick = onToggleWalkieTalkie,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                            modifier = Modifier
                                .heightIn(min = 36.dp)
                                .testTag("walkie_talkie_banner_action_button")
                        ) {
                            Text(
                                text = if (isWalkieActiveHere) "End" else "Talk Back",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryBadge(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun GatheredDeviceNotificationsView(
    notifications: List<ControlPacket.MirroredNotificationPacket>,
    hostFilterMode: NotificationFilterMode,
    onDismiss: (String) -> Unit,
    onReply: (String, String) -> Unit,
    onClearAll: () -> Unit,
    onOpenSettingsForNotifApps: () -> Unit
) {
    var replyingKey by remember { mutableStateOf<String?>(null) }
    var replyDraft by remember { mutableStateOf("") }
    val timeFormatter = remember { SimpleDateFormat("hh:mm a", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("workspace_notifications_view")
    ) {
        if (notifications.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.NotificationsNone,
                        contentDescription = null,
                        modifier = Modifier.size(48.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "No mirrored notifications from this device",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Host Filter Mode: ${hostFilterMode.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = onOpenSettingsForNotifApps,
                        modifier = Modifier.testTag("configure_host_notif_apps_button")
                    ) {
                        Text("Configure App Filter")
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(notifications, key = { it.notifKey }) { notif ->
                    val formattedTime = remember(notif.timestamp) {
                        timeFormatter.format(Date(notif.timestamp))
                    }
                    ElevatedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("mirrored_notif_${notif.notifKey}"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Text(
                                            text = notif.appName,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                    Text(
                                        text = formattedTime,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (notif.canReply) {
                                        FilledTonalButton(
                                            onClick = {
                                                replyingKey = if (replyingKey == notif.notifKey) null else notif.notifKey
                                                replyDraft = ""
                                            },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            modifier = Modifier
                                                .height(34.dp)
                                                .testTag("notif_reply_toggle_${notif.notifKey}")
                                        ) {
                                            Text("Reply", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = { onDismiss(notif.notifKey) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier
                                            .height(34.dp)
                                            .testTag("notif_dismiss_${notif.notifKey}")
                                    ) {
                                        Text("Dismiss", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = notif.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            if (notif.text.isNotBlank()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = notif.text,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            AnimatedVisibility(visible = replyingKey == notif.notifKey) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = replyDraft,
                                        onValueChange = { replyDraft = it },
                                        placeholder = { Text("Write inline reply...") },
                                        singleLine = true,
                                        shape = RoundedCornerShape(20.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("notif_reply_input_${notif.notifKey}")
                                    )
                                    FilledIconButton(
                                        onClick = {
                                            if (replyDraft.isNotBlank()) {
                                                onReply(notif.notifKey, replyDraft.trim())
                                                replyDraft = ""
                                                replyingKey = null
                                            }
                                        },
                                        modifier = Modifier.testTag("notif_reply_send_${notif.notifKey}")
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send Reply")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Surface(
            tonalElevation = 4.dp,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("notifications_summary_bar")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${notifications.size} Notifications",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(
                    onClick = onClearAll,
                    enabled = notifications.isNotEmpty(),
                    modifier = Modifier.testTag("clear_all_notifications_button")
                ) {
                    Icon(Icons.Default.ClearAll, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Clear All")
                }
            }
        }
    }
}

/**
 * Rearranged into 4 logical workflow cards:
 * 1. Connection Speed & Link Mode (Bluetooth / Wi-Fi Direct / Hotspot AP + Keep BT Standby Awake)
 * 2. Remote Hotspot & Internet Sharing (1-Tap Toggle + Band Popup gated by 5GHz support + Auto-Password)
 * 3. Per-Device OS Compatibility & Studio Permission (Android 8 vs 10+ feature gating + Host Studio permission)
 * 4. Device Identity & Saved Memory (Default / Rename / Disconnect Keep Saved / Remove)
 */
@Composable
private fun PerDeviceSettingsPage(
    displayName: String,
    peer: PeerDeviceState?,
    savedPeer: SavedPeerRecord?,
    isHubRole: Boolean,
    topologyMode: TopologyMode,
    peerSdkVersion: Int,
    health: TransportHealthState,
    hotspotState: HotspotWakeState,
    allowHotspotPasswordSharing: Boolean,
    allowReceiverStudioBroadcast: Boolean,
    onConnectBluetooth: () -> Unit,
    onEscalateWifiDirect: () -> Unit,
    onEscalateHotspot: (HotspotBand) -> Unit,
    onAskHostHotspotPassword: () -> Unit,
    onToggleBtOnHotspot: (Boolean) -> Unit,
    onToggleRemoteBackpackMode: (Boolean) -> Unit,
    onSetAllowHotspotPasswordSharing: (Boolean) -> Unit,
    onSetAllowReceiverStudioBroadcast: (Boolean) -> Unit,
    onMakeDefaultPeer: () -> Unit,
    onRenamePeer: (String) -> Unit,
    onDisconnectKeepSaved: () -> Unit,
    onRemovePeerPermanently: () -> Unit,
    onSetTopologyMode: (TopologyMode) -> Unit = {}
) {
    var btEnabledWhileWifi by remember(health.isBluetoothPausedOnHotspot) {
        mutableStateOf(!health.isBluetoothPausedOnHotspot)
    }
    var remoteBackpackLocked by remember(peer?.isBackpackMode) { mutableStateOf(peer?.isBackpackMode == true) }
    var renameText by remember(displayName) { mutableStateOf(displayName) }
    var showRenameInput by remember { mutableStateOf(false) }

    val activeTransport = peer?.activeTransport ?: TransportType.BLUETOOTH_RFCOMM
    val supports5Ghz = peer?.capabilities?.supports5Ghz ?: true
    val isAndroid8Or9 = peerSdkVersion in 24..28
    val peerRole = peer?.topologyMode ?: savedPeer?.topologyMode ?: if (peer?.hasSimCard != false) TopologyMode.HOST else TopologyMode.RECEIVER
    val peerRoleText = if (peerRole == TopologyMode.RECEIVER) "Receiver (Companion)" else "Host (Shares SIM & Files)"
    val localEffectiveRole = if (topologyMode == TopologyMode.SIMULTANEOUS) {
        if (isHubRole) TopologyMode.HOST else TopologyMode.RECEIVER
    } else {
        topologyMode
    }

    val missingSavedPassword = savedPeer?.savedHotspotPassword.isNullOrBlank() ||
        hotspotState.needsHotspotPasswordFromHost

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
            .testTag("per_device_settings_screen"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Card 1: Connection Speed, Role & Link Mode (With Keep-BT-Standby Switch Integrated!)
        ElevatedCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "1. Connection Speed, Role & Link Mode",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Active Link: ${activeTransport.name} · Connected Device Role: $peerRoleText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )

                Text(
                    text = "This Device Role Configuration",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = localEffectiveRole == TopologyMode.HOST,
                        onClick = { onSetTopologyMode(TopologyMode.HOST) },
                        label = { Text("Host (SIM & Files)", maxLines = 1) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("workspace_role_host_chip")
                    )
                    FilterChip(
                        selected = localEffectiveRole == TopologyMode.RECEIVER,
                        onClick = { onSetTopologyMode(TopologyMode.RECEIVER) },
                        label = { Text("Receiver (Companion)", maxLines = 1) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("workspace_role_receiver_chip")
                    )
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = activeTransport == TransportType.BLUETOOTH_RFCOMM,
                        onClick = onConnectBluetooth,
                        label = { Text("Bluetooth", maxLines = 1) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("tier_bt_button")
                    )
                    FilterChip(
                        selected = activeTransport == TransportType.WIFI_DIRECT,
                        onClick = onEscalateWifiDirect,
                        label = { Text("Wi-Fi Direct", maxLines = 1) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("tier_wifidirect_button")
                    )
                    FilterChip(
                        selected = activeTransport == TransportType.HOTSPOT_AP,
                        onClick = {
                            onEscalateHotspot(if (supports5Ghz) HotspotBand.BAND_5GHZ else HotspotBand.BAND_2_4GHZ)
                        },
                        label = { Text("Hotspot AP", maxLines = 1) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("tier_hotspot_button")
                    )
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Keep Bluetooth Standby Link Active on Wi-Fi",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Instant fallback if Wi-Fi Direct or Hotspot disconnects",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = btEnabledWhileWifi,
                        onCheckedChange = { enabled ->
                            btEnabledWhileWifi = enabled
                            onToggleBtOnHotspot(enabled)
                        },
                        modifier = Modifier.testTag("toggle_bt_on_hotspot")
                    )
                }
            }
        }

        // Card 2: Remote Hotspot & Internet Sharing
        ElevatedCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            var bandMenuExpanded by remember { mutableStateOf(false) }
            var chosenBand by remember(hotspotState.activeBand, supports5Ghz) {
                mutableStateOf(if (!supports5Ghz) HotspotBand.BAND_2_4GHZ else hotspotState.activeBand)
            }
            val availableBands = remember(supports5Ghz) {
                if (supports5Ghz) HotspotBand.entries else listOf(HotspotBand.BAND_2_4GHZ)
            }

            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "2. Remote Hotspot & Internet Sharing",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Wakes hotspot and activates SyncBridge Internet Proxy (:45458) so this device shares mobile data or Wi-Fi.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Only show band selector if the peer supports 5 GHz (Per-device capability gating!)
                if (supports5Ghz) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Hotspot Frequency Band",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Box {
                            FilledTonalButton(
                                onClick = { bandMenuExpanded = true },
                                shape = RoundedCornerShape(999.dp),
                                modifier = Modifier.testTag("hotspot_band_popup_button")
                            ) {
                                Text(chosenBand.label, fontWeight = FontWeight.Bold)
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(Icons.Default.ArrowDropDown, contentDescription = null)
                            }
                            DropdownMenu(
                                expanded = bandMenuExpanded,
                                onDismissRequest = { bandMenuExpanded = false }
                            ) {
                                availableBands.forEach { band ->
                                    DropdownMenuItem(
                                        text = { Text(band.label) },
                                        onClick = {
                                            chosenBand = band
                                            bandMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        text = "Band auto-locked to 2.4 GHz for compatibility with this device's Wi-Fi radio.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Button(
                    onClick = { onEscalateHotspot(chosenBand) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("turn_on_host_hotspot_button")
                ) {
                    Icon(Icons.Default.WifiTethering, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Turn On Remote Hotspot & Share Internet")
                }

                if (missingSavedPassword) {
                    FilledTonalButton(
                        onClick = onAskHostHotspotPassword,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ask_hotspot_password_button")
                    ) {
                        Icon(Icons.Default.Key, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Ask Host for Hotspot Password & Auto-Connect")
                    }
                }

                if (isHubRole) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Allow Hotspot Password Sharing with Connected Devices",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Switch(
                            checked = allowHotspotPasswordSharing,
                            onCheckedChange = onSetAllowHotspotPasswordSharing,
                            modifier = Modifier.testTag("workspace_allow_hotspot_pwd_switch")
                        )
                    }
                }
            }
        }

        // Card 3: Per-Device OS Compatibility & Feature Controls (Android 8 vs Android 10+ Gating + Answer 1 Studio Control)
        ElevatedCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "3. OS Compatibility & Feature Controls",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (isAndroid8Or9) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = if (isAndroid8Or9) "Android 8/9 Mode" else "Android 10+ Full",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (isAndroid8Or9) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                Text(
                    text = if (isAndroid8Or9) {
                        "Non-root Android 8/9 mode active for $displayName: Silent Wi-Fi auto-join, Notification Call Answer/Hangup, Live Mic, File Server & receiving Studio streams are all supported. (System Audio capture from this device is hidden because Android 8/9 requires Android 10+)."
                    } else {
                        "All Android 10+ features (including System Audio Capture, Fast QR Wi-Fi Direct, Calls, SMS/OTP, and File Streaming) are supported for this connection."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Answer 1: Host tracks whether Secondary Receiver devices are allowed to start broadcasts in Studio
                if (topologyMode == TopologyMode.HOST || isHubRole) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Allow Receiver Devices to Start Studio Broadcasts",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "When OFF, Receiver devices stay in Listener-Only speaker mode",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = allowReceiverStudioBroadcast,
                            onCheckedChange = onSetAllowReceiverStudioBroadcast,
                            modifier = Modifier.testTag("toggle_allow_receiver_studio_broadcast")
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Backpack Silent Lock on This Device",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Silences ringtones and locks touchscreen with OLED wake guard",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = remoteBackpackLocked,
                        onCheckedChange = { enabled ->
                            remoteBackpackLocked = enabled
                            onToggleRemoteBackpackMode(enabled)
                        },
                        modifier = Modifier.testTag("toggle_remote_backpack_mode")
                    )
                }
            }
        }

        // Card 4: Device Identity & Saved Memory Actions
        ElevatedCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "4. Device Identity & Memory Actions",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onMakeDefaultPeer,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("device_action_make_default")
                    ) {
                        Icon(Icons.Default.Star, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (peer?.isDefaultPeer == true) "Default Device" else "Make Default")
                    }

                    OutlinedButton(
                        onClick = { showRenameInput = !showRenameInput },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("device_action_rename")
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Rename")
                    }
                }

                AnimatedVisibility(visible = showRenameInput) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = renameText,
                            onValueChange = { renameText = it },
                            label = { Text("Device Alias") },
                            singleLine = true,
                            shape = RoundedCornerShape(20.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("device_rename_input")
                        )
                        Button(
                            onClick = {
                                if (renameText.isNotBlank()) {
                                    onRenamePeer(renameText.trim())
                                    showRenameInput = false
                                }
                            },
                            modifier = Modifier.testTag("device_rename_save_button")
                        ) {
                            Text("Save")
                        }
                    }
                }

                OutlinedButton(
                    onClick = onDisconnectKeepSaved,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("device_action_disconnect_keep_saved")
                ) {
                    Icon(Icons.Default.LinkOff, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Disconnect (Keep Saved for Offline Queue)")
                }

                Button(
                    onClick = onRemovePeerPermanently,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("device_action_remove_permanently")
                ) {
                    Icon(Icons.Default.DeleteForever, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Remove Device Permanently")
                }
            }
        }
    }
}
