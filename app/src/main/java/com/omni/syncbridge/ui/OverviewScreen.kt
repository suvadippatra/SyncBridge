package com.omni.syncbridge.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.TabletMac
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Earbuds
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.omni.syncbridge.BtConnectionStatus
import com.omni.syncbridge.ConnectionLifecycleState
import com.omni.syncbridge.DiscoveredBtDevice
import com.omni.syncbridge.HotspotBand
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.SavedPeerRecord
import com.omni.syncbridge.TopologyMode
import com.omni.syncbridge.TransportType
import com.omni.syncbridge.data.ActivityLogEntry
import com.omni.syncbridge.ui.components.RechartsConnectionDashboardCard
import java.util.Locale

private data class MergedPeerDevice(
    val deviceId: String,
    val displayName: String,
    val livePeer: PeerDeviceState?,
    val savedPeer: SavedPeerRecord?,
    val isDefault: Boolean
)

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun OverviewScreen(
    uiState: SyncBridgeUiState,
    connectedPeers: List<PeerDeviceState>,
    onTriggerPeerScan: () -> Unit,
    onTriggerWifiScan: () -> Unit = onTriggerPeerScan,
    onConnectBluetoothDevice: (String) -> Unit,
    onDisconnectBluetoothDevice: (String) -> Unit,
    onConnectLanPeer: (com.omni.syncbridge.DiscoveredLanPeer) -> Unit = {},
    onTriggerHotspotWake: () -> Unit = {},
    onSelectHotspotBand: (HotspotBand) -> Unit = {},
    onControlRemoteHotspot: (Boolean, HotspotBand) -> Unit = { _, _ -> },
    onToggleBackpackMode: () -> Unit = {},
    onDismissPreFlightBanner: () -> Unit,
    onOpenBatteryOptimizationSettings: () -> Unit,
    onOpenHotspotSettings: () -> Unit,
    onSetTopologyMode: (TopologyMode) -> Unit = {},
    onOpenQrPairing: () -> Unit = {},
    onOpenDeviceWorkspace: (String) -> Unit = {},
    onMakeDefaultPeer: (String) -> Unit = {},
    onRenamePeer: (String, String) -> Unit = { _, _ -> },
    onDisconnectPeerKeepSaved: (String) -> Unit = {},
    onRemoveSavedPeer: (String) -> Unit = {},
    onReconnectSavedPeer: (String) -> Unit = {},
    onInitiateBtPairing: (DiscoveredBtDevice) -> Unit = { onConnectBluetoothDevice(it.macAddress) },
    onInitiateLanPairing: (com.omni.syncbridge.DiscoveredLanPeer) -> Unit = { onConnectLanPeer(it) },
    onConnectWifiDirectPeer: (com.omni.syncbridge.WifiDirectPeerInfo) -> Unit = {},
    onAcceptPairing: () -> Unit = {},
    onDeclinePairing: () -> Unit = {},
    onOpenQrWithMode: (com.omni.syncbridge.QrTransportMode) -> Unit = { onOpenQrPairing() },
    activityLogEntries: List<ActivityLogEntry> = emptyList(),
    onClearActivityLog: () -> Unit = {},
    onStartAudioAccessoryScan: () -> Unit = {},
    onAddAudioAccessory: (com.omni.syncbridge.audioaccessory.BluetoothAudioCandidate) -> Unit = {},
    onOpenAudioAccessoryWorkspace: (String) -> Unit = {},
    onRemoveAudioAccessory: (String) -> Unit = {},
    onEnableQuickDropWebAndFtp: () -> Unit = {},
    onRefreshRemoteApps: () -> Unit = {},
    onLaunchRemoteApp: (com.omni.syncbridge.RemoteAppEntry) -> Unit = {},
    isBluetoothDiscoverable: Boolean = true,
    onRequestBtDiscoverable: () -> Unit = {},
    onSwitchPeerTransport: (peerId: String, transport: TransportType) -> Unit = { _, _ -> }
) {
    var showAddDeviceSheet by remember { mutableStateOf(false) }
    var showActivityLog by remember { mutableStateOf(false) }
    var sheetTargetDevice by remember { mutableStateOf<MergedPeerDevice?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var isRenamingInSheet by remember { mutableStateOf(false) }
    var dismissedNoteText by remember { mutableStateOf<String?>(null) }

    if (showActivityLog) {
        ActivityLogSubPage(
            entries = activityLogEntries,
            onClearAll = onClearActivityLog,
            onBack = { showActivityLog = false }
        )
        return
    }

    val mergedDevices = remember(connectedPeers, uiState.savedPeers, uiState.defaultPeerId) {
        val byId = LinkedHashMap<String, MergedPeerDevice>()
        connectedPeers.forEach { live ->
            val saved = uiState.savedPeers.firstOrNull { it.deviceId == live.deviceId }
            val isDefault = live.isDefaultPeer ||
                saved?.isDefault == true ||
                (uiState.defaultPeerId.isNotBlank() && uiState.defaultPeerId == live.deviceId)
            val display = live.customAliasName?.takeIf { it.isNotBlank() }
                ?: saved?.customName?.takeIf { it.isNotBlank() }
                ?: live.deviceName
            byId[live.deviceId] = MergedPeerDevice(
                deviceId = live.deviceId,
                displayName = display,
                livePeer = live,
                savedPeer = saved,
                isDefault = isDefault
            )
        }
        uiState.savedPeers.forEach { saved ->
            if (!byId.containsKey(saved.deviceId)) {
                val isDefault = saved.isDefault ||
                    (uiState.defaultPeerId.isNotBlank() && uiState.defaultPeerId == saved.deviceId)
                byId[saved.deviceId] = MergedPeerDevice(
                    deviceId = saved.deviceId,
                    displayName = saved.customName?.takeIf { it.isNotBlank() } ?: saved.deviceId,
                    livePeer = null,
                    savedPeer = saved,
                    isDefault = isDefault
                )
            }
        }
        byId.values.sortedWith(
            compareByDescending<MergedPeerDevice> { it.isDefault }
                .thenByDescending { it.livePeer != null }
                .thenBy { it.displayName.lowercase() }
        )
    }

    val connectedMergedDevices = remember(mergedDevices) {
        mergedDevices.filter { it.livePeer != null }
    }
    val savedOfflineDevices = remember(mergedDevices) {
        mergedDevices.filter { it.livePeer == null }
    }

    var prevConnectedMergedCount by remember { androidx.compose.runtime.mutableIntStateOf(connectedMergedDevices.size) }
    androidx.compose.runtime.LaunchedEffect(connectedMergedDevices.size) {
        if (showAddDeviceSheet && connectedMergedDevices.size > prevConnectedMergedCount) {
            showAddDeviceSheet = false
        }
        prevConnectedMergedCount = connectedMergedDevices.size
    }

    val isAnyConnecting = uiState.discoveredBtDevices.any { it.connectionStatus == BtConnectionStatus.CONNECTING }

    val effectiveLifecycleState = when {
        uiState.transportHealth.pendingPairingSession != null -> ConnectionLifecycleState.VERIFYING
        connectedPeers.isNotEmpty() -> ConnectionLifecycleState.CONNECTED
        isAnyConnecting || uiState.transportHealth.connectionLifecycleState == ConnectionLifecycleState.SEARCHING ->
            ConnectionLifecycleState.SEARCHING
        else -> ConnectionLifecycleState.IDLE
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
                .testTag("overview_screen_list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Clean Pixel-style Header Row with relocated "+ Add a Device" pill button + Active Verification Banner
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "My Devices",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Button(
                            onClick = { showAddDeviceSheet = !showAddDeviceSheet },
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            modifier = Modifier.testTag("add_a_device_cta_button")
                        ) {
                            Icon(
                                imageVector = if (showAddDeviceSheet) Icons.Default.Close else Icons.Default.Add,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (showAddDeviceSheet) "Close" else "Add a Device",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    ConnectionLifecycleStatusBanner(
                        lifecycleState = effectiveLifecycleState,
                        connectedCount = connectedPeers.size,
                        pendingPairing = uiState.transportHealth.pendingPairingSession
                    )

                    AnimatedVisibility(
                        visible = showAddDeviceSheet,
                        enter = expandVertically(
                            expandFrom = Alignment.Top,
                            animationSpec = tween(durationMillis = 260)
                        ) + fadeIn(animationSpec = tween(durationMillis = 220)),
                        exit = shrinkVertically(
                            shrinkTowards = Alignment.Top,
                            animationSpec = tween(durationMillis = 200)
                        ) + fadeOut()
                    ) {
                        val connectedDeviceIdSet = remember(connectedMergedDevices) {
                            connectedMergedDevices.map { it.deviceId.lowercase() }.toSet()
                        }
                        val connectedMacSet = remember(connectedMergedDevices) {
                            connectedMergedDevices.mapNotNull { dev ->
                                dev.savedPeer?.btMac?.takeIf { m -> m.isNotBlank() }?.uppercase()
                            }.toSet()
                        }
                        AddDeviceGuidedSheet(
                            topologyMode = uiState.topologyMode,
                            lifecycleState = effectiveLifecycleState,
                            connectedCount = connectedPeers.size,
                            pendingPairing = uiState.transportHealth.pendingPairingSession,
                            discoveredBtDevices = uiState.discoveredBtDevices.filterNot { bt ->
                                connectedMacSet.contains(bt.macAddress.uppercase()) ||
                                    (bt.peerDeviceId.isNotBlank() && connectedDeviceIdSet.contains(bt.peerDeviceId.lowercase()))
                            },
                            discoveredLanPeers = uiState.discoveredLanPeers.filterNot { lan ->
                                connectedDeviceIdSet.contains(lan.deviceId.lowercase())
                            },
                            discoveredWifiDirectPeers = uiState.discoveredWifiDirectPeers.filterNot { p2p ->
                                p2p.peerDeviceId.isNotBlank() && connectedDeviceIdSet.contains(p2p.peerDeviceId.lowercase())
                            },
                            onSelectTopologyMode = { mode -> onSetTopologyMode(mode) },
                            onStartBluetoothScan = { onTriggerPeerScan() },
                            onStartWifiScan = { onTriggerWifiScan() },
                            connectingPeerId = uiState.isConnectingPeerId,
                            onConnectBtPeer = { btDev -> onInitiateBtPairing(btDev) },
                            onConnectLanPeer = { lanPeer -> onInitiateLanPairing(lanPeer) },
                            onConnectWifiDirectPeer = { p2pPeer -> onConnectWifiDirectPeer(p2pPeer) },
                            onOpenQrModal = { qrMode ->
                                showAddDeviceSheet = false
                                onOpenQrWithMode(qrMode)
                            },
                            onDismiss = { showAddDeviceSheet = false },
                            detectedAudioCandidates = uiState.audioAccessoryHub.detectedCandidates,
                            isAudioScanning = uiState.audioAccessoryHub.isScanning,
                            onStartAudioScan = onStartAudioAccessoryScan,
                            onAddAudioAccessory = { candidate ->
                                onAddAudioAccessory(candidate)
                                onOpenAudioAccessoryWorkspace(candidate.macAddress)
                            },
                            connectionStatusNote = uiState.transportHealth.lastWatchdogNote,
                            isBluetoothDiscoverable = isBluetoothDiscoverable,
                            onRequestBtDiscoverable = onRequestBtDiscoverable
                        )
                    }

                    val health = uiState.transportHealth
                    if (!showAddDeviceSheet) {
                        val note = health.lastWatchdogNote
                        val lowerNote = note.lowercase()
                        val isFailureNote = connectedPeers.isEmpty() && (
                            lowerNote.contains("failed") ||
                                lowerNote.contains("not found") ||
                                lowerNote.contains("not visible") ||
                                lowerNote.contains("timed out") ||
                                lowerNote.contains("no address")
                            )
                        val isActiveProgress = uiState.isConnectingPeerId != null
                        if ((isActiveProgress || isFailureNote) && dismissedNoteText != note) {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = if (isFailureNote) {
                                    MaterialTheme.colorScheme.errorContainer
                                } else {
                                    MaterialTheme.colorScheme.secondaryContainer
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("overview_live_connection_status_pill")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (!isFailureNote) {
                                        androidx.compose.material3.CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer
                                        )
                                    }
                                    Text(
                                        text = note.ifBlank { "Connecting to peer..." },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isFailureNote) {
                                            MaterialTheme.colorScheme.onErrorContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        },
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = { dismissedNoteText = note },
                                        modifier = Modifier.size(26.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Dismiss connection notice",
                                            tint = if (isFailureNote) {
                                                MaterialTheme.colorScheme.onErrorContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSecondaryContainer
                                            },
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    val showHealOrQueue = health.isAutoHealing || health.pendingWakeCommandCount > 0
                    val showActivityLogButton = uiState.hasConnectedInSession
                    if (showHealOrQueue || showActivityLogButton) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (showHealOrQueue) {
                                val pillLabel = buildString {
                                    if (health.isAutoHealing) {
                                        append(health.autoHealReason.ifBlank { "Auto-Heal Active" })
                                    }
                                    if (health.pendingWakeCommandCount > 0) {
                                        if (isNotEmpty()) append(" · ")
                                        append("Queue Active (${health.pendingWakeCommandCount})")
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                    modifier = Modifier
                                        .weight(1f, fill = false)
                                        .testTag("auto_heal_queue_status_pill")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Autorenew,
                                            contentDescription = "Background Auto-Heal Status",
                                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Text(
                                            text = pillLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            } else {
                                Spacer(modifier = Modifier.width(4.dp))
                            }

                            if (showActivityLogButton) {
                                FilledTonalButton(
                                    onClick = { showActivityLog = true },
                                    shape = RoundedCornerShape(999.dp),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                    modifier = Modifier.testTag("open_activity_log_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.History,
                                        contentDescription = "Activity Log",
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (activityLogEntries.isEmpty()) "Activity Log" else "Activity Log (${activityLogEntries.size})",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Session Throughput & Latency card: NEVER shown when disconnected; respects Settings toggle
            if (connectedMergedDevices.isNotEmpty() && uiState.showDeviceLatencyTelemetry) {
                item {
                    RechartsConnectionDashboardCard(
                        telemetry = uiState.networkTelemetry,
                        compactMode = false,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Section 1: Connected Devices (Emerges from top to bottom ONLY when at least 1 device is connected)
            item {
                AnimatedVisibility(
                    visible = connectedMergedDevices.isNotEmpty(),
                    enter = expandVertically(
                        expandFrom = Alignment.Top,
                        animationSpec = tween(durationMillis = 280)
                    ) + fadeIn(animationSpec = tween(durationMillis = 240)),
                    exit = shrinkVertically(
                        shrinkTowards = Alignment.Top,
                        animationSpec = tween(durationMillis = 200)
                    ) + fadeOut()
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Connected Devices",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    text = "${connectedMergedDevices.size} Active",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier
                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                        .testTag("connected_limit_badge")
                                )
                            }
                        }

                        connectedMergedDevices.forEach { item ->
                            MergedPeerDeviceCard(
                                item = item,
                                topologyMode = uiState.topologyMode,
                                onTapOpenWorkspace = {
                                    onOpenDeviceWorkspace(item.deviceId)
                                },
                                onLongPressManage = {
                                    renameDraft = item.displayName
                                    isRenamingInSheet = false
                                    sheetTargetDevice = item
                                }
                            )
                        }
                    }
                }
            }

            // Section 2: Saved Devices (Unified list gathering saved mobile/tablet peers and neckband/audio accessories)
            item {
                val savedAccessories = uiState.audioAccessoryHub.savedAccessories
                AnimatedVisibility(
                    visible = savedOfflineDevices.isNotEmpty() || savedAccessories.isNotEmpty(),
                    enter = expandVertically(
                        expandFrom = Alignment.Top,
                        animationSpec = tween(durationMillis = 280)
                    ) + fadeIn(animationSpec = tween(durationMillis = 240)),
                    exit = shrinkVertically(
                        shrinkTowards = Alignment.Top,
                        animationSpec = tween(durationMillis = 200)
                    ) + fadeOut()
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Saved Devices",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )

                        savedOfflineDevices.forEach { item ->
                            MergedPeerDeviceCard(
                                item = item,
                                topologyMode = uiState.topologyMode,
                                onTapOpenWorkspace = {
                                    onOpenDeviceWorkspace(item.deviceId)
                                },
                                onLongPressManage = {
                                    renameDraft = item.displayName
                                    isRenamingInSheet = false
                                    sheetTargetDevice = item
                                },
                                onReconnectSavedPeer = {
                                    val btMac = item.savedPeer?.btMac.orEmpty()
                                    if (btMac.isNotBlank()) {
                                        onConnectBluetoothDevice(btMac)
                                    } else {
                                        onReconnectSavedPeer(item.deviceId)
                                    }
                                }
                            )
                        }

                        savedAccessories.forEach { saved ->
                            val live = uiState.audioAccessoryHub.liveStatesByMac[saved.macAddress.uppercase()]
                            BluetoothAudioAccessoryCard(
                                saved = saved,
                                liveState = live,
                                onOpen = { onOpenAudioAccessoryWorkspace(saved.macAddress) },
                                onRemove = { onRemoveAudioAccessory(saved.macAddress) }
                            )
                        }
                    }
                }
            }

            // Pixel-Native Multi-Device Switcher Pill Strip (when 2+ connected or saved devices exist)
            if (mergedDevices.size >= 2) {
                item {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("multi_device_switcher_strip")
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Quick Switch Device",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                mergedDevices.forEach { dev ->
                                    val isOnline = dev.livePeer != null
                                    val isPrimary = dev.isDefault
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = when {
                                            isPrimary && isOnline -> MaterialTheme.colorScheme.primary
                                            isOnline -> MaterialTheme.colorScheme.secondaryContainer
                                            else -> MaterialTheme.colorScheme.surfaceContainerHigh
                                        },
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .combinedClickable(
                                                onClick = {
                                                    onMakeDefaultPeer(dev.deviceId)
                                                    onOpenDeviceWorkspace(dev.deviceId)
                                                },
                                                onLongClick = { onMakeDefaultPeer(dev.deviceId) }
                                            )
                                            .testTag("device_switch_pill_${dev.deviceId}")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                imageVector = if (dev.livePeer?.isTablet == true) Icons.Default.TabletMac else Icons.Default.PhoneAndroid,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                                tint = if (isPrimary && isOnline) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                                            )
                                            val battText = dev.livePeer?.batteryPct?.takeIf { it > 0 }?.let { " · $it%" }.orEmpty()
                                            Text(
                                                text = "${dev.displayName}$battText",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (isPrimary && isOnline) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Connectionless Quick Drop (Web Portal + FTP — No App Required)
            item {
                val webDropUrl = uiState.fileExplorer.webDropUrl
                val ftpState = uiState.clipboardQuickShare.ftpServerState
                val hasActiveSharedFiles = uiState.clipboardQuickShare.hostedQuickShareItems.isNotEmpty()
                val isDropReady = (hasActiveSharedFiles && !webDropUrl.isNullOrBlank()) || ftpState.isRunning
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("connectionless_quick_drop_card")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Wifi,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = "Quick Drop",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            FilledTonalButton(
                                onClick = {
                                    onEnableQuickDropWebAndFtp()
                                    onTriggerHotspotWake()
                                },
                                shape = RoundedCornerShape(999.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("quick_drop_open_button")
                            ) {
                                Text(
                                    text = if (isDropReady) "Share / QR" else "Select Files",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        if (isDropReady) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (hasActiveSharedFiles && !webDropUrl.isNullOrBlank()) {
                                        Text(
                                            text = "Web Browser Drop: $webDropUrl",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (ftpState.isRunning && ftpState.ftpUrl.isNotBlank()) {
                                        Text(
                                            text = "FTP Explorer: ${ftpState.ftpUrl}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Minimalist Empty State when neither Connected, Saved, nor Bluetooth Audio devices exist
            if (connectedMergedDevices.isEmpty() && savedOfflineDevices.isEmpty() && uiState.audioAccessoryHub.savedAccessories.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 22.dp, horizontal = 18.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "No paired devices yet",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }

    val pendingPairingSession = uiState.transportHealth.pendingPairingSession
    if (pendingPairingSession != null) {
        PairingVerificationDialog(
            session = pendingPairingSession,
            onAccept = onAcceptPairing,
            onDecline = onDeclinePairing
        )
    }

    val activeSheetDevice = sheetTargetDevice
    if (activeSheetDevice != null) {
        Dialog(
            onDismissRequest = { sheetTargetDevice = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                shape = RoundedCornerShape(28.dp),
                tonalElevation = 0.dp,
                shadowElevation = 4.dp,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .padding(16.dp)
                    .fillMaxWidth()
                    .widthIn(max = 440.dp)
                    .testTag("device_manage_sheet")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeSheetDevice.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (activeSheetDevice.livePeer != null) {
                                    val transportLabel = when (activeSheetDevice.livePeer.activeTransport) {
                                        TransportType.BLUETOOTH_RFCOMM -> "Bluetooth"
                                        TransportType.BLE_GATT -> "Bluetooth LE"
                                        TransportType.WIFI_DIRECT -> "Wi-Fi Direct"
                                        TransportType.HOTSPOT_AP -> "Wi-Fi Hotspot"
                                        TransportType.LAN_MDNS -> "Wi-Fi LAN"
                                        TransportType.NONE -> "Connecting"
                                    }
                                    "Connected · $transportLabel"
                                } else {
                                    "Saved Offline"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(
                            onClick = { sheetTargetDevice = null },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close Device Menu"
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    if (isRenamingInSheet) {
                        OutlinedTextField(
                            value = renameDraft,
                            onValueChange = { renameDraft = it },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            label = { Text("Device Name") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("sheet_rename_input")
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { isRenamingInSheet = false },
                                shape = RoundedCornerShape(999.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Cancel", maxLines = 1, softWrap = false)
                            }
                            Button(
                                onClick = {
                                    val clean = renameDraft.trim()
                                    if (clean.isNotEmpty()) {
                                        onRenamePeer(activeSheetDevice.deviceId, clean)
                                        sheetTargetDevice = null
                                    }
                                },
                                enabled = renameDraft.isNotBlank(),
                                shape = RoundedCornerShape(999.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("sheet_rename_save")
                            ) {
                                Text("Save", maxLines = 1, softWrap = false)
                            }
                        }
                    } else {
                        Button(
                            onClick = {
                                val targetId = activeSheetDevice.deviceId
                                sheetTargetDevice = null
                                onOpenDeviceWorkspace(targetId)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("sheet_open_workspace"),
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Open Device Page & Chat Hub", maxLines = 1, softWrap = false)
                        }

                        FilledTonalButton(
                            onClick = {
                                onMakeDefaultPeer(if (activeSheetDevice.isDefault) "" else activeSheetDevice.deviceId)
                                sheetTargetDevice = null
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("sheet_make_default"),
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Icon(Icons.Default.Star, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (activeSheetDevice.isDefault) "Clear Default" else "Set as Default Device",
                                maxLines = 1,
                                softWrap = false
                            )
                        }

                        FilledTonalButton(
                            onClick = {
                                renameDraft = activeSheetDevice.displayName
                                isRenamingInSheet = true
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("sheet_rename_device"),
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Rename Device", maxLines = 1, softWrap = false)
                        }

                        if (activeSheetDevice.livePeer != null) {
                            val currentTransport = activeSheetDevice.livePeer.activeTransport
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("sheet_switch_transport_group")
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "Switch Transport Link",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        val transportOptions = listOf(
                                            TransportType.BLUETOOTH_RFCOMM to "Bluetooth",
                                            TransportType.WIFI_DIRECT to "Wi-Fi Direct",
                                            TransportType.HOTSPOT_AP to "Hotspot"
                                        )
                                        transportOptions.forEach { (transport, label) ->
                                            val isSelected = currentTransport == transport
                                            FilledTonalButton(
                                                onClick = {
                                                    onSwitchPeerTransport(activeSheetDevice.deviceId, transport)
                                                    sheetTargetDevice = null
                                                },
                                                shape = RoundedCornerShape(999.dp),
                                                colors = if (isSelected) {
                                                    ButtonDefaults.filledTonalButtonColors(
                                                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                                                    )
                                                } else {
                                                    ButtonDefaults.filledTonalButtonColors(
                                                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                                        contentColor = MaterialTheme.colorScheme.onSurface
                                                    )
                                                },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(40.dp)
                                                    .testTag("sheet_transport_${transport.name.lowercase()}")
                                            ) {
                                                Text(
                                                    text = label,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            OutlinedButton(
                                onClick = {
                                    onDisconnectPeerKeepSaved(activeSheetDevice.deviceId)
                                    sheetTargetDevice = null
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("sheet_disconnect_keep_saved"),
                                shape = RoundedCornerShape(999.dp)
                            ) {
                                Icon(Icons.Default.LinkOff, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Disconnect (Keep in Saved)", maxLines = 1, softWrap = false)
                            }
                        } else {
                            FilledTonalButton(
                                onClick = {
                                    onReconnectSavedPeer(activeSheetDevice.deviceId)
                                    sheetTargetDevice = null
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("sheet_reconnect_saved"),
                                shape = RoundedCornerShape(999.dp)
                            ) {
                                Icon(Icons.Default.Autorenew, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Reconnect Now", maxLines = 1, softWrap = false)
                            }
                        }

                        Button(
                            onClick = {
                                onRemoveSavedPeer(activeSheetDevice.deviceId)
                                sheetTargetDevice = null
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("sheet_remove_device"),
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Remove Permanently", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun MergedPeerDeviceCard(
    item: MergedPeerDevice,
    topologyMode: TopologyMode = TopologyMode.SIMULTANEOUS,
    onTapOpenWorkspace: () -> Unit,
    onLongPressManage: () -> Unit,
    onReconnectSavedPeer: () -> Unit = {}
) {
    val live = item.livePeer
    val isConnected = live != null
    val isTablet = live?.isTablet == true
    val roleHint = (live?.topologyMode ?: item.savedPeer?.topologyMode)?.label
    val statusRoleText = buildString {
        append(if (isConnected) "Connected" else "Saved Offline")
        if (!roleHint.isNullOrBlank()) {
            append(" · ")
            append(roleHint)
        }
    }

    // Flat 100% opaque Google Pixel tonal Surface (eliminates Day Mode inner shadow rectangles!)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .combinedClickable(
                onClick = onTapOpenWorkspace,
                onLongClick = onLongPressManage
            )
            .testTag("peer_card_${item.deviceId}"),
        shape = RoundedCornerShape(24.dp),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        color = if (isConnected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Row 1: Form-factor icon + Full-width device name + Overflow menu
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (isConnected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isTablet) Icons.Default.TabletMac else Icons.Default.PhoneAndroid,
                            contentDescription = if (isTablet) "Tablet" else "Phone",
                            tint = if (isConnected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Text(
                    text = item.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                IconButton(
                    onClick = onLongPressManage,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("peer_menu_${item.deviceId}")
                ) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "Manage Device"
                    )
                }
            }

            // Row 2: Role & status pill + Optional DEFAULT badge + Single-line Connect/Open action
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        modifier = Modifier.weight(1f, fill = false),
                        shape = RoundedCornerShape(999.dp),
                        color = if (isConnected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = if (live?.activeTransport == TransportType.BLUETOOTH_RFCOMM) {
                                    Icons.Default.BluetoothConnected
                                } else {
                                    Icons.Default.Wifi
                                },
                                contentDescription = null,
                                modifier = Modifier.size(13.dp),
                                tint = if (isConnected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            Text(
                                text = statusRoleText,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isConnected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (item.isDefault && topologyMode != TopologyMode.SIMULTANEOUS) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primary
                        ) {
                            Text(
                                text = "DEFAULT",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimary,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                if (!isConnected) {
                    FilledTonalButton(
                        onClick = onReconnectSavedPeer,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.testTag("reconnect_saved_peer_${item.deviceId}")
                    ) {
                        Text(
                            text = "Connect",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                } else {
                    Button(
                        onClick = onTapOpenWorkspace,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.testTag("open_connected_peer_${item.deviceId}")
                    ) {
                        Text(
                            text = "Open",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            if (live != null && live.hasLiveTelemetry) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TelemetryChip(
                        icon = Icons.Default.BatteryChargingFull,
                        text = "Battery ${live.batteryPct}%"
                    )
                    TelemetryChip(
                        icon = Icons.Default.Thermostat,
                        text = String.format(Locale.US, "%.1f°C", live.tempCelsius)
                    )
                    val isBtOnlyLink = live.activeTransport == TransportType.BLUETOOTH_RFCOMM ||
                        live.activeTransport == TransportType.BLE_GATT
                    if (isBtOnlyLink) {
                        TelemetryChip(
                            icon = Icons.Default.BluetoothConnected,
                            text = "BT ${live.btSignalPercent}%"
                        )
                    } else {
                        TelemetryChip(
                            icon = Icons.Default.Wifi,
                            text = "Wi-Fi ${live.wifiSignalPercent}%"
                        )
                    }
                    val cellTypePrefix = live.cellularNetworkType.ifBlank { "SIM" }
                    TelemetryChip(
                        icon = Icons.Default.SignalCellularAlt,
                        text = if (live.hasSimCard) "$cellTypePrefix ${live.cellularSignalBars}/4" else "No SIM"
                    )
                }
            }
        }
    }
}

@Composable
private fun TelemetryChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BluetoothAudioAccessoryCard(
    saved: com.omni.syncbridge.audioaccessory.SavedAudioAccessory,
    liveState: com.omni.syncbridge.audioaccessory.AudioAccessoryLiveState?,
    onOpen: () -> Unit,
    onRemove: () -> Unit
) {
    val isConnected = liveState?.connectionState == com.omni.syncbridge.audioaccessory.AudioAccessoryConnectionState.CONNECTED
    val batteryLabel = if (!isConnected) null else when (val b = liveState?.battery) {
        is com.omni.syncbridge.audioaccessory.BatteryTelemetry.SingleUnit -> "${b.levelPercent}%"
        is com.omni.syncbridge.audioaccessory.BatteryTelemetry.TriUnit ->
            listOfNotNull(
                b.leftPercent?.let { "L $it%" },
                b.rightPercent?.let { "R $it%" },
                b.casePercent?.let { "C $it%" }
            ).joinToString(" · ").ifBlank { null }
        else -> null
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .combinedClickable(
                onClick = onOpen,
                onLongClick = onRemove
            )
            .testTag("audio_accessory_card_${saved.macAddress}"),
        shape = RoundedCornerShape(24.dp),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        color = if (isConnected) {
            MaterialTheme.colorScheme.tertiaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = if (isConnected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.size(42.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (saved.formFactor == com.omni.syncbridge.audioaccessory.AudioFormFactor.TWS_EARBUDS) {
                            Icons.Default.Earbuds
                        } else {
                            Icons.Default.Headphones
                        },
                        contentDescription = saved.formFactor.label,
                        tint = if (isConnected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = saved.effectiveName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isConnected) "Connected" else "Disconnected",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (batteryLabel != null) {
                        Text(
                            text = "· $batteryLabel",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            FilledTonalButton(
                onClick = onOpen,
                shape = RoundedCornerShape(999.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = Modifier
                    .height(44.dp)
                    .testTag("open_audio_accessory_${saved.macAddress}")
            ) {
                Text(if (isConnected) "Control" else "Offline", maxLines = 1, softWrap = false)
            }
        }
    }
}
