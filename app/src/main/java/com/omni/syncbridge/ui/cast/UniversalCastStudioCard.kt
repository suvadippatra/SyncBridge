package com.omni.syncbridge.ui.cast

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.cast.CastOperatingMode
import com.omni.syncbridge.cast.CastProtocolType
import com.omni.syncbridge.cast.UniversalCastUiState

private enum class CastSubPage {
    MENU,
    SYNCBRIDGE_DIRECT,
    GOOGLE_CAST_SENDER,
    GOOGLE_CAST_RECEIVER
}

/**
 * Capability-aware Universal Cast & Wireless Desktop Sheet/Card with individual sub-pages
 * and zero truncated chips or sub-heading clutter.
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
    var currentSubPage by remember { mutableStateOf(CastSubPage.MENU) }

    val isSenderActive = castState.mode == CastOperatingMode.SENDER_CAST ||
        castState.mode == CastOperatingMode.SENDER_MIRACAST ||
        castState.mode == CastOperatingMode.SENDER_VIRTUAL_DESKTOP

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("universal_cast_studio_card"),
        shape = RoundedCornerShape(22.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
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
                    if (currentSubPage != CastSubPage.MENU) {
                        IconButton(
                            onClick = { currentSubPage = CastSubPage.MENU },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to Cast Menu"
                            )
                        }
                    } else {
                        Icon(
                            imageVector = if (castState.mode == CastOperatingMode.IDLE) {
                                Icons.Default.Cast
                            } else {
                                Icons.Default.CastConnected
                            },
                            contentDescription = "Screen Cast",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    Text(
                        text = when (currentSubPage) {
                            CastSubPage.MENU -> "Screen Cast & Desktop"
                            CastSubPage.SYNCBRIDGE_DIRECT -> "SyncBridge Peer Cast"
                            CastSubPage.GOOGLE_CAST_SENDER -> "Google Cast Sender"
                            CastSubPage.GOOGLE_CAST_RECEIVER -> "Google Cast Receiver"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (currentSubPage == CastSubPage.GOOGLE_CAST_SENDER) {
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
            }

            if (isSenderActive) {
                Button(
                    onClick = onStopCastSender,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("stop_cast_sender_button"),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.StopCircle,
                        contentDescription = "Stop Cast",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Stop Casting", fontWeight = FontWeight.Bold)
                }
            }

            AnimatedContent(
                targetState = currentSubPage,
                label = "cast_subpage_transition"
            ) { page ->
                when (page) {
                    CastSubPage.MENU -> {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            // 1. SyncBridge Low-Latency Peer Cast (Relevant when connected to SyncBridge peer or direct IP)
                            CastOptionRowCard(
                                title = if (connectedPeers.isNotEmpty()) {
                                    "Cast to ${connectedPeers.first().deviceName}"
                                } else {
                                    "SyncBridge Direct Cast & PC Mode"
                                },
                                icon = Icons.Default.DesktopWindows,
                                badgeText = if (connectedPeers.isNotEmpty()) "Connected" else null,
                                onClick = {
                                    onSelectProtocol(CastProtocolType.SYNCBRIDGE_DIRECT)
                                    currentSubPage = CastSubPage.SYNCBRIDGE_DIRECT
                                },
                                testTag = "cast_option_syncbridge_direct"
                            )

                            // 2. Google Cast Sender (TVs & Chromecasts on LAN)
                            CastOptionRowCard(
                                title = "Google Cast to TV",
                                icon = Icons.Default.Tv,
                                badgeText = if (castState.discoveredSinks.isNotEmpty()) {
                                    "${castState.discoveredSinks.size} Found"
                                } else null,
                                onClick = {
                                    onSelectProtocol(CastProtocolType.GOOGLE_CAST)
                                    onStartDiscovery()
                                    currentSubPage = CastSubPage.GOOGLE_CAST_SENDER
                                },
                                testTag = "cast_option_google_cast_sender"
                            )

                            // 3. Google Cast Receiver Page (Turn this device into a Cast display screen)
                            CastOptionRowCard(
                                title = "Google Cast Receiver Screen",
                                icon = Icons.Default.CastConnected,
                                badgeText = if (castState.receiverEnabled) "Active" else null,
                                onClick = {
                                    onSelectProtocol(CastProtocolType.GOOGLE_CAST)
                                    currentSubPage = CastSubPage.GOOGLE_CAST_RECEIVER
                                },
                                testTag = "cast_option_google_cast_receiver"
                            )
                        }
                    }

                    CastSubPage.SYNCBRIDGE_DIRECT -> {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (connectedPeers.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    connectedPeers.filter { !it.ipAddress.isNullOrBlank() }.forEach { peer ->
                                        AssistChip(
                                            onClick = { targetIpInput = peer.ipAddress.orEmpty() },
                                            label = {
                                                Text(
                                                    text = peer.deviceName,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        )
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = targetIpInput,
                                onValueChange = { targetIpInput = it },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("cast_target_ip_input"),
                                label = { Text("Peer IP Address") },
                                singleLine = true,
                                shape = RoundedCornerShape(18.dp)
                            )

                            if (!isSenderActive) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    FilledTonalButton(
                                        onClick = { onStartCastSender(targetIpInput, false) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("start_screen_cast_button"),
                                        shape = RoundedCornerShape(16.dp)
                                    ) {
                                        Icon(Icons.Default.Cast, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Mirror Screen", maxLines = 1)
                                    }

                                    Button(
                                        onClick = { onStartCastSender(targetIpInput, true) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("start_desktop_cast_button"),
                                        shape = RoundedCornerShape(16.dp)
                                    ) {
                                        Icon(Icons.Default.DesktopWindows, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("PC Mode 1080p", maxLines = 1)
                                    }
                                }
                            }
                        }
                    }

                    CastSubPage.GOOGLE_CAST_SENDER -> {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (castState.discoveredSinks.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    castState.discoveredSinks.take(4).forEach { sink ->
                                        Surface(
                                            shape = RoundedCornerShape(14.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(14.dp))
                                                .clickable { targetIpInput = sink.ipAddress }
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    Icon(Icons.Default.Tv, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Text(
                                                        text = sink.friendlyName,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        fontWeight = FontWeight.SemiBold
                                                    )
                                                }
                                                Text(
                                                    text = sink.ipAddress,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = targetIpInput,
                                onValueChange = { targetIpInput = it },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("cast_target_ip_input"),
                                label = { Text("Google Cast TV IP") },
                                singleLine = true,
                                shape = RoundedCornerShape(18.dp)
                            )

                            if (!isSenderActive) {
                                Button(
                                    onClick = { onStartCastSender(targetIpInput, false) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("start_screen_cast_button"),
                                    shape = RoundedCornerShape(16.dp)
                                ) {
                                    Icon(Icons.Default.Cast, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Start Google Cast", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    CastSubPage.GOOGLE_CAST_RECEIVER -> {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Enable Cast Receiver Display",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Switch(
                                        checked = castState.receiverEnabled,
                                        onCheckedChange = onToggleReceiverMode,
                                        modifier = Modifier.testTag("cast_receiver_mode_switch")
                                    )
                                }
                            }

                            if (castState.receiverEnabled) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(210.dp)
                                        .clip(RoundedCornerShape(16.dp))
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
                                            shape = RoundedCornerShape(999.dp)
                                        ) {
                                            Text(
                                                text = "Waiting for incoming stream...",
                                                color = Color.White,
                                                style = MaterialTheme.typography.labelSmall,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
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
}

@Composable
private fun CastOptionRowCard(
    title: String,
    icon: ImageVector,
    badgeText: String?,
    onClick: () -> Unit,
    testTag: String
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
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
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = title,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!badgeText.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
