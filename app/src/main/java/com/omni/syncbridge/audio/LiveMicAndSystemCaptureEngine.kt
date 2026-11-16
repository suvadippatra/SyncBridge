package com.omni.syncbridge.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import androidx.core.content.ContextCompat
import com.omni.syncbridge.AudioEngineState
import com.omni.syncbridge.AudioTransportMode
import com.omni.syncbridge.MultiSpeakerAudioEngine
import com.omni.syncbridge.SenderAudioRingBuffer
import com.omni.syncbridge.StudioStreamType
import com.omni.syncbridge.TimestampedAudioFrame
import com.omni.syncbridge.security.BankingAppPauseGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.pow

/**
 * Handles `SYSTEM_AUDIO` (`MediaProjection` + `AudioPlaybackCaptureConfiguration` on Android 10+) and
 * `LIVE_MIC` (`AudioRecord` on Android 8+) capture, Host local delay ring-buffer playout,
 * software Mic Gain Boost (+0 to +12 dB) with Silence Noise Gate, and automatic
 * `CHANNEL_IN_STEREO` -> `CHANNEL_IN_MONO` fallback with mono-to-stereo sample duplication.
 */
internal class LiveMicAndSystemCaptureEngine(
    private val context: Context,
    private val localDeviceId: String,
    private val scope: CoroutineScope,
    private val groupCoordinator: StudioGroupCoordinator,
    private val transport: UdpAndBtAudioTransport,
    private val stateReader: () -> AudioEngineState,
    private val stateUpdater: (AudioEngineState.() -> AudioEngineState) -> Unit
) {
    private val frameSequence = AtomicInteger(0)
    private val senderRingBuffer = SenderAudioRingBuffer(capacityFrames = 80)

    /**
     * Dedicated DSP runtime state for the Host local delayed monitor track so it never races
     * with [UdpAndBtAudioTransport.mixerRuntimeState] used by the Receiver playout loop.
     */
    private val localMonitorMixerState = SpatialMixer.MixerRuntimeState()

    private var captureRecord: AudioRecord? = null
    private var senderLocalTrack: AudioTrack? = null
    private var captureJob: Job? = null
    private var senderLocalPlayoutJob: Job? = null

    @Volatile
    private var localMonitorPreference: Boolean = true

    fun setLocalMonitorMuted(muted: Boolean) {
        val track = senderLocalTrack ?: return
        val allowMonitor = localMonitorPreference && !muted && stateReader().localSpeakerMonitorEnabled
        runCatching { track.setVolume(if (allowMonitor) 1f else 0f) }
    }

    fun onBankingGuardPauseChanged(paused: Boolean) {
        val record = captureRecord ?: return
        if (paused) {
            runCatching {
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    record.stop()
                }
            }
            senderRingBuffer.clear()
        } else {
            runCatching {
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    record.startRecording()
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun startSystemAudioCapture(mediaProjection: MediaProjection, engineEnabled: Boolean): Boolean {
        if (!engineEnabled) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            stateUpdater { copy(statusMessage = "System Audio Capture requires Android 10+ (use Live Play or Live Mic on Android 8/9)") }
            return false
        }
        stopLiveMicCapture()
        stopSystemAudioCapture()

        return runCatching {
            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            val audioFormat = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(MultiSpeakerAudioEngine.SAMPLE_RATE_WIFI_HZ)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()

            val minBuf = AudioRecord.getMinBufferSize(
                MultiSpeakerAudioEngine.SAMPLE_RATE_WIFI_HZ,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(MultiSpeakerAudioEngine.PCM_FRAME_BYTES_48K_STEREO * 4)

            val record = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(captureConfig)
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(minBuf)
                .build()

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                stateUpdater { copy(statusMessage = "Failed to initialize AudioPlaybackCapture") }
                return false
            }

            localMonitorPreference = stateReader().localSpeakerMonitorEnabled
            localMonitorMixerState.reset()
            val localTrack = transport.createLowLatencyAudioTrack(
                sampleRateHz = MultiSpeakerAudioEngine.SAMPLE_RATE_WIFI_HZ,
                channelOutMask = AudioFormat.CHANNEL_OUT_STEREO,
                frameBytes = MultiSpeakerAudioEngine.PCM_FRAME_BYTES_48K_STEREO
            )
            localTrack.setVolume(if (localMonitorPreference && !groupCoordinator.isLocalMuted()) 1f else 0f)
            localTrack.play()
            record.startRecording()

            captureRecord = record
            senderLocalTrack = localTrack
            senderRingBuffer.clear()
            transport.openTxSocket()

            startSenderCaptureAndBroadcastLoop(record, isMonoInput = false, isMicCapture = false)
            startSenderDelayedLocalPlayoutLoop(localTrack)

            stateUpdater {
                copy(
                    isCapturing = true,
                    isLiveMicCapturing = false,
                    activeStreamType = StudioStreamType.SYSTEM_AUDIO,
                    activeTransportMode = transport.resolveActiveTransportMode(),
                    statusMessage = "Capturing 48kHz Stereo system audio & broadcasting 10ms frames"
                )
            }
            true
        }.getOrElse { e ->
            val msg = if (e is SecurityException && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                "Screen capture token expired (Android 14+ single-use). Tap System Audio to grant fresh consent."
            } else {
                "Audio capture error: ${e.message}"
            }
            stateUpdater { copy(statusMessage = msg) }
            false
        }
    }

    /**
     * Starts Live Microphone broadcast with automatic single-mic fallback:
     * tries `CHANNEL_IN_STEREO` (48kHz) first, and if unsupported or fails initialization,
     * falls back cleanly to `CHANNEL_IN_MONO` (48kHz) and duplicates mono samples into stereo frames.
     */
    @SuppressLint("MissingPermission")
    fun startLiveMicCapture(enableLocalMonitor: Boolean, engineEnabled: Boolean): Boolean {
        if (!engineEnabled) return false
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            stateUpdater { copy(statusMessage = "Grant Microphone permission to start Live Mic broadcast") }
            return false
        }
        stopSystemAudioCapture()
        stopLiveMicCapture()

        return runCatching {
            val micHandle = openLiveMicAudioRecordWithFallback()
            if (micHandle == null) {
                stateUpdater { copy(statusMessage = "Failed to initialize Microphone AudioRecord (Stereo & Mono)") }
                return false
            }

            localMonitorPreference = enableLocalMonitor && stateReader().localSpeakerMonitorEnabled
            localMonitorMixerState.reset()
            val localTrack = transport.createLowLatencyAudioTrack(
                sampleRateHz = MultiSpeakerAudioEngine.SAMPLE_RATE_WIFI_HZ,
                channelOutMask = AudioFormat.CHANNEL_OUT_STEREO,
                frameBytes = MultiSpeakerAudioEngine.PCM_FRAME_BYTES_48K_STEREO
            )
            localTrack.setVolume(if (localMonitorPreference && !groupCoordinator.isLocalMuted()) 1f else 0f)
            localTrack.play()
            micHandle.record.startRecording()

            captureRecord = micHandle.record
            senderLocalTrack = localTrack
            senderRingBuffer.clear()
            transport.openTxSocket()

            startSenderCaptureAndBroadcastLoop(
                record = micHandle.record,
                isMonoInput = micHandle.isMonoFallback,
                isMicCapture = true
            )
            startSenderDelayedLocalPlayoutLoop(localTrack)

            val micModeLabel = if (micHandle.isMonoFallback) "48kHz Mono->Stereo" else "48kHz Stereo"
            stateUpdater {
                copy(
                    isCapturing = true,
                    isLiveMicCapturing = true,
                    activeStreamType = StudioStreamType.LIVE_MIC,
                    activeTransportMode = transport.resolveActiveTransportMode(),
                    statusMessage = "Broadcasting Live Microphone ($micModeLabel PCM) to Studio Group"
                )
            }
            true
        }.getOrElse { e ->
            stateUpdater { copy(statusMessage = "Live Mic error: ${e.message}") }
            false
        }
    }

    fun stopLiveMicCapture() {
        if (!stateReader().isLiveMicCapturing) return
        stopSystemAudioCapture()
        stateUpdater {
            copy(
                isCapturing = false,
                isLiveMicCapturing = false,
                statusMessage = "Live Microphone broadcast stopped"
            )
        }
    }

    fun stopSystemAudioCapture() {
        captureJob?.cancel()
        senderLocalPlayoutJob?.cancel()
        captureJob = null
        senderLocalPlayoutJob = null

        runCatching { captureRecord?.stop() }
        runCatching { captureRecord?.release() }
        captureRecord = null

        runCatching { senderLocalTrack?.stop() }
        runCatching { senderLocalTrack?.release() }
        senderLocalTrack = null

        transport.closeTxSocket()
        senderRingBuffer.clear()

        stateUpdater {
            copy(
                isCapturing = false,
                isLiveMicCapturing = false,
                activeTransportMode = if (isReceiving) activeTransportMode else AudioTransportMode.IDLE,
                statusMessage = "Audio capture stopped"
            )
        }
    }

    private data class MicRecordHandle(
        val record: AudioRecord,
        val isMonoFallback: Boolean
    )

    @SuppressLint("MissingPermission")
    private fun openLiveMicAudioRecordWithFallback(): MicRecordHandle? {
        tryOpenMicRecord(
            channelMask = AudioFormat.CHANNEL_IN_STEREO,
            minFrameBytes = MultiSpeakerAudioEngine.PCM_FRAME_BYTES_48K_STEREO * 4
        )?.let { return MicRecordHandle(it, isMonoFallback = false) }

        tryOpenMicRecord(
            channelMask = AudioFormat.CHANNEL_IN_MONO,
            minFrameBytes = PCM_FRAME_BYTES_48K_MONO * 4
        )?.let { return MicRecordHandle(it, isMonoFallback = true) }

        return null
    }

    @SuppressLint("MissingPermission")
    private fun tryOpenMicRecord(channelMask: Int, minFrameBytes: Int): AudioRecord? {
        return runCatching {
            val rawMinBuf = AudioRecord.getMinBufferSize(
                MultiSpeakerAudioEngine.SAMPLE_RATE_WIFI_HZ,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (rawMinBuf <= 0) return null
            val bufferSize = rawMinBuf.coerceAtLeast(minFrameBytes)
            val audioFormat = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(MultiSpeakerAudioEngine.SAMPLE_RATE_WIFI_HZ)
                .setChannelMask(channelMask)
                .build()
            val record = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(bufferSize)
                .build()
            if (record.state == AudioRecord.STATE_INITIALIZED) {
                record
            } else {
                record.release()
                null
            }
        }.getOrNull()
    }

    private fun startSenderCaptureAndBroadcastLoop(
        record: AudioRecord,
        isMonoInput: Boolean,
        isMicCapture: Boolean
    ) {
        captureJob?.cancel()
        val readBufSize = if (isMonoInput) {
            PCM_FRAME_BYTES_48K_MONO
        } else {
            MultiSpeakerAudioEngine.PCM_FRAME_BYTES_48K_STEREO
        }

        captureJob = scope.launch(Dispatchers.IO) {
            val readBuf = ByteArray(readBufSize)
            while (isActive) {
                val isSensitiveStream = stateReader().activeStreamType == StudioStreamType.SYSTEM_AUDIO ||
                    stateReader().activeStreamType == StudioStreamType.LIVE_MIC
                if (BankingAppPauseGuard.isPaused.value && isSensitiveStream) {
                    if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        runCatching { record.stop() }
                    }
                    delay(60L)
                    continue
                } else if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    runCatching { record.startRecording() }
                }

                var offset = 0
                while (offset < readBuf.size && isActive) {
                    val read = record.read(readBuf, offset, readBuf.size - offset)
                    if (read <= 0) break
                    offset += read
                }
                if (offset < readBuf.size || !isActive) continue

                val rawStereo = if (isMonoInput) {
                    duplicateMonoToStereo48k(readBuf)
                } else {
                    readBuf
                }
                val pcmStereo = if (isMicCapture) {
                    applyMicGainAndNoiseGate(rawStereo, stateReader().micGainBoostDb)
                } else {
                    rawStereo
                }

                val seq = frameSequence.incrementAndGet()
                val masterDelay = stateReader().masterSpeakerDelayMs
                val localOffset = transport.getPerDeviceOffsetMs(localDeviceId)
                val basePlayAt = transport.getSyncedTimeMs() + masterDelay

                val localFrame = TimestampedAudioFrame(
                    playAtSyncedTimestampMs = basePlayAt + localOffset,
                    sequence = seq,
                    pcmBytes = pcmStereo.copyOf(),
                    sampleRateHz = MultiSpeakerAudioEngine.SAMPLE_RATE_WIFI_HZ,
                    channelCount = 2
                )
                senderRingBuffer.offer(localFrame)

                transport.broadcastCapturedAudioFrame(
                    basePlayAtSyncedMs = basePlayAt,
                    sequence = seq,
                    pcm48kStereoBytes = pcmStereo
                )
            }
        }
    }

    private fun applyMicGainAndNoiseGate(pcmBytes: ByteArray, gainDb: Float): ByteArray {
        if (gainDb <= 0.1f) return pcmBytes
        val linearGain = 10.0.pow(gainDb.toDouble() / 20.0).toFloat()
        val out = ByteArray(pcmBytes.size)
        val inBuf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        val count = pcmBytes.size / 2
        val gateThreshold = 140
        for (i in 0 until count) {
            val s = inBuf.short.toInt()
            val gated = if (abs(s) < gateThreshold) (s / 2) else s
            val boosted = (gated * linearGain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            outBuf.putShort(boosted)
        }
        return out
    }

    private fun startSenderDelayedLocalPlayoutLoop(track: AudioTrack) {
        senderLocalPlayoutJob?.cancel()
        senderLocalPlayoutJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val nowSynced = transport.getSyncedTimeMs()
                val dueFrame = senderRingBuffer.pollDueFrame(nowSynced)
                if (dueFrame != null) {
                    val localCfg = groupCoordinator.getLocalSpeakerConfig()
                    val allowLocalMonitor = localMonitorPreference &&
                        stateReader().localSpeakerMonitorEnabled &&
                        !localCfg.isMuted &&
                        !groupCoordinator.isLocalMuted()
                    if (allowLocalMonitor) {
                        localMonitorMixerState.spatialStageMultiplier = transport.mixerRuntimeState.spatialStageMultiplier
                        localMonitorMixerState.eqPreset = stateReader().audioEqPreset
                        val mixed = SpatialMixer.processPcm16Frame(
                            pcmBytes = dueFrame.pcmBytes,
                            channelCount = dueFrame.channelCount,
                            config = localCfg,
                            runtimeState = localMonitorMixerState
                        )
                        track.write(mixed, 0, mixed.size)
                    }
                } else {
                    delay(2L)
                }
            }
        }
    }

    companion object {
        const val PCM_FRAME_BYTES_48K_MONO = 960

        fun duplicateMonoToStereo48k(monoPcm: ByteArray): ByteArray {
            val sampleCount = monoPcm.size / 2
            if (sampleCount <= 0) return ByteArray(0)
            val stereo = ByteArray(sampleCount * 4)
            var outIdx = 0
            var inIdx = 0
            while (inIdx + 1 < monoPcm.size) {
                val lo = monoPcm[inIdx]
                val hi = monoPcm[inIdx + 1]
                stereo[outIdx++] = lo
                stereo[outIdx++] = hi
                stereo[outIdx++] = lo
                stereo[outIdx++] = hi
                inIdx += 2
            }
            return stereo
        }
    }
}
