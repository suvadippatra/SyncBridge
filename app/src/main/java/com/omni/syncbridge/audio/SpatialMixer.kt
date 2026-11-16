package com.omni.syncbridge.audio

import com.omni.syncbridge.AudioEqPreset
import com.omni.syncbridge.SpeakerConfig
import com.omni.syncbridge.SpeakerPosition
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure Kotlin DSP Spatial Audio Mixer & BeatSync 2D Virtual Stage Engine.
 *
 * Implements:
 * 1. Per-device smooth gain ramping (10ms frame crossfade to eliminate volume-slider clicks).
 * 2. Channel matrixing (`STEREO`, `LEFT`, `CENTER` vocal mid-mix `(L+R)/2`, `RIGHT`, and
 *    `SURROUND` side-difference `(L-R)*0.75` with a 12ms Haas psychoacoustic surround delay).
 * 3. BeatSync (`beatsync.gg`) 2D Virtual Room Stage distance attenuation & 8D Orbit rotation.
 * 4. One-pole low/mid shelving EQ preset (`FLAT`, `BASS_BOOST`, `CINEMA_DIALOGUE`, `VOCAL_CLARITY`).
 */
object SpatialMixer {

    /** 48kHz * 0.012s = 576 samples (1,152 stereo shorts) for 12ms Haas surround delay. */
    private const val HAAS_DELAY_SAMPLES = 576

    class MixerRuntimeState {
        var currentGain: Float = 1.0f
        var spatialStageMultiplier: Float = 1.0f
        var eqPreset: AudioEqPreset = AudioEqPreset.FLAT
        val haasRingBuffer = ShortArray(HAAS_DELAY_SAMPLES)
        var haasWriteIdx: Int = 0
        var lowPassLeft: Float = 0f
        var lowPassRight: Float = 0f

        fun reset() {
            currentGain = 1.0f
            spatialStageMultiplier = 1.0f
            eqPreset = AudioEqPreset.FLAT
            haasRingBuffer.fill(0)
            haasWriteIdx = 0
            lowPassLeft = 0f
            lowPassRight = 0f
        }
    }

    /**
     * Automatically assigns surround positions across a list of device IDs (Host + connected peers).
     */
    fun autoAssignPositions(deviceIds: List<String>): Map<String, SpeakerPosition> {
        if (deviceIds.isEmpty()) return emptyMap()
        return when (deviceIds.size) {
            1 -> mapOf(deviceIds[0] to SpeakerPosition.STEREO)
            2 -> mapOf(
                deviceIds[0] to SpeakerPosition.LEFT,
                deviceIds[1] to SpeakerPosition.RIGHT
            )
            3 -> mapOf(
                deviceIds[0] to SpeakerPosition.LEFT,
                deviceIds[1] to SpeakerPosition.CENTER,
                deviceIds[2] to SpeakerPosition.RIGHT
            )
            else -> {
                val pattern = listOf(
                    SpeakerPosition.LEFT,
                    SpeakerPosition.CENTER,
                    SpeakerPosition.RIGHT,
                    SpeakerPosition.SURROUND
                )
                deviceIds.mapIndexed { idx, id ->
                    id to pattern[idx % pattern.size]
                }.toMap()
            }
        }
    }

    /**
     * Computes the BeatSync 2D Virtual Room Stage distance gain (`0.12f..1.0f`) for a speaker
     * positioned at angle `speakerIndex / totalSpeakers` around the unit circle relative to
     * the draggable virtual listening source `(sourceX, sourceY)` in `-1f..1f`.
     */
    fun computeSpatialStageGain(
        speakerIndex: Int,
        totalSpeakers: Int,
        sourceX: Float,
        sourceY: Float
    ): Float {
        if (totalSpeakers <= 0) return 1.0f
        if (sourceX == 0f && sourceY == 0f) return 1.0f
        val angleRad = (2.0 * Math.PI * speakerIndex.toDouble() / totalSpeakers.coerceAtLeast(1)) - (Math.PI / 2.0)
        val spkX = (cos(angleRad) * 0.78).toFloat()
        val spkY = (sin(angleRad) * 0.78).toFloat()
        val dx = spkX - sourceX.coerceIn(-1f, 1f)
        val dy = spkY - sourceY.coerceIn(-1f, 1f)
        val distSq = dx * dx + dy * dy
        return (1f / (1f + 2.2f * distSq)).coerceIn(0.12f, 1.0f)
    }

    /**
     * Processes a 16-bit Little-Endian PCM frame (mono or stereo) into a new buffer,
     * applying per-device volume, mute, BeatSync 2D stage multiplier, EQ preset, and L/C/R/Surround matrixing.
     */
    fun processPcm16Frame(
        pcmBytes: ByteArray,
        channelCount: Int,
        config: SpeakerConfig,
        runtimeState: MixerRuntimeState
    ): ByteArray {
        if (pcmBytes.isEmpty()) return pcmBytes
        val targetGain = if (config.isMuted) {
            0f
        } else {
            (config.volume.coerceIn(0f, 1f) * runtimeState.spatialStageMultiplier.coerceIn(0.1f, 1.2f)).coerceIn(0f, 1f)
        }

        // Fast path: unmuted full stereo at 100% volume and Flat EQ
        if (config.position == SpeakerPosition.STEREO &&
            runtimeState.eqPreset == AudioEqPreset.FLAT &&
            kotlin.math.abs(targetGain - 1.0f) < 0.01f &&
            kotlin.math.abs(runtimeState.currentGain - 1.0f) < 0.01f
        ) {
            runtimeState.currentGain = 1.0f
            return pcmBytes
        }

        val outBytes = ByteArray(pcmBytes.size)
        val inBuf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        val outBuf = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN)

