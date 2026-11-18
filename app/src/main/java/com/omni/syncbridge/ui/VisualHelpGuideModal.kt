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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.TransportType
import kotlin.math.cos
import kotlin.math.sin

enum class HelpCategory(val label: String, val icon: ImageVector) {
    ALL("All Features", Icons.Default.AutoAwesome),
    ROLES("Roles & Pairing", Icons.Default.Devices),
    COMMS("Calls & SMS", Icons.Default.PhoneInTalk),
    STUDIO("Studio & Groups", Icons.Default.SpeakerGroup),
    POWER("Backpack & Keep-Alive", Icons.Default.BatterySaver)
}

data class VisualHelpItem(
    val id: String,
    val category: HelpCategory,
    val title: String,
    val badge: String,
    val summary: String,
    val howToUse: String,
    val sketchType: HelpSketchType
)

enum class HelpSketchType {
    ROLES_BRIDGE,
    CALL_SMS_RELAY,
    STUDIO_SYNC_GROUP,
    HEADPHONE_SWITCH,
    BACKPACK_SHIELD,
    KEEP_ALIVE_PULSE
}

private val VISUAL_HELP_ITEMS = listOf(
    VisualHelpItem(
        id = "role_modes",
        category = HelpCategory.ROLES,
        title = "Add a Device, 6-Digit Verification & Dual QR",
        badge = "Devices Tab",
        summary = "Tap 'Add a Device' to choose Host or Receiver and scan role-filtered Bluetooth (BLE beacon) or Wi-Fi (Same Wi-Fi & Wi-Fi Direct) peers. First-time links display a shared 6-digit verification code on both devices (or scan a Bluetooth / Wi-Fi QR code); once saved, 'Connect' reconnects immediately.",
        howToUse = "Tap 'Add a Device' -> select Bluetooth or Wi-Fi tab -> tap 'Connect' and confirm the 6-digit code, or tap 'Show / Scan QR'.",
        sketchType = HelpSketchType.ROLES_BRIDGE
    ),
    VisualHelpItem(
        id = "call_sms_bridge",
        category = HelpCategory.COMMS,
        title = "Remote Call Dialing, Caller ID & SMS Relay",
        badge = "Comms Tab",
        summary = "When a call or SMS arrives on your Host phone, SyncBridge streams the Caller ID, Truecaller name, and SMS conversation live to your Companion tablet or phone.",
        howToUse = "Open the Comms tab to dial numbers, answer/reject calls, or send SMS replies through your Host SIM.",
        sketchType = HelpSketchType.CALL_SMS_RELAY
    ),
    VisualHelpItem(
        id = "studio_groups",
        category = HelpCategory.STUDIO,
        title = "Minimalist 2×2 Studio Deck, 8D Mixer & Audio Tune",
        badge = "Studio Tab",
        summary = "The 2×2 Hero Deck ('Live Play', 'Live Mic', 'System Audio', 'Create Group') starts synchronized broadcasts with zero subtitle clutter. Use the top status bar's '8D Mixer', 'Screen Cast', and 'Tune' buttons to open on-demand pro sheets on phones or side-by-side panes on tablets.",
        howToUse = "Tap any 2×2 Studio tile to start a stream, or tap '8D Mixer' / 'Tune' in the top status strip to adjust surround positions, EQ, and gain.",
        sketchType = HelpSketchType.STUDIO_SYNC_GROUP
    ),
    VisualHelpItem(
        id = "headphone_routing",
        category = HelpCategory.STUDIO,
        title = "Headphone Multipoint & Single-Point Bypass",
        badge = "Settings -> Audio",
        summary = "Prevents Bluetooth earbud glitches when two phones share one headset. Single-Point Bypass keeps your earbuds paired to one device and tunnels media/calls from the second phone over Wi-Fi/LAN.",
        howToUse = "Select Multipoint or Single-Point Bypass in Settings -> Audio & Studio Sync.",
        sketchType = HelpSketchType.HEADPHONE_SWITCH
    ),
    VisualHelpItem(
        id = "backpack_mode",
        category = HelpCategory.POWER,
        title = "Top Bar Default Device Switcher, Quick Share & Backpack Guard",
        badge = "Top App Bar",
        summary = "Tap the top status pill to switch your Default Device, 1-tap wake an idle device, or toggle Remote Hotspot. Tap the Share icon for instant Quick Share & Clipboard Sync, or the Backpack icon to dim the OLED screen in your bag.",
        howToUse = "Tap the Top Bar status pill to switch/wake your Default Device, or tap the Share icon to send files and clipboard text from any tab.",
        sketchType = HelpSketchType.BACKPACK_SHIELD
    ),
    VisualHelpItem(
        id = "keep_alive_health",
        category = HelpCategory.POWER,
        title = "Sleep Auto-Reconnect & Wake-on-Demand Command Queue",
        badge = "Settings -> Network",
        summary = "Automatically heals Bluetooth and Wi-Fi links to your saved Default Device in the background. If you dial a call, send an SMS, or open Remote Files while the Default Device is asleep, SyncBridge queues the action, wakes the link, and dispatches it automatically.",
        howToUse = "Configure 'Auto-Reconnect Default Device' and 'Wake & Queue Calls, SMS & Files' in Settings -> Network & Hotspot.",
        sketchType = HelpSketchType.KEEP_ALIVE_PULSE
    )
)

