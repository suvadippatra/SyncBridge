package com.omni.syncbridge

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.telephony.TelephonyManager
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Snapshot of local cellular and Wi-Fi telemetry read during each 5-second Heartbeat cycle.
 */
data class LocalSignalSnapshot(
    val hasSimCard: Boolean = false,
    val cellularSignalBars: Int = 0,
    val wifiSignalPercent: Int = 0,
    val btSignalPercent: Int = 0
)

/**
 * Per-peer Bluetooth RFCOMM timed-burst telemetry record.
 */
data class BtPeerBurstMetrics(
    val peerKey: String,
    val lastRttMs: Long = 0L,
    val throughputKbps: Int = 0,
    val smoothedStrengthPercent: Int = 0,
    val sampleCount: Int = 0,
    val updatedAtEpochMs: Long = System.currentTimeMillis()
)

/**
 * Measures real Bluetooth RFCOMM link strength via a 512-byte timed probe burst
 * ([ControlPacket.HeartbeatBurstPing]) transmitted every 5 seconds during the Heartbeat cycle,
 * replacing the broken static discovery RSSI lookup (`discoveredMap[mac]?.rssi ?: -55`).
 *
 * Also reads local Cellular bars (`0..4` + `hasSimCard`) and local Wi-Fi signal percentage (`0..100%`).
 */
