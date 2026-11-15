package com.omni.syncbridge.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.TabletMac
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.BtConnectionStatus
import com.omni.syncbridge.BtDeviceClassIcon
import com.omni.syncbridge.DiscoveredBtDevice
import com.omni.syncbridge.HotspotBand
import com.omni.syncbridge.MAX_CONNECTED_PEERS
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.SavedPeerRecord
import com.omni.syncbridge.TransportType
import com.omni.syncbridge.TopologyMode
import com.omni.syncbridge.data.DeviceFormFactor
import com.omni.syncbridge.transport.PowerTierState
import java.util.Locale

private data class MergedPeerDevice(
    val deviceId: String,
    val displayName: String,
    val livePeer: PeerDeviceState?,
    val savedPeer: SavedPeerRecord?,
    val isDefault: Boolean
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun OverviewScreen(
    uiState: SyncBridgeUiState,
    connectedPeers: List<PeerDeviceState>,
    onTriggerPeerScan: () -> Unit,
    onConnectBluetoothDevice: (String) -> Unit,
    onDisconnectBluetoothDevice: (String) -> Unit,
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
    onReconnectSavedPeer: (String) -> Unit = {}
) {
    var setupStepsExpanded by remember { mutableStateOf(false) }
    var isScanningTriggered by remember { mutableStateOf(false) }
    var sheetTargetDevice by remember { mutableStateOf<MergedPeerDevice?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var isRenamingInSheet by remember { mutableStateOf(false) }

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

    val primaryPeer = connectedPeers.firstOrNull()
    val activeTransport = primaryPeer?.activeTransport ?: uiState.localNode.activeTransport
    val missingStepsCount = uiState.capabilities.count { !it.isGranted }.coerceAtLeast(1)
    val isIgnoringBatteryOptimizations = uiState.backpackFirewall.isIgnoringBatteryOptimizations
    val peerLimitReached = connectedPeers.size >= MAX_CONNECTED_PEERS

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("overview_screen_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Step 1 (Top Card): Choose Mode — Host | Receiver | Simultaneous
        item {
            ElevatedCard(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                ),
                modifier = Modifier.fillMaxWidth().testTag("step1_choose_mode_card")
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        val modes = TopologyMode.entries
                        modes.forEachIndexed { idx, mode ->
                            SegmentedButton(
                                selected = uiState.topologyMode == mode,
                                onClick = { onSetTopologyMode(mode) },
                                shape = SegmentedButtonDefaults.itemShape(index = idx, count = modes.size),
                                modifier = Modifier.testTag("topology_${mode.name.lowercase()}_button")
                            ) {
                                Text(mode.label, maxLines = 1)
                            }
                        }
                    }

                    val modeDesc = when (uiState.topologyMode) {
                        TopologyMode.HOST -> "Share your SIM, files, hotspot & studio stream with up to 2 receivers."
                        TopologyMode.RECEIVER -> "Control a host device's calls, SMS, files & speaker."
                        TopologyMode.SIMULTANEOUS -> "All connected devices share everything both ways equally."
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = modeDesc,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        // Step 2: Adaptive Connection Radar & 3 Visual Animations (ConnectionStateCanvas)
        item {
            HeroDiscoveryAndLinkCard(
                localNode = uiState.localNode,
                localFormFactor = uiState.deviceFormFactor,
                primaryPeer = primaryPeer,
                activeTransport = activeTransport,
                isScanning = isScanningTriggered,
                powerTier = uiState.transportHealth.powerTier
            )
        }

        // Step 3: 3 Simplified Connection Actions Row: [🔹 Tap to Scan BT] · [📷 Wi-Fi Direct QR] · [⚡ Hotspot Quick-Link]
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        isScanningTriggered = true
                        onTriggerPeerScan()
                    },
                    modifier = Modifier.weight(1f).testTag("scan_peers_button"),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                ) {
                    Icon(imageVector = Icons.Default.Radar, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (isScanningTriggered) "Scanning..." else "Scan BT",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Button(
                    onClick = onOpenQrPairing,
                    modifier = Modifier.weight(1f).testTag("open_qr_pairing_button"),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                ) {
                    Icon(imageVector = Icons.Default.QrCode2, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Direct QR",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                FilledTonalButton(
                    onClick = onTriggerHotspotWake,
                    modifier = Modifier.weight(1f).testTag("quick_hotspot_button"),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                ) {
                    Icon(imageVector = Icons.Default.Wifi, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Hotspot Link",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Step 4: Connected & Saved Devices (Max 2 simultaneous)
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Connected & Saved Devices",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (peerLimitReached) {
                        MaterialTheme.colorScheme.tertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    }
                ) {
                    Text(
                        text = "${connectedPeers.size} / $MAX_CONNECTED_PEERS connected",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .testTag("connected_limit_badge")
                    )
                }
            }
        }

        if (mergedDevices.isNotEmpty()) {
            items(mergedDevices, key = { it.deviceId }) { item ->
                MergedPeerDeviceCard(
                    item = item,
                    topologyMode = uiState.topologyMode,
                    onTapOpenWorkspace = { onOpenDeviceWorkspace(item.deviceId) },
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
        } else {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "No paired devices yet",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Use Scan Nearby or Pair via QR to link up to 2 devices.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }

        // 4. Section 2: Nearby Available Devices
        if (uiState.discoveredBtDevices.isNotEmpty()) {
            item {
                Text(
                    text = "Nearby Available Devices",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }
            items(uiState.discoveredBtDevices, key = { it.macAddress }) { btDevice ->
                DiscoveredBluetoothDeviceCard(
                    device = btDevice,
                    peerLimitReached = peerLimitReached,
                    onConnect = { onConnectBluetoothDevice(btDevice.macAddress) },
                    onDisconnect = { onDisconnectBluetoothDevice(btDevice.macAddress) }
                )
            }
        }

        // 5. Collapsible & Dismissible Pre-Flight Setup Steps Card
        if (!uiState.dismissedPreFlightBanner) {
            item {
                CollapsibleSetupStepsCard(
                    missingStepsCount = missingStepsCount,
                    isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
                    expanded = setupStepsExpanded,
                    onToggleExpand = { setupStepsExpanded = !setupStepsExpanded },
                    onDismiss = onDismissPreFlightBanner,
                    onOpenBatterySettings = onOpenBatteryOptimizationSettings,
                    onOpenHotspotSettings = onOpenHotspotSettings
                )
            }
        }
    }

    val activeSheetDevice = sheetTargetDevice
    if (activeSheetDevice != null) {
        ModalBottomSheet(
            onDismissRequest = { sheetTargetDevice = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .testTag("device_manage_sheet"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = activeSheetDevice.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                HorizontalDivider()

                if (isRenamingInSheet) {
                    OutlinedTextField(
                        value = renameDraft,
                        onValueChange = { renameDraft = it },
                        singleLine = true,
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
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Cancel")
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
                            modifier = Modifier
                                .weight(1f)
                                .testTag("sheet_rename_save")
                        ) {
                            Text("Save")
                        }
                    }
                } else {
                    if (uiState.topologyMode != TopologyMode.SIMULTANEOUS) {
                        FilledTonalButton(
                            onClick = {
                                onMakeDefaultPeer(if (activeSheetDevice.isDefault) "" else activeSheetDevice.deviceId)
                                sheetTargetDevice = null
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("sheet_make_default"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Default.Star, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(if (activeSheetDevice.isDefault) "Clear Default" else "Make Default")
                        }
                    }

                    FilledTonalButton(
                        onClick = {
                            renameDraft = activeSheetDevice.displayName
                            isRenamingInSheet = true
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("sheet_rename_device"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Rename")
                    }

                    if (activeSheetDevice.livePeer != null) {
                        OutlinedButton(
                            onClick = {
                                onDisconnectPeerKeepSaved(activeSheetDevice.deviceId)
                                sheetTargetDevice = null
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("sheet_disconnect_keep_saved"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Default.LinkOff, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Disconnect for Now")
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
                            .testTag("sheet_remove_device"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Remove Device")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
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
    val transportLabel = if (live != null) badgeForTransport(live.activeTransport) else "Offline · Saved"

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .combinedClickable(
                onClick = onTapOpenWorkspace,
                onLongClick = onLongPressManage
            )
            .testTag("peer_card_${item.deviceId}"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = if (isConnected) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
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
                    Surface(
                        shape = CircleShape,
                        color = if (isConnected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        modifier = Modifier.size(42.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isTablet) Icons.Default.TabletMac else Icons.Default.PhoneAndroid,
                                contentDescription = if (isTablet) "Tablet" else "Phone",
                                tint = if (isConnected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = item.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (item.isDefault && topologyMode != TopologyMode.SIMULTANEOUS) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.primary
                                ) {
                                    Text(
                                        text = "DEFAULT",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                        Row(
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
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            Text(
                                text = transportLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isConnected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                if (!isConnected) {
                    FilledTonalButton(
                        onClick = onReconnectSavedPeer,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.testTag("reconnect_saved_peer_${item.deviceId}")
                    ) {
                        Text("Reconnect", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                }

                IconButton(
                    onClick = onLongPressManage,
                    modifier = Modifier.testTag("peer_menu_${item.deviceId}")
                ) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "Manage Device"
                    )
                }
            }

            if (live != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TelemetryChip(
                        icon = Icons.Default.BatteryChargingFull,
                        text = "${live.batteryPct}%"
                    )
                    TelemetryChip(
                        icon = Icons.Default.Thermostat,
                        text = String.format(Locale.US, "%.1f°C", live.tempCelsius)
                    )
                    TelemetryChip(
                        icon = Icons.Default.Wifi,
                        text = "Wi-Fi ${live.wifiSignalPercent}%"
                    )
                    TelemetryChip(
                        icon = Icons.Default.SignalCellularAlt,
                        text = if (live.hasSimCard) "SIM ${live.cellularSignalBars}/4" else "No SIM"
                    )
                    TelemetryChip(
                        icon = Icons.Default.BluetoothConnected,
                        text = "BT ${live.btSignalPercent}%"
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
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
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

@Composable
private fun HeroDiscoveryAndLinkCard(
    localNode: PeerDeviceState,
    localFormFactor: DeviceFormFactor,
    primaryPeer: PeerDeviceState?,
    activeTransport: TransportType,
    isScanning: Boolean,
    powerTier: PowerTierState = PowerTierState.ACTIVE
) {
    val infiniteTransition = rememberInfiniteTransition(label = "hero_radar_transition")
    val radarPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "radar_phase"
    )
    val linkPulse by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "link_pulse"
    )

    val primaryColor = MaterialTheme.colorScheme.primary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val isLocalTablet = localNode.isTablet || localFormFactor == DeviceFormFactor.TABLET
    val isRemoteTablet = primaryPeer?.isTablet ?: true

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("local_node_card"),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(92.dp),
                contentAlignment = Alignment.Center
            ) {
                ConnectionStateCanvas(
                    activeTransport = activeTransport,
                    isScanning = isScanning,
                    primaryPeer = primaryPeer,
                    radarPhase = radarPhase,
                    linkPulse = linkPulse,
                    modifier = Modifier.fillMaxSize()
                )

                if (primaryPeer == null) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(52.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isLocalTablet) Icons.Default.TabletMac else Icons.Default.PhoneAndroid,
                                contentDescription = localNode.deviceName,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                            modifier = Modifier.width(88.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.size(46.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = if (isLocalTablet) Icons.Default.TabletMac else Icons.Default.PhoneAndroid,
                                        contentDescription = "This Device",
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            }
                            Text(
                                text = localNode.deviceName,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                            modifier = Modifier.width(88.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier.size(46.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = if (isRemoteTablet) Icons.Default.TabletMac else Icons.Default.PhoneAndroid,
                                        contentDescription = primaryPeer.deviceName,
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            }
                            Text(
                                text = primaryPeer.customAliasName ?: primaryPeer.deviceName,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            val isEcoMode = powerTier == PowerTierState.DEEP_DORMANT
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = when {
                    isEcoMode && primaryPeer != null -> Color(0xFFE8F5E9)
                    primaryPeer != null -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.surfaceVariant
                }
            ) {
                Text(
                    text = when {
                        isEcoMode && primaryPeer != null -> "🌿 Connected (Eco) · ${primaryPeer.batteryPct}%"
                        primaryPeer != null -> "${badgeForTransport(activeTransport)} · ${primaryPeer.batteryPct}%"
                        isScanning -> "Scanning Nearby Peers..."
                        else -> "${localNode.deviceName} · Ready"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = when {
                        isEcoMode && primaryPeer != null -> Color(0xFF1B5E20)
                        primaryPeer != null -> MaterialTheme.colorScheme.onPrimaryContainer
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
fun ConnectionStateCanvas(
    activeTransport: TransportType,
    isScanning: Boolean,
    primaryPeer: PeerDeviceState?,
    radarPhase: Float,
    linkPulse: Float,
    modifier: Modifier = Modifier
) {
    val sonarBlue = Color(0xFF2979FF)
    val qrCyan = Color(0xFF00E5FF)
    val emeraldWave = Color(0xFF00E676)

    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val maxRadius = size.minDimension * 0.48f

        if (primaryPeer == null) {
            when {
                // Wi-Fi Direct QR Pairing Mode: Intersecting cyan geometric rings
                activeTransport == TransportType.WIFI_DIRECT -> {
                    val ringOffset = 18.dp.toPx()
                    val ringRadius = maxRadius * 0.65f
                    val leftCenter = Offset(center.x - ringOffset, center.y)
                    val rightCenter = Offset(center.x + ringOffset, center.y)
                    val pulseAlpha = 0.35f + 0.35f * kotlin.math.sin(radarPhase * 2 * Math.PI).toFloat()

                    drawCircle(
                        color = qrCyan.copy(alpha = pulseAlpha),
                        radius = ringRadius,
                        center = leftCenter,
                        style = Stroke(width = 2.dp.toPx())
                    )
                    drawCircle(
                        color = qrCyan.copy(alpha = pulseAlpha),
                        radius = ringRadius,
                        center = rightCenter,
                        style = Stroke(width = 2.dp.toPx())
                    )
                    val diamondSize = 6.dp.toPx()
                    val diamondPath = Path().apply {
                        moveTo(center.x, center.y - diamondSize)
                        lineTo(center.x + diamondSize, center.y)
                        lineTo(center.x, center.y + diamondSize)
                        lineTo(center.x - diamondSize, center.y)
                        close()
                    }
                    drawPath(diamondPath, color = qrCyan)
                }

                // Bluetooth Tap-to-Connect Scan / Idle: Soft concentric blue sonar ripples
                else -> {
                    for (i in 0..2) {
                        val phase = (radarPhase + i * 0.33f) % 1f
                        val radius = maxRadius * phase
                        val alpha = (1f - phase) * (if (isScanning) 0.6f else 0.35f)
                        drawCircle(
                            color = sonarBlue.copy(alpha = alpha),
                            radius = radius,
                            center = center,
                            style = Stroke(width = 2.5.dp.toPx())
                        )
                    }
                }
            }
        } else {
            // Connected Link between local and remote devices
            val startX = 88.dp.toPx()
            val endX = size.width - 88.dp.toPx()
            val y = center.y

            if (activeTransport == TransportType.BLUETOOTH_RFCOMM) {
                // Bluetooth Active Link: Soft blue line with travelling pulse
                drawLine(
                    color = sonarBlue.copy(alpha = 0.35f),
                    start = Offset(startX, y),
                    end = Offset(endX, y),
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), phase = -linkPulse * 40f)
                )
                val pulseX = startX + (endX - startX) * linkPulse
                drawCircle(color = sonarBlue, radius = 5.dp.toPx(), center = Offset(pulseX, y))
            } else {
                // Hotspot / Fast Active Link: Flowing emerald energy wave linking the connected Phone/Tablet icons
                val wavePath = Path()
                val waveLength = (endX - startX).coerceAtLeast(10f)
                val waveAmp = 7.dp.toPx()
                wavePath.moveTo(startX, y)
                val steps = 40
                for (step in 1..steps) {
                    val progress = step.toFloat() / steps
                    val px = startX + progress * waveLength
                    val py = y + kotlin.math.sin(progress * 4 * Math.PI - linkPulse * 2 * Math.PI).toFloat() * waveAmp
                    wavePath.lineTo(px, py)
                }
                drawPath(
                    path = wavePath,
                    color = emeraldWave,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                )
                val particleProgress = linkPulse
                val pX = startX + particleProgress * waveLength
                val pY = y + kotlin.math.sin(particleProgress * 4 * Math.PI - linkPulse * 2 * Math.PI).toFloat() * waveAmp
                drawCircle(color = Color.White, radius = 4.dp.toPx(), center = Offset(pX, pY))
                drawCircle(color = emeraldWave.copy(alpha = 0.6f), radius = 7.dp.toPx(), center = Offset(pX, pY))
            }
        }
    }
}

@Composable
private fun DiscoveredBluetoothDeviceCard(
    device: DiscoveredBtDevice,
    peerLimitReached: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit
) {
    val formFactorLabel = when (device.deviceClass) {
        BtDeviceClassIcon.TABLET -> "Tablet"
        BtDeviceClassIcon.PHONE -> "Phone"
        BtDeviceClassIcon.AUDIO -> "Audio"
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("bt_device_${device.macAddress}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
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
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = when (device.deviceClass) {
                                BtDeviceClassIcon.PHONE -> Icons.Default.PhoneAndroid
                                BtDeviceClassIcon.TABLET -> Icons.Default.TabletMac
                                BtDeviceClassIcon.AUDIO -> Icons.Default.Headphones
                            },
                            contentDescription = formFactorLabel,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = device.name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Text(
                                text = formFactorLabel,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = buildString {
                            append("Bluetooth")
                            if (device.isPaired) append(" · Paired")
                            append(" · ${device.rssi}dBm")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            when (device.connectionStatus) {
                BtConnectionStatus.CONNECTED -> {
                    OutlinedButton(
                        onClick = onDisconnect,
                        modifier = Modifier.testTag("bt_disconnect_${device.macAddress}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.LinkOff,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Disconnect")
                    }
                }
                BtConnectionStatus.CONNECTING -> {
                    FilledTonalButton(
                        onClick = {},
                        enabled = false
                    ) {
                        Text("Linking...")
                    }
                }
                BtConnectionStatus.DISCONNECTED -> {
                    FilledTonalButton(
                        onClick = onConnect,
                        enabled = !peerLimitReached,
                        modifier = Modifier.testTag("bt_connect_${device.macAddress}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Link,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (peerLimitReached) "Max 2" else "Connect")
                    }
                }
            }
        }
    }
}

@Composable
private fun CollapsibleSetupStepsCard(
    missingStepsCount: Int,
    isIgnoringBatteryOptimizations: Boolean,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onDismiss: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenHotspotSettings: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("preflight_warning_banner"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleExpand() },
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
                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (missingStepsCount == 1) {
                            "1 Setup Step Remaining"
                        } else {
                            "$missingStepsCount Setup Steps Remaining"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "Expand Setup Steps",
                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.size(18.dp)
                    )
                }

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(32.dp)
                        .testTag("dismiss_preflight_banner_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Dismiss Setup Card",
                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!isIgnoringBatteryOptimizations) {
                        FilledTonalButton(
                            onClick = onOpenBatterySettings,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Unrestricted Battery", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    FilledTonalButton(
                        onClick = onOpenHotspotSettings,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Hotspot Settings", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

private fun badgeForTransport(transport: TransportType): String = when (transport) {
    TransportType.HOTSPOT_AP -> "Hotspot TCP"
    TransportType.WIFI_DIRECT -> "Wi-Fi Direct"
    TransportType.LAN_MDNS -> "LAN TCP"
    TransportType.BLUETOOTH_RFCOMM -> "Bluetooth"
    TransportType.BLE_GATT -> "BLE"
    TransportType.NONE -> "Standby"
}
