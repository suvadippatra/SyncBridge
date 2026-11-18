package com.omni.syncbridge.ui.viewmodel

import com.omni.syncbridge.ControlPacket
import com.omni.syncbridge.HotspotBand
import com.omni.syncbridge.TopologyMode
import com.omni.syncbridge.data.ConnectionPriority
import com.omni.syncbridge.data.SyncBridgeSettingsStore
import com.omni.syncbridge.transport.TransportRouter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Domain controller (<300 lines) isolating connection orchestration,
 * transport escalations, Bluetooth pairing, and Wi-Fi Direct / Hotspot linking.
 */
class ConnectionController(
    private val scope: CoroutineScope,
    private val routerProvider: () -> TransportRouter?,
    private val settingsStore: SyncBridgeSettingsStore
) {
    val topologyMode: StateFlow<TopologyMode> = settingsStore.topologyMode
    val connectionPriority: StateFlow<ConnectionPriority> = settingsStore.connectionPriority
    val hotspotAutoWakeEnabled: StateFlow<Boolean> = settingsStore.hotspotAutoWakeEnabled
    val allowHotspotPasswordSharing: StateFlow<Boolean> = settingsStore.allowHotspotPasswordSharing

    fun connectBtDevice(macAddress: String) {
        routerProvider()?.connectBtDevice(macAddress)
    }

    fun disconnectBtDevice(macAddress: String) {
        routerProvider()?.disconnectBtDevice(macAddress)
    }

    fun disconnectPeerKeepSaved(peerId: String) {
        val router = routerProvider() ?: return
        router.disconnectPeerKeepSaved(peerId)
    }

    fun startBtDiscoveryScan(): Boolean {
        return routerProvider()?.startBtDiscoveryScan() ?: false
    }

    fun stopBtDiscoveryScan() {
        routerProvider()?.stopBtDiscoveryScan()
    }

    fun escalateToWifiDirect() {
        routerProvider()?.escalateToWifiDirect()
    }

    fun escalateToSystemHotspot(
        preferredBand: HotspotBand = HotspotBand.BAND_5GHZ,
        requireClientJoin: Boolean = false
    ) {
        routerProvider()?.escalateToSystemHotspot(preferredBand)
    }

    fun connectToWifiP2pPeer(deviceAddress: String) {
        routerProvider()?.connectToWifiP2pPeer(deviceAddress)
    }

    fun connectFromQrPayload(payload: ControlPacket.QrPairingPayload) {
        routerProvider()?.connectFromQrPayload(payload)
    }

    fun requestHotspotPasswordFromHost(targetPeerId: String? = null): Boolean {
        return routerProvider()?.requestHotspotPasswordFromHost(targetPeerId) ?: false
    }

    fun setTopologyMode(mode: TopologyMode) {
        scope.launch { settingsStore.setTopologyMode(mode) }
    }

    fun setConnectionPriority(priority: ConnectionPriority) {
        scope.launch { settingsStore.setConnectionPriority(priority) }
    }

    fun setHotspotAutoWake(enabled: Boolean) {
        scope.launch { settingsStore.setHotspotAutoWakeEnabled(enabled) }
    }

    fun setAllowHotspotPasswordSharing(enabled: Boolean) {
        scope.launch { settingsStore.setAllowHotspotPasswordSharing(enabled) }
    }

    fun triggerBluetoothReconnect() {
        routerProvider()?.triggerBluetoothReconnect()
    }

    fun setBluetoothEnabledWhileOnHotspot(enabled: Boolean, peerId: String? = null) {
        routerProvider()?.setBluetoothEnabledWhileOnHotspot(enabled, peerId)
    }

    fun initiatePairingWithPeer(
        peerDeviceId: String,
        peerDeviceName: String,
        peerRole: TopologyMode,
        transport: com.omni.syncbridge.TransportType,
        btMac: String = "",
        ipAddress: String? = null
    ) {
        routerProvider()?.initiatePairingWithPeer(
            peerDeviceId = peerDeviceId,
            peerDeviceName = peerDeviceName,
            peerRole = peerRole,
            transport = transport,
            btMac = btMac,
            ipAddress = ipAddress
        )
    }

    fun acceptIncomingPairing() {
        routerProvider()?.acceptIncomingPairing()
    }

    fun declineIncomingPairing() {
        routerProvider()?.declineIncomingPairing()
    }
}