/**
 * Whole-page (on mobile) or centered popup modal (on tablet) displaying
 * graphical Canvas sketches and minimalist button explanations.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VisualHelpGuideModal(
    isExpandedScreen: Boolean,
    onDismiss: () -> Unit
) {
    var selectedCategory by remember { mutableStateOf(HelpCategory.ALL) }
    val filteredItems = remember(selectedCategory) {
        if (selectedCategory == HelpCategory.ALL) VISUAL_HELP_ITEMS
        else VISUAL_HELP_ITEMS.filter { it.category == selectedCategory }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = if (isExpandedScreen) 0.55f else 0.0f)),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = if (isExpandedScreen) {
                    Modifier
                        .widthIn(max = 640.dp)
                        .fillMaxWidth(0.92f)
                        .fillMaxHeight(0.86f)
                        .clip(RoundedCornerShape(32.dp))
                } else {
                    Modifier.fillMaxSize()
                }.testTag("visual_help_guide_modal"),
                shape = if (isExpandedScreen) RoundedCornerShape(32.dp) else RoundedCornerShape(0.dp),
                color = MaterialTheme.colorScheme.background,
                tonalElevation = 6.dp
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Header
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        tonalElevation = 2.dp
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        modifier = Modifier.size(42.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                Icons.Default.AutoAwesome,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                        }
                                    }
                                    Column {
                                        Text(
                                            "Visual Button & Feature Guide",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.ExtraBold
                                        )
                                        Text(
                                            "Interactive sketches showing how every SyncBridge button works",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                FilledTonalIconButton(
                                    onClick = onDismiss,
                                    modifier = Modifier.testTag("close_visual_help_button")
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Close Help Guide")
                                }
                            }

                            // Pill Category Selector
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                items(HelpCategory.entries) { category ->
                                    val selected = selectedCategory == category
                                    FilterChip(
                                        selected = selected,
                                        onClick = { selectedCategory = category },
                                        shape = RoundedCornerShape(999.dp),
                                        label = {
                                            Text(
                                                category.label,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                category.icon,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // Visual Help Cards List
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp),
                        contentPadding = PaddingValues(vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        items(filteredItems, key = { it.id }) { item ->
                            VisualHelpSketchCard(item = item)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VisualHelpSketchCard(item: VisualHelpItem) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("help_card_${item.id}"),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Animated Graphical Sketch Canvas Banner
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(118.dp),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f)
            ) {
                AnimatedFeatureSketchCanvas(sketchType = item.sketchType)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    item.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        item.badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                item.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 18.sp
            )

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Default.TouchApp,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        item.howToUse,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun AnimatedFeatureSketchCanvas(sketchType: HelpSketchType) {
    val infiniteTransition = rememberInfiniteTransition(label = "sketch_anim")
    val progress by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "progress"
    )
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )

    val primary = MaterialTheme.colorScheme.primary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val secondary = MaterialTheme.colorScheme.secondary
    val onSurface = MaterialTheme.colorScheme.onSurface

    Canvas(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        val cy = size.height / 2f
        val leftX = size.width * 0.2f
        val rightX = size.width * 0.8f
        val midX = size.width * 0.5f

        // Background subtle rotating Material triangle
        rotate(degrees = progress * 360f, pivot = Offset(midX, cy)) {
            val triRadius = 34.dp.toPx()
            val path = Path().apply {
                for (i in 0..2) {
                    val angle = Math.toRadians((i * 120.0) - 90.0)
                    val x = midX + (triRadius * cos(angle)).toFloat()
                    val y = cy + (triRadius * sin(angle)).toFloat()
                    if (i == 0) moveTo(x, y) else lineTo(x, y)
                }
                close()
            }
            drawPath(path, color = primary.copy(alpha = 0.1f), style = Stroke(width = 3.dp.toPx()))
        }

        when (sketchType) {
            HelpSketchType.ROLES_BRIDGE -> {
                // Host phone on left, Companion tablet on right, bidirectional signal packets
                drawRoundRect(
                    color = primary,
                    topLeft = Offset(leftX - 18.dp.toPx(), cy - 28.dp.toPx()),
                    size = Size(36.dp.toPx(), 56.dp.toPx()),
                    cornerRadius = CornerRadius(8.dp.toPx()),
                    style = Stroke(width = 3.dp.toPx())
                )
                drawRoundRect(
                    color = tertiary,
                    topLeft = Offset(rightX - 30.dp.toPx(), cy - 24.dp.toPx()),
                    size = Size(60.dp.toPx(), 48.dp.toPx()),
                    cornerRadius = CornerRadius(10.dp.toPx()),
                    style = Stroke(width = 3.dp.toPx())
                )
                val packetX = leftX + (rightX - leftX) * progress
                drawLine(
                    color = primary.copy(alpha = 0.35f),
                    start = Offset(leftX + 22.dp.toPx(), cy),
                    end = Offset(rightX - 34.dp.toPx(), cy),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawCircle(color = primary, radius = 6.dp.toPx() * pulse, center = Offset(packetX, cy))
            }

            HelpSketchType.CALL_SMS_RELAY -> {
                // Incoming call wave -> Host SIM -> Companion headset/SMS bubble
                drawCircle(
                    color = primary.copy(alpha = 0.22f),
                    radius = 22.dp.toPx() * pulse,
                    center = Offset(leftX, cy)
                )
                drawCircle(color = primary, radius = 10.dp.toPx(), center = Offset(leftX, cy))
                val waveX = leftX + (rightX - leftX) * progress
                drawRoundRect(
                    color = tertiary,
                    topLeft = Offset(waveX - 12.dp.toPx(), cy - 8.dp.toPx()),
                    size = Size(24.dp.toPx(), 16.dp.toPx()),
                    cornerRadius = CornerRadius(6.dp.toPx())
                )
                drawCircle(
                    color = secondary,
                    radius = 16.dp.toPx(),
                    center = Offset(rightX, cy),
                    style = Stroke(width = 3.dp.toPx())
                )
            }

            HelpSketchType.STUDIO_SYNC_GROUP -> {
                // Central Studio broadcaster + 3 synchronized speaker nodes pulsing together
                drawCircle(color = primary, radius = 14.dp.toPx() * pulse, center = Offset(leftX, cy))
                val targets = listOf(
                    Offset(rightX, cy - 24.dp.toPx()),
                    Offset(rightX, cy),
                    Offset(rightX, cy + 24.dp.toPx())
                )
                targets.forEach { target ->
                    drawLine(
                        color = tertiary.copy(alpha = 0.45f),
                        start = Offset(leftX + 14.dp.toPx(), cy),
                        end = target,
                        strokeWidth = 2.dp.toPx()
                    )
                    val dotX = leftX + (target.x - leftX) * progress
                    val dotY = cy + (target.y - cy) * progress
                    drawCircle(color = tertiary, radius = 4.dp.toPx(), center = Offset(dotX, dotY))
                    drawCircle(color = secondary, radius = 8.dp.toPx() * pulse, center = target)
                }
            }

            HelpSketchType.HEADPHONE_SWITCH -> {
                // Two phones routing into one central headphone arc
                drawRoundRect(
                    color = primary,
                    topLeft = Offset(leftX - 14.dp.toPx(), cy - 22.dp.toPx()),
                    size = Size(28.dp.toPx(), 44.dp.toPx()),
                    cornerRadius = CornerRadius(6.dp.toPx()),
                    style = Stroke(width = 2.5.dp.toPx())
                )
                drawRoundRect(
                    color = secondary,
                    topLeft = Offset(rightX - 14.dp.toPx(), cy - 22.dp.toPx()),
                    size = Size(28.dp.toPx(), 44.dp.toPx()),
                    cornerRadius = CornerRadius(6.dp.toPx()),
                    style = Stroke(width = 2.5.dp.toPx())
                )
                drawCircle(
                    color = tertiary,
                    radius = 18.dp.toPx() * pulse,
                    center = Offset(midX, cy),
                    style = Stroke(width = 3.5.dp.toPx())
                )
            }

            HelpSketchType.BACKPACK_SHIELD -> {
                // Dimmed OLED shield protecting battery/thermals
                drawRoundRect(
                    color = onSurface.copy(alpha = 0.2f),
                    topLeft = Offset(midX - 24.dp.toPx(), cy - 30.dp.toPx()),
                    size = Size(48.dp.toPx(), 60.dp.toPx()),
                    cornerRadius = CornerRadius(12.dp.toPx())
                )
                drawCircle(
                    color = primary,
                    radius = 18.dp.toPx() * pulse,
                    center = Offset(midX, cy),
                    style = Stroke(width = 3.dp.toPx())
                )
            }

            HelpSketchType.KEEP_ALIVE_PULSE -> {
                // Heartbeat ECG wave between two nodes
                drawCircle(color = primary, radius = 9.dp.toPx(), center = Offset(leftX, cy))
                drawCircle(color = tertiary, radius = 9.dp.toPx(), center = Offset(rightX, cy))
                val path = Path().apply {
                    moveTo(leftX + 12.dp.toPx(), cy)
                    lineTo(midX - 24.dp.toPx(), cy)
                    lineTo(midX - 10.dp.toPx(), cy - 18.dp.toPx() * pulse)
                    lineTo(midX + 6.dp.toPx(), cy + 18.dp.toPx() * pulse)
                    lineTo(midX + 20.dp.toPx(), cy)
                    lineTo(rightX - 12.dp.toPx(), cy)
                }
                drawPath(path, color = primary, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
            }
        }
    }
}

/**
 * Replaces the old Developer Diagnostics & Packet Inspector raw JSON/code card
 * with a clean, user-friendly Connection Health & Deep-Sleep Keep-Alive card.
 */
