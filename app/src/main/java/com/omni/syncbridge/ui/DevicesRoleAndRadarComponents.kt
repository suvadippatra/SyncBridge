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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.TabletMac
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.TopologyMode
import com.omni.syncbridge.TransportType
import com.omni.syncbridge.data.DeviceFormFactor
import com.omni.syncbridge.transport.PowerTierState
import kotlin.math.cos
import kotlin.math.sin

/**
 * Interactive Material 3 Shape Role Cards (replaces the old 3-divided SegmentedButton).
 * Asks the user to choose/confirm their Role (Host, Receiver, Simultaneous) with animated
 * geometric Canvas icons before triggering active discovery radar.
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
            animation = tween(durationMillis = 3600, easing = LinearEasing),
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
                    Text(
                        text = if (roleConfirmedForSearch) "${selectedMode.label} Ready" else "Tap Role to Start",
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

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                TopologyMode.entries.forEach { mode ->
                    val isSelected = selectedMode == mode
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
                                    TopologyMode.HOST -> "Share SIM & Media"
                                    TopologyMode.RECEIVER -> "Companion View"
                                    TopologyMode.SIMULTANEOUS -> "2-Way Mesh"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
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
        MaterialTheme.colorScheme.surface.copy(alpha = 0.78f)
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
        modifier = Modifier.size(44.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val r = size.minDimension * 0.34f
            when (mode) {
                TopologyMode.HOST -> {
                    // Broadcasting polygon + expanding radio arcs
                    rotate(degrees = if (isSelected) animPhase * 360f else 0f, pivot = Offset(cx, cy)) {
                        val tri = Path().apply {
                            for (i in 0..2) {
                                val a = Math.toRadians((i * 120.0) - 90.0)
                                val px = cx + (r * 0.72f * cos(a)).toFloat()
                                val py = cy + (r * 0.72f * sin(a)).toFloat()
                                if (i == 0) moveTo(px, py) else lineTo(px, py)
                            }
                            close()
                        }
                        drawPath(
                            path = tri,
                            color = accent,
                            style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )
                    }
                    val pulseR = r * (0.85f + 0.35f * sin(animPhase * 2 * Math.PI).toFloat())
                    drawCircle(
                        color = accent.copy(alpha = if (isSelected) 0.45f else 0.2f),
                        radius = pulseR,
                        center = Offset(cx, cy),
                        style = Stroke(width = 1.6.dp.toPx())
                    )
                }

                TopologyMode.RECEIVER -> {
                    // Concentric target rings converging inward
                    val innerR = r * (0.45f + 0.2f * cos(animPhase * 2 * Math.PI).toFloat())
                    drawCircle(
                        color = accent.copy(alpha = 0.35f),
                        radius = r * 1.05f,
                        center = Offset(cx, cy),
                        style = Stroke(width = 1.8.dp.toPx())
                    )
                    drawCircle(
                        color = accent,
                        radius = innerR,
                        center = Offset(cx, cy)
                    )
                }

                TopologyMode.SIMULTANEOUS -> {
                    // Dual-orbiting nodes representing two-way sync
                    rotate(degrees = if (isSelected) animPhase * 360f else 45f, pivot = Offset(cx, cy)) {
                        drawRoundRect(
                            color = accent.copy(alpha = 0.35f),
                            topLeft = Offset(cx - r * 0.85f, cy - r * 0.85f),
                            size = Size(r * 1.7f, r * 1.7f),
                            cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                            style = Stroke(width = 1.8.dp.toPx())
                        )
                        drawCircle(
                            color = accent,
                            radius = 3.5.dp.toPx(),
                            center = Offset(cx - r * 0.65f, cy)
                        )
                        drawCircle(
                            color = accent,
                            radius = 3.5.dp.toPx(),
                            center = Offset(cx + r * 0.65f, cy)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Pill-shaped quick connection action cards with animated icons shown at the top of Devices.
 */
@Composable
fun PillQuickConnectRow(
    isScanningTriggered: Boolean,
    hasConnectedPeers: Boolean,
    onScanBt: () -> Unit,
    onOpenQr: () -> Unit,
    onHotspotLink: () -> Unit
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
                label = if (isScanningTriggered) "Scanning..." else "Scan BT",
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
                label = "Hotspot Link",
                icon = Icons.Default.Wifi,
                isPrimary = false,
                pulseScale = 1f,
                onClick = onHotspotLink,
                modifier = Modifier
                    .weight(1f)
                    .testTag("quick_hotspot_button")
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
                .padding(horizontal = 10.dp),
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

@Composable
fun HeroDiscoveryAndLinkCard(
    localNode: PeerDeviceState,
    localFormFactor: DeviceFormFactor,
    primaryPeer: PeerDeviceState?,
    activeTransport: TransportType,
    isScanning: Boolean,
    roleConfirmed: Boolean = true,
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
            AnimatedVisibility(visible = roleConfirmed || isScanning || primaryPeer != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(88.dp),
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
                            isScanning -> "Searching Nearby Devices..."
                            !roleConfirmed -> "Tap your Role above, then choose a connection method"
                            else -> "${localNode.deviceName} · Ready to Pair"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = when {
                            isEcoMode && primaryPeer != null -> Color(0xFF1B5E20)
                            primaryPeer != null -> MaterialTheme.colorScheme.onPrimaryContainer
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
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
                activeTransport == TransportType.WIFI_DIRECT -> {
                    val ringOffset = 18.dp.toPx()
                    val ringRadius = maxRadius * 0.65f
                    val leftCenter = Offset(center.x - ringOffset, center.y)
                    val rightCenter = Offset(center.x + ringOffset, center.y)
                    val pulseAlpha = 0.35f + 0.35f * sin(radarPhase * 2 * Math.PI).toFloat()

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

                else -> {
                    for (i in 0..2) {
                        val phase = (radarPhase + i * 0.33f) % 1f
                        val radius = maxRadius * phase
                        val alpha = (1f - phase) * (if (isScanning) 0.6f else 0.32f)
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
