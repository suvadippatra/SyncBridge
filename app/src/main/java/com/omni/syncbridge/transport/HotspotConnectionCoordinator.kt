package com.omni.syncbridge.transport

import com.omni.syncbridge.ControlPacket
import com.omni.syncbridge.HotspotBand
import com.omni.syncbridge.HotspotWakeController
import com.omni.syncbridge.LanDiscoveryAndTcpTransport
import com.omni.syncbridge.TransportType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Coordinator (<150 lines) managing Hotspot wake escalation, credential exchange,
 * and TCP link establishment over active local Wi-Fi Hotspots.
 */
class HotspotConnectionCoordinator(
    private val scope: CoroutineScope,
    private val hotspotWakeController: HotspotWakeController,
    private val lanTransport: LanDiscoveryAndTcpTransport,
    private val healthStateReader: () -> TransportHealthState,
    private val healthStateUpdater: (TransportHealthState.() -> TransportHealthState) -> Unit,
    private val packetCoordinatorProvider: () -> TransportPacketCoordinator,
    private val sendPacketAction: (ControlPacket, String?, Boolean) -> Boolean,
    private val refreshHealthAction: (String?) -> Unit
) {
    fun escalateToSystemHotspot(
        preferredBand: HotspotBand = HotspotBand.BAND_5GHZ,
        requireClientJoin: Boolean = false,
        onClientJoined: (() -> Unit)? = null
    ) {
        if (!lanTransport.isRunning) lanTransport.start(healthStateReader().isHubRole)
        if (healthStateReader().isHubRole) {
            hotspotWakeController.startLocalHotspot(preferredBand)
            onClientJoined?.invoke()
        } else {
            sendPacketAction(ControlPacket.HotspotWakeCommand(enableHotspot = true, preferredBand = preferredBand), null, true)
        }
    }

    fun setBluetoothEnabledWhileOnHotspot(enabled: Boolean, peerId: String? = null) {
        healthStateUpdater { copy(isBluetoothPausedOnHotspot = !enabled) }
        val cmd = ControlPacket.HotspotWakeCommand(
            enableHotspot = true
        )
        sendPacketAction(cmd, peerId, true)
    }

    fun requestHotspotPasswordFromHost(targetPeerId: String? = null): Boolean {
        val req = ControlPacket.HotspotPasswordRequestPacket(requesterDeviceId = healthStateReader().localDeviceId)
        return sendPacketAction(req, targetPeerId, true)
    }

    fun joinHostHotspotAndConnectTcp(
        ssid: String,
        passphrase: String,
        targetIp: String?,
        preferredBand: HotspotBand,
        expectedPeerId: String?
    ) {
        hotspotWakeController.joinRemoteHotspot(ssid, passphrase, targetIp, preferredBand) { boundTargetIp ->
            connectTcpOverJoinedHotspot(boundTargetIp, targetIp, ssid, preferredBand, expectedPeerId)
        }
    }

    fun connectTcpOverJoinedHotspot(
        boundTargetIp: String?,
        fallbackTargetIp: String?,
        ssid: String,
        preferredBand: HotspotBand,
        expectedPeerId: String?
    ) {
        val host = boundTargetIp?.takeIf { it.isNotBlank() }
            ?: fallbackTargetIp?.takeIf { it.isNotBlank() }
            ?: "192.168.43.1"
        val isHub = healthStateReader().isHubRole
        val role = if (isHub) com.omni.syncbridge.TopologyMode.HOST else com.omni.syncbridge.TopologyMode.RECEIVER
        if (!lanTransport.isRunning) lanTransport.start(isHub, role)
        lanTransport.connectToHost(
            host = host,
            port = LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT,
            expectedPeerId = expectedPeerId
        )
        if (expectedPeerId != null) {
            packetCoordinatorProvider().upsertDiscoveredPeer(
                expectedPeerId,
                host,
                LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT,
                TransportType.HOTSPOT_AP
            )
        }
        refreshHealthAction("Auto-joined hotspot $ssid (${preferredBand.label}) -> $host")
    }
}
