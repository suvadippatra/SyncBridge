package com.omni.syncbridge.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Earbuds
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.BtDeviceClassIcon
import com.omni.syncbridge.ConnectionLifecycleState
import com.omni.syncbridge.DiscoveredBtDevice
import com.omni.syncbridge.DiscoveredLanPeer
import com.omni.syncbridge.PacketCodec
import com.omni.syncbridge.PendingPairingSession
import com.omni.syncbridge.QrTransportMode
import com.omni.syncbridge.TopologyMode
import com.omni.syncbridge.WifiDirectPeerInfo

/**
 * Compact active verification banner shown ONLY when a 6-digit pairing verification handshake
 * is actively waiting for confirmation (never shown when idle).
 */
@Composable
fun ConnectionLifecycleStatusBanner(
    lifecycleState: ConnectionLifecycleState,
    connectedCount: Int,
    pendingPairing: PendingPairingSession?,
    onOpenVerificationDialog: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    if (lifecycleState != ConnectionLifecycleState.VERIFYING || pendingPairing == null) {
        return
    }

    val badgeColor = Color(0xFFFBBF24)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("connection_lifecycle_status_banner"),
        shape = RoundedCornerShape(18.dp),
        color = badgeColor.copy(alpha = 0.14f)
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
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(badgeColor)
                )
                Text(
                    text = "Verify ${pendingPairing.peerDeviceName}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("connection_lifecycle_state_label")
                )
            }
            FilledTonalButton(
                onClick = onOpenVerificationDialog,
                modifier = Modifier
                    .height(36.dp)
                    .testTag("open_verification_code_button"),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(
                    text = PacketCodec.formatSixDigitCode(pendingPairing.verificationCode),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

/**
 * Inline Progressive Top-to-Bottom Animated "Add a Device" Card:
 * - Role selection card (`Host` or `Receiver`).
 * - Connection card (`Bluetooth` | `Wi-Fi`) emerging top-to-bottom after role selection.
 * - Live Discovery & QR card showing actual count of discovered opposite-role peers.
 */
@Composable
fun AddDeviceGuidedSheet(
    topologyMode: TopologyMode,
    lifecycleState: ConnectionLifecycleState,
    connectedCount: Int,
    pendingPairing: PendingPairingSession?,
    discoveredBtDevices: List<DiscoveredBtDevice>,
    discoveredLanPeers: List<DiscoveredLanPeer>,
    discoveredWifiDirectPeers: List<WifiDirectPeerInfo> = emptyList(),
    onSelectTopologyMode: (TopologyMode) -> Unit,
    onStartScan: () -> Unit = {},
    onStartBluetoothScan: () -> Unit = onStartScan,
    onStartWifiScan: () -> Unit = onStartScan,
    connectingPeerId: String? = null,
    onConnectBtPeer: (DiscoveredBtDevice) -> Unit,
    onConnectLanPeer: (DiscoveredLanPeer) -> Unit,
    onConnectWifiDirectPeer: (WifiDirectPeerInfo) -> Unit = {},
    onOpenQrModal: (QrTransportMode) -> Unit,
    onDismiss: () -> Unit,
    detectedAudioCandidates: List<com.omni.syncbridge.audioaccessory.BluetoothAudioCandidate> = emptyList(),
    isAudioScanning: Boolean = false,
    onStartAudioScan: () -> Unit = {},
    onAddAudioAccessory: (com.omni.syncbridge.audioaccessory.BluetoothAudioCandidate) -> Unit = {},
    connectionStatusNote: String = "",
    isBluetoothDiscoverable: Boolean = true,
    onRequestBtDiscoverable: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    // Progressive step states: Role (Host / Receiver / Bluetooth Audio) -> Connection -> Live Scan & QR
    var selectedRole by remember { mutableStateOf<TopologyMode?>(null) }
    var isAudioModeSelected by remember { mutableStateOf(false) }
    var selectedTransport by remember { mutableStateOf<QrTransportMode?>(null) }
    var promptedBtDiscoverable by remember { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(selectedRole, selectedTransport, isBluetoothDiscoverable) {
        if (selectedRole == TopologyMode.HOST &&
            selectedTransport == QrTransportMode.BLUETOOTH &&
            !isBluetoothDiscoverable &&
            !promptedBtDiscoverable
        ) {
            promptedBtDiscoverable = true
            onRequestBtDiscoverable()
        }
    }

    val effectiveRole = selectedRole
        ?: if (topologyMode == TopologyMode.RECEIVER) TopologyMode.RECEIVER else TopologyMode.HOST
    val targetOppositeRole = if (effectiveRole == TopologyMode.HOST) TopologyMode.RECEIVER else TopologyMode.HOST

    val roleFilteredBtPeers = remember(discoveredBtDevices, effectiveRole) {
        discoveredBtDevices.filter { dev ->
            if (dev.deviceClass == BtDeviceClassIcon.AUDIO) return@filter false
            // Strictly show live available devices (never already-connected or stale offline saved entries)
            if (!dev.hasLiveRssi || dev.connectionStatus == com.omni.syncbridge.BtConnectionStatus.CONNECTED) {
                return@filter false
            }
            val advRole = dev.advertisedRole
            when (effectiveRole) {
                TopologyMode.RECEIVER -> advRole != TopologyMode.RECEIVER
                TopologyMode.HOST -> advRole != TopologyMode.HOST
                TopologyMode.SIMULTANEOUS -> true
            }
        }
    }

    val roleFilteredWifiPeers = remember(discoveredLanPeers, effectiveRole) {
        discoveredLanPeers.filter { peer ->
            when (effectiveRole) {
                TopologyMode.RECEIVER -> peer.topologyMode != TopologyMode.RECEIVER
                TopologyMode.HOST -> peer.topologyMode != TopologyMode.HOST
                TopologyMode.SIMULTANEOUS -> true
            }
        }
    }

    val roleFilteredP2pPeers = remember(discoveredWifiDirectPeers, roleFilteredWifiPeers, effectiveRole) {
        val lanIds = roleFilteredWifiPeers.map { it.deviceId.lowercase() }.toSet()
        val lanNames = roleFilteredWifiPeers.map { it.deviceName.trim().lowercase() }.toSet()
        discoveredWifiDirectPeers.filter { p2p ->
            val p2pRole = p2p.role
            val roleMatches = when (effectiveRole) {
                TopologyMode.RECEIVER -> p2pRole != TopologyMode.RECEIVER
                TopologyMode.HOST -> p2pRole != TopologyMode.HOST
                TopologyMode.SIMULTANEOUS -> true
            }
            val notAlreadyOnLan = (p2p.peerDeviceId.isBlank() || !lanIds.contains(p2p.peerDeviceId.lowercase())) &&
                !lanNames.contains(p2p.deviceName.trim().lowercase())
            roleMatches && notAlreadyOnLan
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("add_device_guided_sheet"),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Sheet Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Radar,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Add a Device",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (selectedTransport != null || isAudioModeSelected) {
                        IconButton(
                            onClick = {
                                when {
                                    isAudioModeSelected -> onStartAudioScan()
                                    selectedTransport == QrTransportMode.WIFI -> onStartWifiScan()
                                    else -> onStartBluetoothScan()
                                }
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("guided_sheet_rescan_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Rescan nearby peers")
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("guided_sheet_close_button")
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close Add a Device sheet")
                    }
                }
            }

            // STEP 1: Role Selection Card (Always visible first)
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Select Role",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ProgressiveSelectionTile(
                            title = "Host",
                            icon = Icons.Default.PhoneAndroid,
                            selected = !isAudioModeSelected && selectedRole == TopologyMode.HOST,
                            onClick = {
                                isAudioModeSelected = false
                                selectedRole = TopologyMode.HOST
                                onSelectTopologyMode(TopologyMode.HOST)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("guided_role_host")
                        )
                        ProgressiveSelectionTile(
                            title = "Receiver",
                            icon = Icons.Default.TabletAndroid,
                            selected = !isAudioModeSelected && selectedRole == TopologyMode.RECEIVER,
                            onClick = {
                                isAudioModeSelected = false
                                selectedRole = TopologyMode.RECEIVER
                                onSelectTopologyMode(TopologyMode.RECEIVER)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("guided_role_receiver")
                        )
                    }

                    ProgressiveSelectionTile(
                        title = "Bluetooth Audio",
                        icon = Icons.Default.Headphones,
                        selected = isAudioModeSelected,
                        onClick = {
                            val activeConnected = detectedAudioCandidates.filter { it.isAudioConnected }
                            if (activeConnected.isNotEmpty()) {
                                onAddAudioAccessory(activeConnected.first())
                                onDismiss()
                            } else {
                                isAudioModeSelected = true
                                selectedRole = null
                                selectedTransport = null
                                onStartAudioScan()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("guided_role_bt_audio")
                    )
                }
            }

            // Bluetooth-Only Audio Accessory Detector Panel
            AnimatedVisibility(
                visible = isAudioModeSelected,
                enter = expandVertically(
                    expandFrom = Alignment.Top,
                    animationSpec = tween(durationMillis = 260)
                ) + fadeIn(animationSpec = tween(durationMillis = 220)),
                exit = shrinkVertically(
                    shrinkTowards = Alignment.Top,
                    animationSpec = tween(durationMillis = 200)
                ) + fadeOut()
            ) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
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
                                if (isAudioScanning) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Bluetooth,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Text(
                                    text = "Bluetooth Audio (${detectedAudioCandidates.size})",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            FilledTonalButton(
                                onClick = onStartAudioScan,
                                shape = RoundedCornerShape(999.dp),
                                modifier = Modifier
                                    .height(40.dp)
                                    .testTag("guided_audio_scan_button")
                            ) {
                                Text(if (isAudioScanning) "Scanning..." else "Scan BT", maxLines = 1)
                            }
                        }

                        if (detectedAudioCandidates.isEmpty()) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh
                            ) {
                                Text(
                                    text = "No Bluetooth headphones, neckbands, or earbuds detected",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(14.dp)
                                )
                            }
                        } else {
                            val connectedOnly = detectedAudioCandidates.filter { it.isAudioConnected }
                            val displayCandidates = if (connectedOnly.isNotEmpty()) {
                                listOf(connectedOnly.first())
                            } else {
                                detectedAudioCandidates
                            }
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                displayCandidates.forEach { candidate ->
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("guided_audio_candidate_${candidate.macAddress}"),
                                        shape = RoundedCornerShape(16.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Icon(
                                                    imageVector = if (candidate.formFactor == com.omni.syncbridge.audioaccessory.AudioFormFactor.TWS_EARBUDS) {
                                                        Icons.Default.Earbuds
                                                    } else {
                                                        Icons.Default.Headphones
                                                    },
                                                    contentDescription = candidate.formFactor.label,
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                                Text(
                                                    text = candidate.name,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Button(
                                                onClick = {
                                                    onAddAudioAccessory(candidate)
                                                    onDismiss()
                                                },
                                                modifier = Modifier
                                                    .height(44.dp)
                                                    .testTag("guided_add_audio_${candidate.macAddress}"),
                                                shape = RoundedCornerShape(999.dp)
                                            ) {
                                                Text(
                                                    text = if (candidate.isAlreadyAdded) "Open" else "Connect",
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
            }

            // STEP 2: Transport Selection Card (Emerges top-to-bottom after Role is selected)
            AnimatedVisibility(
                visible = !isAudioModeSelected && selectedRole != null,
                enter = expandVertically(
                    expandFrom = Alignment.Top,
                    animationSpec = tween(durationMillis = 260)
                ) + fadeIn(animationSpec = tween(durationMillis = 220)),
                exit = shrinkVertically(
                    shrinkTowards = Alignment.Top,
                    animationSpec = tween(durationMillis = 200)
                ) + fadeOut()
            ) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Select Connection",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            ProgressiveSelectionTile(
                                title = "Bluetooth",
                                icon = Icons.Default.Bluetooth,
                                selected = selectedTransport == QrTransportMode.BLUETOOTH,
                                onClick = {
                                    selectedTransport = QrTransportMode.BLUETOOTH
                                    onStartBluetoothScan()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("guided_tab_bluetooth")
                            )
                            ProgressiveSelectionTile(
                                title = "Wi-Fi",
                                icon = Icons.Default.Wifi,
                                selected = selectedTransport == QrTransportMode.WIFI,
                                onClick = {
                                    selectedTransport = QrTransportMode.WIFI
                                    onStartWifiScan()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("guided_tab_wifi")
                            )
                        }
                    }
                }
            }

            // STEP 3: Live Scanning & QR Card (Emerges top-to-bottom after Transport is selected)
            AnimatedVisibility(
                visible = !isAudioModeSelected && selectedRole != null && selectedTransport != null,
                enter = expandVertically(
                    expandFrom = Alignment.Top,
                    animationSpec = tween(durationMillis = 280)
                ) + fadeIn(animationSpec = tween(durationMillis = 240)),
                exit = shrinkVertically(
                    shrinkTowards = Alignment.Top,
                    animationSpec = tween(durationMillis = 200)
                ) + fadeOut()
            ) {
                val activeTransport = selectedTransport ?: QrTransportMode.BLUETOOTH
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val nearbyCount = if (activeTransport == QrTransportMode.BLUETOOTH) {
                                roleFilteredBtPeers.size
                            } else {
                                roleFilteredWifiPeers.size + roleFilteredP2pPeers.size
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "Available ${targetOppositeRole.label}s ($nearbyCount live)",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            FilledTonalButton(
                                onClick = { onOpenQrModal(activeTransport) },
                                shape = RoundedCornerShape(999.dp),
                                modifier = Modifier
                                    .height(36.dp)
                                    .testTag(
                                        if (activeTransport == QrTransportMode.BLUETOOTH) {
                                            "guided_bt_qr_button"
                                        } else {
                                            "guided_wifi_qr_button"
                                        }
                                    )
                            ) {
                                Icon(
                                    imageVector = Icons.Default.QrCodeScanner,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (effectiveRole == TopologyMode.RECEIVER) "Scan Host QR" else "Show Host QR",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        if (effectiveRole == TopologyMode.HOST &&
                            activeTransport == QrTransportMode.BLUETOOTH &&
                            !isBluetoothDiscoverable
                        ) {
                            FilledTonalButton(
                                onClick = onRequestBtDiscoverable,
                                shape = RoundedCornerShape(999.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(40.dp)
                                    .testTag("guided_bt_make_visible_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Bluetooth,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Make Bluetooth Visible",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        val lowerNote = connectionStatusNote.lowercase()
                        val isFailureNote = lowerNote.contains("failed") ||
                            lowerNote.contains("not found") ||
                            lowerNote.contains("not visible") ||
                            lowerNote.contains("timed out") ||
                            lowerNote.contains("no address")
                        val isActiveProgressNote = connectingPeerId != null && (
                            lowerNote.contains("connecting") ||
                                lowerNote.contains("joining") ||
                                lowerNote.contains("searching") ||
                                lowerNote.contains("resolving")
                            )
                        if (isFailureNote || isActiveProgressNote) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = if (isFailureNote) {
                                    MaterialTheme.colorScheme.errorContainer
                                } else {
                                    MaterialTheme.colorScheme.secondaryContainer
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("guided_connection_status_pill")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (!isFailureNote) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer
                                        )
                                    }
                                    Text(
                                        text = connectionStatusNote,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isFailureNote) {
                                            MaterialTheme.colorScheme.onErrorContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        },
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        if (activeTransport == QrTransportMode.BLUETOOTH) {
                            if (roleFilteredBtPeers.isEmpty()) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                                ) {
                                    Text(
                                        text = "Scanning Bluetooth for ${targetOppositeRole.label} devices...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(16.dp)
                                    )
                                }
                            } else {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    roleFilteredBtPeers.forEach { btPeer ->
                                        val isConnecting = btPeer.connectionStatus == com.omni.syncbridge.BtConnectionStatus.CONNECTING ||
                                            (connectingPeerId != null && (
                                                connectingPeerId.equals(btPeer.macAddress, ignoreCase = true) ||
                                                    connectingPeerId == btPeer.peerDeviceId
                                                ))
                                        val friendlyName = btPeer.name.trim()
                                            .takeIf { it.isNotEmpty() && !it.equals(btPeer.macAddress, ignoreCase = true) }
                                            ?: "Bluetooth Device"
                                        Surface(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("guided_bt_peer_${btPeer.macAddress}"),
                                            shape = RoundedCornerShape(16.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                    modifier = Modifier.weight(1f)
                                                ) {
                                                    Icon(
                                                        imageVector = if (btPeer.deviceClass == BtDeviceClassIcon.TABLET) {
                                                            Icons.Default.TabletAndroid
                                                        } else {
                                                            Icons.Default.PhoneAndroid
                                                        },
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.primary
                                                    )
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(
                                                            text = friendlyName,
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            fontWeight = FontWeight.SemiBold,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                        Text(
                                                            text = "Signal ${btPeer.btSignalPercent}% (${btPeer.rssi} dBm)",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.primary,
                                                            maxLines = 1
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Button(
                                                    onClick = { onConnectBtPeer(btPeer) },
                                                    enabled = !isConnecting,
                                                    modifier = Modifier
                                                        .height(40.dp)
                                                        .testTag("guided_connect_bt_${btPeer.macAddress}"),
                                                    shape = RoundedCornerShape(999.dp)
                                                ) {
                                                    if (isConnecting) {
                                                        CircularProgressIndicator(
                                                            modifier = Modifier.size(14.dp),
                                                            strokeWidth = 2.dp
                                                        )
                                                        Spacer(modifier = Modifier.width(6.dp))
                                                        Text("Connecting...", maxLines = 1, softWrap = false)
                                                    } else {
                                                        Text("Connect", maxLines = 1, softWrap = false)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            if (roleFilteredWifiPeers.isEmpty() && roleFilteredP2pPeers.isEmpty()) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                                ) {
                                    Text(
                                        text = "Scanning Wi-Fi & Wi-Fi Direct for ${targetOppositeRole.label} devices...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(16.dp)
                                    )
                                }
                            } else {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    roleFilteredWifiPeers.forEach { wifiPeer ->
                                        val isDirect = wifiPeer.host.startsWith("192.168.49.")
                                        val isHotspot = wifiPeer.host.startsWith("192.168.43.") || wifiPeer.host.startsWith("192.168.137.")
                                        val signalPct = when {
                                            isDirect -> 98
                                            isHotspot -> 95
                                            else -> 92
                                        }
                                        val isConnecting = connectingPeerId != null && (
                                            connectingPeerId == wifiPeer.deviceId ||
                                                connectingPeerId == wifiPeer.host
                                            )
                                        val friendlyName = wifiPeer.deviceName.trim()
                                            .takeIf { it.isNotEmpty() && !it.equals(wifiPeer.host, ignoreCase = true) }
                                            ?: "Wi-Fi Device"
                                        Surface(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("guided_wifi_peer_${wifiPeer.deviceId}"),
                                            shape = RoundedCornerShape(16.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                    modifier = Modifier.weight(1f)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Wifi,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.primary
                                                    )
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(
                                                            text = friendlyName,
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            fontWeight = FontWeight.SemiBold,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                        Text(
                                                            text = "Signal $signalPct% · ${
                                                                when {
                                                                    isDirect -> "Wi-Fi Direct"
                                                                    isHotspot -> "Hotspot"
                                                                    else -> "Same Wi-Fi"
                                                                }
                                                            } (${wifiPeer.host})",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.primary,
                                                            maxLines = 1
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Button(
                                                    onClick = { onConnectLanPeer(wifiPeer) },
                                                    enabled = !isConnecting,
                                                    modifier = Modifier
                                                        .height(40.dp)
                                                        .testTag("guided_connect_wifi_${wifiPeer.deviceId}"),
                                                    shape = RoundedCornerShape(999.dp)
                                                ) {
                                                    if (isConnecting) {
                                                        CircularProgressIndicator(
                                                            modifier = Modifier.size(14.dp),
                                                            strokeWidth = 2.dp
                                                        )
                                                        Spacer(modifier = Modifier.width(6.dp))
                                                        Text("Connecting...", maxLines = 1, softWrap = false)
                                                    } else {
                                                        Text("Connect", maxLines = 1, softWrap = false)
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    roleFilteredP2pPeers.forEach { p2pPeer ->
                                        val isConnecting = connectingPeerId != null && (
                                            connectingPeerId.equals(p2pPeer.deviceAddress, ignoreCase = true) ||
                                                (p2pPeer.peerDeviceId.isNotBlank() && connectingPeerId == p2pPeer.peerDeviceId)
                                            )
                                        val friendlyName = p2pPeer.deviceName.trim()
                                            .takeIf { it.isNotEmpty() && !it.equals(p2pPeer.deviceAddress, ignoreCase = true) }
                                            ?: "Wi-Fi Direct Device"
                                        Surface(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("guided_p2p_peer_${p2pPeer.deviceAddress}"),
                                            shape = RoundedCornerShape(16.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                    modifier = Modifier.weight(1f)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Wifi,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.primary
                                                    )
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(
                                                            text = friendlyName,
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            fontWeight = FontWeight.SemiBold,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                        Text(
                                                            text = "Signal 95% · Wi-Fi Direct",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.primary,
                                                            maxLines = 1
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Button(
                                                    onClick = { onConnectWifiDirectPeer(p2pPeer) },
                                                    enabled = !isConnecting,
                                                    modifier = Modifier
                                                        .height(40.dp)
                                                        .testTag("guided_connect_p2p_${p2pPeer.deviceAddress}"),
                                                    shape = RoundedCornerShape(999.dp)
                                                ) {
                                                    if (isConnecting) {
                                                        CircularProgressIndicator(
                                                            modifier = Modifier.size(14.dp),
                                                            strokeWidth = 2.dp
                                                        )
                                                        Spacer(modifier = Modifier.width(6.dp))
                                                        Text("Connecting...", maxLines = 1, softWrap = false)
                                                    } else {
                                                        Text("Connect", maxLines = 1, softWrap = false)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgressiveSelectionTile(
    title: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .height(54.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = if (selected) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1
            )
        }
    }
}

/**
 * Mutual 6-Digit Verification Code Dialog shown on both devices during first-time pairing.
 */
@Composable
fun PairingVerificationDialog(
    session: PendingPairingSession,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDecline,
        modifier = Modifier
            .widthIn(max = 420.dp)
            .testTag("pairing_verification_dialog"),
        icon = {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = "Verify 6-Digit Pairing Code",
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = {
            Text(
                text = if (session.isIncoming) {
                    "Connect with ${session.peerDeviceName}?"
                } else {
                    "Verify Code on ${session.peerDeviceName}"
                },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.testTag("pairing_verification_code_box")
                ) {
                    Text(
                        text = PacketCodec.formatSixDigitCode(session.verificationCode),
                        style = MaterialTheme.typography.headlineMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
                    )
                }
                Text(
                    text = "${session.peerRole.label} • ${session.transport.name.replace('_', ' ')}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onAccept,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("pairing_accept_button")
            ) {
                Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Accept & Connect")
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDecline,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("pairing_decline_button")
            ) {
                Text("Decline")
            }
        }
    )
}
