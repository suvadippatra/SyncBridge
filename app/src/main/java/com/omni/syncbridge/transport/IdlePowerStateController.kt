package com.omni.syncbridge.transport

import com.omni.syncbridge.AlertCategory
import com.omni.syncbridge.AlertSeverity
import com.omni.syncbridge.ControlPacket
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class PowerTierState(val label: String) {
    ACTIVE("Active"),
    STANDBY("Standby"),
    DEEP_DORMANT("Connected (Eco)")
}

data class IdlePowerSnapshot(
    val tier: PowerTierState = PowerTierState.ACTIVE,
    val heartbeatIntervalMs: Long = 5_000L,
    val isWifiRadioThrottled: Boolean = false,
    val isThermalThrottled: Boolean = false,
    val isIdleEcoMode: Boolean = false,
    val lastActivityElapsedMs: Long = 0L,
    val statusNote: String = "Active (Peak Performance)"
)

/**
 * Super Battery & Thermal Optimization Engine (< 150 lines):
 * 1. Active: Wi-Fi + Bluetooth at full capacity, 5s heartbeat.
 * 2. Standby: After 5 minutes of Wi-Fi inactivity, high-power Wi-Fi Direct / Local Hotspot
 *    radios are gracefully stepped down to conserve battery (unless Backpack Mode is actively
 *    keeping a session reachable); Backpack Mode uses a 15s standby heartbeat.
 * 3. Deep Dormant Sleep: After 15 minutes idle in Backpack Mode (6hr+ battery optimization),
 *    30 minutes idle normally, or Battery < 20%, heartbeat throttles from 5s to 45s and non-essential
 *    burst/clock pings are paused. Bluetooth RFCOMM stays bound so calls/SMS wake in < 400ms.
 * 4. Thermal Protection: If temperature >= 42.0°C, throttles Wi-Fi and notifies peers.
 */
