package com.omni.syncbridge.audio

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.omni.syncbridge.AudioEngineState
import com.omni.syncbridge.ControlPacket
import com.omni.syncbridge.MediaSyncAction
import com.omni.syncbridge.MultiSpeakerAudioEngine
import com.omni.syncbridge.RemoteFileAndStreamServer
import com.omni.syncbridge.StudioStreamType
import com.omni.syncbridge.transport.TransportRouter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import kotlin.math.abs


/**
 * Wraps the unified Media3 [ExoPlayer] for `LOCAL_AUDIO`, `LOCAL_VIDEO` (`/api/proxy-uri` HTTP 206),
 * and File Explorer remote HTTP 206 streams, with exact `SEEK_TO` scrubbing, 250ms slider polling,
 * and 5-second drift correction (`>35ms` threshold).
 */
internal class SynchronizedMediaPlayerController(
    private val context: Context,
    private val localDeviceId: String,
    private val scope: CoroutineScope,
    private val routerProvider: () -> TransportRouter?,
    private val fileServerProvider: () -> RemoteFileAndStreamServer?,
    private val groupCoordinator: StudioGroupCoordinator,
    private val transport: UdpAndBtAudioTransport,
    private val stateReader: () -> AudioEngineState,
    private val stateUpdater: (AudioEngineState.() -> AudioEngineState) -> Unit
) {
    private var exoPlayer: ExoPlayer? = null
    private var exoReadyListener: Player.Listener? = null
    private var driftCorrectionJob: Job? = null
    private var playbackProgressJob: Job? = null
    private var speedResetJob: Job? = null

    @Volatile
    private var awaitingPeersForMediaUrl: String? = null

    @Volatile
    private var syncPlaybackAnchorTimeMs: Long = 0L

    @Volatile
    private var syncPlaybackAnchorPositionMs: Long = 0L

    private val executionHelper = MediaSyncExecutionHelper(
        localDeviceId = localDeviceId,
        scope = scope,
        routerProvider = routerProvider,
        groupCoordinator = groupCoordinator,
        transport = transport,
        playerProvider = { getOrCreateExoPlayer() },
        stateReader = stateReader,
        stateUpdater = { updater -> stateUpdater { updater(this) } },
        onDriftLoopRequested = { start -> if (start) startDriftCorrectionLoop() else stopDriftCorrectionLoop() },
        onProgressLoopRequested = { start -> if (start) startPlaybackProgressPollingLoop() else stopPlaybackProgressPollingLoop() },
        onAnchorUpdated = { time, pos ->
            syncPlaybackAnchorTimeMs = time
            syncPlaybackAnchorPositionMs = pos
        },
        onDriftCheckRequested = { player, expectedPos -> checkAndCorrectPlayerDrift(player, expectedPos) }
    )

    fun getOrCreateExoPlayer(): ExoPlayer {
        val existing = exoPlayer
        if (existing != null) return existing
        val created = ExoPlayer.Builder(context.applicationContext).build()
        exoPlayer = created
        return created
    }

    fun getExoPlayerOrNull(): ExoPlayer? = exoPlayer

    fun setPlayerVolume(volume: Float) {
        scope.launch(Dispatchers.Main.immediate) {
            runCatching { exoPlayer?.volume = volume }
        }
    }

    fun pauseForEngineDisable() {
        stopDriftCorrectionLoop()
        stopPlaybackProgressPollingLoop()
        scope.launch(Dispatchers.Main.immediate) {
            runCatching { exoPlayer?.pause() }
        }
    }

    fun playRemoteHttpStream(streamUrl: String, title: String? = null, engineEnabled: Boolean) {
        if (!engineEnabled) return
        stopDriftCorrectionLoop()
        awaitingPeersForMediaUrl = null
        val displayTitle = title ?: streamUrl.substringAfterLast('/')
        val isVideo = MultiSpeakerAudioEngine.isLikelyVideoTitleOrUrl(displayTitle, streamUrl)
        stateUpdater {
            copy(
                isStreamingRemoteFile = true,
                isPlayingLocalMedia = true,
                isLocalVideoStream = isVideo,
                currentMediaTitle = displayTitle,
                currentMediaUri = streamUrl,
                statusMessage = "Streaming $displayTitle via HTTP 206"
            )
        }
        scope.launch(Dispatchers.Main.immediate) {
            runCatching {
                val player = getOrCreateExoPlayer()
                exoReadyListener?.let { player.removeListener(it) }
                exoReadyListener = null
                player.volume = if (groupCoordinator.isLocalMuted()) 0f else 1f
                player.setMediaItem(MediaItem.fromUri(streamUrl))
                player.prepare()
                player.play()
            }
        }
        startPlaybackProgressPollingLoop()
    }

    fun stopRemoteHttpStream() {
        stopDriftCorrectionLoop()
        stopPlaybackProgressPollingLoop()
        stateUpdater {
            copy(
                isStreamingRemoteFile = false,
                isPlayingLocalMedia = false,
                playbackPositionMs = 0L,
                statusMessage = "Remote stream closed"
            )
        }
        scope.launch(Dispatchers.Main.immediate) {
            runCatching {
                exoPlayer?.pause()
                exoPlayer?.stop()
            }
        }
    }

    fun closeMediaPlayer() {
        stopDriftCorrectionLoop()
        stopPlaybackProgressPollingLoop()
        awaitingPeersForMediaUrl = null
        val stopCmd = ControlPacket.MediaSyncCommand(
            action = MediaSyncAction.STOP,
            executeAtSyncedTimeMs = transport.getSyncedTimeMs(),
            mediaPositionMs = 0L,
            senderDeviceId = localDeviceId
        )
        executionHelper.sendCommandToTargets(stopCmd, groupCoordinator.resolveMediaSyncTargetIds())
        stateUpdater {
            copy(
                isStreamingRemoteFile = false,
                isPlayingLocalMedia = false,
                isLocalVideoStream = false,
                currentMediaTitle = null,
                currentMediaUri = null,
                currentProxyStreamUrl = null,
                playbackPositionMs = 0L,
                playbackDurationMs = 0L,
                statusMessage = "Ready"
            )
        }
        scope.launch(Dispatchers.Main.immediate) {
            runCatching {
                exoPlayer?.pause()
                exoPlayer?.stop()
                exoPlayer?.clearMediaItems()
            }
        }
    }

    fun toggleSubtitles() {
        val nextEnabled = !stateReader().isSubtitlesEnabled
        stateUpdater {
            copy(
                isSubtitlesEnabled = nextEnabled,
                statusMessage = if (nextEnabled) "Subtitles (CC) enabled" else "Subtitles (CC) hidden"
            )
        }
        scope.launch(Dispatchers.Main.immediate) {
            runCatching {
                val player = exoPlayer ?: return@runCatching
                val params = player.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, !nextEnabled)
                    .build()
                player.trackSelectionParameters = params
            }
        }
    }

    fun cycleAudioTrack() {
        scope.launch(Dispatchers.Main.immediate) {
            runCatching {
                val player = exoPlayer
                val current = stateReader()
                val tracks = current.availableAudioTracks.ifEmpty {
                    listOf("Track 1 (Original Stereo)", "Track 2 (Alternate Audio)")
                }
                val nextIndex = (current.currentAudioTrackIndex + 1) % tracks.size.coerceAtLeast(1)
                if (player != null) {
                    val audioGroups = player.currentTracks.groups.filter {
                        it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO && it.length > 0
                    }
                    if (audioGroups.isNotEmpty()) {
                        val groupIdx = nextIndex % audioGroups.size
                        val selectedGroup = audioGroups[groupIdx]
                        val override = androidx.media3.common.TrackSelectionOverride(selectedGroup.mediaTrackGroup, 0)
                        player.trackSelectionParameters = player.trackSelectionParameters
                            .buildUpon()
                            .setOverrideForType(override)
                            .build()
                    }
                }
                stateUpdater {
                    copy(
                        currentAudioTrackIndex = nextIndex,
                        statusMessage = "Audio Track: ${tracks.getOrElse(nextIndex) { "Track ${nextIndex + 1}" }}"
                    )
                }
            }
        }
    }

    suspend fun castFileToStudio(
        uri: Uri,
        title: String? = null,
        isVideo: Boolean = false
    ) {
        val streamType = if (isVideo) StudioStreamType.LOCAL_VIDEO else StudioStreamType.LOCAL_AUDIO
        val resolvedTitle = title ?: resolveDisplayName(uri) ?: uri.lastPathSegment ?: "Studio Media"
        if (stateReader().activeGroupId == null || stateReader().activeStreamType != streamType) {
            groupCoordinator.createBroadcastGroup(
                streamType = streamType,
                mediaTitle = resolvedTitle
            )
        }
        prepareLocalMedia(uri = uri, title = resolvedTitle, isVideo = isVideo)
    }

    suspend fun prepareLocalMedia(
        uri: Uri,
        title: String? = null,
        isVideo: Boolean? = null
    ) {
        val resolvedTitle = title ?: resolveDisplayName(uri) ?: uri.lastPathSegment ?: "Local Media"
        val detectedVideo = isVideo ?: MultiSpeakerAudioEngine.isLikelyVideoTitleOrUrl(resolvedTitle, uri.toString())
        val streamType = if (detectedVideo) StudioStreamType.LOCAL_VIDEO else StudioStreamType.LOCAL_AUDIO

        val router = routerProvider()
        val fileServer = fileServerProvider() ?: router?.fileAndStreamServer
        val preferredHostIp = router?.health?.value?.localIpv4
            ?: RemoteFileAndStreamServer.resolveLocalHighSpeedIpv4()

        val proxyStreamUrl = fileServer?.registerProxyUri(uri, preferredHostIp)
            ?: preferredHostIp?.let { ip ->
                val port = fileServer?.getListeningPort() ?: RemoteFileAndStreamServer.HTTP_PORT
                val token = fileServer?.sessionTokenProvider?.invoke()
                val tokenParam = token?.takeIf { it.isNotBlank() }?.let { "&token=$it" } ?: ""
                val encoded = URLEncoder.encode(uri.toString(), "UTF-8")
                "http://$ip:$port/api/proxy-uri?uri=$encoded$tokenParam"
            }
            ?: uri.toString()

        val targetPeerIds = groupCoordinator.resolveMediaSyncTargetIds()
        groupCoordinator.resetReadyPeers(targetPeerIds)
        awaitingPeersForMediaUrl = proxyStreamUrl

        withContext(Dispatchers.Main.immediate) {
            runCatching {
                val player = getOrCreateExoPlayer()
                exoReadyListener?.let { player.removeListener(it) }
                exoReadyListener = null
                player.volume = if (groupCoordinator.isLocalMuted()) 0f else 1f
                player.setMediaItem(MediaItem.fromUri(uri))
                player.prepare()
            }
        }

        val currentState = stateReader()
        val loadCommand = ControlPacket.MediaSyncCommand(
            action = MediaSyncAction.LOAD_URL,
            executeAtSyncedTimeMs = transport.getSyncedTimeMs(),
            mediaPositionMs = 0L,
            masterDelayMs = currentState.masterSpeakerDelayMs,
            perDeviceOffsetMs = currentState.perDeviceOffsetsMs,
            mediaUrl = proxyStreamUrl,
            mediaTitle = resolvedTitle,
            senderDeviceId = localDeviceId
        )
        executionHelper.sendCommandToTargets(loadCommand, targetPeerIds)

        stateUpdater {
            copy(
                isStreamingRemoteFile = false,
                isLocalVideoStream = detectedVideo,
                activeStreamType = streamType,
                currentMediaTitle = resolvedTitle,
                currentMediaUri = uri.toString(),
                currentProxyStreamUrl = proxyStreamUrl,
                playbackPositionMs = 0L,
                expectedReadyPeerIds = groupCoordinator.expectedReadyPeers.toSet(),
                readyPeerIds = emptySet(),
                statusMessage = if (targetPeerIds.isEmpty()) {
                    "Loaded: $resolvedTitle ($proxyStreamUrl)"
                } else {
                    "Broadcast LOAD_URL to ${targetPeerIds.size} peer(s) — awaiting READY..."
                }
            )
        }
        startPlaybackProgressPollingLoop()
    }

    fun pushLoadUrlToPeer(peerId: String, proxyUrl: String) {
        val s = stateReader()
        val loadCmd = ControlPacket.MediaSyncCommand(
            action = MediaSyncAction.LOAD_URL,
            executeAtSyncedTimeMs = transport.getSyncedTimeMs(),
            mediaPositionMs = s.playbackPositionMs,
            masterDelayMs = s.masterSpeakerDelayMs,
            perDeviceOffsetMs = s.perDeviceOffsetsMs,
            mediaUrl = proxyUrl,
            mediaTitle = s.currentMediaTitle,
            senderDeviceId = localDeviceId
        )
        routerProvider()?.sendPacket(loadCmd, targetDeviceId = peerId)
    }

    fun seekToExactPositionMs(positionMs: Long): ControlPacket.MediaSyncCommand {
        val targetMs = positionMs.coerceAtLeast(0L)
        stateUpdater { copy(playbackPositionMs = targetMs) }
        return dispatchMediaSyncCommand(
            action = MediaSyncAction.SEEK_TO,
            mediaPositionMs = targetMs
        )
    }

    fun skipForward10s(): ControlPacket.MediaSyncCommand {
        val basePos = stateReader().playbackPositionMs.coerceAtLeast(0L)
        val duration = stateReader().playbackDurationMs
        val targetMs = if (duration > 0L) (basePos + 10_000L).coerceAtMost(duration) else basePos + 10_000L
        stateUpdater { copy(playbackPositionMs = targetMs) }
        return dispatchMediaSyncCommand(
            action = MediaSyncAction.SKIP_FORWARD_10S,
            mediaPositionMs = targetMs
        )
    }

    fun skipBackward10s(): ControlPacket.MediaSyncCommand {
        val targetMs = (stateReader().playbackPositionMs.coerceAtLeast(0L) - 10_000L).coerceAtLeast(0L)
        stateUpdater { copy(playbackPositionMs = targetMs) }
        return dispatchMediaSyncCommand(
            action = MediaSyncAction.SKIP_BACKWARD_10S,
            mediaPositionMs = targetMs
        )
    }

    fun dispatchMediaSyncCommand(
        action: MediaSyncAction,
        mediaPositionMs: Long = 0L,
        mediaUrl: String? = stateReader().currentProxyStreamUrl ?: stateReader().currentMediaUri,
        mediaTitle: String? = stateReader().currentMediaTitle
    ): ControlPacket.MediaSyncCommand {
        val s = stateReader()
        val command = ControlPacket.MediaSyncCommand(
            action = action,
            executeAtSyncedTimeMs = transport.getSyncedTimeMs() + s.actionDelayMs,
            mediaPositionMs = mediaPositionMs,
            masterDelayMs = s.masterSpeakerDelayMs,
            perDeviceOffsetMs = s.perDeviceOffsetsMs,
            mediaUrl = mediaUrl,
            mediaTitle = mediaTitle,
            senderDeviceId = localDeviceId
        )
        executionHelper.sendCommandToTargets(command, groupCoordinator.resolveMediaSyncTargetIds())
        executionHelper.scheduleLocalMediaSyncExecution(command)
        return command
    }

    fun onAllPeersReadyStartPlayback(command: ControlPacket.MediaSyncCommand) {
        awaitingPeersForMediaUrl = null
        val s = stateReader()
        dispatchMediaSyncCommand(
            action = MediaSyncAction.PLAY,
            mediaPositionMs = command.mediaPositionMs.coerceAtLeast(0L),
            mediaUrl = command.mediaUrl ?: s.currentProxyStreamUrl ?: s.currentMediaUri,
            mediaTitle = command.mediaTitle ?: s.currentMediaTitle
        )
    }

    fun handleIncomingMediaSyncCommand(command: ControlPacket.MediaSyncCommand, engineEnabled: Boolean) {
        if (!engineEnabled) return
        if (command.action == MediaSyncAction.READY) {
            groupCoordinator.onPeerReportedReady(command)
            return
        }
        if (command.masterDelayMs >= 0L) {
            transport.setMasterSpeakerDelayMs(command.masterDelayMs)
        }
        command.perDeviceOffsetMs.forEach { (id, offset) ->
            transport.perDeviceOffsetsMs[id] = offset.coerceIn(
                -MultiSpeakerAudioEngine.MAX_PER_DEVICE_OFFSET_MS,
                MultiSpeakerAudioEngine.MAX_PER_DEVICE_OFFSET_MS
            )
        }
        // If this node is the Broadcast Host and a Secondary device triggered PLAY/PAUSE/SEEK,
        // relay the synchronized command to all other joined secondary devices in the group.
        val router = routerProvider()
        if (router != null &&
            router.health.value.isHubRole &&
            command.senderDeviceId.isNotBlank() &&
            command.senderDeviceId != localDeviceId &&
            (command.action == MediaSyncAction.PLAY ||
                command.action == MediaSyncAction.PAUSE ||
                command.action == MediaSyncAction.SEEK_TO ||
                command.action == MediaSyncAction.SKIP_FORWARD_10S ||
                command.action == MediaSyncAction.SKIP_BACKWARD_10S)
        ) {
            val otherPeers = groupCoordinator.resolveMediaSyncTargetIds() - command.senderDeviceId
            if (otherPeers.isNotEmpty()) {
                executionHelper.sendCommandToTargets(command, otherPeers)
            }
        }
        executionHelper.scheduleLocalMediaSyncExecution(command)
    }

    fun checkAndCorrectPlayerDrift(player: ExoPlayer, expectedSyncedPos: Long): Boolean {
        val localPos = player.currentPosition
        val drift = localPos - expectedSyncedPos
        val absDrift = abs(drift)

        return when {
            absDrift < 25L -> {
                if (player.playbackParameters.speed != 1.0f) {
                    player.playbackParameters = PlaybackParameters.DEFAULT
                }
                false
            }
            absDrift <= 150L -> {
                val speed = if (drift < 0) 1.03f else 0.97f
                player.playbackParameters = PlaybackParameters(speed)
                speedResetJob?.cancel()
                speedResetJob = scope.launch {
                    delay(1500L)
                    withContext(Dispatchers.Main.immediate) {
                        runCatching {
                            if (player.playbackParameters.speed != 1.0f) {
                                player.playbackParameters = PlaybackParameters.DEFAULT
                            }
                        }
                    }
                }
                stateUpdater {
                    copy(
                        lastDriftCorrectionMs = drift,
                        statusMessage = "Micro-sync drift adjustment (${drift}ms @ ${speed}x)"
                    )
                }
                true
            }
            else -> {
                val clampedTarget = expectedSyncedPos.coerceAtLeast(0L)
                player.playbackParameters = PlaybackParameters.DEFAULT
                player.seekTo(clampedTarget)
                stateUpdater {
                    copy(
                        playbackPositionMs = clampedTarget,
                        lastDriftCorrectionMs = drift,
                        statusMessage = "Hard drift seek (${drift}ms -> ${clampedTarget}ms)"
                    )
                }
                true
            }
        }
    }

    fun release() {
        speedResetJob?.cancel()
        speedResetJob = null
        stopDriftCorrectionLoop()
        stopPlaybackProgressPollingLoop()
        executionHelper.release()
        scope.launch(Dispatchers.Main.immediate) {
            runCatching {
                exoPlayer?.release()
            }
            exoPlayer = null
        }
    }

    private fun startPlaybackProgressPollingLoop() {
        if (playbackProgressJob?.isActive == true) return
        playbackProgressJob = scope.launch {
            while (isActive) {
                withContext(Dispatchers.Main.immediate) {
                    runCatching {
                        val player = exoPlayer ?: return@runCatching
                        val pos = player.currentPosition.coerceAtLeast(0L)
                        val dur = player.duration.takeIf { it > 0L } ?: stateReader().playbackDurationMs
                        val cur = stateReader()
                        if (pos != cur.playbackPositionMs || dur != cur.playbackDurationMs) {
                            stateUpdater {
                                copy(playbackPositionMs = pos, playbackDurationMs = dur.coerceAtLeast(0L))
                            }
                        }
                    }
                }
                delay(MultiSpeakerAudioEngine.PROGRESS_POLL_INTERVAL_MS)
                val s = stateReader()
                if (!s.isPlayingLocalMedia && !s.isStreamingRemoteFile && s.currentMediaUri == null) break
            }
        }
    }

    private fun stopPlaybackProgressPollingLoop() {
        playbackProgressJob?.cancel()
        playbackProgressJob = null
    }

    private fun startDriftCorrectionLoop() {
        if (driftCorrectionJob?.isActive == true) return
        driftCorrectionJob = scope.launch {
            while (isActive && stateReader().isPlayingLocalMedia && !stateReader().isStreamingRemoteFile) {
                delay(MultiSpeakerAudioEngine.DRIFT_CHECK_INTERVAL_MS)
                if (!isActive || !stateReader().isPlayingLocalMedia) break
                withContext(Dispatchers.Main.immediate) {
                    runCatching {
                        val player = exoPlayer ?: return@runCatching
                        if (!player.isPlaying && player.playbackState != Player.STATE_READY) return@runCatching
                        val elapsed = (transport.getSyncedTimeMs() - syncPlaybackAnchorTimeMs).coerceAtLeast(0L)
                        val expectedPos = (syncPlaybackAnchorPositionMs + elapsed).coerceAtLeast(0L)
                        checkAndCorrectPlayerDrift(player, expectedPos)

                        val router = routerProvider()
                        val targetIds = groupCoordinator.resolveMediaSyncTargetIds()
                        if (router != null && router.health.value.isHubRole && targetIds.isNotEmpty()) {
                            val s = stateReader()
                            val driftCmd = ControlPacket.MediaSyncCommand(
                                action = MediaSyncAction.SYNC_DRIFT_CHECK,
                                executeAtSyncedTimeMs = transport.getSyncedTimeMs(),
                                mediaPositionMs = player.currentPosition,
                                masterDelayMs = s.masterSpeakerDelayMs,
                                perDeviceOffsetMs = s.perDeviceOffsetsMs,
                                mediaUrl = s.currentProxyStreamUrl ?: s.currentMediaUri,
                                mediaTitle = s.currentMediaTitle,
                                senderDeviceId = localDeviceId
                            )
                            executionHelper.sendCommandToTargets(driftCmd, targetIds)
                        }
                    }
                }
            }
        }
    }

    private fun stopDriftCorrectionLoop() {
        driftCorrectionJob?.cancel()
        driftCorrectionJob = null
        speedResetJob?.cancel()
        speedResetJob = null
        scope.launch(Dispatchers.Main.immediate) {
            runCatching {
                exoPlayer?.playbackParameters = PlaybackParameters.DEFAULT
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return c.getString(idx)
                }
            }
        }
        return null
    }
}
