package com.omni.syncbridge.ui.cast

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.cast.CastOperatingMode
import com.omni.syncbridge.cast.CastProtocolType
import com.omni.syncbridge.cast.UniversalCastUiState

/**
 * Bi-Directional Universal Cast, Miracast Wi-Fi Display & Wireless Desktop (1080p60) Card
 * displayed inside the Studio tab.
 */
@Composable
fun UniversalCastStudioCard(
    castState: UniversalCastUiState,
    connectedPeers: List<PeerDeviceState>,
    onSelectProtocol: (CastProtocolType) -> Unit,
    onToggleReceiverMode: (Boolean) -> Unit,
    onAttachReceiverSurface: (android.view.Surface?) -> Unit,
    onStartDiscovery: () -> Unit,
    onStartCastSender: (targetIp: String, enableDesktopMode: Boolean) -> Unit,
    onStopCastSender: () -> Unit
) {
    val defaultPeerIp = remember(connectedPeers, castState.discoveredSinks) {
        connectedPeers.firstOrNull { !it.ipAddress.isNullOrBlank() }?.ipAddress
            ?: castState.discoveredSinks.firstOrNull()?.ipAddress
            ?: ""
    }
    var targetIpInput by remember(defaultPeerIp) { mutableStateOf(defaultPeerIp) }

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("universal_cast_studio_card"),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header Row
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
                        imageVector = if (castState.mode == CastOperatingMode.IDLE) {
                            Icons.Default.Cast
                        } else {
                            Icons.Default.CastConnected
                        },
                        contentDescription = "Universal Cast",
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Universal Cast & Desktop",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Receiver",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Switch(
                        checked = castState.receiverEnabled,
                        onCheckedChange = onToggleReceiverMode,
                        modifier = Modifier.testTag("cast_receiver_mode_switch")
                    )
                }
            }

            // Protocol Selector Chips (Google Cast V2 vs Miracast WFD)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CastProtocolType.entries.forEach { proto ->
                    FilterChip(
                        selected = castState.selectedProtocol == proto,
                        onClick = { onSelectProtocol(proto) },
                        label = {
                            Text(
                                text = proto.label,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1
                            )
                        }
                    )
                }
                Spacer(Modifier.weight(1f))
                IconButton(
                    onClick = onStartDiscovery,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Scan Cast Devices",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // Discovered Sinks quick pills
            if (castState.discoveredSinks.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    castState.discoveredSinks.take(3).forEach { sink ->
                        AssistChip(
                            onClick = { targetIpInput = sink.ipAddress },
                            label = {
                                Text(
                                    text = "${sink.friendlyName} (${sink.ipAddress})",
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Tv,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        )
                    }
                }
            }

            // Target IP + Sender / Wireless Desktop Mode Controls
            OutlinedTextField(
                value = targetIpInput,
                onValueChange = { targetIpInput = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cast_target_ip_input"),
                label = { Text("Receiver IP (Cast / Miracast / SyncBridge)") },
                singleLine = true,
                shape = RoundedCornerShape(20.dp)
            )

            val isSenderActive = castState.mode == CastOperatingMode.SENDER_CAST ||
                castState.mode == CastOperatingMode.SENDER_MIRACAST ||
                castState.mode == CastOperatingMode.SENDER_VIRTUAL_DESKTOP

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!isSenderActive) {
                    FilledTonalButton(
                        onClick = { onStartCastSender(targetIpInput, false) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("start_screen_cast_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Cast,
                            contentDescription = "Cast Screen",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Cast Screen")
                    }

                    Button(
                        onClick = { onStartCastSender(targetIpInput, true) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("start_desktop_cast_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DesktopWindows,
                            contentDescription = "Wireless Desktop",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("PC Mode 1080p")
                    }
                } else {
                    Button(
                        onClick = onStopCastSender,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("stop_cast_sender_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.StopCircle,
                            contentDescription = "Stop Cast",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Stop Casting (${castState.telemetry.framesTransmitted} frames)")
                    }
                }
            }

            // Inline Hardware H.264 Receiver Surface when Receiver Mode is enabled
            if (castState.receiverEnabled) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(190.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    AndroidView(
                        factory = { ctx ->
                            SurfaceView(ctx).apply {
                                holder.addCallback(object : SurfaceHolder.Callback {
                                    override fun surfaceCreated(holder: SurfaceHolder) {
                                        onAttachReceiverSurface(holder.surface)
                                    }

                                    override fun surfaceChanged(
                                        holder: SurfaceHolder,
                                        format: Int,
                                        width: Int,
                                        height: Int
                                    ) {}

                                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                                        onAttachReceiverSurface(null)
                                    }
                                })
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )

                    if (castState.telemetry.framesReceived == 0L) {
                        Surface(
                            color = Color.Black.copy(alpha = 0.65f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = "Receiver Ready · Google Cast (:8009) & Miracast (:7236)",
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            Text(
                text = castState.statusMessage,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
