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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import com.omni.syncbridge.*
import com.omni.syncbridge.data.NotificationFilterMode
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
    isExpanded: Boolean = false,
    health: TransportHealthState,
    hotspotState: HotspotWakeState,
    allowHotspotPasswordSharing: Boolean,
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
    onRefreshDirectory: () -> Unit,
    onOpenDirectory: (String) -> Unit,
    onNavigateUp: () -> Unit,
    onPlayStreamEntry: (RemoteFileEntry) -> Unit,
    onCloseStreamEntry: () -> Unit,
    onDownloadEntry: (RemoteFileEntry) -> Unit,
    onRequestUploadFile: () -> Unit,
    onTriggerTransportElevation: () -> Unit,
    onCastEntryToStudio: (RemoteFileEntry) -> Unit,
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
    onMakeDefaultPeer: () -> Unit = {},
    onRenamePeer: (String) -> Unit = {},
    onDisconnectKeepSaved: () -> Unit = {},
    onRemovePeerPermanently: () -> Unit = {},
    onOpenSettingsForNotifApps: () -> Unit,
    onCheckScopePermissions: (PreConnectScope, () -> Unit) -> Unit = { _, action -> action() }
) {
    // 0 = Notifications, 1 = Calls, 2 = SMS, 3 = Files
    var selectedSubTab by remember { mutableIntStateOf(0) }
    var showDeviceSettings by remember { mutableStateOf(false) }

    val hasSimCard = peer?.hasSimCard ?: true
    val displayName = peer?.customAliasName?.takeIf { it.isNotBlank() }
        ?: savedPeer?.customName?.takeIf { it.isNotBlank() }
        ?: peer?.deviceName
        ?: "Companion Device"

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
        topBar = {
            PersistentDeviceTopHeader(
                displayName = displayName,
                peer = peer,
                hasSimCard = hasSimCard,
                showBackButton = showBackButton || showDeviceSettings,
                showDeviceSettings = showDeviceSettings,
                onBackClick = {
                    if (showDeviceSettings) {
                        showDeviceSettings = false
                    } else {
                        onBack()
                    }
                },
                onToggleSettingsClick = { showDeviceSettings = !showDeviceSettings }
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

                    NavigationBarItem(
                        selected = selectedSubTab == 1,
                        onClick = {
                            if (hasSimCard) {
                                onCheckScopePermissions(PreConnectScope.CALLS) {
                                    selectedSubTab = 1
                                }
                            }
                        },
                        enabled = hasSimCard,
                        icon = { Icon(Icons.Default.Phone, contentDescription = "Calls") },
                        label = {
                            Text(
                                if (hasSimCard) "Calls" else "Calls (No SIM)",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier
                            .alpha(if (hasSimCard) 1f else 0.38f)
                            .testTag("workspace_tab_calls")
                    )

                    NavigationBarItem(
                        selected = selectedSubTab == 2,
                        onClick = {
                            if (hasSimCard) {
                                onCheckScopePermissions(PreConnectScope.SMS) {
                                    selectedSubTab = 2
                                }
                            }
                        },
                        enabled = hasSimCard,
                        icon = { Icon(Icons.Default.Sms, contentDescription = "SMS") },
                        label = {
                            Text(
                                if (hasSimCard) "SMS" else "SMS (No SIM)",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier
                            .alpha(if (hasSimCard) 1f else 0.38f)
                            .testTag("workspace_tab_sms")
                    )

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
                    health = health,
                    hotspotState = hotspotState,
                    allowHotspotPasswordSharing = allowHotspotPasswordSharing,
                    onConnectBluetooth = onConnectBluetooth,
                    onEscalateWifiDirect = onEscalateWifiDirect,
                    onEscalateHotspot = onEscalateHotspot,
                    onAskHostHotspotPassword = onAskHostHotspotPassword,
                    onToggleBtOnHotspot = onToggleBtOnHotspot,
                    onToggleRemoteBackpackMode = onToggleRemoteBackpackMode,
                    onSetAllowHotspotPasswordSharing = onSetAllowHotspotPasswordSharing,
                    onMakeDefaultPeer = onMakeDefaultPeer,
                    onRenamePeer = onRenamePeer,
                    onDisconnectKeepSaved = onDisconnectKeepSaved,
                    onRemovePeerPermanently = onRemovePeerPermanently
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
                        onCopyOtp = onCopyOtp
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
                        onCastEntryToStudio = onCastEntryToStudio
                    )
                }
            }
        }
    }
}

@Composable
private fun PersistentDeviceTopHeader(
    displayName: String,
    peer: PeerDeviceState?,
    hasSimCard: Boolean,
    showBackButton: Boolean,
    showDeviceSettings: Boolean,
    onBackClick: () -> Unit,
    onToggleSettingsClick: () -> Unit
) {
    val wifiPct = peer?.wifiSignalPercent ?: 0
    val cellBars = peer?.cellularSignalBars ?: 0
    val btPct = peer?.btSignalPercent ?: 0
    val batteryPct = peer?.batteryPct ?: 100
    val tempStr = String.format(Locale.US, "%.1f°C", peer?.tempCelsius ?: 29.5f)

    Surface(
        tonalElevation = 3.dp,
        shadowElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("workspace_persistent_header")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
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
                        overflow = TextOverflow.Ellipsis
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

                Spacer(modifier = Modifier.height(3.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TelemetryBadge("Wi-Fi $wifiPct%")
                    if (hasSimCard) {
                        TelemetryBadge("Cell ${cellBars}/4")
                    } else {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.testTag("no_sim_device_badge")
                        ) {
                            Text(
                                text = "No SIM in this device",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    TelemetryBadge("BT $btPct%")
                    TelemetryBadge("$batteryPct%")
                    TelemetryBadge(tempStr)
                }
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
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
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

        // Bottom Summary Bar (X Notifications · Clear All)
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

@Composable
private fun PerDeviceSettingsPage(
    displayName: String,
    peer: PeerDeviceState?,
    savedPeer: SavedPeerRecord?,
    isHubRole: Boolean,
    health: TransportHealthState,
    hotspotState: HotspotWakeState,
    allowHotspotPasswordSharing: Boolean,
    onConnectBluetooth: () -> Unit,
    onEscalateWifiDirect: () -> Unit,
    onEscalateHotspot: (HotspotBand) -> Unit,
    onAskHostHotspotPassword: () -> Unit,
    onToggleBtOnHotspot: (Boolean) -> Unit,
    onToggleRemoteBackpackMode: (Boolean) -> Unit,
    onSetAllowHotspotPasswordSharing: (Boolean) -> Unit,
    onMakeDefaultPeer: () -> Unit,
    onRenamePeer: (String) -> Unit,
    onDisconnectKeepSaved: () -> Unit,
    onRemovePeerPermanently: () -> Unit
) {
    var btEnabledWhileWifi by remember(health.isBluetoothPausedOnHotspot) {
        mutableStateOf(!health.isBluetoothPausedOnHotspot)
    }
    var remoteBackpackLocked by remember(peer?.isBackpackMode) { mutableStateOf(peer?.isBackpackMode == true) }
    var renameText by remember(displayName) { mutableStateOf(displayName) }
    var showRenameInput by remember { mutableStateOf(false) }

    val activeTransport = peer?.activeTransport ?: TransportType.BLUETOOTH_RFCOMM
    val isWifiOrHotspotConnected = activeTransport == TransportType.WIFI_DIRECT ||
        activeTransport == TransportType.HOTSPOT_AP ||
        activeTransport == TransportType.LAN_MDNS ||
        hotspotState.isClientBoundToRemoteHotspot ||
        health.tcpConnectedCount > 0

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
        // 1. Connection Transport Toggles
        ElevatedCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Connection Transport Toggles",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Active Link: ${activeTransport.name}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = activeTransport == TransportType.BLUETOOTH_RFCOMM,
                        onClick = onConnectBluetooth,
                        label = { Text("Bluetooth RFCOMM") },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("tier_bt_button")
                    )
                    FilterChip(
                        selected = activeTransport == TransportType.WIFI_DIRECT,
                        onClick = onEscalateWifiDirect,
                        label = { Text("Wi-Fi Direct (Fast P2P)") },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("tier_wifidirect_button")
                    )
                }

                Button(
                    onClick = { onEscalateHotspot(HotspotBand.BAND_5GHZ) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tier_hotspot_button")
                ) {
                    Icon(Icons.Default.WifiTethering, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Wi-Fi / Hotspot")
                }

                // 2. Bluetooth Power Toggle while on Hotspot/Wi-Fi
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Keep Bluetooth Radio ON",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (isWifiOrHotspotConnected) {
                                "Turn OFF to save battery while Hotspot/Wi-Fi keeps SyncBridge connected"
                            } else {
                                "Connect via Wi-Fi Direct or Hotspot first before turning Bluetooth OFF"
                            },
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
                        enabled = isWifiOrHotspotConnected || !btEnabledWhileWifi,
                        modifier = Modifier.testTag("toggle_bt_while_hotspot")
                    )
                }
            }
        }

        // 3. Remote Internet Hotspot Control
        ElevatedCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Remote Internet Hotspot Control",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Button(
                    onClick = { onEscalateHotspot(HotspotBand.BAND_5GHZ) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("turn_on_host_hotspot_button")
                ) {
                    Icon(Icons.Default.WifiTethering, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Turn On Host System Hotspot")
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

        // 4. Backpack Mode Toggle for This Device
        ElevatedCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Backpack Silent Lock on This Device",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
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

        // 5. Device Management Actions
        ElevatedCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Device Management Actions",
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
                        Text(if (peer?.isDefaultPeer == true) "Default Device" else "Make Default Device")
                    }

                    OutlinedButton(
                        onClick = { showRenameInput = !showRenameInput },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("device_action_rename")
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Rename Device")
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
                    Text("Disconnect (Keep Saved in Memory)")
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