        if (channelCount <= 1) {
            val sampleCount = pcmBytes.size / 2
            val step = if (sampleCount > 0) (targetGain - runtimeState.currentGain) / sampleCount else 0f
            var g = runtimeState.currentGain
            for (i in 0 until sampleCount) {
                g += step
                val s = inBuf.short.toInt()
                val eqSample = applySingleChannelEq(s, runtimeState)
                val scaled = (eqSample * g).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                outBuf.putShort(scaled)
            }
            runtimeState.currentGain = targetGain
            return outBytes
        }

        // Stereo (2-channel) frame processing
        val stereoFrames = pcmBytes.size / 4
        val step = if (stereoFrames > 0) (targetGain - runtimeState.currentGain) / stereoFrames else 0f
        var g = runtimeState.currentGain

        for (i in 0 until stereoFrames) {
            g += step
            val rawLeft = inBuf.short.toInt()
            val rawRight = inBuf.short.toInt()
            val (leftIn, rightIn) = applyStereoEq(rawLeft, rawRight, runtimeState)

            val outL: Int
            val outR: Int

            when (config.position) {
                SpeakerPosition.LEFT -> {
                    val v = (leftIn * g).toInt()
                    outL = v
                    outR = v
                }
                SpeakerPosition.RIGHT -> {
                    val v = (rightIn * g).toInt()
                    outL = v
                    outR = v
                }
                SpeakerPosition.CENTER -> {
                    val mid = (((leftIn + rightIn) * 0.5f) * g).toInt()
                    outL = mid
                    outR = mid
                }
                SpeakerPosition.SURROUND -> {
                    val sideNow = ((leftIn - rightIn) * 0.65f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    val delayed = runtimeState.haasRingBuffer[runtimeState.haasWriteIdx].toInt()
                    runtimeState.haasRingBuffer[runtimeState.haasWriteIdx] = sideNow
                    runtimeState.haasWriteIdx = (runtimeState.haasWriteIdx + 1) % HAAS_DELAY_SAMPLES
                    val mixL = (((sideNow.toInt() * 0.6f) + (delayed * 0.5f)) * g).toInt()
                    val mixR = (((-sideNow.toInt() * 0.6f) + (delayed * 0.5f)) * g).toInt()
                    outL = mixL
                    outR = mixR
                }
                SpeakerPosition.STEREO -> {
                    outL = (leftIn * g).toInt()
                    outR = (rightIn * g).toInt()
                }
            }

            outBuf.putShort(outL.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            outBuf.putShort(outR.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        }

        runtimeState.currentGain = targetGain
        return outBytes
    }

    private fun applySingleChannelEq(sample: Int, state: MixerRuntimeState): Int {
        if (state.eqPreset == AudioEqPreset.FLAT) return sample
        state.lowPassLeft += 0.018f * (sample - state.lowPassLeft)
        val low = state.lowPassLeft
        val high = sample - low
        return when (state.eqPreset) {
            AudioEqPreset.BASS_BOOST -> (sample + (low * 0.55f)).toInt()
            AudioEqPreset.CINEMA_DIALOGUE -> ((low * 0.85f) + (high * 1.25f)).toInt()
            AudioEqPreset.VOCAL_CLARITY -> ((low * 0.65f) + (high * 1.35f)).toInt()
            AudioEqPreset.FLAT -> sample
        }
    }

    private fun applyStereoEq(left: Int, right: Int, state: MixerRuntimeState): Pair<Int, Int> {
        if (state.eqPreset == AudioEqPreset.FLAT) return left to right
        state.lowPassLeft += 0.018f * (left - state.lowPassLeft)
        state.lowPassRight += 0.018f * (right - state.lowPassRight)
        val lowL = state.lowPassLeft
        val lowR = state.lowPassRight
        val highL = left - lowL
        val highR = right - lowR
        return when (state.eqPreset) {
            AudioEqPreset.BASS_BOOST ->
                (left + (lowL * 0.55f)).toInt() to (right + (lowR * 0.55f)).toInt()
            AudioEqPreset.CINEMA_DIALOGUE -> {
                val mid = (highL + highR) * 0.2f
                ((lowL * 0.85f) + highL + mid).toInt() to ((lowR * 0.85f) + highR + mid).toInt()
            }
            AudioEqPreset.VOCAL_CLARITY ->
                ((lowL * 0.65f) + (highL * 1.35f)).toInt() to ((lowR * 0.65f) + (highR * 1.35f)).toInt()
            AudioEqPreset.FLAT -> left to right
        }
    }

    /**
     * Attenuates a PCM frame by -6 dB (0.5x) for Packet-Loss Concealment (PLC) when a frame arrives late.
     */
    fun attenuateFrameForPlc(pcmBytes: ByteArray): ByteArray {
        if (pcmBytes.isEmpty()) return pcmBytes
        val out = ByteArray(pcmBytes.size)
        val inBuf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        val count = pcmBytes.size / 2
        for (i in 0 until count) {
            outBuf.putShort((inBuf.short.toInt() / 2).toShort())
        }
        return out
    }
}
