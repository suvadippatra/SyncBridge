package com.omni.syncbridge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backpack
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.SavedPeerRecord
import com.omni.syncbridge.TransportType
import com.omni.syncbridge.ui.components.RechartsConnectionDashboardCard
import com.omni.syncbridge.ui.components.ResizableSplitPane
import java.util.Locale

/**
 * Microsoft "Link to Windows" / Phone Link inspired Tablet & Desktop Shell.
 *
 * - **Left Resizable Sidebar (`ResizableSplitPane`, default 28%, min 21%, max 46%)**:
 *   1. Connected / Default Phone Card (Device name, online dot, Battery %, Temperature, Active Transport badge, SIM slots)
 *   2. Instant Connect & Transport Bar:
 *      - Bluetooth Connect / Auto-Reconnect
 *      - Standalone Wi-Fi Direct Connect (`onInitiateStandaloneWifiDirect`)
 *      - Wake Remote Hotspot (`onWakeRemoteHotspot`)
 *      - Pair via QR (`onOpenQrPairing`)
 *   3. Quick Device Controls Grid (Audio Stream, Quick Share, Sync Clipboard, Backpack Guard)
 *   4. Saved & Discovered Peers List (1-tap bidirectional reconnect from either side)
 *   5. Optional Live Latency & Throughput Telemetry Card (when enabled & connected)
 *
 * - **Right Workspace Pane**:
 *   1. Clean Horizontal Top Workspace Tabs (`Devices`, `Messages & Calls`, `Files`, `Audio & Screen Studio`, `Settings`)
 *   2. Full-height active workspace content (which itself uses `ResizableSplitPane` for inner master-detail views)
 */
