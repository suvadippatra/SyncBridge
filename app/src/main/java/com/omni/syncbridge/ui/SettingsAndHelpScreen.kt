package com.omni.syncbridge.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.BridgeModuleKeys
import com.omni.syncbridge.BuildConfig
import com.omni.syncbridge.HeadphoneRoutingMode
import com.omni.syncbridge.TopologyMode
import com.omni.syncbridge.data.ConnectionPriority
import com.omni.syncbridge.data.NotificationFilterMode
import com.omni.syncbridge.ui.theme.AppFontPreset
import com.omni.syncbridge.ui.theme.AppThemeMode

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
    onLowBatteryGateChange: (Boolean) -> Unit = {}
) {
    var readinessExpanded by rememberSaveable { mutableStateOf(false) }
    var showVisualHelpModal by rememberSaveable { mutableStateOf(false) }
    var showDedicatedNotificationPage by rememberSaveable { mutableStateOf(false) }
    var showDedicatedPowerPage by rememberSaveable { mutableStateOf(false) }
    var showDedicatedReadinessPage by rememberSaveable { mutableStateOf(false) }

    val horizontalPadding = if (isCompact) 16.dp else 24.dp
    val readyCount = uiState.capabilities.count { it.isGranted }
    val totalCapabilities = uiState.capabilities.size

    if (showVisualHelpModal) {
        VisualHelpGuideModal(
            isExpandedScreen = isExpanded,
            onDismiss = { showVisualHelpModal = false }
        )
    }

    // Dedicated Full-Screen Page for Notification Mirroring & App Filter (Screenshot 4 fix)
    if (showDedicatedNotificationPage) {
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
                    onLoadApps = onLoadNotificationApps,
                    onSelectFilterMode = onSelectNotifFilterMode,
                    onSetAppAllowed = onSetNotifAppAllowed,
                    onSetAppExcluded = onSetNotifAppExcluded,
                    onBack = { showDedicatedNotificationPage = false }
                )
            }
        }
        return
    }

    // Dedicated Full-Screen Page for Modular Battery Switches (G7 fix)
    if (showDedicatedPowerPage) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 720.dp)
                    .padding(horizontal = horizontalPadding, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(onClick = { showDedicatedPowerPage = false }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                    Text(
                        text = "Modular Battery Switches",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                PowerModulesCategoryCard(
                    modules = uiState.backpackFirewall.modules,
                    onToggleModule = onToggleModule,
                    powerTaskGate = uiState.powerTaskGate,
                    osCapabilities = uiState.osCapabilities,
                    onToggleLowBatteryGate = onLowBatteryGateChange
                )
            }
        }
        return
    }

    // Dedicated Full-Screen Page for System Readiness & Permissions Check (G7 fix)
    if (showDedicatedReadinessPage) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 720.dp),
                contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        IconButton(onClick = { showDedicatedReadinessPage = false }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                        Text(
                            text = "Permissions & System Check",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                item {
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
            }
        }
        return
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = if (isExpanded) 1040.dp else 580.dp)
                .testTag("settings_lazy_column"),
            contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Visual Help & Button Guide Launcher Card
            item {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(28.dp))
                        .clickable { showVisualHelpModal = true }
                        .testTag("help_section_toggle"),
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 60.dp)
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
                            Column {
                                Text(
                                    text = "Visual Button & Feature Guide",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                Text(
                                    text = "Interactive feature & icon guide",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                )
                            }
                        }

                        FilledTonalButton(
                            onClick = { showVisualHelpModal = true },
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

            if (isExpanded) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(20.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(0.5f),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            ConnectionAndRoleCategoryCard(
                                formFactor = uiState.deviceFormFactor,
                                topologyMode = uiState.topologyMode,
                                connectionPriority = uiState.connectionPriority,
                                hotspotAutoWakeEnabled = uiState.hotspotAutoWakeEnabled,
                                allowHotspotPasswordSharing = uiState.allowHotspotPasswordSharing,
                                pauseForBankingAppsEnabled = uiState.pauseForBankingAppsEnabled,
                                allowReceiverStudioBroadcast = uiState.allowReceiverStudioBroadcast,
                                autoCopyIncomingOtp = uiState.autoCopyIncomingOtp,
                                twoWayNotificationDismissSync = uiState.twoWayNotificationDismissSync,
                                requireFileAcceptConfirmation = uiState.requireFileAcceptConfirmation,
                                autoPlayOpenGroupAudio = uiState.autoPlayOpenGroupAudio,
                                onTopologyModeChange = onTopologyModeChange,
                                onConnectionPriorityChange = onConnectionPriorityChange,
                                onHotspotAutoWakeChange = onHotspotAutoWakeChange,
                                onAllowHotspotPasswordSharingChange = onAllowHotspotPasswordSharingChange,
                                onPauseForBankingAppsChange = onPauseForBankingAppsChange,
                                onAllowReceiverStudioBroadcastChange = onAllowReceiverStudioBroadcastChange,
                                onAutoCopyIncomingOtpChange = onAutoCopyIncomingOtpChange,
                                onTwoWayNotificationDismissSyncChange = onTwoWayNotificationDismissSyncChange,
                                onRequireFileAcceptConfirmationChange = onRequireFileAcceptConfirmationChange,
                                onAutoPlayOpenGroupAudioChange = onAutoPlayOpenGroupAudioChange
                            )

                            NotificationMirroringSummaryCard(
                                filterMode = uiState.notificationFilterMode,
                                allowedCount = uiState.allowedNotificationPackages.size,
                                isListenerConnected = uiState.isNotificationListenerConnected,
                                onOpenDedicatedPage = { showDedicatedNotificationPage = true }
                            )

                            PowerModulesCategoryCard(
                                modules = uiState.backpackFirewall.modules,
                                onToggleModule = onToggleModule,
                                onOpenDedicatedPage = { showDedicatedPowerPage = true },
                                powerTaskGate = uiState.powerTaskGate,
                                osCapabilities = uiState.osCapabilities,
                                onToggleLowBatteryGate = onLowBatteryGateChange
                            )
                        }

                        Column(
                            modifier = Modifier.weight(0.5f),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            HeadphoneRoutingCategoryCard(
                                handoffState = uiState.headphoneHandoff,
                                backpackSpeakerFirewallEnabled = uiState.backpackSpeakerFirewallEnabled,
                                onRoutingModeChange = onRoutingModeChange,
                                onSelectHeadphone = onSelectHeadphone,
                                onRefreshHeadphones = onRefreshHeadphones,
                                onBackpackFirewallChange = onBackpackFirewallChange
                            )

                            AppearanceAndAudioCategoryCard(
                                themeMode = uiState.themeMode,
                                fontPreset = uiState.fontPreset,
                                dynamicColor = uiState.dynamicColor,
                                audioState = uiState.audioEngine,
                                dismissedPreFlightBanner = uiState.dismissedPreFlightBanner,
                                onThemeModeChange = onThemeModeChange,
                                onFontPresetChange = onFontPresetChange,
                                onDynamicColorChange = onDynamicColorChange,
                                onMasterDelayChange = onMasterDelayChange,
                                onActionDelayChange = onActionDelayChange,
                                onDismissPreFlightChange = onDismissPreFlightChange
                            )
                        }
                    }
                }
            } else {
                item {
                    ConnectionAndRoleCategoryCard(
                        formFactor = uiState.deviceFormFactor,
                        topologyMode = uiState.topologyMode,
                        connectionPriority = uiState.connectionPriority,
                        hotspotAutoWakeEnabled = uiState.hotspotAutoWakeEnabled,
                        allowHotspotPasswordSharing = uiState.allowHotspotPasswordSharing,
                        pauseForBankingAppsEnabled = uiState.pauseForBankingAppsEnabled,
                        allowReceiverStudioBroadcast = uiState.allowReceiverStudioBroadcast,
                        autoCopyIncomingOtp = uiState.autoCopyIncomingOtp,
                        twoWayNotificationDismissSync = uiState.twoWayNotificationDismissSync,
                        requireFileAcceptConfirmation = uiState.requireFileAcceptConfirmation,
                        autoPlayOpenGroupAudio = uiState.autoPlayOpenGroupAudio,
                        onTopologyModeChange = onTopologyModeChange,
                        onConnectionPriorityChange = onConnectionPriorityChange,
                        onHotspotAutoWakeChange = onHotspotAutoWakeChange,
                        onAllowHotspotPasswordSharingChange = onAllowHotspotPasswordSharingChange,
                        onPauseForBankingAppsChange = onPauseForBankingAppsChange,
                        onAllowReceiverStudioBroadcastChange = onAllowReceiverStudioBroadcastChange,
                        onAutoCopyIncomingOtpChange = onAutoCopyIncomingOtpChange,
                        onTwoWayNotificationDismissSyncChange = onTwoWayNotificationDismissSyncChange,
                        onRequireFileAcceptConfirmationChange = onRequireFileAcceptConfirmationChange,
                        onAutoPlayOpenGroupAudioChange = onAutoPlayOpenGroupAudioChange
                    )
                }

                item {
                    NotificationMirroringSummaryCard(
                        filterMode = uiState.notificationFilterMode,
                        allowedCount = uiState.allowedNotificationPackages.size,
                        isListenerConnected = uiState.isNotificationListenerConnected,
                        onOpenDedicatedPage = { showDedicatedNotificationPage = true }
                    )
                }

                item {
                    HeadphoneRoutingCategoryCard(
                        handoffState = uiState.headphoneHandoff,
                        backpackSpeakerFirewallEnabled = uiState.backpackSpeakerFirewallEnabled,
                        onRoutingModeChange = onRoutingModeChange,
                        onSelectHeadphone = onSelectHeadphone,
                        onRefreshHeadphones = onRefreshHeadphones,
                        onBackpackFirewallChange = onBackpackFirewallChange
                    )
                }

                item {
                    PowerModulesCategoryCard(
                        modules = uiState.backpackFirewall.modules,
                        onToggleModule = onToggleModule,
                        onOpenDedicatedPage = { showDedicatedPowerPage = true },
                        powerTaskGate = uiState.powerTaskGate,
                        osCapabilities = uiState.osCapabilities,
                        onToggleLowBatteryGate = onLowBatteryGateChange
                    )
                }

                item {
                    AppearanceAndAudioCategoryCard(
                        themeMode = uiState.themeMode,
                        fontPreset = uiState.fontPreset,
                        dynamicColor = uiState.dynamicColor,
                        audioState = uiState.audioEngine,
                        dismissedPreFlightBanner = uiState.dismissedPreFlightBanner,
                        onThemeModeChange = onThemeModeChange,
                        onFontPresetChange = onFontPresetChange,
                        onDynamicColorChange = onDynamicColorChange,
                        onMasterDelayChange = onMasterDelayChange,
                        onActionDelayChange = onActionDelayChange,
                        onDismissPreFlightChange = onDismissPreFlightChange
                    )
                }
            }

            // System Readiness & Permissions Checklist (Simplified + Dedicated Page option)
            item {
                ExpandableCategoryRowCard(
                    title = "Permissions & System Check",
                    subtitle = "",
                    icon = Icons.Outlined.VerifiedUser,
                    badgeText = if (totalCapabilities > 0) "$readyCount/$totalCapabilities Ready" else "Ready",
                    expanded = readinessExpanded,
                    onToggleExpand = { readinessExpanded = !readinessExpanded },
                    rowTestTag = "readiness_section_toggle"
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        FilledTonalButton(
                            onClick = { showDedicatedReadinessPage = true },
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("open_readiness_dedicated_page_button")
                        ) {
                            Text("Open Full Page", style = MaterialTheme.typography.labelSmall)
                        }
                    }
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
            }

            // Connection Health & Deep-Sleep Keep-Alive (Simplified)
            item {
                ConnectionHealthKeepAliveCard(
                    uiState = uiState,
                    keepAliveEnabled = uiState.backpackFirewall.modules.isHeartbeatAutoHealEnabled,
                    onToggleKeepAlive = { enabled ->
                        onToggleModule(BridgeModuleKeys.HEARTBEAT_AUTO_HEAL, enabled)
                    },
                    onToggleExpandDetails = {
                        onDeveloperDiagnosticsChange(!uiState.developerDiagnosticsEnabled)
                    },
                    onSendHeartbeatPulseNow = {
                        onRefreshReadiness()
                    }
                )
            }

            // About SyncBridge Version Row (WP0)
            item {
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
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "SyncBridge Version",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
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
        }
    }
}
