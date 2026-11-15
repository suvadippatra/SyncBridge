package com.omni.syncbridge.data

import android.content.Context
import android.content.SharedPreferences
import com.omni.syncbridge.HeadphoneRoutingMode
import com.omni.syncbridge.PacketCodec
import com.omni.syncbridge.PowerSavingModules
import com.omni.syncbridge.SavedPeerRecord
import com.omni.syncbridge.TopologyMode
import com.omni.syncbridge.ui.theme.AppFontPreset
import com.omni.syncbridge.ui.theme.AppThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString

enum class DeviceFormFactor(val label: String) {
    PHONE("Phone"),
    TABLET("Tablet")
}

enum class ConnectionPriority(val label: String) {
    WIFI_HOTSPOT_FIRST("Wi-Fi / Hotspot"),
    WIFI_DIRECT_FIRST("Wi-Fi Direct"),
    BLUETOOTH_LOW_POWER("BT Low Power")
}

enum class NotificationFilterMode(val label: String) {
    CHOOSE_APPS("Choose Apps"),
    EXCLUDE_FROM_CHOSEN("Exclude Apps"),
    DISABLED("Paused")
}

data class AudioCalibrationSettings(
    val actionDelayMs: Long = DEFAULT_ACTION_DELAY_MS,
    val masterSpeakerDelayMs: Long = DEFAULT_MASTER_SPEAKER_DELAY_MS,
    val perDeviceOffsetMap: Map<String, Long> = emptyMap()
) {
    companion object {
        const val DEFAULT_ACTION_DELAY_MS = 200L
        const val DEFAULT_MASTER_SPEAKER_DELAY_MS = 120L
    }
}

/**
 * Persistent SharedPreferences ("syncbridge_settings") store backing hardware,
 * topology mode, routing, power module, audio calibration, and UI preference state.
 */
class SyncBridgeSettingsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _deviceFormFactor = MutableStateFlow(
        detectFormFactor(context.resources.configuration.smallestScreenWidthDp)
    )
    val deviceFormFactor: StateFlow<DeviceFormFactor> = _deviceFormFactor.asStateFlow()

    private val _topologyMode = MutableStateFlow(
        readEnum(KEY_TOPOLOGY_MODE, TopologyMode.SIMULTANEOUS)
    )
    val topologyMode: StateFlow<TopologyMode> = _topologyMode.asStateFlow()

    private val _savedPeers = MutableStateFlow(readSavedPeers())
    val savedPeers: StateFlow<List<SavedPeerRecord>> = _savedPeers.asStateFlow()

    private val _defaultPeerId = MutableStateFlow(
        if (_topologyMode.value == TopologyMode.SIMULTANEOUS) {
            null
        } else {
            prefs.getString(KEY_DEFAULT_PEER_ID, null)?.trim()?.ifEmpty { null }
        }
    )
    val defaultPeerId: StateFlow<String?> = _defaultPeerId.asStateFlow()

    private val _allowHotspotPasswordSharing = MutableStateFlow(
        prefs.getBoolean(KEY_ALLOW_HOTSPOT_PASSWORD_SHARING, false)
    )
    val allowHotspotPasswordSharing: StateFlow<Boolean> = _allowHotspotPasswordSharing.asStateFlow()

    private val _mirrorAllNotifications = MutableStateFlow(
        prefs.getBoolean(KEY_MIRROR_ALL_NOTIFICATIONS, false)
    )
    val mirrorAllNotifications: StateFlow<Boolean> = _mirrorAllNotifications.asStateFlow()

    private val _notificationFilterMode = MutableStateFlow(
        readEnum(KEY_NOTIFICATION_FILTER_MODE, NotificationFilterMode.CHOOSE_APPS)
    )
    val notificationFilterMode: StateFlow<NotificationFilterMode> = _notificationFilterMode.asStateFlow()

    private val _allowedNotificationPackages = MutableStateFlow(
        prefs.getStringSet(KEY_ALLOWED_NOTIFICATION_PACKAGES, emptySet())?.toSet() ?: emptySet()
    )
    val allowedNotificationPackages: StateFlow<Set<String>> = _allowedNotificationPackages.asStateFlow()

    private val _hiddenNotificationPackages = MutableStateFlow(
        prefs.getStringSet(KEY_HIDDEN_NOTIFICATION_PACKAGES, emptySet())?.toSet() ?: emptySet()
    )
    val hiddenNotificationPackages: StateFlow<Set<String>> = _hiddenNotificationPackages.asStateFlow()

    private val _connectionPriority = MutableStateFlow(
        readEnum(KEY_CONNECTION_PRIORITY, ConnectionPriority.WIFI_HOTSPOT_FIRST)
    )
    val connectionPriority: StateFlow<ConnectionPriority> = _connectionPriority.asStateFlow()

    private val _headphoneRoutingMode = MutableStateFlow(
        readEnum(KEY_HEADPHONE_ROUTING_MODE, HeadphoneRoutingMode.MULTIPOINT)
    )
    val headphoneRoutingMode: StateFlow<HeadphoneRoutingMode> = _headphoneRoutingMode.asStateFlow()

    private val _savedHeadphoneMac = MutableStateFlow(
        prefs.getString(KEY_SAVED_HEADPHONE_MAC, "").orEmpty()
    )
    val savedHeadphoneMac: StateFlow<String> = _savedHeadphoneMac.asStateFlow()

    private val _powerModules = MutableStateFlow(readPowerModules())
    val powerModules: StateFlow<PowerSavingModules> = _powerModules.asStateFlow()

    private val _audioCalibration = MutableStateFlow(readAudioCalibration())
    val audioCalibration: StateFlow<AudioCalibrationSettings> = _audioCalibration.asStateFlow()

    private val _dismissedPreFlightBanner = MutableStateFlow(
        prefs.getBoolean(KEY_DISMISSED_PREFLIGHT_BANNER, false)
    )
    val dismissedPreFlightBanner: StateFlow<Boolean> = _dismissedPreFlightBanner.asStateFlow()

    private val _dismissedCommsCapabilityNotice = MutableStateFlow(
        prefs.getBoolean(KEY_DISMISSED_COMMS_CAPABILITY_NOTICE, false)
    )
    val dismissedCommsCapabilityNotice: StateFlow<Boolean> =
        _dismissedCommsCapabilityNotice.asStateFlow()

    private val _developerDiagnosticsEnabled = MutableStateFlow(
        prefs.getBoolean(KEY_DEVELOPER_DIAGNOSTICS_ENABLED, false)
    )
    val developerDiagnosticsEnabled: StateFlow<Boolean> =
        _developerDiagnosticsEnabled.asStateFlow()

    private val _themeMode = MutableStateFlow(readEnum(KEY_THEME_MODE, AppThemeMode.NIGHT))
    val themeMode: StateFlow<AppThemeMode> = _themeMode.asStateFlow()

    private val _fontPreset = MutableStateFlow(readEnum(KEY_FONT_PRESET, AppFontPreset.PREMIUM))
    val fontPreset: StateFlow<AppFontPreset> = _fontPreset.asStateFlow()

    private val _dynamicColor = MutableStateFlow(prefs.getBoolean(KEY_DYNAMIC_COLOR, true))
    val dynamicColor: StateFlow<Boolean> = _dynamicColor.asStateFlow()

    private val _hotspotAutoWakeEnabled = MutableStateFlow(
        prefs.getBoolean(KEY_HOTSPOT_AUTO_WAKE_ENABLED, true)
    )
    val hotspotAutoWakeEnabled: StateFlow<Boolean> = _hotspotAutoWakeEnabled.asStateFlow()

    private val _backpackSpeakerFirewallEnabled = MutableStateFlow(
        prefs.getBoolean(KEY_BACKPACK_SPEAKER_FIREWALL_ENABLED, true)
    )
    val backpackSpeakerFirewallEnabled: StateFlow<Boolean> =
        _backpackSpeakerFirewallEnabled.asStateFlow()

    private val _hasCompletedPermissionOnboarding = MutableStateFlow(
        prefs.getBoolean(KEY_HAS_COMPLETED_PERMISSION_ONBOARDING, false)
    )
    val hasCompletedPermissionOnboarding: StateFlow<Boolean> =
        _hasCompletedPermissionOnboarding.asStateFlow()

    private val _pauseForBankingAppsEnabled = MutableStateFlow(
        prefs.getBoolean(KEY_PAUSE_FOR_BANKING_APPS_ENABLED, true)
    )
    val pauseForBankingAppsEnabled: StateFlow<Boolean> =
        _pauseForBankingAppsEnabled.asStateFlow()

    fun refreshFormFactor(smallestScreenWidthDp: Int) {
        _deviceFormFactor.value = detectFormFactor(smallestScreenWidthDp)
    }

    fun resolveIsHubRole(mode: TopologyMode = _topologyMode.value): Boolean = when (mode) {
        TopologyMode.HOST -> true
        TopologyMode.RECEIVER -> false
        TopologyMode.SIMULTANEOUS -> true
    }

    fun setTopologyMode(mode: TopologyMode) {
        _topologyMode.value = mode
        prefs.edit().putString(KEY_TOPOLOGY_MODE, mode.name).apply()
        if (mode == TopologyMode.SIMULTANEOUS) {
            setDefaultPeer(null)
        }
    }

    fun setHasCompletedPermissionOnboarding(completed: Boolean) {
        _hasCompletedPermissionOnboarding.value = completed
        prefs.edit().putBoolean(KEY_HAS_COMPLETED_PERMISSION_ONBOARDING, completed).apply()
    }

    fun setPauseForBankingAppsEnabled(enabled: Boolean) {
        _pauseForBankingAppsEnabled.value = enabled
        prefs.edit().putBoolean(KEY_PAUSE_FOR_BANKING_APPS_ENABLED, enabled).apply()
    }

    fun getSavedPeer(id: String): SavedPeerRecord? =
        _savedPeers.value.firstOrNull { it.deviceId == id }

    fun saveOrUpdatePeer(peer: SavedPeerRecord) {
        val current = _savedPeers.value.toMutableList()
        val idx = current.indexOfFirst { it.deviceId == peer.deviceId }
        if (idx >= 0) {
            current[idx] = peer
        } else {
            current.add(peer)
        }
        _savedPeers.value = current
        persistSavedPeers(current)
        if (peer.isDefault && _topologyMode.value != TopologyMode.SIMULTANEOUS) {
            setDefaultPeer(peer.deviceId)
        }
    }

    fun upsertSavedPeer(peer: SavedPeerRecord) = saveOrUpdatePeer(peer)

    fun renamePeer(id: String, newName: String) {
        val cleanName = newName.trim().ifEmpty { null }
        val current = _savedPeers.value.map {
            if (it.deviceId == id) it.copy(customName = cleanName) else it
        }
        _savedPeers.value = current
        persistSavedPeers(current)
    }

    fun renameSavedPeer(id: String, newName: String) = renamePeer(id, newName)

    fun setDefaultPeer(id: String?) {
        if (_topologyMode.value == TopologyMode.SIMULTANEOUS) {
            _defaultPeerId.value = null
            prefs.edit().remove(KEY_DEFAULT_PEER_ID).apply()
            return
        }
        val cleanId = id?.trim()?.ifEmpty { null }
        _defaultPeerId.value = cleanId
        prefs.edit().putString(KEY_DEFAULT_PEER_ID, cleanId).apply()
        val updated = _savedPeers.value.map {
            it.copy(isDefault = it.deviceId == cleanId)
        }
        _savedPeers.value = updated
        persistSavedPeers(updated)
    }

    fun setDefaultPeerId(id: String?) = setDefaultPeer(id)

    fun disconnectPeerKeepSaved(id: String) {
        val exists = _savedPeers.value.any { it.deviceId == id }
        if (!exists) {
            saveOrUpdatePeer(SavedPeerRecord(deviceId = id))
        }
    }

    fun removeSavedPeer(id: String) {
        val current = _savedPeers.value.filter { it.deviceId != id }
        _savedPeers.value = current
        persistSavedPeers(current)
        if (_defaultPeerId.value == id) {
            setDefaultPeer(null)
        }
    }

    fun setAllowHotspotPasswordSharing(allowed: Boolean) {
        _allowHotspotPasswordSharing.value = allowed
        prefs.edit().putBoolean(KEY_ALLOW_HOTSPOT_PASSWORD_SHARING, allowed).apply()
    }

    fun setMirrorAllNotifications(mirror: Boolean) {
        _mirrorAllNotifications.value = mirror
        prefs.edit().putBoolean(KEY_MIRROR_ALL_NOTIFICATIONS, mirror).apply()
    }

    fun setNotificationFilterMode(mode: NotificationFilterMode) {
        _notificationFilterMode.value = mode
        prefs.edit().putString(KEY_NOTIFICATION_FILTER_MODE, mode.name).apply()
    }

    fun setAllowedNotificationPackages(pkgs: Set<String>) {
        _allowedNotificationPackages.value = pkgs
        prefs.edit().putStringSet(KEY_ALLOWED_NOTIFICATION_PACKAGES, pkgs).apply()
    }

    fun setAppAllowedForMirroring(pkg: String, allowed: Boolean) {
        val clean = pkg.trim()
        if (clean.isEmpty()) return
        val nextAllowed = if (allowed) {
            _allowedNotificationPackages.value + clean
        } else {
            _allowedNotificationPackages.value - clean
        }
        setAllowedNotificationPackages(nextAllowed)
        if (allowed && _hiddenNotificationPackages.value.contains(clean)) {
            removeHiddenNotificationPackage(clean)
        }
    }

    fun setHiddenNotificationPackages(pkgs: Set<String>) {
        _hiddenNotificationPackages.value = pkgs
        prefs.edit().putStringSet(KEY_HIDDEN_NOTIFICATION_PACKAGES, pkgs).apply()
    }

    fun setAppExcludedFromMirroring(pkg: String, excluded: Boolean) {
        val clean = pkg.trim()
        if (clean.isEmpty()) return
        if (excluded) {
            addHiddenNotificationPackage(clean)
        } else {
            removeHiddenNotificationPackage(clean)
        }
    }

    fun addHiddenNotificationPackage(pkg: String) {
        setHiddenNotificationPackages(_hiddenNotificationPackages.value + pkg)
    }

    fun removeHiddenNotificationPackage(pkg: String) {
        setHiddenNotificationPackages(_hiddenNotificationPackages.value - pkg)
    }

    fun isNotificationAllowed(packageName: String): Boolean {
        val mode = _notificationFilterMode.value
        if (mode == NotificationFilterMode.DISABLED) return false
        if (_hiddenNotificationPackages.value.contains(packageName)) return false
        if (_mirrorAllNotifications.value) return true
        return when (mode) {
            NotificationFilterMode.CHOOSE_APPS ->
                _allowedNotificationPackages.value.contains(packageName)
            NotificationFilterMode.EXCLUDE_FROM_CHOSEN ->
                if (_allowedNotificationPackages.value.isNotEmpty()) {
                    _allowedNotificationPackages.value.contains(packageName)
                } else {
                    true
                }
            NotificationFilterMode.DISABLED -> false
        }
    }

    private fun persistSavedPeers(peers: List<SavedPeerRecord>) {
        val encoded = runCatching {
            PacketCodec.json.encodeToString(peers)
        }.getOrDefault("[]")
        prefs.edit().putString(KEY_SAVED_PEERS, encoded).apply()
    }

    private fun readSavedPeers(): List<SavedPeerRecord> {
        val raw = prefs.getString(KEY_SAVED_PEERS, "[]").orEmpty()
        return runCatching {
            PacketCodec.json.decodeFromString<List<SavedPeerRecord>>(raw)
        }.getOrDefault(emptyList())
    }

    fun setConnectionPriority(priority: ConnectionPriority) {
        _connectionPriority.value = priority
        prefs.edit().putString(KEY_CONNECTION_PRIORITY, priority.name).apply()
    }

    fun setHeadphoneRoutingMode(mode: HeadphoneRoutingMode) {
        _headphoneRoutingMode.value = mode
        prefs.edit().putString(KEY_HEADPHONE_ROUTING_MODE, mode.name).apply()
    }

    fun setSavedHeadphoneMac(mac: String) {
        val clean = mac.trim()
        _savedHeadphoneMac.value = clean
        prefs.edit().putString(KEY_SAVED_HEADPHONE_MAC, clean).apply()
    }

    fun setPowerModules(modules: PowerSavingModules) {
        _powerModules.value = modules
        prefs.edit()
            .putBoolean(KEY_MOD_AUDIO_ENGINE, modules.isAudioEngineEnabled)
            .putBoolean(KEY_MOD_FILE_SERVER, modules.isFileServerEnabled)
            .putBoolean(KEY_MOD_TRUECALLER_SCRAPER, modules.isTruecallerScraperEnabled)
            .putBoolean(KEY_MOD_SMS_SYNC, modules.isSmsSyncEnabled)
            .putBoolean(KEY_MOD_HEARTBEAT_AUTO_HEAL, modules.isHeartbeatAutoHealEnabled)
            .putBoolean(KEY_MOD_SINGLE_HEADPHONE_BYPASS, modules.isSingleHeadphoneBypassEnabled)
            .apply()
    }

    fun updatePowerModules(transform: (PowerSavingModules) -> PowerSavingModules) {
        setPowerModules(transform(_powerModules.value))
    }

    fun setActionDelayMs(delayMs: Long) {
        val clamped = delayMs.coerceIn(50L, 500L)
        val updated = _audioCalibration.value.copy(actionDelayMs = clamped)
        _audioCalibration.value = updated
        prefs.edit().putLong(KEY_ACTION_DELAY_MS, clamped).apply()
    }

    fun setMasterSpeakerDelayMs(delayMs: Long) {
        val clamped = delayMs.coerceIn(0L, 500L)
        val updated = _audioCalibration.value.copy(masterSpeakerDelayMs = clamped)
        _audioCalibration.value = updated
        prefs.edit().putLong(KEY_MASTER_SPEAKER_DELAY_MS, clamped).apply()
    }

    fun setPerDeviceOffsetMs(deviceId: String, offsetMs: Long) {
        val clamped = offsetMs.coerceIn(-100L, 100L)
        val updatedMap = _audioCalibration.value.perDeviceOffsetMap.toMutableMap().apply {
            put(deviceId, clamped)
        }
        setPerDeviceOffsetMap(updatedMap)
    }

    fun setPerDeviceOffsetMap(offsetMap: Map<String, Long>) {
        val sanitized = offsetMap.mapValues { (_, v) -> v.coerceIn(-100L, 100L) }
        _audioCalibration.value = _audioCalibration.value.copy(perDeviceOffsetMap = sanitized)
        val encoded = runCatching { PacketCodec.json.encodeToString(sanitized) }.getOrDefault("{}")
        prefs.edit().putString(KEY_PER_DEVICE_OFFSET_MAP, encoded).apply()
    }

    fun setDismissedPreFlightBanner(dismissed: Boolean) {
        _dismissedPreFlightBanner.value = dismissed
        prefs.edit().putBoolean(KEY_DISMISSED_PREFLIGHT_BANNER, dismissed).apply()
    }

    fun setDismissedCommsCapabilityNotice(dismissed: Boolean) {
        _dismissedCommsCapabilityNotice.value = dismissed
        prefs.edit().putBoolean(KEY_DISMISSED_COMMS_CAPABILITY_NOTICE, dismissed).apply()
    }

    fun setDeveloperDiagnosticsEnabled(enabled: Boolean) {
        _developerDiagnosticsEnabled.value = enabled
        prefs.edit().putBoolean(KEY_DEVELOPER_DIAGNOSTICS_ENABLED, enabled).apply()
    }

    fun setThemeMode(mode: AppThemeMode) {
        _themeMode.value = mode
        prefs.edit().putString(KEY_THEME_MODE, mode.name).apply()
    }

    fun setFontPreset(preset: AppFontPreset) {
        _fontPreset.value = preset
        prefs.edit().putString(KEY_FONT_PRESET, preset.name).apply()
    }

    fun setDynamicColor(enabled: Boolean) {
        _dynamicColor.value = enabled
        prefs.edit().putBoolean(KEY_DYNAMIC_COLOR, enabled).apply()
    }

    fun setHotspotAutoWakeEnabled(enabled: Boolean) {
        _hotspotAutoWakeEnabled.value = enabled
        prefs.edit().putBoolean(KEY_HOTSPOT_AUTO_WAKE_ENABLED, enabled).apply()
    }

    fun setBackpackSpeakerFirewallEnabled(enabled: Boolean) {
        _backpackSpeakerFirewallEnabled.value = enabled
        prefs.edit().putBoolean(KEY_BACKPACK_SPEAKER_FIREWALL_ENABLED, enabled).apply()
    }

    private fun readPowerModules(): PowerSavingModules = PowerSavingModules(
        isAudioEngineEnabled = prefs.getBoolean(KEY_MOD_AUDIO_ENGINE, true),
        isFileServerEnabled = prefs.getBoolean(KEY_MOD_FILE_SERVER, true),
        isTruecallerScraperEnabled = prefs.getBoolean(KEY_MOD_TRUECALLER_SCRAPER, false),
        isSmsSyncEnabled = prefs.getBoolean(KEY_MOD_SMS_SYNC, true),
        isHeartbeatAutoHealEnabled = prefs.getBoolean(KEY_MOD_HEARTBEAT_AUTO_HEAL, true),
        isSingleHeadphoneBypassEnabled = prefs.getBoolean(KEY_MOD_SINGLE_HEADPHONE_BYPASS, false)
    )

    private fun readAudioCalibration(): AudioCalibrationSettings {
        val rawMap = prefs.getString(KEY_PER_DEVICE_OFFSET_MAP, "{}").orEmpty()
        val parsedMap = runCatching {
            PacketCodec.json.decodeFromString<Map<String, Long>>(rawMap)
        }.getOrDefault(emptyMap())

        return AudioCalibrationSettings(
            actionDelayMs = prefs.getLong(
                KEY_ACTION_DELAY_MS,
                AudioCalibrationSettings.DEFAULT_ACTION_DELAY_MS
            ).coerceIn(50L, 500L),
            masterSpeakerDelayMs = prefs.getLong(
                KEY_MASTER_SPEAKER_DELAY_MS,
                AudioCalibrationSettings.DEFAULT_MASTER_SPEAKER_DELAY_MS
            ).coerceIn(0L, 500L),
            perDeviceOffsetMap = parsedMap.mapValues { (_, v) -> v.coerceIn(-100L, 100L) }
        )
    }

    private inline fun <reified T : Enum<T>> readEnum(key: String, default: T): T {
        val raw = prefs.getString(key, default.name) ?: default.name
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(default)
    }

    companion object {
        const val PREFS_NAME = "syncbridge_settings"

        private const val KEY_TOPOLOGY_MODE = "topology_mode"
        private const val KEY_CONNECTION_PRIORITY = "connection_priority"
        private const val KEY_HEADPHONE_ROUTING_MODE = "headphone_routing_mode"
        private const val KEY_SAVED_HEADPHONE_MAC = "saved_headphone_mac"
        private const val KEY_MOD_AUDIO_ENGINE = "mod_audio_engine"
        private const val KEY_MOD_FILE_SERVER = "mod_file_server"
        private const val KEY_MOD_TRUECALLER_SCRAPER = "mod_truecaller_scraper"
        private const val KEY_MOD_SMS_SYNC = "mod_sms_sync"
        private const val KEY_MOD_HEARTBEAT_AUTO_HEAL = "mod_heartbeat_auto_heal"
        private const val KEY_MOD_SINGLE_HEADPHONE_BYPASS = "mod_single_headphone_bypass"
        private const val KEY_ACTION_DELAY_MS = "audio_action_delay_ms"
        private const val KEY_MASTER_SPEAKER_DELAY_MS = "audio_master_speaker_delay_ms"
        private const val KEY_PER_DEVICE_OFFSET_MAP = "audio_per_device_offset_map"
        private const val KEY_DISMISSED_PREFLIGHT_BANNER = "dismissed_preflight_banner"
        private const val KEY_DISMISSED_COMMS_CAPABILITY_NOTICE = "dismissed_comms_capability_notice"
        private const val KEY_DEVELOPER_DIAGNOSTICS_ENABLED = "developer_diagnostics_enabled"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_FONT_PRESET = "font_preset"
        private const val KEY_DYNAMIC_COLOR = "dynamic_color"
        private const val KEY_HOTSPOT_AUTO_WAKE_ENABLED = "hotspot_auto_wake_enabled"
        private const val KEY_BACKPACK_SPEAKER_FIREWALL_ENABLED = "backpack_speaker_firewall_enabled"
        private const val KEY_SAVED_PEERS = "saved_peers_json"
        private const val KEY_DEFAULT_PEER_ID = "default_peer_id"
        private const val KEY_ALLOW_HOTSPOT_PASSWORD_SHARING = "allow_hotspot_password_sharing"
        private const val KEY_MIRROR_ALL_NOTIFICATIONS = "mirror_all_notifications"
        private const val KEY_NOTIFICATION_FILTER_MODE = "notification_filter_mode"
        private const val KEY_ALLOWED_NOTIFICATION_PACKAGES = "allowed_notification_packages"
        private const val KEY_HIDDEN_NOTIFICATION_PACKAGES = "hidden_notification_packages"
        private const val KEY_HAS_COMPLETED_PERMISSION_ONBOARDING = "has_completed_permission_onboarding"
        private const val KEY_PAUSE_FOR_BANKING_APPS_ENABLED = "pause_for_banking_apps_enabled"

        fun detectFormFactor(smallestScreenWidthDp: Int): DeviceFormFactor =
            if (smallestScreenWidthDp >= 600) DeviceFormFactor.TABLET else DeviceFormFactor.PHONE
    }
}
