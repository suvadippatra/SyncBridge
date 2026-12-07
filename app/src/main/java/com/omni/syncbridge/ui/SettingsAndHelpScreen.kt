package com.omni.syncbridge.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.BuildConfig
import com.omni.syncbridge.HeadphoneRoutingMode
import com.omni.syncbridge.R
import com.omni.syncbridge.TopologyMode
import com.omni.syncbridge.data.ConnectionPriority
import com.omni.syncbridge.data.NotificationFilterMode
import com.omni.syncbridge.ui.theme.AppFontPreset
import com.omni.syncbridge.ui.theme.AppThemeMode
import com.omni.syncbridge.ui.theme.MaterialThemePalette

private enum class PixelSettingsSubPage(val title: String) {
    MAIN("Settings"),
    NETWORK("Network & Hotspot"),
    NOTIFICATIONS("Notifications & OTP"),
    AUDIO_HEADPHONES("Audio & Headphones"),
    PERMISSIONS("Permissions & System Check"),
    PRO_ADVANCED("Pro & Advanced Settings"),
    NOTIFICATION_APP_FILTER("App Notification Filter")
}

@Composable
fun SettingsAndHelpScreen(
    uiState: SyncBridgeUiState,
    hotspotWarning: String,
    batteryOptimizationIntent: Intent,
    hotspotSettingsIntent: Intent,
    dndPolicyIntent: Intent,
    isCompact: Boolean,
    isExpanded: Boolean,
    onThemeModeChange: (AppThemeMode) -> Unit,
    onFontPresetChange: (AppFontPreset) -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
    onMaterialPaletteChange: (MaterialThemePalette) -> Unit = {},
    onTopologyModeChange: (TopologyMode) -> Unit,
    onConnectionPriorityChange: (ConnectionPriority) -> Unit,
    onHotspotAutoWakeChange: (Boolean) -> Unit = {},
    onAllowHotspotPasswordSharingChange: (Boolean) -> Unit = {},
    onBackpackFirewallChange: (Boolean) -> Unit = {},
    onRoutingModeChange: (HeadphoneRoutingMode) -> Unit,
    onSelectHeadphone: (String, String?) -> Unit,
    onRefreshHeadphones: () -> Unit,
    onToggleModule: (String, Boolean) -> Unit,
    onMasterDelayChange: (Long) -> Unit,
    onActionDelayChange: (Long) -> Unit,
    onDismissPreFlightChange: (Boolean) -> Unit,
    onDeveloperDiagnosticsChange: (Boolean) -> Unit,
    onSelectPacketKind: (PacketSampleKind) -> Unit,
    onRequestRuntimePermissions: () -> Unit,
    onRequestCapabilityPermissions: (String) -> Unit = { onRequestRuntimePermissions() },
    onRefreshReadiness: () -> Unit,
    onLoadNotificationApps: () -> Unit = {},
    onSelectNotifFilterMode: (NotificationFilterMode) -> Unit = {},
    onSetNotifAppAllowed: (String, Boolean) -> Unit = { _, _ -> },
    onSetNotifAppExcluded: (String, Boolean) -> Unit = { _, _ -> },
    onPauseForBankingAppsChange: (Boolean) -> Unit = {},
    onAllowReceiverStudioBroadcastChange: (Boolean) -> Unit = {},
    onAutoCopyIncomingOtpChange: (Boolean) -> Unit = {},
    onTwoWayNotificationDismissSyncChange: (Boolean) -> Unit = {},
    onRequireFileAcceptConfirmationChange: (Boolean) -> Unit = {},
    onAutoPlayOpenGroupAudioChange: (Boolean) -> Unit = {},
    onLowBatteryGateChange: (Boolean) -> Unit = {},
    onBackgroundAutoReconnectChange: (Boolean) -> Unit = {},
    onWakeOnDemandCommandsChange: (Boolean) -> Unit = {},
    onShowDeviceLatencyTelemetryChange: (Boolean) -> Unit = {},
    onAnnounceCallerIdOnReceiverChange: (Boolean) -> Unit = {},
    onAnnounceCallerIdOnHostAccessoriesChange: (Boolean) -> Unit = {},
    onAutoReadIncomingSmsAloudChange: (Boolean) -> Unit = {}
) {
    var showVisualHelpModal by rememberSaveable { mutableStateOf(false) }
    var activeSubPage by rememberSaveable {
        mutableStateOf(if (isExpanded) PixelSettingsSubPage.NETWORK else PixelSettingsSubPage.MAIN)
    }

    val horizontalPadding = if (isCompact) 16.dp else 24.dp

    if (showVisualHelpModal) {
        VisualHelpGuideModal(
            isExpandedScreen = isExpanded,
            onDismiss = { showVisualHelpModal = false }
        )
    }

    // Dedicated Full-Screen Page for App Notification Filter
    if (activeSubPage == PixelSettingsSubPage.NOTIFICATION_APP_FILTER) {
        BackHandler {
            activeSubPage = PixelSettingsSubPage.NOTIFICATIONS
        }
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
            Box(modifier = Modifier.widthIn(max = 720.dp)) {
                NotificationMirroringDedicatedPage(
                    filterMode = uiState.notificationFilterMode,
                    installedApps = uiState.installedApps,
                    allowedPackages = uiState.allowedNotificationPackages,
                    hiddenPackages = uiState.hiddenNotificationPackages,
                    isListenerConnected = uiState.isNotificationListenerConnected,
                    isLoadingApps = uiState.isLoadingInstalledApps,
                    isHubRole = uiState.isHubRole,
                    onLoadApps = onLoadNotificationApps,
                    onSelectFilterMode = onSelectNotifFilterMode,
                    onSetAppAllowed = onSetNotifAppAllowed,
                    onSetAppExcluded = onSetNotifAppExcluded,
                    onBack = { activeSubPage = PixelSettingsSubPage.NOTIFICATIONS }
                )
            }
        }
        return
    }

    @Composable
    fun SubPageDetailContent(page: PixelSettingsSubPage) {
        when (page) {
            PixelSettingsSubPage.NETWORK, PixelSettingsSubPage.MAIN -> {
                NetworkAndHotspotSettingsCard(
                    hotspotAutoWakeEnabled = uiState.hotspotAutoWakeEnabled,
                    allowHotspotPasswordSharing = uiState.allowHotspotPasswordSharing,
                    backgroundAutoReconnectDefault = uiState.backgroundAutoReconnectDefault,
                    wakeOnDemandCommandsEnabled = uiState.wakeOnDemandCommandsEnabled,
                    showDeviceLatencyTelemetry = uiState.showDeviceLatencyTelemetry,
                    onHotspotAutoWakeChange = onHotspotAutoWakeChange,
                    onAllowHotspotPasswordSharingChange = onAllowHotspotPasswordSharingChange,
                    onBackgroundAutoReconnectChange = onBackgroundAutoReconnectChange,
                    onWakeOnDemandCommandsChange = onWakeOnDemandCommandsChange,
                    onShowDeviceLatencyTelemetryChange = onShowDeviceLatencyTelemetryChange
                )
            }

            PixelSettingsSubPage.NOTIFICATIONS -> {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    NotificationsAndOtpSettingsCard(
                        autoCopyIncomingOtp = uiState.autoCopyIncomingOtp,
                        twoWayNotificationDismissSync = uiState.twoWayNotificationDismissSync,
                        onAutoCopyIncomingOtpChange = onAutoCopyIncomingOtpChange,
                        onTwoWayNotificationDismissSyncChange = onTwoWayNotificationDismissSyncChange,
                        onOpenAppFilterPage = { activeSubPage = PixelSettingsSubPage.NOTIFICATION_APP_FILTER }
                    )
                    VoiceAnnouncementSettingsCard(
                        announceCallerIdOnReceiver = uiState.announceCallerIdOnReceiver,
                        announceCallerIdOnHostAccessories = uiState.announceCallerIdOnHostAccessories,
                        autoReadIncomingSmsAloud = uiState.autoReadIncomingSmsAloud,
                        onAnnounceCallerIdOnReceiverChange = onAnnounceCallerIdOnReceiverChange,
                        onAnnounceCallerIdOnHostAccessoriesChange = onAnnounceCallerIdOnHostAccessoriesChange,
                        onAutoReadIncomingSmsAloudChange = onAutoReadIncomingSmsAloudChange
                    )
                }
            }

            PixelSettingsSubPage.AUDIO_HEADPHONES -> {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    HeadphoneRoutingCategoryCard(
                        handoffState = uiState.headphoneHandoff,
                        backpackSpeakerFirewallEnabled = uiState.backpackSpeakerFirewallEnabled,
                        onRoutingModeChange = onRoutingModeChange,
                        onSelectHeadphone = onSelectHeadphone,
                        onRefreshHeadphones = onRefreshHeadphones,
                        onBackpackFirewallChange = onBackpackFirewallChange
                    )
                    VoiceAnnouncementSettingsCard(
                        announceCallerIdOnReceiver = uiState.announceCallerIdOnReceiver,
                        announceCallerIdOnHostAccessories = uiState.announceCallerIdOnHostAccessories,
                        autoReadIncomingSmsAloud = uiState.autoReadIncomingSmsAloud,
                        onAnnounceCallerIdOnReceiverChange = onAnnounceCallerIdOnReceiverChange,
                        onAnnounceCallerIdOnHostAccessoriesChange = onAnnounceCallerIdOnHostAccessoriesChange,
                        onAutoReadIncomingSmsAloudChange = onAutoReadIncomingSmsAloudChange
                    )
                    Surface(
                        shape = RoundedCornerShape(28.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(modifier = Modifier.padding(18.dp)) {
                            MinimalistSwitchRow(
                                icon = Icons.AutoMirrored.Filled.VolumeUp,
                                title = "Auto-Play Open Group Audio",
                                checked = uiState.autoPlayOpenGroupAudio,
                                onCheckedChange = onAutoPlayOpenGroupAudioChange,
                                switchTestTag = "auto_play_open_group_audio_switch"
                            )
                        }
                    }
                }
            }

            PixelSettingsSubPage.PERMISSIONS -> {
                ReadinessScreen(
                    capabilities = uiState.capabilities,
                    hotspotWarning = hotspotWarning,
                    batteryOptimizationIntent = batteryOptimizationIntent,
                    hotspotSettingsIntent = hotspotSettingsIntent,
                    dndPolicyIntent = dndPolicyIntent,
                    isCompact = isCompact,
                    onRequestRuntimePermissions = onRequestRuntimePermissions,
                    onRequestCapabilityPermissions = onRequestCapabilityPermissions,
                    onRefresh = onRefreshReadiness
                )
            }

            PixelSettingsSubPage.PRO_ADVANCED -> {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    ProAdvancedSettingsCard(
                        pauseForBankingAppsEnabled = uiState.pauseForBankingAppsEnabled,
                        allowReceiverStudioBroadcast = uiState.allowReceiverStudioBroadcast,
                        requireFileAcceptConfirmation = uiState.requireFileAcceptConfirmation,
                        onPauseForBankingAppsChange = onPauseForBankingAppsChange,
                        onAllowReceiverStudioBroadcastChange = onAllowReceiverStudioBroadcastChange,
                        onRequireFileAcceptConfirmationChange = onRequireFileAcceptConfirmationChange
                    )

                    PowerModulesCategoryCard(
                        modules = uiState.backpackFirewall.modules,
                        onToggleModule = onToggleModule,
                        powerTaskGate = uiState.powerTaskGate,
                        osCapabilities = uiState.osCapabilities,
                        onToggleLowBatteryGate = onLowBatteryGateChange
                    )

                    ConnectionHealthKeepAliveCard(
                        uiState = uiState,
                        onToggleExpandDetails = {
                            onDeveloperDiagnosticsChange(!uiState.developerDiagnosticsEnabled)
                        },
                        onSendHeartbeatPulseNow = {
                            onRefreshReadiness()
                        }
                    )
                }
            }

            PixelSettingsSubPage.NOTIFICATION_APP_FILTER -> Unit
        }
    }

    // Tablet / Desktop 2-Pane Master-Detail Layout (Google Pixel Tablet Settings style)
    if (isExpanded) {
        val tabletDetailPage = if (activeSubPage == PixelSettingsSubPage.MAIN) {
            PixelSettingsSubPage.NETWORK
        } else {
            activeSubPage
        }
        Row(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.captionBar))
                .testTag("settings_tablet_split_pane")
        ) {
            LazyColumn(
                modifier = Modifier
                    .weight(0.45f)
                    .fillMaxSize()
                    .testTag("settings_lazy_column"),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                    )
                }

                item {
                    HelpGuideTopCard(
                        isExpanded = true,
                        onClick = { showVisualHelpModal = true }
                    )
                }

                item {
                    AppearanceAndAudioCategoryCard(
                        themeMode = uiState.themeMode,
                        fontPreset = uiState.fontPreset,
                        dynamicColor = uiState.dynamicColor,
                        materialPalette = uiState.materialPalette,
                        audioState = uiState.audioEngine,
                        dismissedPreFlightBanner = uiState.dismissedPreFlightBanner,
                        onThemeModeChange = onThemeModeChange,
                        onFontPresetChange = onFontPresetChange,
                        onDynamicColorChange = onDynamicColorChange,
                        onMaterialPaletteChange = onMaterialPaletteChange,
                        onMasterDelayChange = onMasterDelayChange,
                        onActionDelayChange = onActionDelayChange,
                        onDismissPreFlightChange = onDismissPreFlightChange
                    )
                }

                item {
                    PixelCategoryListSection(
                        selectedSubPage = tabletDetailPage,
                        onSelectSubPage = { activeSubPage = it }
                    )
                }

                item {
                    AboutVersionRowCard()
                }
            }

            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            LazyColumn(
                modifier = Modifier
                    .weight(0.55f)
                    .fillMaxSize()
                    .testTag("settings_tablet_detail_pane"),
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    Text(
                        text = tabletDetailPage.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                item {
                    SubPageDetailContent(page = tabletDetailPage)
                }
            }
        }
        return
    }

    // Phone Sub-Page View
    if (activeSubPage != PixelSettingsSubPage.MAIN) {
        BackHandler {
            activeSubPage = PixelSettingsSubPage.MAIN
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.captionBar)),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 600.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = horizontalPadding, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = { activeSubPage = PixelSettingsSubPage.MAIN },
                        modifier = Modifier.testTag("settings_subpage_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                    Text(
                        text = activeSubPage.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("settings_subpage_lazy_column"),
                    contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    item {
                        SubPageDetailContent(page = activeSubPage)
                    }
                }
            }
        }
        return
    }

    // Phone Main Pixel-Style Settings List
    Box(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.captionBar)),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 580.dp)
                .testTag("settings_lazy_column"),
            contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .padding(horizontal = 4.dp, vertical = 4.dp)
                        .testTag("settings_screen_header")
                )
            }

            // 1. Visual Button & Feature Guide Card (Zero Subtitle)
            item {
                HelpGuideTopCard(
                    isExpanded = false,
                    onClick = { showVisualHelpModal = true }
                )
            }

            // 2. Appearance & Typography Card (Theme, Font, Dynamic Color)
            item {
                AppearanceAndAudioCategoryCard(
                    themeMode = uiState.themeMode,
                    fontPreset = uiState.fontPreset,
                    dynamicColor = uiState.dynamicColor,
                    materialPalette = uiState.materialPalette,
                    audioState = uiState.audioEngine,
                    dismissedPreFlightBanner = uiState.dismissedPreFlightBanner,
                    onThemeModeChange = onThemeModeChange,
                    onFontPresetChange = onFontPresetChange,
                    onDynamicColorChange = onDynamicColorChange,
                    onMaterialPaletteChange = onMaterialPaletteChange,
                    onMasterDelayChange = onMasterDelayChange,
                    onActionDelayChange = onActionDelayChange,
                    onDismissPreFlightChange = onDismissPreFlightChange
                )
            }

            // 3. Clean Pixel-Style Category Rows + Bottom Pro & Advanced Section
            item {
                PixelCategoryListSection(
                    selectedSubPage = null,
                    onSelectSubPage = { activeSubPage = it }
                )
            }

            // 4. Version Badge Row
            item {
                AboutVersionRowCard()
            }
        }
    }
}