class HeartbeatAndSignalMonitor(
    context: Context
) {
    private val appContext = context.applicationContext

    private val telephonyManager: TelephonyManager? =
        appContext.getSystemService(TelephonyManager::class.java)
    private val wifiManager: WifiManager? =
        appContext.getSystemService(WifiManager::class.java)

    private val burstCounter = AtomicLong(0L)

    // PeerKey (canonical deviceId or normalized MAC) -> smoothed EMA value (Double)
    private val emaByPeer = ConcurrentHashMap<String, Double>()
    private val metricsByPeer = ConcurrentHashMap<String, BtPeerBurstMetrics>()
    private val aliasToCanonicalPeer = ConcurrentHashMap<String, String>()

    /**
     * Builds a fresh 512-byte timed probe burst packet ([ControlPacket.HeartbeatBurstPing])
     * stamped with [System.nanoTime] for exact round-trip transfer duration measurement.
     */
    fun createTimedBurstPing(nowNanoTime: Long = System.nanoTime()): ControlPacket.HeartbeatBurstPing {
        val seq = burstCounter.incrementAndGet()
        return ControlPacket.HeartbeatBurstPing(
            burstId = "burst-$seq-$nowNanoTime",
            sentNanoTime = nowNanoTime,
            payload512B = PAYLOAD_512_BYTES,
            isEcho = false
        )
    }

    /**
     * Creates the echo reply packet for an incoming [ControlPacket.HeartbeatBurstPing],
     * preserving the sender's original [ControlPacket.HeartbeatBurstPing.sentNanoTime] and
     * 512-byte payload so the full round-trip transfer of 512 bytes in both directions is timed.
     */
    fun createBurstEcho(incomingPing: ControlPacket.HeartbeatBurstPing): ControlPacket.HeartbeatBurstPing {
        return incomingPing.copy(
            payload512B = if (incomingPing.payload512B.length == BURST_PAYLOAD_BYTES) {
                incomingPing.payload512B
            } else {
                PAYLOAD_512_BYTES
            },
            isEcho = true
        )
    }

    /**
     * Links a Bluetooth MAC address or temporary `bt-*` key to a canonical `deviceId` so
     * lookup by either identifier returns the same smoothed Bluetooth signal strength.
     */
    fun bindPeerAlias(canonicalPeerId: String, aliasOrMac: String?) {
        val canonical = canonicalPeerId.trim()
        if (canonical.isBlank() || aliasOrMac.isNullOrBlank()) return
        val normalizedAlias = normalizeKey(aliasOrMac)
        aliasToCanonicalPeer[normalizedAlias] = canonical
        aliasToCanonicalPeer["BT-$normalizedAlias"] = canonical

        val existingEma = emaByPeer[normalizedAlias]
        if (existingEma != null && !emaByPeer.containsKey(canonical)) {
            emaByPeer[canonical] = existingEma
        }
        val existingMetrics = metricsByPeer[normalizedAlias]
        if (existingMetrics != null && !metricsByPeer.containsKey(canonical)) {
            metricsByPeer[canonical] = existingMetrics.copy(peerKey = canonical)
        }
    }

    /**
     * Records an incoming [ControlPacket.HeartbeatBurstPing] echo, measures the round-trip
     * transfer duration (`rttMs`), maps `rttMs` and transfer throughput into `0..100%`, and updates
     * the 3-sample exponential moving average (EMA) for [peerKey].
     *
     * @return The updated smoothed `0..100%` Bluetooth Connection Strength percentage.
     */
    fun onBurstEchoReceived(
        peerKey: String,
        btAddress: String? = null,
        echoPacket: ControlPacket.HeartbeatBurstPing,
        receivedNanoTime: Long = System.nanoTime()
    ): Int {
        val elapsedNanos = (receivedNanoTime - echoPacket.sentNanoTime).coerceAtLeast(1_000_000L)
        val rttMs = (elapsedNanos / 1_000_000L).coerceAtLeast(1L)
        val bytesTransferred = (echoPacket.payload512B.length.coerceAtLeast(BURST_PAYLOAD_BYTES)) * 2
        return recordMeasuredRtt(
            peerKey = peerKey,
            btAddress = btAddress,
            rttMs = rttMs,
            roundTripBytes = bytesTransferred
        )
    }

    /**
     * Records a measured round-trip transfer duration (`rttMs`) for [peerKey], applies the
     * 3-sample exponential moving average (`alpha = 0.5`), and stores the latest [BtPeerBurstMetrics].
     */
    fun recordMeasuredRtt(
        peerKey: String,
        btAddress: String? = null,
        rttMs: Long,
        roundTripBytes: Int = BURST_PAYLOAD_BYTES * 2
    ): Int {
        val canonical = resolveCanonicalKey(peerKey, btAddress)
        if (!btAddress.isNullOrBlank()) {
            bindPeerAlias(canonical, btAddress)
        }
        val instantPct = mapRttMsToStrengthPercent(rttMs)
        val previousEma = emaByPeer[canonical]
        val nextEma = if (previousEma == null) {
            instantPct.toDouble()
        } else {
            (EMA_ALPHA * instantPct.toDouble()) + ((1.0 - EMA_ALPHA) * previousEma)
        }
        val smoothedPct = nextEma.roundToInt().coerceIn(0, 100)
        emaByPeer[canonical] = nextEma

        val throughputKbps = if (rttMs > 0L) {
            ((roundTripBytes * 8L * 1000L) / (rttMs * 1024L)).toInt().coerceAtLeast(1)
        } else {
            512
        }

        val prevCount = metricsByPeer[canonical]?.sampleCount ?: 0
        val updatedMetrics = BtPeerBurstMetrics(
            peerKey = canonical,
            lastRttMs = rttMs,
            throughputKbps = throughputKbps,
            smoothedStrengthPercent = smoothedPct,
            sampleCount = prevCount + 1,
            updatedAtEpochMs = System.currentTimeMillis()
        )
        metricsByPeer[canonical] = updatedMetrics
        if (!btAddress.isNullOrBlank()) {
            val normMac = normalizeKey(btAddress)
            emaByPeer[normMac] = nextEma
            metricsByPeer[normMac] = updatedMetrics
        }
        return smoothedPct
    }

    /**
     * Returns the current smoothed `0..100%` Bluetooth Connection Strength for [peerKeyOrMac].
     * If a connection just opened and its first 512-byte burst echo is still in flight, returns `0`
     * (never a fake hardcoded `-55 dBm` / `61%`).
     */
    fun getPeerBtSignalPercent(peerKeyOrMac: String?): Int {
        if (peerKeyOrMac.isNullOrBlank()) return 0
        val canonical = resolveCanonicalKey(peerKeyOrMac, null)
        metricsByPeer[canonical]?.let { return it.smoothedStrengthPercent }
        val normalized = normalizeKey(peerKeyOrMac)
        metricsByPeer[normalized]?.let { return it.smoothedStrengthPercent }
        return 0
    }

    /**
     * Returns the full [BtPeerBurstMetrics] for [peerKeyOrMac] if available.
     */
    fun getPeerBurstMetrics(peerKeyOrMac: String?): BtPeerBurstMetrics? {
        if (peerKeyOrMac.isNullOrBlank()) return null
        val canonical = resolveCanonicalKey(peerKeyOrMac, null)
        return metricsByPeer[canonical] ?: metricsByPeer[normalizeKey(peerKeyOrMac)]
    }

    /**
     * Clears stored EMA and RTT metrics when a peer disconnects from Bluetooth RFCOMM.
     */
    fun clearPeerMetrics(peerKeyOrMac: String) {
        val canonical = resolveCanonicalKey(peerKeyOrMac, null)
        val normalized = normalizeKey(peerKeyOrMac)
        emaByPeer.remove(canonical)
        emaByPeer.remove(normalized)
        metricsByPeer.remove(canonical)
        metricsByPeer.remove(normalized)
    }

    /**
     * Reads local SIM card presence (`hasSimCard`) and cellular signal bars (`0..4`).
     */
    @SuppressLint("MissingPermission")
    fun readLocalCellularTelemetry(): Pair<Boolean, Int> {
        val tm = telephonyManager ?: return false to 0
        val hasSim = runCatching {
            tm.simState == TelephonyManager.SIM_STATE_READY
        }.getOrDefault(false)
        val bars = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                (tm.signalStrength?.level ?: 0).coerceIn(0, 4)
            } else {
                0
            }
        }.getOrDefault(0)
        return hasSim to (if (hasSim) bars else 0)
    }

    /**
     * Reads local Wi-Fi signal percentage (`0..100%`).
     */
    @SuppressLint("MissingPermission")
    fun readLocalWifiSignalPercent(): Int {
        val wm = wifiManager ?: return 0
        return runCatching {
            @Suppress("DEPRECATION")
            val rssi = wm.connectionInfo?.rssi ?: return@runCatching 0
            if (rssi <= -127 || rssi >= 0) return@runCatching 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                wm.calculateSignalLevel(rssi) * 100 / wm.maxSignalLevel.coerceAtLeast(1)
            } else {
                ((rssi + 100) * 2).coerceIn(0, 100)
            }
        }.getOrDefault(0).coerceIn(0, 100)
    }

    /**
     * Captures a full [LocalSignalSnapshot] combining Cellular bars (`0..4` + `hasSimCard`),
     * Wi-Fi percentage (`0..100%`), and the primary connected peer's smoothed Bluetooth percentage.
     */
    fun readLocalSignalSnapshot(primaryBtPeerKey: String?): LocalSignalSnapshot {
        val (hasSim, cellBars) = readLocalCellularTelemetry()
        val wifiPct = readLocalWifiSignalPercent()
        val btPct = getPeerBtSignalPercent(primaryBtPeerKey)
        return LocalSignalSnapshot(
            hasSimCard = hasSim,
            cellularSignalBars = cellBars,
            wifiSignalPercent = wifiPct,
            btSignalPercent = btPct
        )
    }

    private fun resolveCanonicalKey(peerKey: String, btAddress: String?): String {
        val trimmed = peerKey.trim()
        aliasToCanonicalPeer[normalizeKey(trimmed)]?.let { return it }
        if (!btAddress.isNullOrBlank()) {
            aliasToCanonicalPeer[normalizeKey(btAddress)]?.let { return it }
        }
        return if (trimmed.startsWith("bt-", ignoreCase = true)) {
            normalizeKey(trimmed)
        } else {
            trimmed
        }
    }

    private fun normalizeKey(raw: String): String {
        return raw.trim().removePrefix("bt-").removePrefix("BT-").uppercase()
    }

    companion object {
        const val BURST_PAYLOAD_BYTES = 512

        // 3-sample Exponential Moving Average smoothing factor: alpha = 2 / (N + 1) = 2 / 4 = 0.5
        const val EMA_ALPHA = 0.5

        val PAYLOAD_512_BYTES: String = buildString(BURST_PAYLOAD_BYTES) {
            val pattern = "OMNISYNC_BT_PROBE_512B_V4_TIMED_BURST_"
            while (length < BURST_PAYLOAD_BYTES) {
                val remaining = BURST_PAYLOAD_BYTES - length
                append(if (remaining >= pattern.length) pattern else pattern.substring(0, remaining))
            }
        }

        /**
         * Maps a 512-byte Bluetooth RFCOMM burst round-trip time (`rttMs`) into a `0..100%`
         * Bluetooth Connection Strength percentage using piece-wise linear interpolation:
         * - `rttMs <= 18`      -> `95..100%`
         * - `rttMs in 19..60`  -> `65..94%`
         * - `rttMs in 61..150` -> `25..64%`
         * - `rttMs > 150`      -> `10..24%`
         */
        fun mapRttMsToStrengthPercent(rttMs: Long): Int {
            val clampedRtt = rttMs.coerceAtLeast(1L)
            return when {
                clampedRtt <= 18L -> {
                    // 1ms -> 100%, 18ms -> 95%
                    val ratio = (clampedRtt - 1L).toDouble() / 17.0
                    (100.0 - ratio * 5.0).roundToInt().coerceIn(95, 100)
                }
                clampedRtt <= 60L -> {
                    // 19ms -> 94%, 60ms -> 65%
                    val ratio = (clampedRtt - 19L).toDouble() / 41.0
                    (94.0 - ratio * 29.0).roundToInt().coerceIn(65, 94)
                }
                clampedRtt <= 150L -> {
                    // 61ms -> 64%, 150ms -> 25%
                    val ratio = (clampedRtt - 61L).toDouble() / 89.0
                    (64.0 - ratio * 39.0).roundToInt().coerceIn(25, 64)
                }
                else -> {
                    // 151ms -> 24%, >= 450ms -> 10%
                    val capped = clampedRtt.coerceAtMost(450L)
                    val ratio = (capped - 151L).toDouble() / 299.0
                    (24.0 - ratio * 14.0).roundToInt().coerceIn(10, 24)
                }
            }
        }
    }
}
