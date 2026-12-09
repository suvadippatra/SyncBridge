package com.omni.syncbridge.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import com.omni.syncbridge.ControlPacket
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.TransportType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

data class WalkieTalkieUiState(
    val isActive: Boolean = false,
    val activePeerId: String? = null,
    val isPeerTransmitting: Boolean = false,
    val transportLabel: String = "",
    val elapsedSeconds: Long = 0L,
    val lastError: String? = null
)

/**
 * Tap-once continuous two-way Walkie-Talkie controller supporting both Wi-Fi UDP (16 kHz PCM
 * on dedicated port 45459) and Bluetooth RFCOMM packet streaming (`WalkieTalkieAudioFramePacket`)
 * with Acoustic Echo Canceler and Noise Suppressor so two devices communicate cleanly without
 * conflicting with Studio multi-speaker playback or the HTTP File Server on 45457.
 */
class WalkieTalkieController(
    private val scope: CoroutineScope,
    private val localDeviceIdProvider: () -> String,
    private val onSendPacket: (ControlPacket, String?, Boolean) -> Boolean,
    private val onActivityLog: ((String, String, Boolean) -> Unit)? = null
) {
    private val _uiState = MutableStateFlow(WalkieTalkieUiState())
    val uiState: StateFlow<WalkieTalkieUiState> = _uiState.asStateFlow()

    private val sequenceCounter = AtomicInteger(0)
    private val trackLock = Any()

    private var txJob: Job? = null
    private var udpRxJob: Job? = null
    private var timerJob: Job? = null

    private var audioRecord: AudioRecord? = null
    private var aecEffect: AcousticEchoCanceler? = null
    private var nsEffect: NoiseSuppressor? = null
    private var audioTrack: AudioTrack? = null
    private var udpRxSocket: DatagramSocket? = null
    private var udpTxSocket: DatagramSocket? = null

    @Volatile
    private var activeTargetIp: String? = null

    fun toggleWalkieTalkie(
        peerId: String,
        peers: List<PeerDeviceState>,
        hasMicPermission: Boolean
    ): Boolean {
        val current = _uiState.value
        return if (current.isActive && current.activePeerId == peerId) {
            stopSession(notifyPeer = true)
            true
        } else {
            startSession(peerId, peers, hasMicPermission)
        }
    }

    @SuppressLint("MissingPermission")
    fun startSession(
        peerId: String,
        peers: List<PeerDeviceState>,
        hasMicPermission: Boolean
    ): Boolean {
        val cleanPeerId = peerId.trim()
        if (cleanPeerId.isEmpty()) return false

        if (!hasMicPermission) {
            _uiState.value = _uiState.value.copy(lastError = "Microphone permission required for Walkie-Talkie")
            return false
        }

        if (_uiState.value.isActive && _uiState.value.activePeerId != null && _uiState.value.activePeerId != cleanPeerId) {
            stopSession(notifyPeer = true)
        }

        val peer = peers.firstOrNull {
            it.deviceId == cleanPeerId &&
                it.connectionLifecycleState == com.omni.syncbridge.ConnectionLifecycleState.CONNECTED
        }
        if (peer == null) {
            _uiState.value = _uiState.value.copy(
                isActive = false,
                activePeerId = null,
                lastError = "Connect a device first to use Walkie-Talkie"
            )
            return false
        }
        val peerIp = peer.ipAddress?.takeIf { it.isNotBlank() }
        val useWifiUdp = peerIp != null
        val transportLabel = when {
            useWifiUdp -> "Wi-Fi UDP 16kHz"
            peer.activeTransport == TransportType.BLUETOOTH_RFCOMM -> "BT RFCOMM 16kHz"
            else -> "BT / Queue 16kHz"
        }

        activeTargetIp = peerIp
        _uiState.value = _uiState.value.copy(
            isActive = true,
            activePeerId = cleanPeerId,
            transportLabel = transportLabel,
            elapsedSeconds = if (_uiState.value.isPeerTransmitting) _uiState.value.elapsedSeconds else 0L,
            lastError = null
        )

        onSendPacket(
            ControlPacket.WalkieTalkieCommand(
                isActive = true,
                transportLabel = transportLabel,
                senderDeviceId = localDeviceIdProvider(),
                udpPort = WALKIE_UDP_PORT
            ),
            cleanPeerId,
            !useWifiUdp
        )
        onActivityLog?.invoke("Walkie-Talkie started", "$transportLabel · $cleanPeerId", false)

        ensureRxListenerAndTrackStarted()
        startTxCaptureLoop(cleanPeerId, peerIp)
        ensureTimerRunning()
        return true
    }

    fun stopSession(notifyPeer: Boolean = true) {
        val current = _uiState.value
        val targetPeer = current.activePeerId

        txJob?.cancel()
        txJob = null
        releaseRecorder()

        if (notifyPeer && !targetPeer.isNullOrBlank()) {
            onSendPacket(
                ControlPacket.WalkieTalkieCommand(
                    isActive = false,
                    transportLabel = current.transportLabel,
                    senderDeviceId = localDeviceIdProvider(),
                    udpPort = WALKIE_UDP_PORT
                ),
                targetPeer,
                activeTargetIp.isNullOrBlank()
            )
            onActivityLog?.invoke("Walkie-Talkie ended", "${current.elapsedSeconds}s (${current.transportLabel})", false)
        }

        activeTargetIp = null
        if (!current.isPeerTransmitting) {
            stopRxAndTimer()
            _uiState.value = WalkieTalkieUiState()
        } else {
            _uiState.value = current.copy(isActive = false, lastError = null)
        }
    }

    fun handleRemoteCommand(peerId: String, command: ControlPacket.WalkieTalkieCommand) {
        val effectivePeerId = command.senderDeviceId.ifBlank { peerId }
        if (command.isActive) {
            val current = _uiState.value
            _uiState.value = current.copy(
                activePeerId = current.activePeerId ?: effectivePeerId,
                isPeerTransmitting = true,
                transportLabel = command.transportLabel.ifBlank { current.transportLabel.ifBlank { "Live Voice" } },
                elapsedSeconds = if (current.isActive) current.elapsedSeconds else 0L,
                lastError = null
            )
            ensureRxListenerAndTrackStarted()
            ensureTimerRunning()
            onActivityLog?.invoke("Peer Walkie-Talkie active", "$effectivePeerId (${command.transportLabel})", false)
        } else {
            val current = _uiState.value
            if (!current.isActive) {
                stopRxAndTimer()
                _uiState.value = WalkieTalkieUiState()
            } else {
                _uiState.value = current.copy(isPeerTransmitting = false)
            }
        }
    }

    fun handleIncomingBtAudioFrame(frame: ControlPacket.WalkieTalkieAudioFramePacket) {
        val current = _uiState.value
        if (!current.isActive && !current.isPeerTransmitting) return
        val activePeer = current.activePeerId
        if (!activePeer.isNullOrBlank() && frame.senderDeviceId.isNotBlank() && frame.senderDeviceId != activePeer) {
            return
        }
        val pcmBytes = runCatching {
            Base64.decode(frame.pcm16Base64, Base64.NO_WRAP)
        }.getOrNull() ?: return
        if (pcmBytes.isNotEmpty()) {
            writePcmToTrack(pcmBytes)
        }
    }

    private fun ensureTimerRunning() {
        if (timerJob?.isActive == true) return
        timerJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                delay(1_000L)
                val state = _uiState.value
                if (!state.isActive && !state.isPeerTransmitting) break
                _uiState.value = state.copy(elapsedSeconds = state.elapsedSeconds + 1L)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startTxCaptureLoop(peerId: String, peerIp: String?) {
        txJob?.cancel()
        txJob = scope.launch(Dispatchers.IO) {
            val minBuf = runCatching {
                AudioRecord.getMinBufferSize(
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
            }.getOrDefault(FRAME_BYTES_20MS * 4).coerceAtLeast(FRAME_BYTES_20MS * 4)

            val recorder = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf
                )
            }.getOrNull() ?: return@launch

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { recorder.release() }
                _uiState.value = _uiState.value.copy(lastError = "Unable to initialize microphone")
                return@launch
            }

            audioRecord = recorder
            runCatching {
                if (AcousticEchoCanceler.isAvailable()) {
                    aecEffect = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
                }
                if (NoiseSuppressor.isAvailable()) {
                    nsEffect = NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
                }
            }

            val txSocket = if (!peerIp.isNullOrBlank()) {
                runCatching { DatagramSocket() }.getOrNull().also { udpTxSocket = it }
            } else {
                null
            }
            val targetAddr = peerIp?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }

            runCatching { recorder.startRecording() }
            val udpFrameBuf = ByteArray(FRAME_BYTES_20MS)
            val btAccumBuf = ByteArray(BT_CHUNK_BYTES_40MS)
            var btAccumOffset = 0

            try {
                while (isActive && _uiState.value.isActive) {
                    val read = recorder.read(udpFrameBuf, 0, udpFrameBuf.size)
                    if (read <= 0) {
                        delay(5L)
                        continue
                    }
                    val pcmChunk = if (read == udpFrameBuf.size) udpFrameBuf.copyOf() else udpFrameBuf.copyOf(read)
                    val seq = sequenceCounter.incrementAndGet()

                    if (txSocket != null && targetAddr != null) {
                        val wire = encodeUdpAudioDatagram(seq, pcmChunk)
                        val packet = DatagramPacket(wire, wire.size, targetAddr, WALKIE_UDP_PORT)
                        runCatching { txSocket.send(packet) }
                    } else {
                        val spaceLeft = btAccumBuf.size - btAccumOffset
                        val copyLen = pcmChunk.size.coerceAtMost(spaceLeft)
                        System.arraycopy(pcmChunk, 0, btAccumBuf, btAccumOffset, copyLen)
                        btAccumOffset += copyLen
                        if (btAccumOffset >= BT_CHUNK_BYTES_40MS) {
                            val b64 = Base64.encodeToString(btAccumBuf, 0, btAccumOffset, Base64.NO_WRAP)
                            onSendPacket(
                                ControlPacket.WalkieTalkieAudioFramePacket(
                                    senderDeviceId = localDeviceIdProvider(),
                                    sequence = seq,
                                    sampleRateHz = SAMPLE_RATE_HZ,
                                    pcm16Base64 = b64
                                ),
                                peerId,
                                true
                            )
                            btAccumOffset = 0
                        }
                    }
                }
            } finally {
                runCatching { txSocket?.close() }
                udpTxSocket = null
                releaseRecorder()
            }
        }
    }

    private fun ensureRxListenerAndTrackStarted() {
        synchronized(trackLock) {
            if (audioTrack == null) {
                val minBuf = runCatching {
                    AudioTrack.getMinBufferSize(
                        SAMPLE_RATE_HZ,
                        AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_16BIT
                    )
                }.getOrDefault(FRAME_BYTES_20MS * 4).coerceAtLeast(FRAME_BYTES_20MS * 4)

                runCatching {
                    val track = AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setSampleRate(SAMPLE_RATE_HZ)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .build()
                        )
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .setBufferSizeInBytes(minBuf)
                        .build()
                    if (track.state == AudioTrack.STATE_INITIALIZED) {
                        track.play()
                        audioTrack = track
                    } else {
                        track.release()
                    }
                }
            }
        }

        if (udpRxJob?.isActive == true) return
        udpRxJob = scope.launch(Dispatchers.IO) {
            val socket = runCatching {
                DatagramSocket(WALKIE_UDP_PORT).apply { reuseAddress = true }
            }.getOrElse {
                _uiState.value = _uiState.value.copy(
                    lastError = "UDP port $WALKIE_UDP_PORT busy — using Bluetooth voice stream"
                )
                return@launch
            }
            udpRxSocket = socket
            val rxBuf = ByteArray(UDP_HEADER_BYTES + FRAME_BYTES_20MS * 4)
            try {
                while (isActive && (_uiState.value.isActive || _uiState.value.isPeerTransmitting)) {
                    val dp = DatagramPacket(rxBuf, rxBuf.size)
                    socket.receive(dp)
                    val decoded = decodeUdpAudioDatagram(dp.data, dp.offset, dp.length) ?: continue
                    writePcmToTrack(decoded.second)
                }
            } catch (_: Exception) {
                // Socket closed cleanly when Walkie-Talkie stops
            } finally {
                runCatching { socket.close() }
                udpRxSocket = null
            }
        }
    }

    private fun writePcmToTrack(pcm: ByteArray) {
        synchronized(trackLock) {
            runCatching {
                audioTrack?.write(pcm, 0, pcm.size)
            }
        }
    }

    private fun releaseRecorder() {
        runCatching { aecEffect?.release() }
        aecEffect = null
        runCatching { nsEffect?.release() }
        nsEffect = null
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
    }

    private fun stopRxAndTimer() {
        timerJob?.cancel()
        timerJob = null
        udpRxJob?.cancel()
        udpRxJob = null
        runCatching { udpRxSocket?.close() }
        udpRxSocket = null
        synchronized(trackLock) {
            runCatching { audioTrack?.stop() }
            runCatching { audioTrack?.release() }
            audioTrack = null
        }
    }

    @Volatile
    private var meshPttRecordingJob: Job? = null

    @Volatile
    private var meshPttStopRequested: Boolean = false

    val isRecordingOfflineMeshVoice: Boolean
        get() = meshPttRecordingJob?.isActive == true

    /**
     * Captures a compact 8 kHz mono 4-bit IMA-ADPCM voice clip (up to [maxDurationMs], default 4s)
     * for offline mesh E2E transmission. Calling again while recording stops early and sends the clip.
     */
    @SuppressLint("MissingPermission")
    fun toggleOfflineMeshVoiceCapture(
        hasMicPermission: Boolean,
        maxDurationMs: Long = 4_000L,
        onRecordingStateChanged: (Boolean) -> Unit,
        onClipCaptured: (adpcmBytes: ByteArray, durationMs: Int) -> Unit
    ): Boolean {
        if (meshPttRecordingJob?.isActive == true) {
            meshPttStopRequested = true
            return true
        }
        if (!hasMicPermission) {
            _uiState.value = _uiState.value.copy(lastError = "Microphone permission required for Mesh PTT")
            onRecordingStateChanged(false)
            return false
        }
        meshPttStopRequested = false
        onRecordingStateChanged(true)
        meshPttRecordingJob = scope.launch(Dispatchers.IO) {
            val sr = ImaAdpcmCodec.MESH_VOICE_SAMPLE_RATE_HZ
            val minBuf = runCatching {
                AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            }.getOrDefault(1600).coerceAtLeast(1600)

            val recorder = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    sr,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            }.getOrNull()

            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { recorder?.release() }
                onRecordingStateChanged(false)
                _uiState.value = _uiState.value.copy(lastError = "Unable to start Mesh PTT microphone")
                return@launch
            }

            val pcmOut = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(640)
            val startMs = System.currentTimeMillis()
            try {
                recorder.startRecording()
                while (isActive && !meshPttStopRequested && (System.currentTimeMillis() - startMs) < maxDurationMs) {
                    val read = recorder.read(chunk, 0, chunk.size)
                    if (read > 0) {
                        pcmOut.write(chunk, 0, read)
                    } else {
                        delay(10L)
                    }
                }
            } finally {
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
                onRecordingStateChanged(false)
            }

            val rawPcm = pcmOut.toByteArray()
            if (rawPcm.size >= 640) {
                val adpcm = ImaAdpcmCodec.encodePcm16Le(rawPcm)
                val durationMs = ImaAdpcmCodec.estimateDurationMs(adpcm.size, sr)
                onClipCaptured(adpcm, durationMs)
            }
        }
        return true
    }

    /**
     * Decodes and plays back a received 4-bit IMA-ADPCM offline mesh voice PTT clip via [AudioTrack].
     */
    fun playOfflineMeshVoiceClip(adpcmBytes: ByteArray) {
        if (adpcmBytes.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            val pcm = ImaAdpcmCodec.decodeToPcm16Le(adpcmBytes)
            if (pcm.isEmpty()) return@launch
            val sr = ImaAdpcmCodec.MESH_VOICE_SAMPLE_RATE_HZ
            val minBuf = runCatching {
                AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            }.getOrDefault(1600).coerceAtLeast(1600)

            val track = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(sr)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build()
                    )
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(minBuf * 2)
                    .build()
            }.getOrNull() ?: return@launch

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                runCatching { track.release() }
                return@launch
            }
            try {
                track.play()
                var offset = 0
                while (offset < pcm.size && isActive) {
                    val toWrite = (pcm.size - offset).coerceAtMost(minBuf)
                    val written = track.write(pcm, offset, toWrite)
                    if (written <= 0) break
                    offset += written
                }
                delay(180L)
            } finally {
                runCatching { track.stop() }
                runCatching { track.release() }
            }
        }
    }

    fun destroy() {
        meshPttStopRequested = true
        meshPttRecordingJob?.cancel()
        meshPttRecordingJob = null
        if (_uiState.value.isActive) {
            stopSession(notifyPeer = true)
        }
        stopRxAndTimer()
    }

    companion object {
        const val WALKIE_UDP_PORT = 45459
        const val SAMPLE_RATE_HZ = 16_000
        const val FRAME_BYTES_20MS = 640
        const val BT_CHUNK_BYTES_40MS = 1_280
        const val UDP_HEADER_BYTES = 8
        const val UDP_MAGIC = 0x574B544B // "WKTK"

        fun encodeUdpAudioDatagram(sequence: Int, pcmBytes: ByteArray): ByteArray {
            val out = ByteArray(UDP_HEADER_BYTES + pcmBytes.size)
            ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN).apply {
                putInt(UDP_MAGIC)
                putInt(sequence)
                put(pcmBytes)
            }
            return out
        }

        fun decodeUdpAudioDatagram(buffer: ByteArray, offset: Int = 0, length: Int = buffer.size): Pair<Int, ByteArray>? {
            if (length <= UDP_HEADER_BYTES || offset + length > buffer.size) return null
            val bb = ByteBuffer.wrap(buffer, offset, length).order(ByteOrder.BIG_ENDIAN)
            if (bb.int != UDP_MAGIC) return null
            val seq = bb.int
            val pcm = ByteArray(length - UDP_HEADER_BYTES).also { bb.get(it) }
            return seq to pcm
        }
    }
}
