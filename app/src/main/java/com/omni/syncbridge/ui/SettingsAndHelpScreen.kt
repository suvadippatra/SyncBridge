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
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.BridgeModuleKeys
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
    onRefreshReadiness: () -> Unit,
    onLoadNotificationApps: () -> Unit = {},
    onSelectNotifFilterMode: (NotificationFilterMode) -> Unit = {},
    onSetNotifAppAllowed: (String, Boolean) -> Unit = { _, _ -> },
    onSetNotifAppExcluded: (String, Boolean) -> Unit = { _, _ -> },
    onPauseForBankingAppsChange: (Boolean) -> Unit = {}
) {
    var readinessExpanded by rememberSaveable { mutableStateOf(false) }
    var showVisualHelpModal by rememberSaveable { mutableStateOf(false) }

    val horizontalPadding = if (isCompact) 16.dp else 24.dp
    val readyCount = uiState.capabilities.count { it.isGranted }
    val totalCapabilities = uiState.capabilities.size

    if (showVisualHelpModal) {
        VisualHelpGuideModal(
            isExpandedScreen = isExpanded,
            onDismiss = { showVisualHelpModal = false }
        )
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
            // Dedicated Visual Help & Button Guide Launcher Card at the top/middle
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
                            .heightIn(min = 64.dp)
                            .padding(horizontal = 18.dp, vertical = 14.dp),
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
                                modifier = Modifier.size(40.dp)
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
                                    text = if (isExpanded) "Open popup guide with graphical feature sketches"
                                    else "Open full-page guide with graphical feature sketches",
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
                            Text("Open Guide", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            if (isExpanded) {
                // Constrained 2-Column Layout for Tablets & Desktop (never stretches edge-to-edge)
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
                                onTopologyModeChange = onTopologyModeChange,
                                onConnectionPriorityChange = onConnectionPriorityChange,
                                onHotspotAutoWakeChange = onHotspotAutoWakeChange,
                                onAllowHotspotPasswordSharingChange = onAllowHotspotPasswordSharingChange,
                                onPauseForBankingAppsChange = onPauseForBankingAppsChange
                            )

                            HostNotificationFilterCard(
                                filterMode = uiState.notificationFilterMode,
                                installedApps = uiState.installedApps,
                                allowedPackages = uiState.allowedNotificationPackages,
                                hiddenPackages = uiState.hiddenNotificationPackages,
                                isListenerConnected = uiState.isNotificationListenerConnected,
                                isLoadingApps = uiState.isLoadingInstalledApps,
                                onLoadApps = onLoadNotificationApps,
                                onSelectFilterMode = onSelectNotifFilterMode,
                                onSetAppAllowed = onSetNotifAppAllowed,
                                onSetAppExcluded = onSetNotifAppExcluded
                            )

                            PowerModulesCategoryCard(
                                modules = uiState.backpackFirewall.modules,
                                onToggleModule = onToggleModule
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
                // Single-Column Native Scrollable Flow for Mobile
                item {
                    ConnectionAndRoleCategoryCard(
                        formFactor = uiState.deviceFormFactor,
                        topologyMode = uiState.topologyMode,
                        connectionPriority = uiState.connectionPriority,
                        hotspotAutoWakeEnabled = uiState.hotspotAutoWakeEnabled,
                        allowHotspotPasswordSharing = uiState.allowHotspotPasswordSharing,
                        pauseForBankingAppsEnabled = uiState.pauseForBankingAppsEnabled,
                        onTopologyModeChange = onTopologyModeChange,
                        onConnectionPriorityChange = onConnectionPriorityChange,
                        onHotspotAutoWakeChange = onHotspotAutoWakeChange,
                        onAllowHotspotPasswordSharingChange = onAllowHotspotPasswordSharingChange,
                        onPauseForBankingAppsChange = onPauseForBankingAppsChange
                    )
                }

                item {
                    HostNotificationFilterCard(
                        filterMode = uiState.notificationFilterMode,
                        installedApps = uiState.installedApps,
                        allowedPackages = uiState.allowedNotificationPackages,
                        hiddenPackages = uiState.hiddenNotificationPackages,
                        isListenerConnected = uiState.isNotificationListenerConnected,
                        isLoadingApps = uiState.isLoadingInstalledApps,
                        onLoadApps = onLoadNotificationApps,
                        onSelectFilterMode = onSelectNotifFilterMode,
                        onSetAppAllowed = onSetNotifAppAllowed,
                        onSetAppExcluded = onSetNotifAppExcluded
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
                        onToggleModule = onToggleModule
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

            // System Readiness & Permissions Checklist (Expandable Inline Section)
            item {
                ExpandableCategoryRowCard(
                    title = "System Readiness & Permissions Checklist",
                    subtitle = "",
                    icon = Icons.Outlined.VerifiedUser,
                    badgeText = if (totalCapabilities > 0) "$readyCount/$totalCapabilities Ready" else null,
                    expanded = readinessExpanded,
                    onToggleExpand = { readinessExpanded = !readinessExpanded },
                    rowTestTag = "readiness_section_toggle"
                ) {
                    ReadinessScreen(
                        capabilities = uiState.capabilities,
                        hotspotWarning = hotspotWarning,
                        batteryOptimizationIntent = batteryOptimizationIntent,
                        hotspotSettingsIntent = hotspotSettingsIntent,
                        dndPolicyIntent = dndPolicyIntent,
                        isCompact = isCompact,
                        onRequestRuntimePermissions = onRequestRuntimePermissions,
                        onRefresh = onRefreshReadiness
                    )
                }
            }

            // User-Friendly Connection Health & Deep-Sleep Keep-Alive (Replaces raw Developer Diagnostics & Packet Inspector)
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
        }
    }
}