@Composable
private fun HelpGuideTopCard(
    isExpanded: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .clickable(onClick = onClick)
            .testTag("help_section_toggle"),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 58.dp)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Text(
                    text = "Button & Feature Guide",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }

            FilledTonalButton(
                onClick = onClick,
                shape = RoundedCornerShape(999.dp)
            ) {
                Icon(
                    imageVector = if (isExpanded) Icons.Default.OpenInFull else Icons.Default.AutoAwesome,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text("Guide", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun PixelCategoryListSection(
    selectedSubPage: PixelSettingsSubPage?,
    onSelectSubPage: (PixelSettingsSubPage) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PixelSettingsCategoryRow(
            title = "Network & Hotspot",
            icon = Icons.Default.Wifi,
            selected = selectedSubPage == PixelSettingsSubPage.NETWORK,
            onClick = { onSelectSubPage(PixelSettingsSubPage.NETWORK) },
            rowTestTag = "pixel_row_network"
        )

        PixelSettingsCategoryRow(
            title = "Notifications & OTP",
            icon = Icons.Default.Notifications,
            selected = selectedSubPage == PixelSettingsSubPage.NOTIFICATIONS,
            onClick = { onSelectSubPage(PixelSettingsSubPage.NOTIFICATIONS) },
            rowTestTag = "pixel_row_notifications"
        )

        PixelSettingsCategoryRow(
            title = "Audio & Headphones",
            icon = Icons.Default.Headphones,
            selected = selectedSubPage == PixelSettingsSubPage.AUDIO_HEADPHONES,
            onClick = { onSelectSubPage(PixelSettingsSubPage.AUDIO_HEADPHONES) },
            rowTestTag = "pixel_row_audio"
        )

        PixelSettingsCategoryRow(
            title = "Permissions & System Check",
            icon = Icons.Outlined.VerifiedUser,
            selected = selectedSubPage == PixelSettingsSubPage.PERMISSIONS,
            onClick = { onSelectSubPage(PixelSettingsSubPage.PERMISSIONS) },
            rowTestTag = "readiness_section_toggle"
        )

        // Separate Pro & Experienced User Section at the bottom
        PixelSettingsCategoryRow(
            title = "Pro & Advanced Settings",
            icon = Icons.Default.Tune,
            selected = selectedSubPage == PixelSettingsSubPage.PRO_ADVANCED,
            onClick = { onSelectSubPage(PixelSettingsSubPage.PRO_ADVANCED) },
            rowTestTag = "pixel_row_pro_advanced"
        )
    }
}

@Composable
private fun AboutVersionRowCard() {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_about_version_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Image(
                    painter = painterResource(id = R.drawable.syncbridge_logo_foreground_1796643081860),
                    contentDescription = "SyncBridge logo",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(11.dp))
                )
                Text(
                    text = "SyncBridge",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                style = MaterialTheme.typography.labelLarge,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}
