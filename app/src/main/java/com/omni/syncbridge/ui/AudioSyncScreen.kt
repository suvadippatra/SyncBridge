package com.omni.syncbridge.ui

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.SpeakerGroup
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.TabletMac
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import com.omni.syncbridge.AudioEngineState
import com.omni.syncbridge.MediaSyncAction
import com.omni.syncbridge.MultiSpeakerAudioEngine
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.StudioStreamType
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
    onCreatePasswordBroadcastGroup: (StudioStreamType, Set<String>, Boolean, String) -> Unit = { type, peerIds, _, _ ->
        onCreateBroadcastGroupWithPeers(type, peerIds)
    },
    onRespondToGroupInvite: (Boolean) -> Unit = {},
    onRespondToGroupInviteWithPassword: (Boolean, String) -> Unit = { accepted, _ ->
        onRespondToGroupInvite(accepted)
    },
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
    onToggleAudioTrack: () -> Unit = {},
    onToggleSubtitles: () -> Unit = {},
    onCloseMediaPlayer: () -> Unit = { onDispatchMediaAction(MediaSyncAction.STOP) },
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
    var usePasswordGroup by remember(audioState.isGroupPasswordProtected) {
        mutableStateOf(audioState.isGroupPasswordProtected)
    }
    var groupPasswordDraft by remember(audioState.groupPassword) {
        mutableStateOf(audioState.groupPassword)
    }
    var dismissedStatusMessage by remember(audioState.statusMessage) { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("audio_sync_screen_list"),
        contentPadding = PaddingValues(horizontal = if (isExpanded) 24.dp else 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 0. Status Banner (only when informative or error)
        val statusMsg = audioState.statusMessage
        if (!statusMsg.isNullOrBlank() && statusMsg != "Ready" && !dismissedStatusMessage) {
            val isExpiredToken = statusMsg.contains("expired", ignoreCase = true) ||
                statusMsg.contains("single-use", ignoreCase = true) ||
                statusMsg.contains("consent", ignoreCase = true) ||
                statusMsg.contains("incorrect", ignoreCase = true)
            val isBankingPause = audioState.isPausedByBankingGuard
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("audio_status_message_banner"),
                    shape = RoundedCornerShape(18.dp),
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
                            modifier = Modifier.size(20.dp)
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
                            if (isExpiredToken && statusMsg.contains("consent", ignoreCase = true)) {
                                Spacer(modifier = Modifier.height(6.dp))
                                FilledTonalButton(
                                    onClick = onRequestMediaProjection,
                                    shape = RoundedCornerShape(999.dp),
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

        // 1. Incoming Studio Broadcast Group Invite Banner (Visible on all connected secondary devices)
        val pendingInvite = audioState.incomingGroupInvite
        if (pendingInvite != null) {
            item {
                IncomingStudioInviteBanner(
                    invite = pendingInvite,
                    onAccept = { enteredPw -> onRespondToGroupInviteWithPassword(true, enteredPw) },
                    onDecline = { onRespondToGroupInviteWithPassword(false, "") }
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

        // 2. Top Synchronized Movie & Music Player Tile (Hidden until a media file or stream is active!)
        if (audioState.hasActiveMediaOrStream) {
            item {
                SynchronizedTopMediaPlayerDeck(
                    audioState = audioState,
                    exoPlayer = exoPlayer,
                    onDispatchMediaAction = onDispatchMediaAction,
                    onSeekToPositionMs = onSeekToPositionMs,
                    onSeekDeltaMs = onSeekDeltaMs,
                    onToggleAudioTrack = onToggleAudioTrack,
                    onToggleSubtitles = onToggleSubtitles,
                    onStopAndClose = {
                        when {
                            audioState.isLiveMicCapturing -> onToggleLiveMic()
                            audioState.isCapturing -> onStopCapture()
                            audioState.isReceiving -> onToggleReceiver()
                            else -> onCloseMediaPlayer()
                        }
                    }
                )
            }
        }

        // 3. The 4 Fundamental Studio Source Cards:
        //    (1) Stream Audio / Video File, (2) Live Mic Broadcast, (3) Capture System/App Audio
        item {
            VisualSourceSelectorRow(
                audioState = audioState,
                onStartOrStopLiveCapture = {
                    if (audioState.isCapturing && !audioState.isLiveMicCapturing) {
                        onStopCapture()
                    } else {
                        selectedBroadcastMode = StudioStreamType.SYSTEM_AUDIO
                        onCreatePasswordBroadcastGroup(
                            StudioStreamType.SYSTEM_AUDIO,
                            selectedPeerIds,
                            usePasswordGroup,
                            groupPasswordDraft
                        )
                        onRequestMediaProjection()
                    }
                },
                onPickLocalMedia = {
                    if (selectedBroadcastMode != StudioStreamType.LOCAL_VIDEO) {
                        selectedBroadcastMode = StudioStreamType.LOCAL_AUDIO
                    }
                    onCreatePasswordBroadcastGroup(
                        selectedBroadcastMode,
                        selectedPeerIds,
                        usePasswordGroup,
                        groupPasswordDraft
                    )
                    onPickLocalMedia()
                },
                onToggleLiveMic = {
                    if (!audioState.isLiveMicCapturing) {
                        selectedBroadcastMode = StudioStreamType.LIVE_MIC
                        onCreatePasswordBroadcastGroup(
                            StudioStreamType.LIVE_MIC,
                            selectedPeerIds,
                            usePasswordGroup,
                            groupPasswordDraft
                        )
                    }
                    onToggleLiveMic()
                }
            )
        }

        // 4. Fundamental Card #4: Create Broadcast Group (Stream to All Secondary Devices OR Password-Protected Group)
        item {
            HostBroadcastGroupStudioCard(
                peers = peers.take(2),
                selectedPeerIds = selectedPeerIds,
                selectedMode = selectedBroadcastMode,
                usePasswordGroup = usePasswordGroup,
                groupPasswordDraft = groupPasswordDraft,
                isReceiving = audioState.isReceiving,
                onTogglePeerSelection = { peerId ->
                    selectedPeerIds = if (selectedPeerIds.contains(peerId)) {
                        selectedPeerIds - peerId
                    } else if (selectedPeerIds.size < 2) {
                        selectedPeerIds + peerId
                    } else {
                        selectedPeerIds
                    }
                },
                onSelectMode = { mode -> selectedBroadcastMode = mode },
                onTogglePasswordMode = { usePasswordGroup = it },
                onPasswordDraftChange = { groupPasswordDraft = it },
                onToggleReceiver = onToggleReceiver,
                onCreateGroupAndInvite = {
                    val targetPeers = if (selectedPeerIds.isEmpty()) {
                        peers.take(2).map { it.deviceId }.toSet()
                    } else {
                        selectedPeerIds
                    }
                    onCreatePasswordBroadcastGroup(
                        selectedBroadcastMode,
                        targetPeers,
                        usePasswordGroup,
                        groupPasswordDraft
                    )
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

        // 5. Connected Speakers Group (Per-Speaker Mute Toggles)
        item {
            ConnectedSpeakersGroupCard(
                localDeviceId = localDeviceId,
                localDeviceName = localDeviceName,
                peers = peers,
                audioState = audioState,
                onInvitePeersToGroup = {
                    onCreatePasswordBroadcastGroup(
                        selectedBroadcastMode,
                        selectedPeerIds,
                        usePasswordGroup,
                        groupPasswordDraft
                    )
                },
                onToggleSpeaker = { id, enabled ->
                    onToggleSpeakerMember(id, enabled)
                }
            )
        }

        // 6. Clean Low-Latency Room & Speaker Sync Calibration Card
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
    usePasswordGroup: Boolean,
    groupPasswordDraft: String,
    isReceiving: Boolean,
    onTogglePeerSelection: (String) -> Unit,
    onSelectMode: (StudioStreamType) -> Unit,
    onTogglePasswordMode: (Boolean) -> Unit,
    onPasswordDraftChange: (String) -> Unit,
    onToggleReceiver: () -> Unit,
    onCreateGroupAndInvite: () -> Unit
) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("host_broadcast_group_studio_card"),
        shape = RoundedCornerShape(24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Broadcast Group & Access Control",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (usePasswordGroup) {
                        MaterialTheme.colorScheme.tertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    }
                ) {
                    Text(
                        text = if (usePasswordGroup) "Password Group" else "All Devices",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            // Open to All Secondary Devices vs Selective Password Group Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = !usePasswordGroup,
                    onClick = { onTogglePasswordMode(false) },
                    leadingIcon = {
                        Icon(Icons.Default.LockOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    label = { Text("All Secondary Devices", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("group_access_all_devices_chip")
                )
                FilterChip(
                    selected = usePasswordGroup,
                    onClick = { onTogglePasswordMode(true) },
                    leadingIcon = {
                        Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    label = { Text("Password Group", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("group_access_password_chip")
                )
            }

            AnimatedVisibility(visible = usePasswordGroup) {
                OutlinedTextField(
                    value = groupPasswordDraft,
                    onValueChange = onPasswordDraftChange,
                    singleLine = true,
                    shape = RoundedCornerShape(999.dp),
                    label = { Text("Group Password / PIN (selective join)") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("studio_group_password_input")
                )
            }

            // Connected devices selection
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
                            shape = RoundedCornerShape(999.dp),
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

            // 4 Broadcast Mode Selector Chips (2x2 Grid)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedMode == StudioStreamType.LOCAL_AUDIO,
                    onClick = { onSelectMode(StudioStreamType.LOCAL_AUDIO) },
                    shape = RoundedCornerShape(999.dp),
                    label = { Text("Music / Audio File", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("mode_chip_music_audio")
                )
                FilterChip(
                    selected = selectedMode == StudioStreamType.LOCAL_VIDEO,
                    onClick = { onSelectMode(StudioStreamType.LOCAL_VIDEO) },
                    shape = RoundedCornerShape(999.dp),
                    label = { Text("Movie / Video Sync", maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                    shape = RoundedCornerShape(999.dp),
                    label = { Text("Live Mic", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("mode_chip_live_mic")
                )
                FilterChip(
                    selected = selectedMode == StudioStreamType.SYSTEM_AUDIO,
                    onClick = { onSelectMode(StudioStreamType.SYSTEM_AUDIO) },
                    shape = RoundedCornerShape(999.dp),
                    label = { Text("System / App Audio", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("mode_chip_captured_app_audio")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onCreateGroupAndInvite,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("create_sharing_group_button"),
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Icon(Icons.Default.SpeakerGroup, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (usePasswordGroup) "Create Locked Group" else "Broadcast to Group",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                FilledTonalButton(
                    onClick = onToggleReceiver,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.testTag(if (isReceiving) "stop_receiver_button" else "start_receiver_button")
                ) {
                    Icon(Icons.Default.Headphones, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isReceiving) "Stop Receiver" else "Join Receiver",
                        maxLines = 1
                    )
                }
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
        shape = RoundedCornerShape(22.dp),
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
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.testTag("leave_studio_group_button")
            ) {
                Text("Leave")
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
            // Card 1: Stream Audio / Video File (Movie & Music Synchronized Player)
            ElevatedCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onPickLocalMedia() }
                    .testTag("pick_local_media_button"),
                shape = RoundedCornerShape(24.dp),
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
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        modifier = Modifier.size(42.dp)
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
                        text = "Stream File (Video/Music)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Live synchronized movie & music player",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Card 2: Capture System / App Audio (Bluetooth Speaker style)
            ElevatedCard(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onStartOrStopLiveCapture() }
                    .testTag("start_capture_button"),
                shape = RoundedCornerShape(24.dp),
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
                    verticalArrangement = Arrangement.spacedBy(8.dp)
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
                            modifier = Modifier.size(42.dp)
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
                                    .height(22.dp)
                            )
                        }
                    }

                    Text(
                        text = if (isSystemCapturing) "Streaming System Audio" else "Capture System Audio",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (isSystemCapturing) "Tap to stop capture" else "Use phones as wireless speakers",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Card 3: Live Microphone Broadcast (Meeting / Large Speaker PA)
        ElevatedCard(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleLiveMic() }
                .testTag("toggle_live_mic_button"),
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.elevatedCardColors(
                containerColor = if (isMicCapturing) {
                    MaterialTheme.colorScheme.tertiaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                }
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (isMicCapturing) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = null,
                                tint = if (isMicCapturing) {
                                    MaterialTheme.colorScheme.onTertiary
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Column {
                        Text(
                            text = if (isMicCapturing) "Broadcasting Live Microphone" else "Live Microphone (Meeting Speaker)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (isMicCapturing) "Tap to stop live 48kHz mic broadcast" else "Turn connected devices into a meeting PA speaker",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (isMicCapturing) {
                    AnimatedEqualizerWave(
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier
                            .width(42.dp)
                            .height(22.dp)
                    )
                }
            }
        }
    }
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
        shape = RoundedCornerShape(24.dp)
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
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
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

            SpeakerNodeRow(
                speakerId = "local",
                title = "$localDeviceName (This Device)",
                subtitle = "Master Clock · Delay +${audioState.masterSpeakerDelayMs}ms",
                isTablet = false,
                enabled = isLocalEnabled,
                onToggle = { onToggleSpeaker("local", it) }
            )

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
                    subtitle = "$statusTag · Trim ${sign}ms · ${peer.batteryPct}%",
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
        shape = RoundedCornerShape(24.dp),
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
                            text = "Low-Latency Room & Speaker Sync",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (audioState.bestRttMs > 0L) {
                                "Clock Offset ${audioState.syncedClockOffsetMs}ms · RTT ${audioState.bestRttMs}ms"
                            } else {
                                "Automatic Wi-Fi / Hotspot low-latency alignment"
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
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    HorizontalDivider()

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
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.testTag("run_ntp_sync_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Sync,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sync Now")
                        }
                    }

                    // Room Acoustic Presets (Ultra-Low Wi-Fi, Balanced, Bluetooth Buffer)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = audioState.masterSpeakerDelayMs <= 60L,
                            onClick = {
                                onSetActionDelayMs(90L)
                                onSetSpeakerDelayMs(45L)
                            },
                            shape = RoundedCornerShape(999.dp),
                            label = { Text("Wi-Fi Ultra-Low (45ms)", maxLines = 1) },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = audioState.masterSpeakerDelayMs in 61L..160L,
                            onClick = {
                                onSetActionDelayMs(180L)
                                onSetSpeakerDelayMs(120L)
                            },
                            shape = RoundedCornerShape(999.dp),
                            label = { Text("Balanced (120ms)", maxLines = 1) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Play/Pause Sync Lead Time",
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

                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Host Speaker Buffer",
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

                    if (peers.isNotEmpty()) {
                        HorizontalDivider()
                        peers.forEach { peer ->
                            val currentOffset = audioState.perDeviceOffsetsMs[peer.deviceId] ?: 0L
                            Column {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "${peer.customAliasName ?: peer.deviceName} Trim",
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
