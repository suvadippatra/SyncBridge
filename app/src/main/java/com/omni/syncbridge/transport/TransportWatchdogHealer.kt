package com.omni.syncbridge.transport

import com.omni.syncbridge.BackpackAndPowerManager
import com.omni.syncbridge.BluetoothRfcommTransport
import com.omni.syncbridge.ControlPacket
import com.omni.syncbridge.LanDiscoveryAndTcpTransport
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.WifiDirectTransport
import com.omni.syncbridge.data.ConnectionPriority
import com.omni.syncbridge.data.SyncBridgeSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Controller dedicated to Heartbeat transmission, Watchdog link healing,
 * exponential backoff retry cycles, and stale peer pruning.
 *
 * Strictly honors Quick Share / single-tap connect rules:
 * - Never auto-connects paired or saved Bluetooth devices when idle.
 * - Only heals an already-established link if it drops mid-session (e.g., Backpack Mode).
 */
class TransportWatchdogHealer(
    private val scope: CoroutineScope,
    private val settingsStore: SyncBridgeSettingsStore,
    private val backpackManager: BackpackAndPowerManager,
    private val bluetoothTransport: BluetoothRfcommTransport,
    private val lanTransport: LanDiscoveryAndTcpTransport,
    private val wifiDirectTransport: WifiDirectTransport,
    private val signalMonitor: HeartbeatAndSignalMonitor,
    private val healthStateReader: () -> TransportHealthState,
    private val healthStateUpdater: (TransportHealthState.() -> TransportHealthState) -> Unit,
    private val snapshotProvider: () -> PeerDeviceState,
    private val reconnectSavedBtPeers: () -> Unit,
    private val pruneStalePeersAction: () -> Unit,
    private val refreshHealthAction: (String?) -> Unit,
    private val txCounterIncrement: () -> Unit,
    private val meshPeersProvider: () -> List<PeerDeviceState> = { emptyList() },
    private val heartbeatIntervalProvider: () -> Long = { HEARTBEAT_INTERVAL_MS },
    private val wifiThrottledProvider: () -> Boolean = { false },
    private val isIdleEcoProvider: () -> Boolean = { false }
) {
    companion object {
        const val HEARTBEAT_INTERVAL_MS = 5_000L
        val BACKOFF_STEPS_MS = listOf(5_000L, 10_000L, 20_000L, 30_000L, 60_000L)
    }

    private var heartbeatJob: Job? = null
    private var watchdogJob: Job? = null

    val isWatchdogActive: Boolean
        get() = watchdogJob?.isActive == true

    fun startHeartbeatLoop() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            var cycleCount = 0L
            while (isActive && healthStateReader().isStarted) {
                val hasTcpPeers = lanTransport.connectedPeerIds().isNotEmpty()
                val hasBtPeers = !healthStateReader().isBluetoothPausedOnHotspot &&
                    bluetoothTransport.connectedControlPeers().isNotEmpty()
                val idleEco = isIdleEcoProvider()

                if (hasTcpPeers || hasBtPeers) {
                    val localSnapshot = snapshotProvider()
                    val heartbeat = ControlPacket.HeartbeatPacket(
                        state = localSnapshot,
                        sentAtEpochMs = System.currentTimeMillis(),
                        meshTelemetry = meshPeersProvider()
                    )
                    val ping = if (!idleEco) ControlPacket.ClockPingPong(t1 = System.currentTimeMillis()) else null
                    if (hasTcpPeers) {
                        if (lanTransport.sendPacket(null, heartbeat)) txCounterIncrement()
                        if (ping != null && lanTransport.sendPacket(null, ping)) txCounterIncrement()
                    }
                    if (hasBtPeers) {
                        if (!idleEco && cycleCount % 3L == 0L) {
                            val burstProbe = signalMonitor.createTimedBurstPing()
                            if (bluetoothTransport.sendPacket(null, burstProbe)) txCounterIncrement()
                        }
                        if (bluetoothTransport.sendPacket(null, heartbeat)) txCounterIncrement()
                        if (ping != null && cycleCount % 2L == 0L) {
                            if (bluetoothTransport.sendPacket(null, ping)) txCounterIncrement()
                        }
                    }
                    cycleCount++
                }
                pruneStalePeersAction()
                refreshHealthAction(null)
                delay(heartbeatIntervalProvider())
            }
        }
    }

    fun startWatchdogLoop() {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            var backoffIdx = 0
            while (isActive && healthStateReader().isStarted) {
                val autoHealEnabled = backpackManager.state.value.modules.isHeartbeatAutoHealEnabled &&
                    settingsStore.powerModules.value.isHeartbeatAutoHealEnabled
                if (!autoHealEnabled) {
                    backoffIdx = 0
                    healthStateUpdater { copy(watchdogBackoffStepSec = 0, lastWatchdogNote = "Heartbeat auto-heal paused in Settings") }
                    delay(maxOf(HEARTBEAT_INTERVAL_MS, heartbeatIntervalProvider()))
                    continue
                }
                val isBackpackMode = healthStateReader().isBackpackMode
                val wifiAllowed = settingsStore.connectionPriority.value != ConnectionPriority.BLUETOOTH_LOW_POWER &&
                    !wifiThrottledProvider()
                val hasSavedBtTarget = settingsStore.savedPeers.value.any { it.btMac.isNotBlank() }
                // Only heal LAN server if it unexpectedly stopped; do not spin backoff when intentionally idling over BT
                val wifiNeedsHeal = isBackpackMode && wifiAllowed && !lanTransport.isRunning
                val btNeedsHeal = isBackpackMode &&
                    hasSavedBtTarget &&
                    !healthStateReader().isBluetoothPausedOnHotspot &&
                    bluetoothTransport.isBluetoothEnabled() &&
                    bluetoothTransport.connectedControlPeers().isEmpty() &&
                    lanTransport.connectedPeerIds().isEmpty()

                if (btNeedsHeal || wifiNeedsHeal) {
                    val delayMs = BACKOFF_STEPS_MS[backoffIdx.coerceAtMost(BACKOFF_STEPS_MS.lastIndex)]
                    healthStateUpdater {
                        copy(
                            watchdogBackoffStepSec = (delayMs / 1000L).toInt(),
                            lastWatchdogNote = "Backoff heal in ${delayMs / 1000L}s (BT=$btNeedsHeal, WiFi=$wifiNeedsHeal)"
                        )
                    }
                    delay(delayMs)
                    if (!isActive || !healthStateReader().isStarted) break
                    if (btNeedsHeal) {
                        reconnectSavedBtPeers()
                    }
                    if (wifiAllowed && wifiNeedsHeal && !lanTransport.isRunning) {
                        lanTransport.start(healthStateReader().isHubRole, settingsStore.topologyMode.value)
                    }
                    if (backoffIdx < BACKOFF_STEPS_MS.lastIndex) backoffIdx++
                } else {
                    if (backoffIdx != 0) {
                        backoffIdx = 0
                        healthStateUpdater { copy(watchdogBackoffStepSec = 0, lastWatchdogNote = "Links healthy") }
                    }
                    delay(maxOf(HEARTBEAT_INTERVAL_MS, heartbeatIntervalProvider()))
                }
            }
        }
    }

    fun triggerSelfHealNow(reason: String) {
        scope.launch {
            if (settingsStore.connectionPriority.value != ConnectionPriority.BLUETOOTH_LOW_POWER && !lanTransport.isRunning) {
                lanTransport.start(healthStateReader().isHubRole, settingsStore.topologyMode.value)
            }
            refreshHealthAction("Self-healed: $reason")
        }
    }

    fun scheduleBackoffHeal(reason: String) {
        refreshHealthAction(reason)
        if (watchdogJob?.isActive != true && healthStateReader().isStarted) {
            startWatchdogLoop()
        }
    }

    fun cancelAll() {
        heartbeatJob?.cancel()
        watchdogJob?.cancel()
        heartbeatJob = null
        watchdogJob = null
    }
}
