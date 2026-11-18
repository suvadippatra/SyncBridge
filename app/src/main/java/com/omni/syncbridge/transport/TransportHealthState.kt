package com.omni.syncbridge.transport

import com.omni.syncbridge.ConnectionLifecycleState
import com.omni.syncbridge.HotspotWakeState
import com.omni.syncbridge.PendingPairingSession
import com.omni.syncbridge.WifiDirectStatus

/**
 * Health telemetry state describing all active mesh link statuses, socket counts,
 * packet throughput, 3-state connection lifecycle (`Searching` / `Verifying` / `Connected`),
 * and watchdog auto-heal notes.
 */
data class TransportHealthState(
    val isStarted: Boolean = false,
    val isHubRole: Boolean = true,
    val isBackpackMode: Boolean = false,
    val localDeviceId: String = "",
    val localIpv4: String? = null,
    val isBluetoothEnabled: Boolean = false,
    val isBluetoothPausedOnHotspot: Boolean = false,
    val bluetoothConnectedCount: Int = 0,
    val tcpConnectedCount: Int = 0,
    val txPacketCount: Long = 0L,
    val rxPacketCount: Long = 0L,
    val wifiDirectStatus: WifiDirectStatus = WifiDirectStatus(),
    val hotspotWakeState: HotspotWakeState = HotspotWakeState(),
    val watchdogBackoffStepSec: Int = 0,
    val lastWatchdogNote: String = "Idle",
    val powerTier: PowerTierState = PowerTierState.ACTIVE,
    val heartbeatIntervalMs: Long = 5_000L,
    val powerStatusNote: String = "Active (Peak Performance)",
    val connectionLifecycleState: ConnectionLifecycleState = ConnectionLifecycleState.IDLE,
    val pendingPairingSession: PendingPairingSession? = null,
    val isAutoHealing: Boolean = false,
    val pendingWakeCommandCount: Int = 0,
    val autoHealReason: String = ""
)

typealias TransportRouter = com.omni.syncbridge.TransportRouter
typealias TransportPacketCoordinator = com.omni.syncbridge.TransportPacketCoordinator
typealias HeartbeatAndSignalMonitor = com.omni.syncbridge.HeartbeatAndSignalMonitor

