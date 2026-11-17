package com.omni.syncbridge.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.TabletMac
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.BtConnectionStatus
import com.omni.syncbridge.DiscoveredBtDevice
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.TopologyMode
import com.omni.syncbridge.TransportType
import com.omni.syncbridge.data.DeviceFormFactor
import com.omni.syncbridge.transport.PowerTierState
import kotlin.math.sin

/**
 * Interactive Material 3 Role Cards with clear, self-explanatory Device Role graphics:
 * - Host: Smartphone with SIM notch + outward radio broadcast arcs.
 * - Receiver: Companion Tablet receiving inward radio waves.
 * - Simultaneous: Dual Phone + Tablet linked by two-way sync arrows (⇄).
 */
@Composable
fun InteractiveRoleSelectorCard(
    selectedMode: TopologyMode,
    roleConfirmedForSearch: Boolean,
    onSelectRoleAndActivate: (TopologyMode) -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "role_card_anim")
    val animPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "role_phase"
    )

    ElevatedCard(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("step1_choose_mode_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (roleConfirmedForSearch) "Active Operating Role" else "Step 1 · Select Device Role",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (roleConfirmedForSearch) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    }
                ) {
                    val displayRoleLabel = if (selectedMode == TopologyMode.SIMULTANEOUS) TopologyMode.HOST.label else selectedMode.label
                    Text(
                        text = if (roleConfirmedForSearch) "$displayRoleLabel Ready" else "Tap Role to Start",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (roleConfirmedForSearch) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            val visibleRoles = remember { listOf(TopologyMode.HOST, TopologyMode.RECEIVER) }
            val effectiveSelectedMode = if (selectedMode == TopologyMode.SIMULTANEOUS) TopologyMode.HOST else selectedMode
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                visibleRoles.forEach { mode ->
                    val isSelected = effectiveSelectedMode == mode
                    val cardShape = when (mode) {
                        TopologyMode.HOST -> RoundedCornerShape(topStart = 26.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 26.dp)
                        TopologyMode.RECEIVER -> RoundedCornerShape(24.dp)
                        TopologyMode.SIMULTANEOUS -> RoundedCornerShape(topStart = 16.dp, topEnd = 26.dp, bottomStart = 26.dp, bottomEnd = 16.dp)
                    }
                    Surface(
                        shape = cardShape,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        border = if (isSelected) {
                            BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                        } else {
                            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                        },
                        modifier = Modifier
                            .weight(1f)
                            .clip(cardShape)
                            .clickable { onSelectRoleAndActivate(mode) }
                            .testTag("topology_${mode.name.lowercase()}_button")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            AnimatedRoleShapeBadge(
                                mode = mode,
                                isSelected = isSelected,
                                animPhase = animPhase
                            )
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = when (mode) {
                                    TopologyMode.HOST -> "Shares SIM & files"
                                    TopologyMode.RECEIVER -> "Uses the host"
                                    TopologyMode.SIMULTANEOUS -> "Shares both ways"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AnimatedRoleShapeBadge(
    mode: TopologyMode,
    isSelected: Boolean,
    animPhase: Float
) {
    val accent = if (isSelected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val container = if (isSelected) {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.82f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)
    }

    val badgeShape = when (mode) {
        TopologyMode.HOST -> RoundedCornerShape(16.dp)
        TopologyMode.RECEIVER -> CircleShape
        TopologyMode.SIMULTANEOUS -> CutCornerShape(10.dp)
    }

    Surface(
        shape = badgeShape,
        color = container,
        modifier = Modifier.size(46.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            when (mode) {
                TopologyMode.HOST -> {
                    // Phone silhouette on left + outward radio broadcast arcs on right
                    val phoneX = cx - 7.dp.toPx()
                    drawRoundRect(
                        color = accent,
                        topLeft = Offset(phoneX - 6.dp.toPx(), cy - 10.dp.toPx()),
                        size = Size(12.dp.toPx(), 20.dp.toPx()),
                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                        style = Stroke(width = 2.dp.toPx())
                    )
                    // Small SIM card dot inside phone
                    drawCircle(
                        color = accent,
                        radius = 2.dp.toPx(),
                        center = Offset(phoneX, cy)
                    )
                    // Outward radio arcs
                    for (i in 0..1) {
                        val waveOffset = if (isSelected) ((animPhase + i * 0.5f) % 1f) * 5.dp.toPx() else (i * 4).dp.toPx()
                        val arcRadius = 6.dp.toPx() + waveOffset
                        drawArc(
                            color = accent.copy(alpha = if (isSelected) 0.85f else 0.55f),
                            startAngle = -45f,
                            sweepAngle = 90f,
                            useCenter = false,
                            topLeft = Offset(phoneX + 3.dp.toPx() - arcRadius, cy - arcRadius),
                            size = Size(arcRadius * 2f, arcRadius * 2f),
                            style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                }

                TopologyMode.RECEIVER -> {
                    // Companion Tablet silhouette on right + incoming wave arrow from left
                    val tabX = cx + 4.dp.toPx()
                    drawRoundRect(
                        color = accent,
                        topLeft = Offset(tabX - 8.dp.toPx(), cy - 11.dp.toPx()),
                        size = Size(16.dp.toPx(), 22.dp.toPx()),
                        cornerRadius = CornerRadius(3.5.dp.toPx(), 3.5.dp.toPx()),
                        style = Stroke(width = 2.dp.toPx())
                    )
                    // Incoming signal arrow pointing into the tablet
                    val shift = if (isSelected) (animPhase * 4.dp.toPx()) else 2.dp.toPx()
                    val arrowEndX = tabX - 5.dp.toPx() + shift * 0.4f
                    drawLine(
                        color = accent,
                        start = Offset(cx - 13.dp.toPx(), cy),
                        end = Offset(arrowEndX, cy),
                        strokeWidth = 2.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    drawCircle(
                        color = accent,
                        radius = 2.6.dp.toPx(),
                        center = Offset(tabX, cy)
                    )
                }

                TopologyMode.SIMULTANEOUS -> {
                    // Dual devices (Phone on left, Tablet on right) with bi-directional sync arrows (⇄)
                    val leftDevX = cx - 9.dp.toPx()
                    val rightDevX = cx + 9.dp.toPx()
                    drawRoundRect(
                        color = accent,
                        topLeft = Offset(leftDevX - 4.5.dp.toPx(), cy - 8.dp.toPx()),
                        size = Size(9.dp.toPx(), 16.dp.toPx()),
                        cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx()),
                        style = Stroke(width = 1.8.dp.toPx())
                    )
                    drawRoundRect(
                        color = accent,
                        topLeft = Offset(rightDevX - 5.5.dp.toPx(), cy - 9.dp.toPx()),
                        size = Size(11.dp.toPx(), 18.dp.toPx()),
                        cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx()),
                        style = Stroke(width = 1.8.dp.toPx())
                    )
                    // Bi-directional horizontal bridge lines
                    drawLine(
                        color = accent,
                        start = Offset(leftDevX + 5.dp.toPx(), cy - 3.dp.toPx()),
                        end = Offset(rightDevX - 6.dp.toPx(), cy - 3.dp.toPx()),
                        strokeWidth = 1.8.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = accent,
                        start = Offset(rightDevX - 6.dp.toPx(), cy + 3.dp.toPx()),
                        end = Offset(leftDevX + 5.dp.toPx(), cy + 3.dp.toPx()),
                        strokeWidth = 1.8.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }
        }
    }
}

/**
 * Pill-shaped quick connection action cards shown at the top of Devices.
 * Note: "Hotspot Link" has been moved inside each connected device's internal workspace
 * (both in the Device Top Bar and Device Settings page).
 */
@Composable
fun PillQuickConnectRow(
    isScanningTriggered: Boolean,
    hasConnectedPeers: Boolean,
    onScanBt: () -> Unit,
    onOpenQr: () -> Unit,
    onHotspotLink: () -> Unit = {}
) {
    val infiniteTransition = rememberInfiniteTransition(label = "pill_connect_anim")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.88f,
        targetValue = 1.14f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pill_pulse"
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (hasConnectedPeers) {
            Text(
                text = "Connect Another Device",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PillActionCard(
                label = if (isScanningTriggered) "Searching..." else "Scan BT",
                icon = Icons.Default.Radar,
                isPrimary = false,
                pulseScale = if (isScanningTriggered) pulse else 1f,
                onClick = onScanBt,
                modifier = Modifier
                    .weight(1f)
                    .testTag("scan_peers_button")
            )
            PillActionCard(
                label = "Direct QR",
                icon = Icons.Default.QrCode2,
                isPrimary = true,
                pulseScale = pulse,
                onClick = onOpenQr,
                modifier = Modifier
                    .weight(1f)
                    .testTag("open_qr_pairing_button")
            )
            PillActionCard(
                label = "Quick Share",
                icon = Icons.Default.QrCode2,
                isPrimary = false,
                pulseScale = 1f,
                onClick = onHotspotLink,
                modifier = Modifier
                    .weight(1f)
                    .testTag("open_quick_share_button")
            )
        }
    }
}

@Composable
private fun PillActionCard(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    isPrimary: Boolean,
    pulseScale: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val containerColor = if (isPrimary) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (isPrimary) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
        tonalElevation = if (isPrimary) 4.dp else 1.dp,
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier.size(22.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawCircle(
                        color = contentColor.copy(alpha = 0.16f),
                        radius = (size.minDimension / 2f) * pulseScale
                    )
                }
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(16.dp)
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Adaptive Discovery Radar & Link Card:
 * - The radar scanning animation is ONLY shown when actively searching for a new device (`isScanning == true`)
 *   or when displaying an active peer link (`primaryPeer != null`).
 */
@Composable
fun HeroDiscoveryAndLinkCard(
    localNode: PeerDeviceState,
    localFormFactor: DeviceFormFactor,
    primaryPeer: PeerDeviceState?,
    activeTransport: TransportType,
    isScanning: Boolean,
    isConnecting: Boolean = false,
    topologyMode: TopologyMode = TopologyMode.HOST,
    roleConfirmed: Boolean = true,
    powerTier: PowerTierState = PowerTierState.ACTIVE,
    discoveredBtDevices: List<DiscoveredBtDevice> = emptyList(),
    discoveredLanPeers: List<com.omni.syncbridge.DiscoveredLanPeer> = emptyList(),
    onConnectBt: (String) -> Unit = {},
    onConnectLan: (com.omni.syncbridge.DiscoveredLanPeer) -> Unit = {}
) {
    val totalDiscovered = discoveredBtDevices.size + discoveredLanPeers.size
    AnimatedVisibility(visible = isScanning || isConnecting || totalDiscovered > 0) {
        val infiniteTransition = rememberInfiniteTransition(label = "hero_radar_transition")
        val radarPhase by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = LinearEasing),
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

        val isLocalTablet = localNode.isTablet || localFormFactor == DeviceFormFactor.TABLET
        val isRemoteTablet = primaryPeer?.isTablet ?: true

        ElevatedCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("local_node_card"),
            shape = RoundedCornerShape(26.dp),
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
                        .height(104.dp),
                    contentAlignment = Alignment.Center
                ) {
                    ConnectionStateCanvas(
                        activeTransport = activeTransport,
                        isScanning = isScanning || totalDiscovered > 0,
                        primaryPeer = primaryPeer,
                        radarPhase = radarPhase,
                        linkPulse = linkPulse,
                        discoveredCount = totalDiscovered,
                        modifier = Modifier.fillMaxSize()
                    )

                    if (primaryPeer == null) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(50.dp)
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
                        totalDiscovered > 0 -> MaterialTheme.colorScheme.secondaryContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (primaryPeer != null) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = if (isEcoMode) Color(0xFF1B5E20) else MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Text(
                            text = when {
                                isEcoMode && primaryPeer != null -> "Connected (Eco Keep-Alive) · ${primaryPeer.deviceName}"
                                primaryPeer != null -> "${badgeForTransport(activeTransport)} · Linked to ${primaryPeer.customAliasName ?: primaryPeer.deviceName}"
                                isConnecting -> "Connecting to Selected Device..."
                                totalDiscovered > 0 -> "Radar Found $totalDiscovered Nearby Device(s) — Tap Below to Connect"
                                else -> when (topologyMode) {
                                    TopologyMode.RECEIVER -> "Radar Scanning for Host Devices..."
                                    TopologyMode.HOST, TopologyMode.SIMULTANEOUS -> "Radar Scanning for Nearby Devices..."
                                }
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = when {
                                isEcoMode && primaryPeer != null -> Color(0xFF1B5E20)
                                primaryPeer != null -> MaterialTheme.colorScheme.onPrimaryContainer
                                totalDiscovered > 0 -> MaterialTheme.colorScheme.onSecondaryContainer
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }

                if (totalDiscovered > 0) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        discoveredLanPeers.take(4).forEach { lanPeer ->
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { onConnectLan(lanPeer) }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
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
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = lanPeer.deviceName,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${lanPeer.topologyMode.label} · ${lanPeer.host}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    FilledTonalButton(
                                        onClick = { onConnectLan(lanPeer) },
                                        shape = RoundedCornerShape(999.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                        modifier = Modifier.height(34.dp)
                                    ) {
                                        Text("Connect", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                        discoveredBtDevices.take(5).forEach { bt ->
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { onConnectBt(bt.macAddress) }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Bluetooth,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = bt.name,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = if (bt.isPaired) "Paired Bluetooth · ${bt.macAddress}" else "Nearby Bluetooth · ${bt.macAddress}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    FilledTonalButton(
                                        onClick = { onConnectBt(bt.macAddress) },
                                        shape = RoundedCornerShape(999.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                        modifier = Modifier.height(34.dp)
                                    ) {
                                        Text(
                                            text = when (bt.connectionStatus) {
                                                BtConnectionStatus.CONNECTING -> "Linking..."
                                                BtConnectionStatus.CONNECTED -> "Linked"
                                                else -> "Connect"
                                            },
                                            style = MaterialTheme.typography.labelMedium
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
}

@Composable
fun ConnectionStateCanvas(
    activeTransport: TransportType,
    isScanning: Boolean,
    primaryPeer: PeerDeviceState?,
    radarPhase: Float,
    linkPulse: Float,
    discoveredCount: Int = 0,
    modifier: Modifier = Modifier
) {
    val sonarBlue = Color(0xFF2979FF)
    val emeraldWave = Color(0xFF00E676)

    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val maxRadius = size.minDimension * 0.48f

        if (primaryPeer == null) {
            if (isScanning) {
                for (i in 0..2) {
                    val phase = (radarPhase + i * 0.33f) % 1f
                    val radius = maxRadius * phase
                    val alpha = (1f - phase) * 0.65f
                    drawCircle(
                        color = sonarBlue.copy(alpha = alpha),
                        radius = radius,
                        center = center,
                        style = Stroke(width = 2.5.dp.toPx())
                    )
                }
                rotate(degrees = radarPhase * 360f, pivot = center) {
                    drawLine(
                        color = sonarBlue.copy(alpha = 0.85f),
                        start = center,
                        end = Offset(center.x, center.y - maxRadius),
                        strokeWidth = 2.5.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
                val blipCount = discoveredCount.coerceIn(0, 6)
                for (idx in 0 until blipCount) {
                    val angleRad = ((idx * 60f + 35f) * Math.PI / 180.0)
                    val dist = maxRadius * (0.58f + (idx % 2) * 0.24f)
                    val bx = center.x + (kotlin.math.cos(angleRad) * dist).toFloat()
                    val by = center.y + (kotlin.math.sin(angleRad) * dist).toFloat()
                    drawCircle(
                        color = emeraldWave.copy(alpha = 0.35f),
                        radius = 8.dp.toPx(),
                        center = Offset(bx, by)
                    )
                    drawCircle(
                        color = emeraldWave,
                        radius = 4.dp.toPx(),
                        center = Offset(bx, by)
                    )
                }
            }
        } else {
            val startX = 88.dp.toPx()
            val endX = size.width - 88.dp.toPx()
            val y = center.y

            if (activeTransport == TransportType.BLUETOOTH_RFCOMM) {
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
                val wavePath = Path()
                val waveLength = (endX - startX).coerceAtLeast(10f)
                val waveAmp = 7.dp.toPx()
                wavePath.moveTo(startX, y)
                val steps = 40
                for (step in 1..steps) {
                    val progress = step.toFloat() / steps
                    val px = startX + progress * waveLength
                    val py = y + sin(progress * 4 * Math.PI - linkPulse * 2 * Math.PI).toFloat() * waveAmp
                    wavePath.lineTo(px, py)
                }
                drawPath(
                    path = wavePath,
                    color = emeraldWave,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                )
                val particleProgress = linkPulse
                val pX = startX + particleProgress * waveLength
                val pY = y + sin(particleProgress * 4 * Math.PI - linkPulse * 2 * Math.PI).toFloat() * waveAmp
                drawCircle(color = Color.White, radius = 4.dp.toPx(), center = Offset(pX, pY))
                drawCircle(color = emeraldWave.copy(alpha = 0.6f), radius = 7.dp.toPx(), center = Offset(pX, pY))
            }
        }
    }
}

internal fun badgeForTransport(transport: TransportType): String = when (transport) {
    TransportType.HOTSPOT_AP -> "Hotspot TCP"
    TransportType.WIFI_DIRECT -> "Wi-Fi Direct"
    TransportType.LAN_MDNS -> "LAN TCP"
    TransportType.BLUETOOTH_RFCOMM -> "Bluetooth"
    TransportType.BLE_GATT -> "BLE"
    TransportType.NONE -> "Standby"
}