@Composable
fun LinkToWindowsTabletShell(
    uiState: SyncBridgeUiState,
    connectedPeers: List<PeerDeviceState>,
    visibleTabs: List<PrimaryTab>,
    currentTab: PrimaryTab,
    onSelectTab: (PrimaryTab) -> Unit,
    onSelectPeerWorkspace: (String) -> Unit,
    onReconnectSavedPeer: (String) -> Unit,
    onMakeDefaultPeer: (String) -> Unit,
    onStartBluetoothScan: () -> Unit,
    onInitiateStandaloneWifiDirect: () -> Unit,
    onWakeRemoteHotspot: () -> Unit,
    onOpenQrPairing: () -> Unit,
    onOpenQuickShare: () -> Unit,
    onSyncClipboardNow: () -> Unit,
    onOpenBackpackSheet: () -> Unit,
    onRefreshDataSync: () -> Unit,
    modifier: Modifier = Modifier,
    workspaceContent: @Composable () -> Unit
) {
    val activePeer = remember(connectedPeers, uiState.selectedWorkspacePeerId, uiState.defaultPeerId) {
        connectedPeers.firstOrNull { it.deviceId == uiState.selectedWorkspacePeerId }
            ?: connectedPeers.firstOrNull { it.deviceId == uiState.defaultPeerId || it.isDefaultPeer }
            ?: connectedPeers.firstOrNull()
    }
    val savedDefaultPeer = remember(uiState.savedPeers, uiState.defaultPeerId) {
        uiState.savedPeers.firstOrNull { it.isDefault || it.deviceId == uiState.defaultPeerId }
            ?: uiState.savedPeers.firstOrNull()
    }
    val activeTransport = activePeer?.activeTransport ?: uiState.localNode.activeTransport

    var isLeftSidebarCollapsed by androidx.compose.runtime.saveable.rememberSaveable {
        androidx.compose.runtime.mutableStateOf(false)
    }

    val leftPanelComposable: @Composable () -> Unit = {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .fillMaxSize()
                .testTag("link_to_windows_left_device_panel")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 1. Phone Link Style Device Status Card
                LinkToWindowsDeviceHeaderCard(
                    activePeer = activePeer,
                    savedDefaultPeer = savedDefaultPeer,
                    activeTransport = activeTransport,
                    isConnecting = !uiState.isConnectingPeerId.isNullOrBlank(),
                    onReconnectDefault = {
                        val targetId = activePeer?.deviceId
                            ?: savedDefaultPeer?.deviceId
                        if (!targetId.isNullOrBlank()) {
                            onReconnectSavedPeer(targetId)
                        } else {
                            onStartBluetoothScan()
                        }
                    },
                    onRefreshDataSync = onRefreshDataSync
                )

                // 2. Dual Transport Instant Connect Bar (Bluetooth + Standalone Wi-Fi Direct + QR)
                ElevatedCard(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Link & Transport",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            softWrap = false
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    val savedId = savedDefaultPeer?.deviceId
                                    if (!savedId.isNullOrBlank() && activePeer == null) {
                                        onReconnectSavedPeer(savedId)
                                    } else {
                                        onStartBluetoothScan()
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("ltw_bluetooth_connect_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Bluetooth,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = if (activePeer != null) "BT Scan" else "Bluetooth",
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            FilledTonalButton(
                                onClick = onInitiateStandaloneWifiDirect,
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("ltw_wifi_direct_connect_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Wifi,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = "Wi-Fi Direct",
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onWakeRemoteHotspot,
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("ltw_hotspot_boost_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.WifiTethering,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = "5GHz Boost",
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            OutlinedButton(
                                onClick = onOpenQrPairing,
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("ltw_qr_pair_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.QrCode2,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = "QR Link",
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // 3. Phone Link Quick Toggles (Quick Share, Clipboard, Audio Studio, Bag Lock)
                ElevatedCard(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Quick Actions",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            softWrap = false
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            QuickActionPillButton(
                                icon = Icons.Default.Share,
                                label = "Quick Share",
                                onClick = onOpenQuickShare,
                                modifier = Modifier.weight(1f),
                                testTag = "ltw_quick_share_button"
                            )
                            QuickActionPillButton(
                                icon = Icons.Default.ContentPaste,
                                label = "Clipboard",
                                onClick = onSyncClipboardNow,
                                modifier = Modifier.weight(1f),
                                testTag = "ltw_clipboard_sync_button"
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            QuickActionPillButton(
                                icon = Icons.Default.GraphicEq,
                                label = "Audio Studio",
                                onClick = { onSelectTab(PrimaryTab.STUDIO) },
                                modifier = Modifier.weight(1f),
                                testTag = "ltw_audio_studio_button"
                            )
                            QuickActionPillButton(
                                icon = Icons.Default.Backpack,
                                label = if (uiState.backpackScopeMode != BackpackScopeMode.OFF) "Bag Guard On" else "Bag Guard",
                                onClick = onOpenBackpackSheet,
                                modifier = Modifier.weight(1f),
                                testTag = "ltw_backpack_button"
                            )
                        }
                    }
                }

                // 4. Saved & Linked Devices List (1-tap switch or instant reconnect)
                if (uiState.savedPeers.isNotEmpty() || connectedPeers.isNotEmpty()) {
                    ElevatedCard(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "My Linked Devices",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                softWrap = false
                            )

                            uiState.savedPeers.forEach { saved ->
                                val livePeer = connectedPeers.firstOrNull {
                                    it.deviceId == saved.deviceId ||
                                        (saved.btMac.isNotBlank() && it.deviceId.equals(saved.btMac, ignoreCase = true))
                                }
                                val isOnline = livePeer != null
                                val isSelected = uiState.selectedWorkspacePeerId == saved.deviceId ||
                                    (uiState.selectedWorkspacePeerId == null && saved.isDefault)
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerLow
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable {
                                            onSelectPeerWorkspace(saved.deviceId)
                                            if (!isOnline) {
                                                onReconnectSavedPeer(saved.deviceId)
                                            }
                                        }
                                        .testTag("ltw_saved_peer_${saved.deviceId}")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(9.dp)
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (isOnline) Color(0xFF22C55E)
                                                        else MaterialTheme.colorScheme.outline
                                                    )
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = saved.customName?.takeIf { it.isNotBlank() } ?: saved.deviceId,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = if (isOnline) {
                                                        "Online · ${shortTransportLabel(livePeer?.activeTransport ?: TransportType.NONE)}"
                                                    } else {
                                                        "Saved · Tap to Connect"
                                                    },
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (isOnline) {
                                                        MaterialTheme.colorScheme.primary
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }

                                        IconButton(
                                            onClick = { onMakeDefaultPeer(saved.deviceId) },
                                            modifier = Modifier.size(30.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Star,
                                                contentDescription = "Default Device",
                                                tint = if (saved.isDefault) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.outline
                                                },
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 5. Optional Live Latency & Throughput Telemetry (only when connected and enabled in settings)
                if (uiState.showDeviceLatencyTelemetry && connectedPeers.isNotEmpty()) {
                    RechartsConnectionDashboardCard(
                        telemetry = uiState.networkTelemetry,
                        compactMode = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }

    val rightWorkspaceComposable: @Composable () -> Unit = {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Horizontal Workspace Bar (Link to Windows style)
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("link_to_windows_top_tab_bar")
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterChip(
                                selected = !isLeftSidebarCollapsed,
                                onClick = { isLeftSidebarCollapsed = !isLeftSidebarCollapsed },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.PhoneAndroid,
                                        contentDescription = "Toggle Device Panel",
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = {
                                    Text(
                                        text = if (isLeftSidebarCollapsed) "Show Phone" else "Phone Panel",
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                modifier = Modifier.testTag("ltw_toggle_sidebar_chip")
                            )

                            visibleTabs.forEach { tab ->
                                val selected = currentTab == tab
                                FilterChip(
                                    selected = selected,
                                    onClick = { onSelectTab(tab) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = linkToWindowsTabIcon(tab),
                                            contentDescription = null,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = linkToWindowsTabTitle(tab),
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    },
                                    modifier = Modifier.testTag(tab.tag)
                                )
                            }
                        }

                        if (connectedPeers.isNotEmpty()) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                                ) {
                                    Text(
                                        text = "${uiState.personalData.contacts.size} Contacts · ${uiState.personalData.callHistory.size} Calls · ${uiState.personalData.smsThreads.size} SMS",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }

                                FilledTonalButton(
                                    onClick = onRefreshDataSync,
                                    shape = RoundedCornerShape(999.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier.testTag("ltw_top_sync_all_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = "Sync All",
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = "Sync All",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                workspaceContent()
            }
        }
    }

    if (isLeftSidebarCollapsed) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .testTag("link_to_windows_tablet_shell")
        ) {
            rightWorkspaceComposable()
        }
    } else {
        ResizableSplitPane(
            initialSplitFraction = 0.28f,
            minSplitFraction = 0.21f,
            maxSplitFraction = 0.45f,
            splitKey = "link_to_windows_tablet_shell",
            modifier = modifier
                .fillMaxSize()
                .testTag("link_to_windows_tablet_shell"),
            leftPane = { leftPanelComposable() },
            rightPane = { rightWorkspaceComposable() }
        )
    }
}

@Composable
private fun LinkToWindowsDeviceHeaderCard(
    activePeer: PeerDeviceState?,
    savedDefaultPeer: SavedPeerRecord?,
    activeTransport: TransportType,
    isConnecting: Boolean,
    onReconnectDefault: () -> Unit,
    onRefreshDataSync: () -> Unit
) {
    val deviceTitle = activePeer?.customAliasName?.takeIf { it.isNotBlank() }
        ?: activePeer?.deviceName
        ?: savedDefaultPeer?.customName?.takeIf { it.isNotBlank() }
        ?: savedDefaultPeer?.deviceId
        ?: "No Phone Linked"

    val isConnected = activePeer != null
    val statusBadgeColor = when {
        isConnected && (
            activeTransport == TransportType.WIFI_DIRECT ||
                activeTransport == TransportType.HOTSPOT_AP ||
                activeTransport == TransportType.LAN_MDNS
            ) -> Color(0xFF16A34A)
        isConnected -> Color(0xFF2563EB)
        isConnecting -> Color(0xFFD97706)
        else -> MaterialTheme.colorScheme.outline
    }

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ltw_device_header_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(42.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.PhoneAndroid,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = deviceTitle,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(statusBadgeColor)
                            )
                            Text(
                                text = when {
                                    isConnected -> shortTransportLabel(activeTransport)
                                    isConnecting -> "Connecting..."
                                    savedDefaultPeer != null -> "Saved · Ready"
                                    else -> "Unpaired"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (isConnected) {
                    IconButton(
                        onClick = onRefreshDataSync,
                        modifier = Modifier
                            .size(34.dp)
                            .testTag("ltw_refresh_sync_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Sync Data",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                } else if (savedDefaultPeer != null) {
                    Button(
                        onClick = onReconnectDefault,
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("ltw_instant_reconnect_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Bolt,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Connect", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                    }
                }
            }

            // Live Battery, Thermal, and SIM Badges Row
            if (activePeer != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.BatteryChargingFull,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "${activePeer.batteryPct}%",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Thermostat,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = String.format(Locale.US, "%.1f°C", activePeer.tempCelsius),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    if (activePeer.hasSimCard) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SimCard,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "SIM Ready",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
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

@Composable
private fun QuickActionPillButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String = ""
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .then(if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun shortTransportLabel(transport: TransportType): String = when (transport) {
    TransportType.WIFI_DIRECT -> "Wi-Fi Direct P2P"
    TransportType.HOTSPOT_AP -> "5GHz Hotspot"
    TransportType.LAN_MDNS -> "Wi-Fi LAN"
    TransportType.BLUETOOTH_RFCOMM -> "Bluetooth + P2P Ready"
    TransportType.BLE_GATT -> "Bluetooth LE"
    TransportType.NONE -> "Connected"
}

private fun linkToWindowsTabIcon(tab: PrimaryTab): ImageVector = when (tab) {
    PrimaryTab.DEVICES -> Icons.Default.Notifications
    PrimaryTab.COMMS -> Icons.Default.Call
    PrimaryTab.FILES -> Icons.Default.Folder
    PrimaryTab.STUDIO -> Icons.Default.GraphicEq
    PrimaryTab.SETTINGS -> Icons.Default.Settings
}

@Composable
private fun linkToWindowsTabTitle(tab: PrimaryTab): String = when (tab) {
    PrimaryTab.DEVICES -> "Overview & Notifications"
    PrimaryTab.COMMS -> "Messages & Calls"
    PrimaryTab.FILES -> "Files"
    PrimaryTab.STUDIO -> "Audio & Screen Studio"
    PrimaryTab.SETTINGS -> stringResource(tab.titleRes)
}
