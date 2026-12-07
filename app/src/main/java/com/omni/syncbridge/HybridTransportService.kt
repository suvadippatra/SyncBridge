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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Persistent ForegroundService hosting [TransportRouter] for simultaneous Hub -> Secondary
 * multi-transport connectivity (LAN/Hotspot TCP, Wi-Fi Direct P2P, Bluetooth RFCOMM)
 * and posting background Studio Open-Group Audio / Video notifications when the app UI is closed.
 *
 * Battery-Efficiency & Android 14+ Hardening:
 * - Only acquires CPU [PowerManager.PARTIAL_WAKE_LOCK] and [WifiManager.WIFI_MODE_FULL_LOW_LATENCY]
 *   when audio/video streaming or file transfers are actively running (`updateDynamicPowerLocks`),
 *   releasing them immediately on standby so idle battery drain is near zero.
 * - Uses `.distinctUntilChanged()` on notification updates so `NotificationManager.notify()` is never
 *   spammed every 5 seconds during background heartbeats.
 * - Uses safe `MEDIA_PLAYBACK | CONNECTED_DEVICE` foreground service types so Android 14/15 never
 *   throws `SecurityException` on startup.
 */
class HybridTransportService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val binder = LocalBinder()

    lateinit var router: TransportRouter
        private set

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var notificationUpdateJob: Job? = null
    private var studioNotificationJob: Job? = null
    private var pairingNotificationJob: Job? = null
    private var powerLockMonitorJob: Job? = null
    private var wakeLockRenewalJob: Job? = null
    private var lastNotifiedVideoGroupId: String? = null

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

    private var isInForeground = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTransportEngine()
                if (isInForeground) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    isInForeground = false
                }
                getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_LEAVE_STUDIO_GROUP -> {
                router.audioEngine.leaveOrCloseBroadcastGroup()
                router.audioEngine.stopReceiverPipeline()
                getSystemService(NotificationManager::class.java)?.cancel(STUDIO_MEDIA_NOTIFICATION_ID)
                return START_STICKY
            }

            ACTION_MUTE_STUDIO_GROUP -> {
                val isCurrentlyMuted = router.audioEngine.state.value.mutedGroupMemberIds.contains(router.localDeviceId)
                router.audioEngine.setGroupMemberMuted(router.localDeviceId, !isCurrentlyMuted)
                return START_STICKY
            }

            ACTION_REQUEST_HIGH_BANDWIDTH -> {
                router.requestHighBandwidthLink()
                return START_STICKY
            }

            ACTION_ACCEPT_INCOMING_PAIRING -> {
                router.acceptIncomingPairing()
                getSystemService(NotificationManager::class.java)?.cancel(PAIRING_ALERT_NOTIFICATION_ID)
                return START_STICKY
            }

            ACTION_DECLINE_INCOMING_PAIRING -> {
                router.declineIncomingPairing()
                getSystemService(NotificationManager::class.java)?.cancel(PAIRING_ALERT_NOTIFICATION_ID)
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
                if (!router.health.value.isStarted) {
                    router.start(hubMode = hubMode, backpackMode = backpackMode)
                } else {
                    router.setRole(hubMode)
                    router.setBackpackMode(backpackMode)
                }
                val hasSavedAutoReconnect = router.settingsStore.backgroundAutoReconnectDefault.value &&
                    router.settingsStore.savedPeers.value.isNotEmpty()
                val liveConnectedPeers = router.peers.value.filter {
                    it.connectionLifecycleState == ConnectionLifecycleState.CONNECTED
                }
                val hasActiveConnection = liveConnectedPeers.isNotEmpty() ||
                    backpackMode ||
                    hasSavedAutoReconnect
                if (hasActiveConnection) {
                    val hasActiveWifiPeer = liveConnectedPeers.any {
                        it.activeTransport == TransportType.WIFI_DIRECT ||
                            it.activeTransport == TransportType.HOTSPOT_AP ||
                            it.activeTransport == TransportType.LAN_MDNS
                    }
                    val (title, body) = formatCleanNotificationStatus(
                        peerNames = liveConnectedPeers.map { (it.customAliasName ?: it.deviceName).ifBlank { "Device" } },
                        hasWifiLink = hasActiveWifiPeer,
                        hasBluetoothLink = router.health.value.bluetoothConnectedCount > 0,
                        isBackpackMode = backpackMode
                    )
                    startForegroundWithType(buildNotification(title = title, statusText = body))
                    isInForeground = true
                } else {
                    if (isInForeground) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        isInForeground = false
                    }
                    getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
                }
                _isServiceRunning.value = true
                observeRouterForNotification()
                observeStudioGroupForBackgroundNotifications()
                observeIncomingPairingForBackgroundNotification()
                observeActiveWorkForPowerLocks()
                return START_STICKY
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val shouldKeepAlive = router.peers.value.isNotEmpty() ||
            router.health.value.isBackpackMode ||
            (router.settingsStore.backgroundAutoReconnectDefault.value &&
                router.settingsStore.savedPeers.value.isNotEmpty())
        if (shouldKeepAlive) {
            start(
                context = applicationContext,
                hubMode = router.settingsStore.resolveIsHubRole(),
                backpackMode = router.health.value.isBackpackMode
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        if (!router.health.value.isStarted && router.settingsStore.hasCompletedPermissionOnboarding.value) {
            val defaultHub = router.settingsStore.resolveIsHubRole()
            router.start(hubMode = defaultHub, backpackMode = false)
            _isServiceRunning.value = true
            observeRouterForNotification()
            observeStudioGroupForBackgroundNotifications()
            observeIncomingPairingForBackgroundNotification()
            observeActiveWorkForPowerLocks()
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
        studioNotificationJob?.cancel()
        studioNotificationJob = null
        pairingNotificationJob?.cancel()
        pairingNotificationJob = null
        powerLockMonitorJob?.cancel()
        powerLockMonitorJob = null
        wakeLockRenewalJob?.cancel()
        wakeLockRenewalJob = null
        _isServiceRunning.value = false
        router.stop()
        releaseAllLocks()
    }

    private data class RichNotificationSnapshot(
        val shouldShowNotification: Boolean,
        val title: String,
        val body: String,
        val inboxLines: List<String>,
        val transferPercent: Int?
    )

    private fun observeRouterForNotification() {
        notificationUpdateJob?.cancel()
        notificationUpdateJob = serviceScope.launch {
            combine(
                router.peers,
                router.health,
                router.fileAndStreamServer.state,
                router.audioEngine.state,
                router.powerTaskGateMonitor.state
            ) { peers, health, fileState, audioState, powerGate ->
                val hasSavedAutoReconnect = router.settingsStore.backgroundAutoReconnectDefault.value &&
                    router.settingsStore.savedPeers.value.isNotEmpty()
                val connectedPeers = peers.filter {
                    it.connectionLifecycleState == ConnectionLifecycleState.CONNECTED
                }
                val shouldShowNotification = connectedPeers.isNotEmpty() || health.isBackpackMode || hasSavedAutoReconnect
                val isTransferring = fileState.isUploading || fileState.isDownloading
                val transferName = if (isTransferring) fileState.transferLabel else null
                val transferPct = fileState.transferProgress?.let { (it * 100f).toInt().coerceIn(0, 100) }
                val hasActiveWifiPeer = connectedPeers.any {
                    it.activeTransport == TransportType.WIFI_DIRECT ||
                        it.activeTransport == TransportType.HOTSPOT_AP ||
                        it.activeTransport == TransportType.LAN_MDNS
                }
                val (title, body) = formatCleanNotificationStatus(
                    peerNames = connectedPeers.map { (it.customAliasName ?: it.deviceName).ifBlank { "Device" } },
                    hasWifiLink = hasActiveWifiPeer,
                    hasBluetoothLink = health.bluetoothConnectedCount > 0,
                    isBackpackMode = health.isBackpackMode,
                    isLowBatterySaver = powerGate.isLowBatteryGated,
                    activeTransferFileName = transferName,
                    activeTransferPercent = transferPct,
                    isSharingAudio = audioState.hasActiveMediaOrStream
                )
                val peerLines = connectedPeers.take(4).map { peer ->
                    val name = (peer.customAliasName ?: peer.deviceName).ifBlank { "Device" }
                    val transportLabel = when (peer.activeTransport) {
                        TransportType.WIFI_DIRECT -> "Wi-Fi Direct"
                        TransportType.HOTSPOT_AP -> "5GHz Hotspot"
                        TransportType.LAN_MDNS -> "Wi-Fi LAN"
                        TransportType.BLUETOOTH_RFCOMM -> "Bluetooth"
                        else -> "Direct"
                    }
                    val battPart = if (peer.batteryPct > 0) " · ${peer.batteryPct}%" else ""
                    val rttPart = if (peer.rttMs > 0L) " · ${peer.rttMs}ms" else ""
                    "• $name — $transportLabel$battPart$rttPart"
                }.toMutableList()
                if (!fileState.webDropUrl.isNullOrBlank()) {
                    peerLines.add("Quick Drop: ${fileState.webDropUrl}")
                }
                RichNotificationSnapshot(
                    shouldShowNotification = shouldShowNotification,
                    title = title,
                    body = body,
                    inboxLines = peerLines,
                    transferPercent = if (isTransferring) transferPct else null
                )
            }
                .distinctUntilChanged()
                .collect { snap ->
                    val mgr = getSystemService(NotificationManager::class.java)
                    if (snap.shouldShowNotification) {
                        val notification = buildNotification(
                            title = snap.title,
                            statusText = snap.body,
                            inboxLines = snap.inboxLines,
                            transferPercent = snap.transferPercent
                        )
                        if (!isInForeground) {
                            startForegroundWithType(notification)
                            isInForeground = true
                        } else {
                            mgr?.notify(NOTIFICATION_ID, notification)
                        }
                    } else {
                        if (isInForeground) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            isInForeground = false
                        }
                        mgr?.cancel(NOTIFICATION_ID)
                    }
                }
        }
    }

    /**
     * Optimizes 6hr+ Backpack Mode battery life while keeping long sessions resilient:
     * - Holds [WifiManager.WIFI_MODE_FULL_LOW_LATENCY] ONLY while audio/video streaming, live
     *   capture, or file transfers are actively running (so idle Backpack standby uses DTIM sleep).
     * - Holds [PowerManager.PARTIAL_WAKE_LOCK] during active streams/transfers OR Backpack Mode
     *   and renews it every 2 hours so sessions running 6–12+ hours never expire at 4 hours.
     */
    private fun observeActiveWorkForPowerLocks() {
        powerLockMonitorJob?.cancel()
        powerLockMonitorJob = serviceScope.launch {
            combine(
                router.audioEngine.state,
                router.fileAndStreamServer.state,
                router.health
            ) { audio, files, health ->
                val needsLowLatencyWifi = audio.hasActiveMediaOrStream || files.activeTransfers.isNotEmpty()
                val hasActivePeers = health.bluetoothConnectedCount > 0 || health.tcpConnectedCount > 0
                val needsCpuWakeLock = needsLowLatencyWifi || health.isBackpackMode || hasActivePeers || health.isAutoHealing
                needsCpuWakeLock to needsLowLatencyWifi
            }
                .distinctUntilChanged()
                .collect { (needsCpuWakeLock, needsLowLatencyWifi) ->
                    if (needsCpuWakeLock) {
                        startCpuWakeLockWithRenewal()
                    } else {
                        stopCpuWakeLock()
                    }
                    if (needsLowLatencyWifi) {
                        acquireWifiLock()
                    } else {
                        releaseWifiLock()
                    }
                }
        }
    }

    /**
     * Posts background playback controls (`Mute` / `Leave`) when an Open audio group auto-plays
     * in the background, and posts a high-priority `"Tap to open & watch"` alert when an Open
     * video group invite arrives while the user is not watching.
     */
    private fun observeStudioGroupForBackgroundNotifications() {
        studioNotificationJob?.cancel()
        studioNotificationJob = serviceScope.launch {
            router.audioEngine.state.collect { audio ->
                val mgr = getSystemService(NotificationManager::class.java) ?: return@collect

                // 1. Open Audio Group Auto-Receiving Notification
                if (audio.isReceiving && !audio.activeGroupId.isNullOrBlank()) {
                    val isMuted = audio.mutedGroupMemberIds.contains(router.localDeviceId)
                    val groupLabel = audio.groupName.ifBlank { "Studio Audio Group" }
                    mgr.notify(
                        STUDIO_MEDIA_NOTIFICATION_ID,
                        buildStudioAudioNotification(groupLabel, audio.currentMediaTitle, isMuted)
                    )
                } else {
                    mgr.cancel(STUDIO_MEDIA_NOTIFICATION_ID)
                }

                // 2. Incoming Video Stream Notification ("Tap to open & watch")
                val invite = audio.incomingGroupInvite
                if (invite != null &&
                    !invite.isGroupClosed &&
                    invite.streamType == StudioStreamType.LOCAL_VIDEO &&
                    invite.groupId != lastNotifiedVideoGroupId
                ) {
                    lastNotifiedVideoGroupId = invite.groupId
                    mgr.notify(
                        STUDIO_VIDEO_NOTIFICATION_ID,
                        buildIncomingVideoNotification(
                            groupName = invite.groupName.ifBlank { "Studio Video" },
                            hostName = invite.hostName,
                            videoTitle = invite.mediaTitle ?: "Synchronized Video Stream"
                        )
                    )
                }
            }
        }
    }

    private fun buildStudioAudioNotification(
        groupName: String,
        mediaTitle: String?,
        isMuted: Boolean
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this,
            10,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val muteIntent = Intent(this, HybridTransportService::class.java).apply {
            action = ACTION_MUTE_STUDIO_GROUP
        }
        val mutePi = PendingIntent.getService(
            this,
            11,
            muteIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val leaveIntent = Intent(this, HybridTransportService::class.java).apply {
            action = ACTION_LEAVE_STUDIO_GROUP
        }
        val leavePi = PendingIntent.getService(
            this,
            12,
            leaveIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_syncbridge)
            .setContentTitle("Playing from $groupName")
            .setContentText(mediaTitle?.takeIf { it.isNotBlank() } ?: "Live Synchronized Audio Stream")
            .setContentIntent(contentPi)
            .setOngoing(true)
            .addAction(0, if (isMuted) "Unmute" else "Mute", mutePi)
            .addAction(0, "Leave Group", leavePi)
            .build()
    }

    private fun observeIncomingPairingForBackgroundNotification() {
        pairingNotificationJob?.cancel()
        pairingNotificationJob = serviceScope.launch {
            router.health
                .map { it.pendingPairingSession }
                .distinctUntilChanged()
                .collect { session ->
                    val mgr = getSystemService(NotificationManager::class.java) ?: return@collect
                    if (session != null && session.isIncoming) {
                        mgr.notify(
                            PAIRING_ALERT_NOTIFICATION_ID,
                            buildIncomingPairingNotification(session)
                        )
                    } else {
                        mgr.cancel(PAIRING_ALERT_NOTIFICATION_ID)
                    }
                }
        }
    }

    private fun buildIncomingPairingNotification(session: PendingPairingSession): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this,
            30,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val acceptIntent = Intent(this, HybridTransportService::class.java).apply {
            action = ACTION_ACCEPT_INCOMING_PAIRING
        }
        val acceptPi = PendingIntent.getService(
            this,
            31,
            acceptIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val declineIntent = Intent(this, HybridTransportService::class.java).apply {
            action = ACTION_DECLINE_INCOMING_PAIRING
        }
        val declinePi = PendingIntent.getService(
            this,
            32,
            declineIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val formattedCode = PacketCodec.formatSixDigitCode(session.verificationCode)
        return NotificationCompat.Builder(this, MEDIA_ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_syncbridge)
            .setContentTitle("Connect with ${session.peerDeviceName}?")
            .setContentText("6-Digit Verification Code: $formattedCode (${session.peerRole.label})")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(contentPi)
            .addAction(0, "Accept & Connect", acceptPi)
            .addAction(0, "Decline", declinePi)
            .build()
    }

    private fun buildIncomingVideoNotification(
        groupName: String,
        hostName: String,
        videoTitle: String
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this,
            20,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, MEDIA_ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_syncbridge)
            .setContentTitle("$groupName ($hostName) is streaming video")
            .setContentText("$videoTitle — Tap to open SyncBridge & watch")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(contentPi)
            .build()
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
                var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                if (hasBtConnect && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                }
                startForeground(NOTIFICATION_ID, notification, types)
            }.recover {
                runCatching {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                    )
                }.recover {
                    startForeground(NOTIFICATION_ID, notification)
                }
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startCpuWakeLockWithRenewal() {
        acquireCpuWakeLockOnce()
        if (wakeLockRenewalJob?.isActive == true) return
        wakeLockRenewalJob = serviceScope.launch {
            while (isActive) {
                delay(WAKE_LOCK_RENEWAL_INTERVAL_MS)
                if (!isActive) break
                acquireCpuWakeLockOnce()
            }
        }
    }

    private fun acquireCpuWakeLockOnce() {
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
            // Refresh 4-hour safety window cleanly every 2 hours so 6hr+ sessions never drop
            wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun stopCpuWakeLock() {
        wakeLockRenewalJob?.cancel()
        wakeLockRenewalJob = null
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun acquireWifiLock() {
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

    private fun releaseWifiLock() {
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        wifiLock = null
    }

    private fun releaseAllLocks() {
        stopCpuWakeLock()
        releaseWifiLock()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.service_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.service_notification_channel_desc)
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)

            val mediaAlertChannel = NotificationChannel(
                MEDIA_ALERT_CHANNEL_ID,
                "Studio Video & Stream Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alerts when a connected Host starts a video broadcast"
            }
            nm.createNotificationChannel(mediaAlertChannel)
        }
    }

    private fun buildNotification(
        title: String,
        statusText: String,
        inboxLines: List<String> = emptyList(),
        transferPercent: Int? = null
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val boostIntent = Intent(this, HybridTransportService::class.java).apply {
            action = ACTION_REQUEST_HIGH_BANDWIDTH
        }
        val boostPendingIntent = PendingIntent.getService(
            this,
            1,
            boostIntent,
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

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(statusText)
            .setSmallIcon(R.drawable.ic_notification_syncbridge)
            .setContentIntent(contentPendingIntent)
            .setOngoing(true)
            .addAction(0, "Wi-Fi Boost", boostPendingIntent)
            .addAction(0, "Disconnect", stopPendingIntent)

        if (transferPercent != null) {
            builder.setProgress(100, transferPercent.coerceIn(0, 100), false)
        }
        if (inboxLines.isNotEmpty()) {
            val inbox = NotificationCompat.InboxStyle().setBigContentTitle(title)
            inboxLines.forEach { line -> inbox.addLine(line) }
            builder.setStyle(inbox)
        }
        return builder.build()
    }

    companion object {
        const val CHANNEL_ID = "syncbridge_hybrid_transport_channel"
        const val MEDIA_ALERT_CHANNEL_ID = "syncbridge_studio_media_alert_channel"
        const val NOTIFICATION_ID = 1003
        const val STUDIO_MEDIA_NOTIFICATION_ID = 1004
        const val STUDIO_VIDEO_NOTIFICATION_ID = 1005
        const val PAIRING_ALERT_NOTIFICATION_ID = 1006
        private const val WAKE_LOCK_TIMEOUT_MS = 4 * 60 * 60 * 1000L
        private const val WAKE_LOCK_RENEWAL_INTERVAL_MS = 2 * 60 * 60 * 1000L

        const val ACTION_START = "com.omni.syncbridge.action.START_HYBRID_TRANSPORT"
        const val ACTION_STOP = "com.omni.syncbridge.action.STOP_HYBRID_TRANSPORT"
        const val ACTION_LEAVE_STUDIO_GROUP = "com.omni.syncbridge.action.LEAVE_STUDIO_GROUP"
        const val ACTION_MUTE_STUDIO_GROUP = "com.omni.syncbridge.action.MUTE_STUDIO_GROUP"
        const val ACTION_REQUEST_HIGH_BANDWIDTH = "com.omni.syncbridge.action.REQUEST_HIGH_BANDWIDTH"
        const val ACTION_ACCEPT_INCOMING_PAIRING = "com.omni.syncbridge.action.ACCEPT_INCOMING_PAIRING"
        const val ACTION_DECLINE_INCOMING_PAIRING = "com.omni.syncbridge.action.DECLINE_INCOMING_PAIRING"

        const val EXTRA_HUB_MODE = "extra_hub_mode"
        const val EXTRA_BACKPACK_MODE = "extra_backpack_mode"

        @Volatile
        var activeRouter: TransportRouter? = null
            private set

        private val _isServiceRunning = MutableStateFlow(false)
        val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

        fun formatCleanNotificationStatus(
            peerNames: List<String>,
            hasWifiLink: Boolean,
            hasBluetoothLink: Boolean,
            isBackpackMode: Boolean,
            isLowBatterySaver: Boolean = false,
            activeTransferFileName: String? = null,
            activeTransferPercent: Int? = null,
            isSharingAudio: Boolean = false
        ): Pair<String, String> {
            if (peerNames.isEmpty()) {
                val standbyBody = when {
                    isBackpackMode && isLowBatterySaver -> "Backpack Mode · Battery Saver"
                    isBackpackMode -> "Backpack Mode · Waiting for nearby devices"
                    isLowBatterySaver -> "Battery Saver · Waiting for nearby devices"
                    else -> "Waiting for nearby devices"
                }
                return "SyncBridge · Ready" to standbyBody
            }

            val title = if (peerNames.size == 1) {
                "Connected to ${peerNames.first()}"
            } else {
                "Connected to ${peerNames.size} devices"
            }

            if (!activeTransferFileName.isNullOrBlank()) {
                val pct = (activeTransferPercent ?: 0).coerceIn(0, 100)
                return title to "Sharing $activeTransferFileName ($pct%)"
            }

            val linkLabel = when {
                hasWifiLink -> "Wi-Fi"
                hasBluetoothLink -> "Bluetooth"
                else -> "Direct Link"
            }

            val activityLabel = when {
                isSharingAudio -> "Sharing Audio"
                isBackpackMode -> "Backpack Mode · Battery Saver"
                isLowBatterySaver -> "Battery Saver · Active"
                else -> "Active"
            }

            val body = if (peerNames.size == 1) {
                "$linkLabel · $activityLabel"
            } else {
                "${peerNames.take(2).joinToString(", ")} · $activityLabel"
            }
            return title to body
        }

        fun start(context: Context, hubMode: Boolean = true, backpackMode: Boolean = false) {
            val intent = Intent(context, HybridTransportService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_HUB_MODE, hubMode)
                putExtra(EXTRA_BACKPACK_MODE, backpackMode)
            }
            runCatching {
                if (backpackMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, HybridTransportService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
