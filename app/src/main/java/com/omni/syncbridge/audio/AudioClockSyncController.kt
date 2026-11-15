package com.omni.syncbridge.audio

import com.omni.syncbridge.AudioEngineState
import com.omni.syncbridge.ControlPacket
import com.omni.syncbridge.MultiSpeakerAudioEngine
import com.omni.syncbridge.PeerClockSyncResult
import com.omni.syncbridge.TransportType
import com.omni.syncbridge.transport.TransportRouter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Controller (<200 lines) dedicated to NTP 5-ping round-trip clock offset measurement,
 * per-device acoustic delay calibration, and master speaker lead-delay adjustments.
 */
class AudioClockSyncController(
    private val routerProvider: () -> TransportRouter?,
    private val stateUpdater: (AudioEngineState.() -> AudioEngineState) -> Unit
) {
    val clockOffsetAtomicMs = AtomicLong(0L)
    val bestRttAtomicMs = AtomicLong(0L)
    val perDeviceOffsetsMs = ConcurrentHashMap<String, Long>()
    val peerClockOffsets = ConcurrentHashMap<String, PeerClockSyncResult>()

    fun getSyncedTimeMs(): Long = System.currentTimeMillis() + clockOffsetAtomicMs.get()

    fun getPerDeviceOffsetMs(deviceId: String): Long = perDeviceOffsetsMs[deviceId] ?: 0L

    fun setMasterSpeakerDelayMs(delayMs: Long) {
        val clamped = delayMs.coerceIn(0L, MultiSpeakerAudioEngine.MAX_MASTER_DELAY_MS)
        stateUpdater {
            copy(
                masterSpeakerDelayMs = clamped,
                statusMessage = "Master speaker delay: ${clamped}ms"
            )
        }
    }

    fun setActionDelayMs(delayMs: Long) {
        val clamped = delayMs.coerceIn(50L, 1_000L)
        stateUpdater { copy(actionDelayMs = clamped) }
    }

    fun setPerDeviceAcousticOffsetMs(deviceId: String, offsetMs: Long) {
        val clamped = offsetMs.coerceIn(
            -MultiSpeakerAudioEngine.MAX_PER_DEVICE_OFFSET_MS,
            MultiSpeakerAudioEngine.MAX_PER_DEVICE_OFFSET_MS
        )
        perDeviceOffsetsMs[deviceId] = clamped
        stateUpdater {
            copy(
                perDeviceOffsetsMs = this@AudioClockSyncController.perDeviceOffsetsMs.toMap(),
                statusMessage = "Offset for $deviceId: ${clamped}ms"
            )
        }
    }

    fun applyCalibrationSettings(
        actionDelayMs: Long,
        masterSpeakerDelayMs: Long,
        perDeviceOffsetMap: Map<String, Long>
    ) {
        val clampedAction = actionDelayMs.coerceIn(50L, 1_000L)
        val clampedMaster = masterSpeakerDelayMs.coerceIn(0L, MultiSpeakerAudioEngine.MAX_MASTER_DELAY_MS)
        perDeviceOffsetsMs.clear()
        perDeviceOffsetMap.forEach { (id, offset) ->
            perDeviceOffsetsMs[id] = offset.coerceIn(
                -MultiSpeakerAudioEngine.MAX_PER_DEVICE_OFFSET_MS,
                MultiSpeakerAudioEngine.MAX_PER_DEVICE_OFFSET_MS
            )
        }
        stateUpdater {
            copy(
                actionDelayMs = clampedAction,
                masterSpeakerDelayMs = clampedMaster,
                perDeviceOffsetsMs = this@AudioClockSyncController.perDeviceOffsetsMs.toMap()
            )
        }
    }

    suspend fun syncClocksWithPeers(pingCount: Int = MultiSpeakerAudioEngine.NTP_PING_COUNT): Map<String, PeerClockSyncResult> {
        val router = routerProvider() ?: return emptyMap()
        val connectedPeers = router.peers.value
        if (connectedPeers.isEmpty()) {
            stateUpdater { copy(statusMessage = "No peers connected for NTP clock sync") }
            return emptyMap()
        }

        stateUpdater { copy(isClockSyncing = true, statusMessage = "Syncing clocks ($pingCount pings per peer)...") }
        val results = LinkedHashMap<String, PeerClockSyncResult>()

        for (peer in connectedPeers) {
            val samples = mutableListOf<ControlPacket.ClockPingPong>()
            repeat(pingCount) {
                val t1 = System.currentTimeMillis()
                val preferBt = peer.activeTransport == TransportType.BLUETOOTH_RFCOMM
                router.sendPacket(
                    packet = ControlPacket.ClockPingPong(t1 = t1),
                    targetDeviceId = peer.deviceId,
                    preferLowPowerBt = preferBt
                )
                val pongPair = withTimeoutOrNull(MultiSpeakerAudioEngine.NTP_PING_TIMEOUT_MS) {
                    router.incomingPongs
                        .filter { (peerKey, pong) ->
                            (peerKey == peer.deviceId || pong.t1 == t1) && pong.t1 == t1 && pong.t4 > 0L
                        }
                        .first()
                }
                if (pongPair != null) {
                    samples.add(pongPair.second)
                }
                delay(MultiSpeakerAudioEngine.NTP_INTER_PING_DELAY_MS)
            }

            if (samples.isNotEmpty()) {
                val bestSample = samples.minByOrNull { sample ->
                    val rtt = sample.roundTripDelayMs
                    if (rtt > 0L) rtt else Long.MAX_VALUE
                } ?: samples.first()

                val syncResult = PeerClockSyncResult(
                    peerId = peer.deviceId,
                    bestRttMs = bestSample.roundTripDelayMs.coerceAtLeast(1L),
                    clockOffsetMs = bestSample.clockOffsetMs,
                    sampleCount = samples.size
                )
                peerClockOffsets[peer.deviceId] = syncResult
                results[peer.deviceId] = syncResult
            }
        }

        if (results.isNotEmpty()) {
            val primaryBest = results.values.minByOrNull { it.bestRttMs } ?: results.values.first()
            clockOffsetAtomicMs.set(primaryBest.clockOffsetMs)
            bestRttAtomicMs.set(primaryBest.bestRttMs)
            stateUpdater {
                copy(
                    isClockSyncing = false,
                    syncedClockOffsetMs = primaryBest.clockOffsetMs,
                    bestRttMs = primaryBest.bestRttMs,
                    peerClockResults = peerClockOffsets.toMap(),
                    statusMessage = "NTP synced (${results.size} peer(s), RTT ${primaryBest.bestRttMs}ms, offset ${primaryBest.clockOffsetMs}ms)"
                )
            }
        } else {
            stateUpdater {
                copy(
                    isClockSyncing = false,
                    statusMessage = "Clock sync timed out — using last offset ${clockOffsetAtomicMs.get()}ms"
                )
            }
        }
        return results
    }

    fun applyMeasuredClockOffset(offsetMs: Long, rttMs: Long = 0L) {
        clockOffsetAtomicMs.set(offsetMs)
        bestRttAtomicMs.set(rttMs)
        stateUpdater {
            copy(
                syncedClockOffsetMs = offsetMs,
                bestRttMs = rttMs
            )
        }
    }
}