class IdlePowerStateController(
    private val onAlertTriggered: (ControlPacket.SystemAlertPacket) -> Unit = {}
) {
    private val _powerState = MutableStateFlow(IdlePowerSnapshot())
    val powerState: StateFlow<IdlePowerSnapshot> = _powerState.asStateFlow()

    @Volatile
    private var lastActivityEpochMs: Long = System.currentTimeMillis()

    @Volatile
    private var lastThermalWarningMs: Long = 0L

    fun notifyUserActivity() {
        lastActivityEpochMs = System.currentTimeMillis()
        if (_powerState.value.tier != PowerTierState.ACTIVE && !_powerState.value.isThermalThrottled) {
            _powerState.value = _powerState.value.copy(
                tier = PowerTierState.ACTIVE,
                heartbeatIntervalMs = ACTIVE_HEARTBEAT_MS,
                isWifiRadioThrottled = false,
                isIdleEcoMode = false,
                statusNote = "Active (Peak Performance)"
            )
        }
    }

    fun evaluatePowerState(
        batteryPct: Int,
        tempCelsius: Float,
        isBackpackMode: Boolean,
        hasActiveTransfersOrStreams: Boolean,
        nowEpochMs: Long = System.currentTimeMillis()
    ): IdlePowerSnapshot {
        if (hasActiveTransfersOrStreams) {
            lastActivityEpochMs = nowEpochMs
        }
        val idleMs = (nowEpochMs - lastActivityEpochMs).coerceAtLeast(0L)

        // Thermal evaluation
        val isHot = tempCelsius >= THERMAL_CRITICAL_TEMP_C
        val isRecovered = tempCelsius <= THERMAL_RECOVERY_TEMP_C
        val thermalThrottled = if (isHot) true else if (isRecovered) false else _powerState.value.isThermalThrottled

        if (isHot && (nowEpochMs - lastThermalWarningMs) > THERMAL_ALERT_COOLDOWN_MS) {
            lastThermalWarningMs = nowEpochMs
            onAlertTriggered(
                ControlPacket.SystemAlertPacket(
                    deviceId = "",
                    category = AlertCategory.THERMAL_OVERHEAT,
                    severity = AlertSeverity.CRITICAL,
                    title = "Device Overheating",
                    message = "Temperature reached ${tempCelsius}°C. High-power radios throttled to cool device.",
                    tempCelsius = tempCelsius,
                    batteryPct = batteryPct,
                    timestampMs = nowEpochMs
                )
            )
        }

        val dormantThresholdMs = if (isBackpackMode) BACKPACK_DEEP_DORMANT_TIMEOUT_MS else DEEP_DORMANT_TIMEOUT_MS
        val isDeepDormant = (!hasActiveTransfersOrStreams && (idleMs >= dormantThresholdMs || batteryPct < LOW_BATTERY_THRESHOLD_PCT)) || thermalThrottled
        val isStandby = !hasActiveTransfersOrStreams && idleMs >= STANDBY_TIMEOUT_MS

        val nextTier = when {
            isDeepDormant -> PowerTierState.DEEP_DORMANT
            isStandby -> PowerTierState.STANDBY
            else -> PowerTierState.ACTIVE
        }

        val nextHeartbeatInterval = when (nextTier) {
            PowerTierState.DEEP_DORMANT -> DORMANT_HEARTBEAT_MS
            PowerTierState.STANDBY -> if (isBackpackMode) BACKPACK_STANDBY_HEARTBEAT_MS else ACTIVE_HEARTBEAT_MS
            PowerTierState.ACTIVE -> ACTIVE_HEARTBEAT_MS
        }

        // Preserve intentional Hotspot/LAN during Backpack Mode unless overheating
        val wifiThrottled = (nextTier != PowerTierState.ACTIVE && !isBackpackMode) || thermalThrottled
        val isIdleEco = !hasActiveTransfersOrStreams && nextTier != PowerTierState.ACTIVE

        val note = when {
            thermalThrottled -> "Thermal Throttling (${tempCelsius}°C) — Wi-Fi stepped down"
            isBackpackMode && nextTier == PowerTierState.DEEP_DORMANT -> "Backpack Eco Sleep (6hr+ Battery Saver · BT Instant Wake)"
            nextTier == PowerTierState.DEEP_DORMANT -> "Connected (Eco) · Bluetooth Instant Wake"
            nextTier == PowerTierState.STANDBY -> "Standby Mode (Low-Duty Heartbeat · Bluetooth Active)"
            isBackpackMode -> "Backpack Mode Active (Speaker Guard + Thermal Monitor)"
            else -> "Active (Peak Performance)"
        }

        val snapshot = IdlePowerSnapshot(
            tier = nextTier,
            heartbeatIntervalMs = nextHeartbeatInterval,
            isWifiRadioThrottled = wifiThrottled,
            isThermalThrottled = thermalThrottled,
            isIdleEcoMode = isIdleEco,
            lastActivityElapsedMs = idleMs,
            statusNote = note
        )
        _powerState.value = snapshot
        return snapshot
    }

    companion object {
        const val ACTIVE_HEARTBEAT_MS = 5_000L
        const val BACKPACK_STANDBY_HEARTBEAT_MS = 15_000L
        const val DORMANT_HEARTBEAT_MS = 45_000L
        const val STANDBY_TIMEOUT_MS = 5 * 60 * 1000L // 5 minutes
        const val BACKPACK_DEEP_DORMANT_TIMEOUT_MS = 15 * 60 * 1000L // 15 minutes for 6hr+ backpack
        const val DEEP_DORMANT_TIMEOUT_MS = 30 * 60 * 1000L // 30 minutes
        const val LOW_BATTERY_THRESHOLD_PCT = 20
        const val THERMAL_CRITICAL_TEMP_C = 42.0f
        const val THERMAL_RECOVERY_TEMP_C = 38.0f
        private const val THERMAL_ALERT_COOLDOWN_MS = 60_000L
    }
}
