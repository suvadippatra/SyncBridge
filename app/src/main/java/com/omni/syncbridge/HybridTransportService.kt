package com.omni.syncbridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Persistent ForegroundService hosting [TransportRouter] for simultaneous Hub -> Secondary
 * multi-transport connectivity (LAN/Hotspot TCP, Wi-Fi Direct P2P, Bluetooth RFCOMM).
 */
class HybridTransportService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val binder = LocalBinder()

    lateinit var router: TransportRouter
        private set

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var notificationUpdateJob: Job? = null

    inner class LocalBinder : Binder() {
        fun getService(): HybridTransportService = this@HybridTransportService
        fun getRouter(): TransportRouter = router
    }

    override fun onCreate() {
        super.onCreate()
        router = TransportRouter(applicationContext)
        activeRouter = router
        _isServiceRunning.value = false
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTransportEngine()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_REQUEST_HIGH_BANDWIDTH -> {
                router.requestHighBandwidthLink()
                return START_STICKY
            }

            else -> {
                val defaultHub = router.settingsStore.resolveIsHubRole()
                val hubMode = if (intent?.hasExtra(EXTRA_HUB_MODE) == true) {
                    intent.getBooleanExtra(EXTRA_HUB_MODE, defaultHub)
                } else {
                    defaultHub
                }
                val backpackMode = intent?.getBooleanExtra(EXTRA_BACKPACK_MODE, false) ?: false
                startForegroundWithType(buildNotification("Starting hybrid transports...", 0))
                acquireLocks()
                if (!router.health.value.isStarted) {
                    router.start(hubMode = hubMode, backpackMode = backpackMode)
                } else {
                    router.setRole(hubMode)
                    router.setBackpackMode(backpackMode)
                }
                _isServiceRunning.value = true
                observeRouterForNotification()
                return START_STICKY
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        if (!router.health.value.isStarted) {
            val defaultHub = router.settingsStore.resolveIsHubRole()
            start(applicationContext, hubMode = defaultHub)
        }
        return binder
    }

    override fun onDestroy() {
        stopTransportEngine()
        if (activeRouter === router) {
            activeRouter = null
        }
        router.destroy()
        serviceScope.cancel()
        super.onDestroy()
    }

    fun getPeersFlow(): StateFlow<List<PeerDeviceState>> = router.peers

    fun getPacketsFlow(): SharedFlow<ControlPacket> = router.packets

    private fun stopTransportEngine() {
        notificationUpdateJob?.cancel()
        notificationUpdateJob = null
        _isServiceRunning.value = false
        router.stop()
        releaseLocks()
    }

    private fun observeRouterForNotification() {
        notificationUpdateJob?.cancel()
        notificationUpdateJob = serviceScope.launch {
            combine(router.peers, router.health) { peers, health ->
                val roleLabel = if (health.isHubRole) "Hub" else "Secondary"
                val backpackLabel = if (health.isBackpackMode) " · Backpack" else ""
                val summary = "$roleLabel$backpackLabel · ${peers.size} peer(s) · " +
                    "TCP:${health.tcpConnectedCount} BT:${health.bluetoothConnectedCount}"
                summary to peers.size
            }.collect { (summary, peerCount) ->
                val mgr = getSystemService(NotificationManager::class.java)
                mgr?.notify(NOTIFICATION_ID, buildNotification(summary, peerCount))
            }
        }
    }

    private fun startForegroundWithType(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val hasBtConnect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    androidx.core.content.ContextCompat.checkSelfPermission(
                        this,
                        android.Manifest.permission.BLUETOOTH_CONNECT
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                } else {
                    true
                }
                val hasRecordAudio = androidx.core.content.ContextCompat.checkSelfPermission(
                    this,
                    android.Manifest.permission.RECORD_AUDIO
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED

                var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                if (hasBtConnect && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
                }
                if (hasRecordAudio && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                startForeground(NOTIFICATION_ID, notification, types)
            }.recover {
                startForeground(NOTIFICATION_ID, notification)
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun acquireLocks() {
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(PowerManager::class.java)
                wakeLock = pm?.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "SyncBridge::HybridTransportWakeLock"
                )?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(60 * 60 * 1000L)
            }
        }
        runCatching {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(WifiManager::class.java)
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "SyncBridge::LowLatencyWifiLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        wakeLock = null
        wifiLock = null
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.service_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.service_notification_channel_desc)
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(statusText: String, peerCount: Int): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, HybridTransportService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            2,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("SyncBridge Hybrid Transport ($peerCount)")
            .setContentText(statusText)
            .setSmallIcon(R.drawable.ic_notification_syncbridge)
            .setContentIntent(contentPendingIntent)
            .setOngoing(true)
            .addAction(0, "Stop", stopPendingIntent)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "syncbridge_hybrid_transport_channel"
        const val NOTIFICATION_ID = 1003

        const val ACTION_START = "com.omni.syncbridge.action.START_HYBRID_TRANSPORT"
        const val ACTION_STOP = "com.omni.syncbridge.action.STOP_HYBRID_TRANSPORT"
        const val ACTION_REQUEST_HIGH_BANDWIDTH = "com.omni.syncbridge.action.REQUEST_HIGH_BANDWIDTH"

        const val EXTRA_HUB_MODE = "extra_hub_mode"
        const val EXTRA_BACKPACK_MODE = "extra_backpack_mode"

        @Volatile
        var activeRouter: TransportRouter? = null
            private set

        private val _isServiceRunning = MutableStateFlow(false)
        val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

        fun start(context: Context, hubMode: Boolean = true, backpackMode: Boolean = false) {
            val intent = Intent(context, HybridTransportService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_HUB_MODE, hubMode)
                putExtra(EXTRA_BACKPACK_MODE, backpackMode)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, HybridTransportService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
