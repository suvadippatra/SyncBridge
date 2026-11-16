package com.omni.syncbridge

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.telephony.CellInfo
import android.telephony.PhoneStateListener
import android.telephony.SignalStrength
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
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
 * ([ControlPacket.HeartbeatBurstPing]) and reads accurate local Cellular bars (`0..4` + `hasSimCard`)
 * across Single-SIM, Dual-SIM, and Android 8–16 devices.
 */
class HeartbeatAndSignalMonitor(
    context: Context
) {
    private val appContext = context.applicationContext

    private val telephonyManager: TelephonyManager? =
        appContext.getSystemService(TelephonyManager::class.java)
    private val subscriptionManager: SubscriptionManager? =
        appContext.getSystemService(SubscriptionManager::class.java)
    private val wifiManager: WifiManager? =
        appContext.getSystemService(WifiManager::class.java)

    private val burstCounter = AtomicLong(0L)
    private val cachedCellularBars = AtomicInteger(-1)

    @Volatile
    private var listenerRegistered = false

    private val emaByPeer = ConcurrentHashMap<String, Double>()
    private val metricsByPeer = ConcurrentHashMap<String, BtPeerBurstMetrics>()
    private val aliasToCanonicalPeer = ConcurrentHashMap<String, String>()

    init {
        registerCellularSignalListenerIfPermitted()
    }

    @SuppressLint("MissingPermission")
    fun registerCellularSignalListenerIfPermitted() {
        if (listenerRegistered) return
        val tm = telephonyManager ?: return
        val hasPhoneState = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPhoneState) return

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val callback = object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
                    override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                        cachedCellularBars.set(signalStrength.level.coerceIn(0, 4))
                    }
                }
                tm.registerTelephonyCallback(appContext.mainExecutor, callback)
                listenerRegistered = true
            } else {
                @Suppress("DEPRECATION")
                val listener = object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onSignalStrengthsChanged(signalStrength: SignalStrength?) {
                        if (signalStrength != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            cachedCellularBars.set(signalStrength.level.coerceIn(0, 4))
                        }
                    }
                }
                @Suppress("DEPRECATION")
                tm.listen(listener, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS)
                listenerRegistered = true
            }
        }
    }

    fun createTimedBurstPing(nowNanoTime: Long = System.nanoTime()): ControlPacket.HeartbeatBurstPing {
        val seq = burstCounter.incrementAndGet()
        return ControlPacket.HeartbeatBurstPing(
            burstId = "burst-$seq-$nowNanoTime",
            sentNanoTime = nowNanoTime,
            payload512B = PAYLOAD_512_BYTES,
            isEcho = false
        )
    }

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

    fun getPeerBtSignalPercent(peerKeyOrMac: String?): Int {
        if (peerKeyOrMac.isNullOrBlank()) return 0
        val canonical = resolveCanonicalKey(peerKeyOrMac, null)
        metricsByPeer[canonical]?.let { return it.smoothedStrengthPercent }
        val normalized = normalizeKey(peerKeyOrMac)
        metricsByPeer[normalized]?.let { return it.smoothedStrengthPercent }
        return 0
    }

    fun getPeerBurstMetrics(peerKeyOrMac: String?): BtPeerBurstMetrics? {
        if (peerKeyOrMac.isNullOrBlank()) return null
        val canonical = resolveCanonicalKey(peerKeyOrMac, null)
        return metricsByPeer[canonical] ?: metricsByPeer[normalizeKey(peerKeyOrMac)]
    }

    fun clearPeerMetrics(peerKeyOrMac: String) {
        val canonical = resolveCanonicalKey(peerKeyOrMac, null)
        val normalized = normalizeKey(peerKeyOrMac)
        emaByPeer.remove(canonical)
        emaByPeer.remove(normalized)
        metricsByPeer.remove(canonical)
        metricsByPeer.remove(normalized)
    }

    /**
     * Reads local SIM card presence (`hasSimCard`) and cellular signal bars (`0..4`),
     * supporting Dual-SIM slots, `SubscriptionManager`, `TelephonyCallback`/`PhoneStateListener`,
     * and Android 8 (`allCellInfo`) fallback.
     */
    @SuppressLint("MissingPermission")
    fun readLocalCellularTelemetry(): Pair<Boolean, Int> {
        registerCellularSignalListenerIfPermitted()
        val tm = telephonyManager ?: return false to 0

        val hasPhoneState = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        val hasFineLocation = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val activeSubs = if (hasPhoneState) {
            runCatching { subscriptionManager?.activeSubscriptionInfoList.orEmpty() }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val hasReadySlot = (0..1).any { slot ->
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    tm.getSimState(slot) == TelephonyManager.SIM_STATE_READY
                } else {
                    false
                }
            }.getOrDefault(false)
        }
        val hasSim = runCatching {
            tm.simState == TelephonyManager.SIM_STATE_READY ||
                hasReadySlot ||
                activeSubs.isNotEmpty()
        }.getOrDefault(false)

        if (!hasSim) return false to 0

        var bestBars = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            bestBars = maxOf(bestBars, runCatching { tm.signalStrength?.level ?: 0 }.getOrDefault(0))
            activeSubs.forEach { sub ->
                val subLevel = runCatching {
                    tm.createForSubscriptionId(sub.subscriptionId).signalStrength?.level ?: 0
                }.getOrDefault(0)
                bestBars = maxOf(bestBars, subLevel)
            }
        }
        val cached = cachedCellularBars.get()
        if (cached >= 0) {
            bestBars = maxOf(bestBars, cached)
        }
        if (bestBars == 0 && hasFineLocation) {
            val cellLevel = runCatching {
                @Suppress("DEPRECATION")
                val infos: List<CellInfo> = tm.allCellInfo.orEmpty()
                infos.filter { it.isRegistered }.maxOfOrNull { info ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        info.cellSignalStrength.level
                    } else {
                        info.cellSignalStrength.level
                    }
                } ?: 0
            }.getOrDefault(0)
            bestBars = maxOf(bestBars, cellLevel)
        }

        return true to bestBars.coerceIn(0, 4)
    }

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
        const val EMA_ALPHA = 0.5

        val PAYLOAD_512_BYTES: String = buildString(BURST_PAYLOAD_BYTES) {
            val pattern = "OMNISYNC_BT_PROBE_512B_V4_TIMED_BURST_"
            while (length < BURST_PAYLOAD_BYTES) {
                val remaining = BURST_PAYLOAD_BYTES - length
                append(if (remaining >= pattern.length) pattern else pattern.substring(0, remaining))
            }
        }

        fun mapRttMsToStrengthPercent(rttMs: Long): Int {
            val clampedRtt = rttMs.coerceAtLeast(1L)
            return when {
                clampedRtt <= 18L -> {
                    val ratio = (clampedRtt - 1L).toDouble() / 17.0
                    (100.0 - ratio * 5.0).roundToInt().coerceIn(95, 100)
                }
                clampedRtt <= 60L -> {
                    val ratio = (clampedRtt - 19L).toDouble() / 41.0
                    (94.0 - ratio * 29.0).roundToInt().coerceIn(65, 94)
                }
                clampedRtt <= 150L -> {
                    val ratio = (clampedRtt - 61L).toDouble() / 89.0
                    (64.0 - ratio * 39.0).roundToInt().coerceIn(25, 64)
                }
                else -> {
                    val capped = clampedRtt.coerceAtMost(450L)
                    val ratio = (capped - 151L).toDouble() / 299.0
                    (24.0 - ratio * 14.0).roundToInt().coerceIn(10, 24)
                }
            }
        }
    }
}
