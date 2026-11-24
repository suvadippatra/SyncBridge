package com.omni.syncbridge.ui.comms

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.mesh.MeshChatMessage
import com.omni.syncbridge.mesh.MeshPeerSummary
import com.omni.syncbridge.mesh.OfflineMeshUiState

/**
 * Minimalist Dual-Radio E2E Offline Mesh Chat View (BLE L2CAP + Wi-Fi Aware NAN + LAN/BT).
 * Adapts automatically between compact mobile single-pane and wide tablet/desktop split-pane
 * (Mesh Peer Roster on left -> E2E Chat thread on right) with Broadcast (*) and 1:1 X3DH targeting.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OfflineMeshChatView(
    meshState: OfflineMeshUiState,
    onSendMessage: (text: String, targetDeviceId: String) -> Unit,
    onTypingChanged: (Boolean) -> Unit,
    onSendVoiceNoteMarker: (targetDeviceId: String) -> Unit,
    onPlayVoiceClip: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var draft by remember { mutableStateOf("") }
    var selectedTargetId by remember { mutableStateOf("*") }

    val selectedPeer = remember(selectedTargetId, meshState.peers) {
        meshState.peers.firstOrNull { it.deviceId == selectedTargetId }
    }
    val visibleMessages = remember(meshState.messages, selectedTargetId) {
        if (selectedTargetId == "*") {
            meshState.messages
        } else {
            meshState.messages.filter { msg ->
                msg.targetDeviceId == selectedTargetId ||
                    msg.senderDeviceId == selectedTargetId ||
                    msg.targetDeviceId == "*"
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("offline_mesh_chat_view")
    ) {
        val isSplitPane = maxWidth >= 700.dp

        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            // Compact radio link status strip (non-interactive status pills: E2E / L2CAP / NAN / LAN / Queued)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MeshRadioStatusPill(
                    icon = Icons.Default.Lock,
                    label = if (meshState.verifiedPeerKeysCount > 0) "E2E:${meshState.verifiedPeerKeysCount}" else "E2E",
                    active = true
                )
                MeshRadioStatusPill(
                    icon = Icons.Default.Bluetooth,
                    label = if (meshState.l2capStatus.isListening) "L2CAP:${meshState.l2capStatus.listeningPsm}" else "L2CAP",
                    active = meshState.l2capStatus.isListening
                )
                MeshRadioStatusPill(
                    icon = Icons.Default.Wifi,
                    label = if (meshState.nanStatus.isAttached) "NAN:${meshState.nanStatus.discoveredPeers}" else "NAN",
                    active = meshState.nanStatus.isAttached
                )
                MeshRadioStatusPill(
                    icon = Icons.Default.Lan,
                    label = "LAN",
                    active = meshState.lanBridgeActive
                )
                if (meshState.queuedEnvelopeCount > 0) {
                    MeshRadioStatusPill(
                        icon = Icons.Default.Schedule,
                        label = "Q:${meshState.queuedEnvelopeCount}",
                        active = false
                    )
                }
            }

            if (isSplitPane) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("offline_mesh_split_pane")
                ) {
                    MeshPeerRosterPane(
                        peers = meshState.peers,
                        selectedTargetId = selectedTargetId,
                        onSelectTarget = { selectedTargetId = it },
                        modifier = Modifier
                            .weight(0.32f)
                            .fillMaxHeight()
                    )
                    VerticalDivider()
                    MeshChatThreadPane(
                        meshState = meshState,
                        messages = visibleMessages,
                        selectedTargetId = selectedTargetId,
                        selectedPeer = selectedPeer,
                        draft = draft,
                        onDraftChanged = { next ->
                            draft = next
                            onTypingChanged(next.isNotBlank())
                        },
                        onSend = {
                            if (draft.isNotBlank()) {
                                onSendMessage(draft, selectedTargetId)
                                draft = ""
                                onTypingChanged(false)
                            }
                        },
                        onSendVoice = { onSendVoiceNoteMarker(selectedTargetId) },
                        onPlayVoiceClip = onPlayVoiceClip,
                        modifier = Modifier
                            .weight(0.68f)
                            .fillMaxHeight()
                    )
                }
            } else {
                if (meshState.peers.isNotEmpty()) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("offline_mesh_peer_chips")
                    ) {
                        item(key = "broadcast_all") {
                            FilterChip(
                                selected = selectedTargetId == "*",
                                onClick = { selectedTargetId = "*" },
                                label = { Text("All Nearby", maxLines = 1) },
                                leadingIcon = {
                                    Icon(Icons.Default.Groups, contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                            )
                        }
                        items(meshState.peers, key = { it.deviceId }) { peer ->
                            FilterChip(
                                selected = selectedTargetId == peer.deviceId,
                                onClick = { selectedTargetId = peer.deviceId },
                                label = { Text(peer.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (peer.hasVerifiedX3dhKeys) Icons.Default.VerifiedUser else Icons.Default.Devices,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            )
                        }
                    }
                }

                MeshChatThreadPane(
                    meshState = meshState,
                    messages = visibleMessages,
                    selectedTargetId = selectedTargetId,
                    selectedPeer = selectedPeer,
                    draft = draft,
                    onDraftChanged = { next ->
                        draft = next
                        onTypingChanged(next.isNotBlank())
                    },
                    onSend = {
                        if (draft.isNotBlank()) {
                            onSendMessage(draft, selectedTargetId)
                            draft = ""
                            onTypingChanged(false)
                        }
                    },
                    onSendVoice = { onSendVoiceNoteMarker(selectedTargetId) },
                    onPlayVoiceClip = onPlayVoiceClip,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun MeshPeerRosterPane(
    peers: List<MeshPeerSummary>,
    selectedTargetId: String,
    onSelectTarget: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier.testTag("offline_mesh_peer_roster")
    ) {
        item(key = "roster_broadcast") {
            MeshPeerRosterItem(
                title = "All Nearby",
                badge = "Broadcast",
                isVerified = true,
                selected = selectedTargetId == "*",
                onClick = { onSelectTarget("*") },
                testTag = "mesh_peer_all"
            )
        }
        items(peers, key = { it.deviceId }) { peer ->
            MeshPeerRosterItem(
                title = peer.displayName,
                badge = if (peer.hasVerifiedX3dhKeys) "X3DH" else "Mesh",
                isVerified = peer.hasVerifiedX3dhKeys,
                selected = selectedTargetId == peer.deviceId,
                onClick = { onSelectTarget(peer.deviceId) },
                testTag = "mesh_peer_${peer.deviceId}"
            )
        }
    }
}

@Composable
private fun MeshPeerRosterItem(
    title: String,
    badge: String,
    isVerified: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = if (title == "All Nearby") Icons.Default.Groups else if (isVerified) Icons.Default.VerifiedUser else Icons.Default.Devices,
                    contentDescription = null,
                    tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = badge,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun MeshChatThreadPane(
    meshState: OfflineMeshUiState,
    messages: List<MeshChatMessage>,
    selectedTargetId: String,
    selectedPeer: MeshPeerSummary?,
    draft: String,
    onDraftChanged: (String) -> Unit,
    onSend: () -> Unit,
    onSendVoice: () -> Unit,
    onPlayVoiceClip: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
    ) {
        if (messages.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                Text(
                    text = meshState.statusNote,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("offline_mesh_message_list")
            ) {
                items(messages, key = { it.id }) { msg ->
                    MeshChatBubble(
                        message = msg,
                        onPlayVoiceClip = onPlayVoiceClip
                    )
                }
            }
        }

        if (meshState.typingPeers.isNotEmpty()) {
            Text(
                text = "${meshState.typingPeers.joinToString(", ") { it.displayName }} typing...",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = onDraftChanged,
                placeholder = {
                    Text(
                        if (selectedTargetId == "*" || selectedPeer == null) {
                            "Encrypted mesh message"
                        } else {
                            "X3DH to ${selectedPeer.displayName}"
                        }
                    )
                },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("offline_mesh_input")
            )
            IconButton(
                onClick = onSendVoice,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("offline_mesh_ptt_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Mic,
                    contentDescription = if (meshState.isRecordingVoicePtt) "Stop & Send PTT Voice" else "Record PTT Voice",
                    tint = if (meshState.isRecordingVoicePtt) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            FilledTonalIconButton(
                onClick = onSend,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("offline_mesh_send_button")
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send Mesh Message")
            }
        }
    }
}

@Composable
private fun MeshRadioStatusPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (active) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (active) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}

@Composable
private fun MeshChatBubble(
    message: MeshChatMessage,
    onPlayVoiceClip: (String) -> Unit
) {
    val alignment = if (message.isFromLocal) Alignment.End else Alignment.Start
    val container = if (message.isFromLocal) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val onContainer = if (message.isFromLocal) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Column(
        horizontalAlignment = alignment,
        modifier = Modifier.fillMaxWidth()
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = container,
            modifier = Modifier.widthIn(max = 360.dp)
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                if (!message.isFromLocal) {
                    Text(
                        text = message.senderName,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                val clipBase64 = message.voiceClipBase64
                if (clipBase64.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        IconButton(
                            onClick = { onPlayVoiceClip(clipBase64) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("mesh_voice_play_${message.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = "Play Voice Clip",
                                tint = onContainer
                            )
                        }
                        Text(
                            text = message.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = onContainer
                        )
                    }
                } else {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = onContainer
                    )
                }
                Spacer(Modifier.height(1.dp))
                Text(
                    text = buildString {
                        append(message.deliveryStatus.label)
                        if (message.targetDeviceId != "*") append(" · Direct")
                        if (message.hopsUsed > 0) append(" · ${message.hopsUsed} hop")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = onContainer.copy(alpha = 0.72f)
                )
            }
        }
    }
}
