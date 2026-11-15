package com.omni.syncbridge.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SpeakerGroup
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.TabletMac
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.exoplayer.ExoPlayer
import com.omni.syncbridge.AudioEngineState
import com.omni.syncbridge.ControlPacket
import com.omni.syncbridge.MediaSyncAction
import com.omni.syncbridge.MultiSpeakerAudioEngine
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.StudioStreamType
import androidx.compose.material3.FilterChip
import kotlin.math.roundToInt

@Composable
fun AudioSyncScreen(
    audioState: AudioEngineState,
    peers: List<PeerDeviceState>,
    localDeviceId: String = "local",
    localDeviceName: String = "This Device",
    isHubRole: Boolean = true,
    isExpanded: Boolean = false,
    exoPlayer: ExoPlayer? = null,
    onRequestMediaProjection: () -> Unit,
    onStopCapture: () -> Unit,
    onToggleLiveMic: () -> Unit = {},
    onToggleReceiver: () -> Unit,
    onRunNtpClockSync: () -> Unit,
    onPickLocalMedia: () -> Unit,
    onCreateBroadcastGroup: (StudioStreamType) -> Unit = {},
    onCreateBroadcastGroupWithPeers: (StudioStreamType, Set<String>) -> Unit = { type, _ ->
        onCreateBroadcastGroup(type)
    },
    onRespondToGroupInvite: (Boolean) -> Unit = {},
    onToggleSpeakerMember: (String, Boolean) -> Unit = { _, _ -> },
    onDispatchMediaAction: (MediaSyncAction) -> Unit,
    onSeekToPositionMs: (Long) -> Unit = { pos ->
        exoPlayer?.seekTo(pos)
        onDispatchMediaAction(MediaSyncAction.SEEK_TO)
    },
    onSeekDeltaMs: (Long) -> Unit = { delta ->
        if (delta >= 0L) onDispatchMediaAction(MediaSyncAction.SKIP_FORWARD_10S)
        else onDispatchMediaAction(MediaSyncAction.SKIP_BACKWARD_10S)
    },
    onSetActionDelayMs: (Long) -> Unit,
    onSetSpeakerDelayMs: (Long) -> Unit,
    onSetPeerSpeakerDelayMs: (String, Long) -> Unit
) {
    var calibrationExpanded by remember { mutableStateOf(false) }
    var selectedBroadcastMode by remember(audioState.activeStreamType) {
        mutableStateOf(audioState.activeStreamType)
    }
    var selectedPeerIds by remember(peers) {
        mutableStateOf(peers.take(2).map { it.deviceId }.toSet())
    }
    var dismissedStatusMessage by remember(audioState.statusMessage) { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("audio_sync_screen_list"),
        contentPadding = PaddingValues(horizontal = if (isExpanded) 24.dp else 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 0A. System / MediaProjection / Live Mic Status & Error Banner
        val statusMsg = audioState.statusMessage
        if (!statusMsg.isNullOrBlank() && !dismissedStatusMessage) {
            val isExpiredToken = statusMsg.contains("expired", ignoreCase = true) ||
                statusMsg.contains("single-use", ignoreCase = true) ||
                statusMsg.contains("consent", ignoreCase = true)
            val isBankingPause = audioState.isPausedByBankingGuard
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("audio_status_message_banner"),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isExpiredToken) {
                            MaterialTheme.colorScheme.errorContainer
                        } else if (isBankingPause) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        }
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = if (isExpiredToken) Icons.Default.Warning else Icons.Default.Info,
                            contentDescription = "Status",
                            tint = if (isExpiredToken) {
                                MaterialTheme.colorScheme.error
                            } else if (isBankingPause) {
                                MaterialTheme.colorScheme.onTertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            modifier = Modifier.size(22.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = statusMsg,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = if (isExpiredToken) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else if (isBankingPause) {
                                    MaterialTheme.colorScheme.onTertiaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            if (isExpiredToken) {
                                Spacer(modifier = Modifier.height(6.dp))
                                FilledTonalButton(
                                    onClick = onRequestMediaProjection,
                                    modifier = Modifier.height(30.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                                ) {
                                    Text("Re-grant Consent", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        IconButton(
                            onClick = { dismissedStatusMessage = true },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Dismiss",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }

        // 0. Incoming Studio Broadcast Group Invite Banner (Receiver Side)
        val pendingInvite = audioState.incomingGroupInvite
        if (pendingInvite != null) {
            item {
                IncomingStudioInviteBanner(
                    invite = pendingInvite,
                    onAccept = { onRespondToGroupInvite(true) },
                    onDecline = { onRespondToGroupInvite(false) }
                )
            }
        } else if (audioState.isReceiving || (!isHubRole && audioState.activeGroupId != null)) {
            item {
                ReceiverSyncedPlaybackBanner(
                    audioState = audioState,
                    onLeaveOrStop = onToggleReceiver
                )
            }
        }

        // 1. Host Broadcast Group & 4-Source Studio Selector Card
        item {
            HostBroadcastGroupStudioCard(
                peers = peers.take(2),
                selectedPeerIds = selectedPeerIds,
                selectedMode = selectedBroadcastMode,
                onTogglePeerSelection = { peerId ->
                    selectedPeerIds = if (selectedPeerIds.contains(peerId)) {
                        selectedPeerIds - peerId
                    } else if (selectedPeerIds.size < 2) {
                        selectedPeerIds + peerId
                    } else {
                        selectedPeerIds
                    }
                },
                onSelectMode = { mode ->
                    selectedBroadcastMode = mode
                },
                onCreateGroupAndInvite = {
                    val targetPeers = if (selectedPeerIds.isEmpty()) {
                        peers.take(2).map { it.deviceId }.toSet()
                    } else {
                        selectedPeerIds
                    }
                    onCreateBroadcastGroupWithPeers(selectedBroadcastMode, targetPeers)
                    when (selectedBroadcastMode) {
                        StudioStreamType.LOCAL_AUDIO, StudioStreamType.LOCAL_VIDEO -> {
                            if (audioState.currentMediaTitle.isNullOrBlank()) {
                                onPickLocalMedia()
                            }
                        }
                        StudioStreamType.LIVE_MIC -> {
                            if (!audioState.isLiveMicCapturing) {
                                onToggleLiveMic()
                            }
                        }
                        StudioStreamType.SYSTEM_AUDIO -> {
                            if (!audioState.isCapturing || audioState.isLiveMicCapturing) {
                                onRequestMediaProjection()
                            }
                        }
                    }
                }
            )
        }

        // 1b. Quick Source Action Cards (System Audio, Local Audio/Video, Live Mic)
        item {
            VisualSourceSelectorRow(
                audioState = audioState,
                onStartOrStopLiveCapture = {
                    if (audioState.isCapturing && !audioState.isLiveMicCapturing) {
                        onStopCapture()
                    } else {
                        selectedBroadcastMode = StudioStreamType.SYSTEM_AUDIO
                        onCreateBroadcastGroup(StudioStreamType.SYSTEM_AUDIO)
                        onRequestMediaProjection()
                    }
                },
                onPickLocalMedia = {
                    if (selectedBroadcastMode != StudioStreamType.LOCAL_VIDEO) {
                        selectedBroadcastMode = StudioStreamType.LOCAL_AUDIO
                    }
                    onCreateBroadcastGroup(selectedBroadcastMode)
                    onPickLocalMedia()
                },
                onToggleLiveMic = {
                    if (!audioState.isLiveMicCapturing) {
                        selectedBroadcastMode = StudioStreamType.LIVE_MIC
                        onCreateBroadcastGroup(StudioStreamType.LIVE_MIC)
                    }
                    onToggleLiveMic()
                }
            )
        }

        // 2. Center Now-Playing Deck (Large artwork/video/visualizer, track title, live seek bar, tactile transport buttons)
        item {
            NowPlayingStudioDeck(
                audioState = audioState,
                exoPlayer = exoPlayer,
                onDispatchMediaAction = onDispatchMediaAction,
                onSeekToPositionMs = onSeekToPositionMs,
                onSeekDeltaMs = onSeekDeltaMs,
                onStop = {
                    when {
                        audioState.isLiveMicCapturing -> onToggleLiveMic()
                        audioState.isCapturing -> onStopCapture()
                        audioState.isReceiving -> onToggleReceiver()
                        else -> onDispatchMediaAction(MediaSyncAction.STOP)
                    }
                },
                onPickLocalMedia = onPickLocalMedia,
                onToggleReceiver = onToggleReceiver
            )
        }

        // 3. Connected Speakers Group (Spotify Connect / Apple AirPlay style with Host Group Invite & Live Mute Toggles)
        item {
            ConnectedSpeakersGroupCard(
                localDeviceId = localDeviceId,
                localDeviceName = localDeviceName,
                peers = peers,
                audioState = audioState,
                onInvitePeersToGroup = {
                    onCreateBroadcastGroupWithPeers(selectedBroadcastMode, selectedPeerIds)
                },
                onToggleSpeaker = { id, enabled ->
                    onToggleSpeakerMember(id, enabled)
                }
            )
        }

        // 4. Collapsible 'Acoustic Sync & Delay Calibration' Accordion Card
        item {
            AcousticCalibrationAccordionCard(
                audioState = audioState,
                peers = peers,
                expanded = calibrationExpanded,
                onToggleExpand = { calibrationExpanded = !calibrationExpanded },
                onRunNtpClockSync = onRunNtpClockSync,
                onSetActionDelayMs = onSetActionDelayMs,
                onSetSpeakerDelayMs = onSetSpeakerDelayMs,
                onSetPeerSpeakerDelayMs = onSetPeerSpeakerDelayMs
            )
        }
    }
}

@Composable
private fun HostBroadcastGroupStudioCard(
    peers: List<PeerDeviceState>,
    selectedPeerIds: Set<String>,
    selectedMode: StudioStreamType,
    onTogglePeerSelection: (String) -> Unit,
    onSelectMode: (StudioStreamType) -> Unit,
    onCreateGroupAndInvite: () -> Unit
) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("host_broadcast_group_studio_card"),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Host Broadcast Group & 4-Source Studio",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            // Connected devices selection (up to 2)
            if (peers.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    peers.forEach { peer ->
                        val isSelected = selectedPeerIds.contains(peer.deviceId)
                        FilterChip(
                            selected = isSelected,
                            onClick = { onTogglePeerSelection(peer.deviceId) },
                            label = {
                                Text(
                                    text = peer.customAliasName ?: peer.deviceName,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("group_peer_select_${peer.deviceId}")
                        )
                    }
                }
            }

            // 4 Broadcast Mode Selector Chips (2x2 Grid for 360dp readiness)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedMode == StudioStreamType.LOCAL_AUDIO,
                    onClick = { onSelectMode(StudioStreamType.LOCAL_AUDIO) },
                    label = { Text("Music / Audio File", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("mode_chip_music_audio")
                )
                FilterChip(
                    selected = selectedMode == StudioStreamType.LOCAL_VIDEO,
                    onClick = { onSelectMode(StudioStreamType.LOCAL_VIDEO) },
                    label = { Text("Video Sync", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("mode_chip_video_sync")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedMode == StudioStreamType.LIVE_MIC,
                    onClick = { onSelectMode(StudioStreamType.LIVE_MIC) },
                    label = { Text("Live Mic", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("mode_chip_live_mic")
                )
                FilterChip(
                    selected = selectedMode == StudioStreamType.SYSTEM_AUDIO,
                    onClick = { onSelectMode(StudioStreamType.SYSTEM_AUDIO) },
                    label = { Text("Captured App Audio", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("mode_chip_captured_app_audio")
                )
            }

            Button(
                onClick = onCreateGroupAndInvite,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("create_sharing_group_button"),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.SpeakerGroup, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Create Sharing Group & Send Invites")
            }
        }
    }
}

@Composable
private fun ReceiverSyncedPlaybackBanner(
    audioState: AudioEngineState,
    onLeaveOrStop: () -> Unit
) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("receiver_synced_playback_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Joined Studio Group · Synced Playback Active",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Text(
                    text = audioState.currentMediaTitle ?: MultiSpeakerAudioEngine.formatStreamTypeLabel(audioState.activeStreamType),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                )
            }
            OutlinedButton(
                onClick = onLeaveOrStop,
                modifier = Modifier.testTag("leave_studio_group_button")
            ) {
                Text("Leave")
            }
        }
    }
}

@Composable
private fun IncomingStudioInviteBanner(
    invite: ControlPacket.StudioGroupInvitePacket,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    val streamLabel = MultiSpeakerAudioEngine.formatStreamTypeLabel(invite.streamType)
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("incoming_studio_invite_card"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Host invited you to join Studio Group (${invite.hostName} · $streamLabel)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            if (!invite.mediaTitle.isNullOrBlank()) {
                Text(
                    text = "Now playing: ${invite.mediaTitle}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
            ) {
                OutlinedButton(
                    onClick = onDecline,
                    modifier = Modifier.testTag("decline_studio_invite_button")
                ) {
                    Text("Decline")
                }
                Button(
                    onClick = onAccept,
                    modifier = Modifier.testTag("accept_studio_invite_button")
                ) {
                    Text("Accept & Join")
                }
            }
        }
    }
}

@Composable
private fun VisualSourceSelectorRow(
    audioState: AudioEngineState,
    onStartOrStopLiveCapture: () -> Unit,
    onPickLocalMedia: () -> Unit,
    onToggleLiveMic: () -> Unit
) {
    val isSystemCapturing = audioState.isCapturing && !audioState.isLiveMicCapturing
    val isMicCapturing = audioState.isLiveMicCapturing
    val hasLocalMedia = !audioState.currentMediaTitle.isNullOrBlank()

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Card 1: Stream Any App Audio (YouTube, Spotify, Browser via Live Capture)
            ElevatedCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onStartOrStopLiveCapture() }
                    .testTag("start_capture_button"),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = if (isSystemCapturing) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    }
                )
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
                        Surface(
                            shape = CircleShape,
                            color = if (isSystemCapturing) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.GraphicEq,
                                    contentDescription = null,
                                    tint = if (isSystemCapturing) {
                                        MaterialTheme.colorScheme.onPrimary
                                    } else {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    }
                                )
                            }
                        }

                        if (isSystemCapturing) {
                            AnimatedEqualizerWave(
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .width(44.dp)
                                    .height(24.dp)
                            )
                        }
                    }

                    Text(
                        text = if (isSystemCapturing) "Streaming App Audio" else "Stream Any App Audio",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (isSystemCapturing) "Tap to stop live capture" else "YouTube, Spotify, Browser",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Card 2: Play Local Audio / Video File (automatically proxied to all connected speakers)
            ElevatedCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onPickLocalMedia() }
                    .testTag("pick_local_media_button"),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = if (hasLocalMedia && !audioState.isCapturing) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    }
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (audioState.isLocalVideoStream) Icons.Default.Movie else Icons.Default.AudioFile,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }

                    Text(
                        text = "Play Local Audio / Video",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Synced across all speakers",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Card 3: Live Microphone Broadcast (48kHz Low-Latency Megaphone / Intercom to Group)
        ElevatedCard(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleLiveMic() }
                .testTag("toggle_live_mic_button"),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.elevatedCardColors(
                containerColor = if (isMicCapturing) {
                    MaterialTheme.colorScheme.tertiaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                }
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
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (isMicCapturing) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = null,
                                tint = if (isMicCapturing) {
                                    MaterialTheme.colorScheme.onTertiary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Column {
                        Text(
                            text = if (isMicCapturing) "Broadcasting Live Microphone" else "Live Microphone Broadcast",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (isMicCapturing) "Tap to stop live 48kHz PCM mic stream" else "Stream voice / room audio to group",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (isMicCapturing) {
                    AnimatedEqualizerWave(
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier
                            .width(40.dp)
                            .height(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun NowPlayingStudioDeck(
    audioState: AudioEngineState,
    exoPlayer: ExoPlayer?,
    onDispatchMediaAction: (MediaSyncAction) -> Unit,
    onSeekToPositionMs: (Long) -> Unit,
    onSeekDeltaMs: (Long) -> Unit,
    onStop: () -> Unit,
    onPickLocalMedia: () -> Unit,
    onToggleReceiver: () -> Unit
) {
    var isUserDraggingSlider by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val isLiveActive = audioState.isCapturing || audioState.isReceiving || audioState.isPlayingLocalMedia
    val hasMediaLoaded = !audioState.currentMediaTitle.isNullOrBlank()
    val isVideoTitle = audioState.isLocalVideoStream ||
        audioState.activeStreamType == StudioStreamType.LOCAL_VIDEO ||
        (audioState.currentMediaTitle?.let { name ->
            MultiSpeakerAudioEngine.isLikelyVideoTitleOrUrl(name, audioState.currentMediaUri)
        } ?: false)

    val headlineTitle = when {
        audioState.isLiveMicCapturing -> "Live Microphone (${audioState.activeAudioTransportLabel})"
        audioState.isCapturing -> "Live App Audio (${audioState.activeAudioTransportLabel})"
        audioState.isReceiving -> "Receiving Synced Multi-Speaker Audio"
        !audioState.currentMediaTitle.isNullOrBlank() -> audioState.currentMediaTitle
        else -> "Ready to Play or Broadcast"
    }

    val effectiveProgress = if (isUserDraggingSlider) {
        dragFraction
    } else {
        audioState.playbackProgressFraction
    }

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("now_playing_deck_card"),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (isVideoTitle && exoPlayer != null) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(190.dp)
                        .testTag("studio_video_surface_container"),
                    shape = RoundedCornerShape(16.dp),
                    color = Color.Black
                ) {
                    com.omni.syncbridge.audio.ProportionalPlayerView(
                        exoPlayer = exoPlayer,
                        modifier = Modifier
                            .fillMaxSize()
                            .aspectRatio(16f / 9f)
                    )
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (isLiveActive) {
                            AnimatedEqualizerWave(
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .width(160.dp)
                                    .height(58.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.MusicNote,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.65f),
                                modifier = Modifier.size(48.dp)
                            )
                        }
                    }
                }
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = headlineTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = when {
                        audioState.bestRttMs > 0L -> "Sub-35ms Drift Lock Armed · Offset ${audioState.syncedClockOffsetMs}ms"
                        audioState.isReceiving -> "Companion Speaker Receiver Active"
                        else -> "Select an audio source above or join as a companion speaker"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }

            if (hasMediaLoaded) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Slider(
                        value = effectiveProgress,
                        onValueChange = { fraction ->
                            isUserDraggingSlider = true
                            dragFraction = fraction
                        },
                        onValueChangeFinished = {
                            val dur = audioState.playbackDurationMs.takeIf { it > 0L }
                                ?: exoPlayer?.duration?.takeIf { it > 0L }
                                ?: 60_000L
                            val targetMs = (dur * dragFraction).toLong().coerceAtLeast(0L)
                            onSeekToPositionMs(targetMs)
                            isUserDraggingSlider = false
                        },
                        valueRange = 0f..1f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("local_media_seek_slider")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = formatDurationMs(audioState.playbackPositionMs),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = formatDurationMs(audioState.playbackDurationMs),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Tactile Transport Controls: -10s, Play/Pause, +10s, Stop
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { onSeekDeltaMs(-10_000L) },
                    enabled = hasMediaLoaded,
                    modifier = Modifier.testTag("skip_backward_10s_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Replay10,
                        contentDescription = "Rewind 10 seconds"
                    )
                }

                FilledIconButton(
                    onClick = {
                        if (hasMediaLoaded) {
                            val action = if (audioState.isPlayingLocalMedia) {
                                MediaSyncAction.PAUSE
                            } else {
                                MediaSyncAction.PLAY
                            }
                            onDispatchMediaAction(action)
                        } else {
                            onPickLocalMedia()
                        }
                    },
                    modifier = Modifier
                        .size(60.dp)
                        .testTag("play_pause_local_media_button")
                ) {
                    Icon(
                        imageVector = if (audioState.isPlayingLocalMedia) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (audioState.isPlayingLocalMedia) "Pause" else "Play",
                        modifier = Modifier.size(30.dp)
                    )
                }

                IconButton(
                    onClick = { onSeekDeltaMs(10_000L) },
                    enabled = hasMediaLoaded,
                    modifier = Modifier.testTag("skip_forward_10s_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Forward10,
                        contentDescription = "Skip Forward 10 seconds"
                    )
                }

                IconButton(
                    onClick = onStop,
                    enabled = isLiveActive || hasMediaLoaded,
                    modifier = Modifier.testTag("stop_local_media_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = "Stop Playback"
                    )
                }
            }

            // Companion Speaker Receiver Quick Toggle Row
            FilledTonalButton(
                onClick = onToggleReceiver,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(if (audioState.isReceiving) "stop_receiver_button" else "start_receiver_button"),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Headphones,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (audioState.isReceiving) {
                        "Stop Companion Speaker Receiver"
                    } else {
                        "Join as Companion Speaker Receiver"
                    }
                )
            }
        }
    }
}

private fun formatDurationMs(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L).toInt()
    val min = totalSec / 60
    val sec = totalSec % 60
    return "%d:%02d".format(min, sec)
}

@Composable
private fun ConnectedSpeakersGroupCard(
    localDeviceId: String,
    localDeviceName: String,
    peers: List<PeerDeviceState>,
    audioState: AudioEngineState,
    onInvitePeersToGroup: () -> Unit,
    onToggleSpeaker: (String, Boolean) -> Unit
) {
    val isLocalEnabled = !audioState.mutedGroupMemberIds.contains(localDeviceId) &&
        !audioState.mutedGroupMemberIds.contains("local")

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("connected_speakers_group_card"),
        shape = RoundedCornerShape(20.dp)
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.SpeakerGroup,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Connected Speakers Group",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (peers.isNotEmpty()) {
                        FilledTonalButton(
                            onClick = onInvitePeersToGroup,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("invite_group_peers_button")
                        ) {
                            Text("Invite Group", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = "${peers.size + 1} Active",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            // Primary Speaker: This Device
            SpeakerNodeRow(
                speakerId = "local",
                title = "$localDeviceName (This Device)",
                subtitle = "Master Clock · Offset +${audioState.masterSpeakerDelayMs}ms",
                isTablet = false,
                enabled = isLocalEnabled,
                onToggle = { onToggleSpeaker("local", it) }
            )

            // Connected Secondary Phones / Tablets
            peers.forEach { peer ->
                val isTablet = peer.isTablet
                val peerOffset = audioState.perDeviceOffsetsMs[peer.deviceId] ?: 0L
                val sign = if (peerOffset >= 0L) "+$peerOffset" else "$peerOffset"
                val isPeerMuted = audioState.mutedGroupMemberIds.contains(peer.deviceId)
                val isJoined = audioState.joinedGroupMemberIds.isEmpty() ||
                    audioState.joinedGroupMemberIds.contains(peer.deviceId)
                val statusTag = if (audioState.joinedGroupMemberIds.contains(peer.deviceId)) {
                    "Joined Group"
                } else if (audioState.invitedGroupPeerIds.contains(peer.deviceId)) {
                    "Invite Sent"
                } else {
                    "Synced Speaker"
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SpeakerNodeRow(
                    speakerId = peer.deviceId,
                    title = peer.customAliasName ?: peer.deviceName,
                    subtitle = "$statusTag · Calibration ${sign}ms · ${peer.batteryPct}%",
                    isTablet = isTablet,
                    enabled = isJoined && !isPeerMuted,
                    onToggle = { onToggleSpeaker(peer.deviceId, it) }
                )
            }
        }
    }
}

@Composable
private fun SpeakerNodeRow(
    speakerId: String,
    title: String,
    subtitle: String,
    isTablet: Boolean,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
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
                color = if (enabled) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (isTablet) Icons.Default.TabletMac else Icons.Default.PhoneAndroid,
                        contentDescription = null,
                        tint = if (enabled) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Switch(
            checked = enabled,
            onCheckedChange = onToggle,
            modifier = Modifier.testTag("speaker_toggle_$speakerId")
        )
    }
}

@Composable
private fun AcousticCalibrationAccordionCard(
    audioState: AudioEngineState,
    peers: List<PeerDeviceState>,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onRunNtpClockSync: () -> Unit,
    onSetActionDelayMs: (Long) -> Unit,
    onSetSpeakerDelayMs: (Long) -> Unit,
    onSetPeerSpeakerDelayMs: (String, Long) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ntp_clock_card"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleExpand() }
                    .testTag("toggle_acoustic_calibration_accordion"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = "Acoustic Sync & Delay Calibration",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (audioState.bestRttMs > 0L) {
                                "Clock Offset ${audioState.syncedClockOffsetMs}ms · Min RTT ${audioState.bestRttMs}ms"
                            } else {
                                "5-Ping Clock Sync · Action & Speaker Delays"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse Calibration" else "Expand Calibration"
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    HorizontalDivider()

                    // 5-Ping NTP Clock Sync Button
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Sub-Millisecond Clock Lock",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Offset: ${audioState.syncedClockOffsetMs} ms · Min RTT: ${audioState.bestRttMs} ms",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FilledTonalButton(
                            onClick = onRunNtpClockSync,
                            modifier = Modifier.testTag("run_ntp_sync_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Sync,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("5-Ping Sync")
                        }
                    }

                    // Slider 1: Play/Pause Action Delay (50-500ms)
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Play/Pause Action Delay",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "${audioState.actionDelayMs} ms",
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Slider(
                            value = audioState.actionDelayMs.toFloat(),
                            onValueChange = { onSetActionDelayMs(it.roundToInt().toLong()) },
                            valueRange = 50f..500f,
                            modifier = Modifier.testTag("action_delay_slider")
                        )
                    }

                    // Slider 2: Main Speaker Delay (0-500ms)
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Main Speaker Delay",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "${audioState.masterSpeakerDelayMs} ms",
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                        Slider(
                            value = audioState.masterSpeakerDelayMs.toFloat(),
                            onValueChange = { onSetSpeakerDelayMs(it.roundToInt().toLong()) },
                            valueRange = 0f..500f,
                            modifier = Modifier.testTag("speaker_delay_slider")
                        )
                    }

                    // Per-Device Fine Acoustic Calibration (-100ms to +100ms)
                    if (peers.isNotEmpty()) {
                        HorizontalDivider()
                        Text(
                            text = "Per-Speaker Acoustic Trim (-100ms to +100ms)",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        peers.forEach { peer ->
                            val currentOffset = audioState.perDeviceOffsetsMs[peer.deviceId] ?: 0L
                            Column {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = peer.customAliasName ?: peer.deviceName,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Text(
                                        text = "${if (currentOffset >= 0L) "+$currentOffset" else "$currentOffset"} ms",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                                Slider(
                                    value = currentOffset.toFloat(),
                                    onValueChange = {
                                        onSetPeerSpeakerDelayMs(peer.deviceId, it.roundToInt().toLong())
                                    },
                                    valueRange = -100f..100f,
                                    modifier = Modifier.testTag("peer_delay_slider_${peer.deviceId}")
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
private fun AnimatedEqualizerWave(
    color: Color,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "eq_wave")
    val b1 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(tween(420, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "b1"
    )
    val b2 by transition.animateFloat(
        initialValue = 0.85f,
        targetValue = 0.30f,
        animationSpec = infiniteRepeatable(tween(360, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "b2"
    )
    val b3 by transition.animateFloat(
        initialValue = 0.40f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(500, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "b3"
    )
    val b4 by transition.animateFloat(
        initialValue = 0.75f,
        targetValue = 0.20f,
        animationSpec = infiniteRepeatable(tween(440, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "b4"
    )

    val bars = listOf(b1, b2, b3, b4, b2, b3)
    Canvas(modifier = modifier) {
        val count = bars.size
        val spacing = size.width / (count * 2f)
        val barWidth = spacing * 1.1f
        bars.forEachIndexed { index, ratio ->
            val h = (size.height * ratio).coerceAtLeast(4.dp.toPx())
            val x = index * (barWidth + spacing) + spacing / 2f
            val y = (size.height - h) / 2f
            drawRoundRect(
                color = color,
                topLeft = Offset(x, y),
                size = Size(barWidth, h),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}
