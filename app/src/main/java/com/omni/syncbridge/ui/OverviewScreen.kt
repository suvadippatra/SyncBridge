package com.omni.syncbridge.ui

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhoneAndroid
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.BtConnectionStatus
import com.omni.syncbridge.BtDeviceClassIcon
import com.omni.syncbridge.DiscoveredBtDevice
import com.omni.syncbridge.HotspotBand
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.SavedPeerRecord
import com.omni.syncbridge.TopologyMode
import com.omni.syncbridge.TransportType
import kotlinx.coroutines.delay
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
    onReconnectSavedPeer: (String) -> Unit = {}
) {
    var isScanningTriggered by remember { mutableStateOf(false) }
    var rolePromptWarning by remember { mutableStateOf(false) }
    var roleConfirmedForSearch by remember(connectedPeers.isNotEmpty()) {
        mutableStateOf(connectedPeers.isNotEmpty())
    }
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
    val peerLimitReached = false
    val isAnyConnecting = uiState.discoveredBtDevices.any { it.connectionStatus == BtConnectionStatus.CONNECTING }

    var lastConnectedCount by remember { mutableStateOf(connectedPeers.size) }
    LaunchedEffect(connectedPeers.size) {
        if (connectedPeers.size > lastConnectedCount) {
            isScanningTriggered = false
        }
        lastConnectedCount = connectedPeers.size
    }
    LaunchedEffect(isScanningTriggered) {
        if (isScanningTriggered) {
            delay(18_000L)
            isScanningTriggered = false
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("overview_screen_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Step 1: Ask User First the Role (Host searches Receivers; Receiver searches Hosts)
        item {
            InteractiveRoleSelectorCard(
                selectedMode = uiState.topologyMode,
                roleConfirmedForSearch = roleConfirmedForSearch,
                onSelectRoleAndActivate = { mode ->
                    onSetTopologyMode(mode)
                    roleConfirmedForSearch = true
                    rolePromptWarning = false
                }
            )
        }

        if (rolePromptWarning && !roleConfirmedForSearch) {
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Select your Role above first (Host, Receiver, or Simultaneous) so SyncBridge searches only compatible devices.",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }
        }

        // Step 2: Pill-Shaped Quick-Connect Action Cards (Scan & Direct QR)
        item {
            PillQuickConnectRow(
                isScanningTriggered = isScanningTriggered,
                hasConnectedPeers = connectedPeers.isNotEmpty(),
                onScanBt = {
                    if (!roleConfirmedForSearch) {
                        rolePromptWarning = true
                    } else {
                        isScanningTriggered = true
                        onTriggerPeerScan()
                    }
                },
                onOpenQr = {
                    if (!roleConfirmedForSearch) {
                        rolePromptWarning = true
                    } else {
                        onOpenQrPairing()
                    }
                },
                onHotspotLink = {
                    if (!roleConfirmedForSearch) {
                        rolePromptWarning = true
                    } else {
                        onTriggerHotspotWake()
                    }
                }
            )
        }

        // Step 3: Radar Scanning Animation ONLY when actively scanning or connecting
        if (isScanningTriggered || isAnyConnecting) {
            item {
                HeroDiscoveryAndLinkCard(
                    localNode = uiState.localNode,
                    localFormFactor = uiState.deviceFormFactor,
                    primaryPeer = null,
                    activeTransport = activeTransport,
                    isScanning = isScanningTriggered || isAnyConnecting,
                    isConnecting = isAnyConnecting,
                    topologyMode = uiState.topologyMode,
                    roleConfirmed = roleConfirmedForSearch,
                    powerTier = uiState.transportHealth.powerTier
                )
            }
        }

        // Step 4: Connected & Saved Devices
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
                        text = "${connectedPeers.size} connected",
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
        } else {
            item {
                Card(
                    shape = RoundedCornerShape(22.dp),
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
                            text = "Select your Role above, then tap Direct QR or Scan BT.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }

        // Nearby Available Devices (Role-Filtered Wi-Fi/LAN + Phone/Tablet Bluetooth)
        val availableBtDevices = uiState.discoveredBtDevices.filter {
            it.deviceClass != BtDeviceClassIcon.AUDIO || it.connectionStatus != BtConnectionStatus.DISCONNECTED
        }
        if (roleConfirmedForSearch && (uiState.discoveredLanPeers.isNotEmpty() || availableBtDevices.isNotEmpty())) {
            item {
                val targetRoleTitle = when (uiState.topologyMode) {
                    TopologyMode.RECEIVER -> "Available Hosts"
                    TopologyMode.HOST -> "Available Receivers"
                    TopologyMode.SIMULTANEOUS -> "Nearby Available Devices"
                }
                Text(
                    text = targetRoleTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }
            items(uiState.discoveredLanPeers, key = { "lan_${it.deviceId}" }) { lanPeer ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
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
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.size(38.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Wifi,
                                        contentDescription = "Wi-Fi Peer",
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = lanPeer.deviceName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${lanPeer.topologyMode.label} · Wi-Fi (${lanPeer.host})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        FilledTonalButton(
                            onClick = { onConnectLanPeer(lanPeer) },
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Connect")
                        }
                    }
                }
            }
            items(availableBtDevices, key = { it.macAddress }) { btDevice ->
                DiscoveredBluetoothDeviceCard(
                    device = btDevice,
                    peerLimitReached = peerLimitReached,
                    onConnect = { onConnectBluetoothDevice(btDevice.macAddress) },
                    onDisconnect = { onDisconnectBluetoothDevice(btDevice.macAddress) }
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
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .align(Alignment.CenterHorizontally)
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
                        shape = RoundedCornerShape(999.dp),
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
                            shape = RoundedCornerShape(999.dp),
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
                            shape = RoundedCornerShape(999.dp)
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
                        shape = RoundedCornerShape(999.dp)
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
                            shape = RoundedCornerShape(999.dp)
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
                        shape = RoundedCornerShape(999.dp)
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
            .clip(RoundedCornerShape(22.dp))
            .combinedClickable(
                onClick = onTapOpenWorkspace,
                onLongClick = onLongPressManage
            )
            .testTag("peer_card_${item.deviceId}"),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = if (isConnected) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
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
                        modifier = Modifier.size(44.dp)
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
                                    shape = RoundedCornerShape(999.dp),
                                    color = MaterialTheme.colorScheme.primary
                                ) {
                                    Text(
                                        text = "DEFAULT",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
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
                        shape = RoundedCornerShape(999.dp),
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
                        text = "Battery ${live.batteryPct}%"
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
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f)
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
        shape = RoundedCornerShape(20.dp),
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
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Text(
                                text = formFactorLabel,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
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
                        shape = RoundedCornerShape(999.dp),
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
                        enabled = false,
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text("Linking...")
                    }
                }
                BtConnectionStatus.DISCONNECTED -> {
                    FilledTonalButton(
                        onClick = onConnect,
                        enabled = !peerLimitReached,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.testTag("bt_connect_${device.macAddress}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Link,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Connect")
                    }
                }
            }
        }
    }
}


