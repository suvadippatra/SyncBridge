package com.omni.syncbridge

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class WifiDirectStatus(
    val isSupported: Boolean = false,
    val isP2pEnabled: Boolean = false,
    val isGroupFormed: Boolean = false,
    val isGroupOwner: Boolean = false,
    val groupOwnerIp: String? = null,
    val groupNetworkName: String? = null,
    val discoveredPeerCount: Int = 0
)

/**
 * Layer 2 Transport: Wi-Fi Direct P2P via [WifiP2pManager].
 * Supports both on-demand autonomous group creation and concurrent peer discovery +
 * [connectToWifiP2pPeer] with explicit `groupOwnerIntent` negotiation (0..15) so two
 * peers can connect even when neither device pre-created a Group Owner session.
 */
@SuppressLint("MissingPermission")
class WifiDirectTransport(
    private val context: Context,
    private val onGroupReady: (isGroupOwner: Boolean, groupOwnerIp: String) -> Unit,
    private val onPeersUpdated: (List<WifiP2pDevice>) -> Unit
) {
    private val manager: WifiP2pManager? =
        context.applicationContext.getSystemService(WifiP2pManager::class.java)
    private var channel: WifiP2pManager.Channel? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _status = MutableStateFlow(WifiDirectStatus(isSupported = manager != null))
    val status: StateFlow<WifiDirectStatus> = _status.asStateFlow()

    private val _discoveredPeers = MutableStateFlow<List<WifiP2pDevice>>(emptyList())
    val discoveredPeers: StateFlow<List<WifiP2pDevice>> = _discoveredPeers.asStateFlow()

    private val _dnsSdRolesByAddress = MutableStateFlow<Map<String, TopologyMode>>(emptyMap())
    val dnsSdRolesByAddress: StateFlow<Map<String, TopologyMode>> = _dnsSdRolesByAddress.asStateFlow()

    private var activeDnsSdService: android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo? = null
    private var receiverRegistered = false
    private var lastConnectingAddress: String? = null

    private val p2pReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(
                        WifiP2pManager.EXTRA_WIFI_STATE,
                        WifiP2pManager.WIFI_P2P_STATE_DISABLED
                    )
                    val enabled = state == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                    _status.value = _status.value.copy(isP2pEnabled = enabled)
                }

                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    if (!hasP2pPermissions()) return
                    val ch = channel ?: return
                    manager?.requestPeers(ch) { peerList ->
                        val devices = peerList?.deviceList?.toList().orEmpty()
                        _discoveredPeers.value = devices
                        _status.value = _status.value.copy(discoveredPeerCount = devices.size)
                        onPeersUpdated(devices)
                    }
                }

                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    val ch = channel ?: return
                    @Suppress("DEPRECATION")
                    val netInfo = intent.getParcelableExtra<android.net.NetworkInfo>(WifiP2pManager.EXTRA_NETWORK_INFO)
                    @Suppress("DEPRECATION")
                    val isNetConnected = netInfo?.isConnected == true
                    if (isNetConnected) {
                        manager?.requestConnectionInfo(ch, connectionInfoListener)
                        if (hasP2pPermissions()) {
                            manager?.requestGroupInfo(ch) { group ->
                                _status.value = _status.value.copy(
                                    groupNetworkName = group?.networkName
                                )
                            }
                        }
                    } else {
                        lastConnectingAddress = null
                        _status.value = _status.value.copy(
                            isGroupFormed = false,
                            isGroupOwner = false,
                            groupOwnerIp = null,
                            groupNetworkName = null
                        )
                        unbindProcessNetwork()
                    }
                }
            }
        }
    }

    private val connectionInfoListener = WifiP2pManager.ConnectionInfoListener { info ->
        if (info != null && info.groupFormed) {
            val ownerAddress = info.groupOwnerAddress?.hostAddress
            if (ownerAddress == null && !info.isGroupOwner) {
                // IP not yet assigned by DHCP on Android 8/9; retry once after short delay
                val ch = channel
                val mgr = manager
                if (ch != null && mgr != null) {
                    mainHandler.postDelayed({
                        mgr.requestConnectionInfo(ch) { retryInfo ->
                            val retryIp = retryInfo?.groupOwnerAddress?.hostAddress ?: "192.168.49.1"
                            lastConnectingAddress = null
                            _status.value = _status.value.copy(
                                isGroupFormed = true,
                                isGroupOwner = retryInfo?.isGroupOwner ?: false,
                                groupOwnerIp = retryIp
                            )
                            bindProcessToWifiNetwork()
                            onGroupReady(retryInfo?.isGroupOwner ?: false, retryIp)
                        }
                    }, 350L)
                    return@ConnectionInfoListener
                }
            }
            val ownerIp = ownerAddress ?: "192.168.49.1"
            lastConnectingAddress = null
            _status.value = _status.value.copy(
                isGroupFormed = true,
                isGroupOwner = info.isGroupOwner,
                groupOwnerIp = ownerIp
            )
            bindProcessToWifiNetwork()
            onGroupReady(info.isGroupOwner, ownerIp)
        }
    }

    fun start() {
        if (manager == null) return
        if (channel == null) {
            channel = manager.initialize(context.applicationContext, Looper.getMainLooper(), null)
        }
        registerReceiver()
    }

    fun stop() {
        unregisterReceiver()
        clearDnsSdServices()
        teardownGroup()
    }

    /**
     * Registers a Wi-Fi Direct Bonjour/DNS-SD local service (`_omnisync._tcp`) advertising
     * this device's active role (`HOST` / `RECEIVER`), `deviceId`, and `deviceName` so
     * nearby SyncBridge peers can filter out random TVs and printers.
     */
    fun registerDnsSdRoleService(
        deviceId: String,
        deviceName: String,
        role: TopologyMode
    ) {
        val mgr = manager ?: return
        val ch = channel ?: return
        if (!hasP2pPermissions()) return

        runCatching {
            activeDnsSdService?.let { prev ->
                mgr.removeLocalService(ch, prev, null)
            }
            val record = mapOf(
                "app" to "omnisync",
                "id" to deviceId,
                "name" to deviceName.take(28),
                "role" to role.name
            )
            val serviceInfo = android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo.newInstance(
                "_omnisync",
                "_tcp",
                record
            )
            activeDnsSdService = serviceInfo
            mgr.addLocalService(ch, serviceInfo, null)
        }
    }

    private fun clearDnsSdServices() {
        val mgr = manager ?: return
        val ch = channel ?: return
        runCatching {
            activeDnsSdService?.let { mgr.removeLocalService(ch, it, null) }
            activeDnsSdService = null
            mgr.clearServiceRequests(ch, null)
        }
    }

    /**
     * Hub-side on-demand high-bandwidth group creation.
     */
    fun createGroupOnDemand(onResult: (Boolean) -> Unit = {}) {
        val mgr = manager ?: return onResult(false)
        val ch = channel ?: return onResult(false)
        if (!hasP2pPermissions()) return onResult(false)

        mgr.requestConnectionInfo(ch) { existingInfo ->
            if (existingInfo != null && existingInfo.groupFormed) {
                connectionInfoListener.onConnectionInfoAvailable(existingInfo)
                onResult(true)
            } else {
                val startLegacyGroup = {
                    mgr.createGroup(ch, object : WifiP2pManager.ActionListener {
                        override fun onSuccess() {
                            mgr.requestConnectionInfo(ch, connectionInfoListener)
                            onResult(true)
                        }

                        override fun onFailure(reason: Int) {
                            Log.w(TAG, "createGroup failed: reason=$reason; falling back to discoverPeers")
                            discoverPeers(onResult)
                        }
                    })
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val config5G = runCatching {
                        WifiP2pConfig.Builder()
                            .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ)
                            .build()
                    }.getOrNull()

                    if (config5G != null) {
                        mgr.createGroup(ch, config5G, object : WifiP2pManager.ActionListener {
                            override fun onSuccess() {
                                mgr.requestConnectionInfo(ch, connectionInfoListener)
                                onResult(true)
                            }

                            override fun onFailure(reason: Int) {
                                Log.d(TAG, "createGroup 5GHz failed ($reason) — falling back to AUTO band")
                                val configAuto = runCatching {
                                    WifiP2pConfig.Builder()
                                        .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_AUTO)
                                        .build()
                                }.getOrNull()
                                if (configAuto != null) {
                                    mgr.createGroup(ch, configAuto, object : WifiP2pManager.ActionListener {
                                        override fun onSuccess() {
                                            mgr.requestConnectionInfo(ch, connectionInfoListener)
                                            onResult(true)
                                        }

                                        override fun onFailure(rAuto: Int) {
                                            startLegacyGroup()
                                        }
                                    })
                                } else {
                                    startLegacyGroup()
                                }
                            }
                        })
                    } else {
                        startLegacyGroup()
                    }
                } else {
                    startLegacyGroup()
                }
            }
        }
    }

    /**
     * Creates or queries an autonomous Wi-Fi Direct group and returns its SSID, passphrase, and Group Owner IP
     * so credentials can be exchanged over Bluetooth for zero-prompt high-speed elevation.
     */
    fun createGroupWithCredentials(
        onCredentialsReady: (ssid: String, passphrase: String, groupOwnerIp: String) -> Unit
    ) {
        val mgr = manager ?: return
        val ch = channel ?: return
        if (!hasP2pPermissions()) return

        val queryAndEmitGroupInfo = {
            mainHandler.postDelayed({
                if (hasP2pPermissions()) {
                    mgr.requestGroupInfo(ch) { group ->
                        val ssid = group?.networkName.orEmpty()
                        val pass = group?.passphrase.orEmpty()
                        val ip = _status.value.groupOwnerIp ?: "192.168.49.1"
                        if (ssid.isNotBlank() && pass.isNotBlank()) {
                            _status.value = _status.value.copy(
                                isGroupFormed = true,
                                isGroupOwner = group?.isGroupOwner ?: true,
                                groupOwnerIp = ip,
                                groupNetworkName = ssid
                            )
                            onCredentialsReady(ssid, pass, ip)
                        }
                    }
                }
            }, 350L)
        }

        createGroupOnDemand { ok ->
            if (ok) {
                queryAndEmitGroupInfo()
            }
        }
    }

    /**
     * Secondary-side or concurrent P2P peer discovery + DNS-SD service discovery.
     */
    fun discoverPeers(onResult: (Boolean) -> Unit = {}) {
        val mgr = manager ?: return onResult(false)
        val ch = channel ?: return onResult(false)
        if (!hasP2pPermissions()) return onResult(false)

        runCatching {
            mgr.setDnsSdResponseListeners(
                ch,
                { _, _, _ -> },
                { _, record, srcDevice ->
                    if (record["app"] == "omnisync") {
                        val roleStr = record["role"].orEmpty()
                        val role = runCatching { TopologyMode.valueOf(roleStr) }.getOrDefault(TopologyMode.HOST)
                        val addr = srcDevice?.deviceAddress?.uppercase().orEmpty()
                        if (addr.isNotBlank()) {
                            _dnsSdRolesByAddress.value = _dnsSdRolesByAddress.value + (addr to role)
                        }
                    }
                }
            )
            val req = android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest.newInstance()
            mgr.clearServiceRequests(ch, null)
            mgr.addServiceRequest(ch, req, null)
            mgr.discoverServices(ch, null)
        }

        mgr.discoverPeers(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                onResult(true)
            }

            override fun onFailure(reason: Int) {
                Log.w(TAG, "discoverPeers failed: reason=$reason")
                onResult(false)
            }
        })
    }

    /**
     * Connects to a discovered Wi-Fi Direct peer with explicit [groupOwnerIntent] negotiation (0..15),
     * enabling two concurrent peers to form a Wi-Fi Direct group even if neither device started
     * as an autonomous Group Owner beforehand.
     */
    fun connectToWifiP2pPeer(
        deviceAddress: String,
        groupOwnerIntent: Int = DEFAULT_GROUP_OWNER_INTENT,
        onResult: (Boolean) -> Unit = {}
    ) {
        val cleanAddress = deviceAddress.trim()
        if (cleanAddress.isBlank()) return onResult(false)
        if (_status.value.isGroupFormed) return onResult(true)
        if (lastConnectingAddress == cleanAddress) return onResult(true)

        val mgr = manager ?: return onResult(false)
        val ch = channel ?: return onResult(false)
        if (!hasP2pPermissions()) return onResult(false)

        val config = WifiP2pConfig().apply {
            this.deviceAddress = cleanAddress
            this.wps.setup = WpsInfo.PBC
            this.groupOwnerIntent = groupOwnerIntent.coerceIn(MIN_GROUP_OWNER_INTENT, MAX_GROUP_OWNER_INTENT)
        }
        lastConnectingAddress = cleanAddress
        mgr.connect(ch, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                Log.d(TAG, "WifiP2pManager.connect initiated to $cleanAddress (intent=${config.groupOwnerIntent})")
                onResult(true)
            }

            override fun onFailure(reason: Int) {
                lastConnectingAddress = null
                Log.w(TAG, "connectToWifiP2pPeer($cleanAddress) failed: reason=$reason")
                onResult(false)
            }
        })
    }

    fun connectToPeer(
        deviceAddress: String,
        groupOwnerIntent: Int = DEFAULT_GROUP_OWNER_INTENT
    ) {
        connectToWifiP2pPeer(deviceAddress = deviceAddress, groupOwnerIntent = groupOwnerIntent)
    }

    fun teardownGroup() {
        val mgr = manager ?: return
        val ch = channel ?: return
        lastConnectingAddress = null
        unbindProcessNetwork()
        runCatching {
            mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _status.value = _status.value.copy(
                        isGroupFormed = false,
                        isGroupOwner = false,
                        groupOwnerIp = null,
                        groupNetworkName = null
                    )
                }

                override fun onFailure(reason: Int) {}
            })
        }
    }

    private fun bindProcessToWifiNetwork() {
        runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
            @Suppress("DEPRECATION")
            val wifiNet = cm.allNetworks.firstOrNull { net ->
                val caps = cm.getNetworkCapabilities(net)
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
            if (wifiNet != null) {
                cm.bindProcessToNetwork(wifiNet)
            }
        }
    }

    private fun unbindProcessNetwork() {
        runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            cm?.bindProcessToNetwork(null)
        }
    }

    private fun hasP2pPermissions(): Boolean {
        val fineLocation = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val nearbyWifi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.NEARBY_WIFI_DEVICES
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return fineLocation || nearbyWifi
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(p2pReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(p2pReceiver, filter)
        }
        receiverRegistered = true
    }

    private fun unregisterReceiver() {
        if (!receiverRegistered) return
        runCatching { context.unregisterReceiver(p2pReceiver) }
        receiverRegistered = false
    }

    companion object {
        private const val TAG = "WifiDirectTransport"
        const val MIN_GROUP_OWNER_INTENT = 0
        const val DEFAULT_GROUP_OWNER_INTENT = 7
        const val MAX_GROUP_OWNER_INTENT = 15
        const val HUB_GROUP_OWNER_INTENT = 14
        const val COMPANION_GROUP_OWNER_INTENT = 2
    }
}