@Composable
fun ConnectionHealthKeepAliveCard(
    uiState: SyncBridgeUiState,
    peers: List<PeerDeviceState> = emptyList(),
    onToggleExpandDetails: () -> Unit = {},
    onSendHeartbeatPulseNow: () -> Unit
) {
    val activePeer: PeerDeviceState? = remember(peers, uiState.defaultPeerId) {
        peers.find { it.deviceId == uiState.defaultPeerId || it.isDefaultPeer } ?: peers.firstOrNull()
    }

    val signalPercent = when {
        activePeer != null && activePeer.wifiSignalPercent > 0 -> activePeer.wifiSignalPercent
        activePeer != null && activePeer.btSignalPercent > 0 -> activePeer.btSignalPercent
        activePeer != null -> 92
        uiState.transportHealth.tcpConnectedCount > 0 || uiState.transportHealth.bluetoothConnectedCount > 0 -> 88
        else -> 0
    }

    val transportLabel = when {
        activePeer != null && activePeer.activeTransport != TransportType.NONE ->
            activePeer.activeTransport.name.replace("_", " ")
        uiState.transportHealth.tcpConnectedCount > 0 -> "WI-FI LAN / HOTSPOT"
        uiState.transportHealth.bluetoothConnectedCount > 0 -> "BLUETOOTH RFCOMM"
        else -> "Standby (Waiting for Peer)"
    }

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("connection_health_keepalive_card"),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { onToggleExpandDetails() }
                    .testTag("developer_diagnostics_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(42.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.Favorite,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Column {
                        Text(
                            "Connection Health & Deep-Sleep Monitor",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            "Auto-Heal always active • Tap for TX/RX counters",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = "Toggle Diagnostics",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }

            // Signal Strength & Link Pill Metrics
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = if (transportLabel.contains("BLUETOOTH", ignoreCase = true))
                                Icons.Default.BluetoothConnected else Icons.Default.Wifi,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Column {
                            Text(
                                "Signal Strength",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                if (signalPercent > 0) "$signalPercent% ($transportLabel)" else "Standby • Ready",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                FilledTonalButton(
                    onClick = onSendHeartbeatPulseNow,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .height(54.dp)
                        .testTag("send_keepalive_pulse_button")
                ) {
                    Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Pulse Now", fontWeight = FontWeight.Bold)
                }
            }

            AnimatedVisibility(visible = uiState.developerDiagnosticsEnabled) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("raw_tx_rx_counters_card"),
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val intervalSec = (uiState.transportHealth.heartbeatIntervalMs / 1000L).coerceAtLeast(1L)
                            Text(
                                "Heartbeat: ${uiState.transportHealth.powerTier.label} (Every ${intervalSec}s)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "Pulses Sent: ${uiState.transportHealth.txPacketCount} • Received: ${uiState.transportHealth.rxPacketCount}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("live_packet_traffic_card"),
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Auto-Heal Status: ${uiState.transportHealth.lastWatchdogNote}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                uiState.transportHealth.powerStatusNote,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }
                }
            }
        }
    }
}
