package com.omni.syncbridge.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.HeadphoneRoutingMode
import com.omni.syncbridge.data.ConnectionPriority
import com.omni.syncbridge.data.NotificationFilterMode
import com.omni.syncbridge.TopologyMode
import com.omni.syncbridge.ui.theme.AppFontPreset
import com.omni.syncbridge.ui.theme.AppThemeMode

private data class ButtonHelpEntry(
    val buttonName: String,
    val description: String
)

private val MinimalButtonHelpItems = listOf(
    ButtonHelpEntry("Host / Receiver Role", "Switches this device between Host (serves SIM calls, SMS, notifications, and files) and Receiver (controls them remotely)."),
    ButtonHelpEntry("Pair via QR Code", "Generates an offline QR payload with Bluetooth MAC and IP, or scans a peer's QR code for 1-step pairing."),
    ButtonHelpEntry("Device Workspace (Phone / Files / Notifs / Link)", "Tap any connected or saved device card to open its dedicated Phone, Files, Mirrored Notifications, and 3-Tier Link tabs. Long-press to Make Default, Rename, Disconnect, or Remove."),
    ButtonHelpEntry("3-Tier Connection Escalation", "Starts with low-power Bluetooth RFCOMM, upgrades on demand to Wi-Fi Direct P2P, and switches cleanly to System Tethered Hotspot when internet sharing or top speed is needed."),
    ButtonHelpEntry("Notification Mirroring (Choose / Exclude / Paused)", "Opt-in Host mirroring lets you pick allowed apps, exclude specific apps, or pause mirroring. Search any installed app by name or package without scrolling."),
    ButtonHelpEntry("Backpack Mode (Local / Remote / Off)", "Off disables silent firewall everywhere. Local arms AMOLED lock and mutes loudspeakers unless a Bluetooth headset is connected. Remote arms Backpack Mode on the bagged peer."),
    ButtonHelpEntry("Multipoint vs Single-Point vs Disabled", "Multipoint keeps both devices paired to dual-device headsets. Single-Point moves one headset MAC between Hand Phone and SIM Host on incoming calls."),
    ButtonHelpEntry("Modular Battery-Saving Switches", "Independently disables unused Audio Engine, HTTP File Server, Truecaller Scraper, SMS Sync, or Background Heartbeat Auto-Heal listeners."),
    ButtonHelpEntry("Clock Sync & Delay Sliders", "Sync Clocks measures latency between devices. Action Lead Delay schedules synced Play/Pause events, Master Speaker Delay aligns buffer latency, and per-device sliders tune phase."),
    ButtonHelpEntry("Phone (Standard System Dialer & SMS)", "Works without replacing your default Dialer or SMS app: dials/answers calls, syncs contacts & recents with 30-item pagination, sends SMS immediately, and copies OTP codes.")
)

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
    var helpExpanded by rememberSaveable { mutableStateOf(false) }

    val horizontalPadding = if (isCompact) 16.dp else 24.dp
    val readyCount = uiState.capabilities.count { it.isGranted }
    val totalCapabilities = uiState.capabilities.size

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_lazy_column"),
        contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (isExpanded) {
            // Full 2-Column Layout for Tablets & Desktop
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

        // Category 4: System Readiness & Permissions Checklist (Expandable Inline Section)
        item {
            ExpandableCategoryRowCard(
                title = "System Readiness & Permissions Checklist",
                subtitle = "Battery optimization, Hotspot auto-off, Notification Listener, Accessibility, All Files & Default Dialer role",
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

        // Expandable Minimalist Button Help Guide
        item {
            ExpandableCategoryRowCard(
                title = "Quick Help & Button Guide",
                subtitle = "Concise descriptions for every SyncBridge control and mode",
                icon = Icons.AutoMirrored.Outlined.HelpOutline,
                expanded = helpExpanded,
                onToggleExpand = { helpExpanded = !helpExpanded },
                rowTestTag = "help_section_toggle"
            ) {
                MinimalHelpList(isExpanded = isExpanded)
            }
        }

        // Collapsed Developer Diagnostics & Packet Inspector Row at the very bottom
        item {
            ExpandableCategoryRowCard(
                title = "Developer Diagnostics & Packet Inspector",
                subtitle = if (uiState.developerDiagnosticsEnabled) {
                    "Showing raw TX/RX frame counters and live protocol packet stream"
                } else {
                    "Collapsed for daily use · Tap to inspect raw TX/RX counters and wire packets"
                },
                icon = Icons.Outlined.BugReport,
                badgeText = if (uiState.developerDiagnosticsEnabled) "Active" else null,
                expanded = uiState.developerDiagnosticsEnabled,
                onToggleExpand = {
                    onDeveloperDiagnosticsChange(!uiState.developerDiagnosticsEnabled)
                },
                rowTestTag = "developer_diagnostics_row"
            ) {
                ProtocolScreen(
                    uiState = uiState,
                    isExpanded = isExpanded,
                    onSelectKind = onSelectPacketKind
                )
            }
        }
    }
}

@Composable
private fun MinimalHelpList(isExpanded: Boolean) {
    if (isExpanded) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MinimalButtonHelpItems.chunked(2).forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    pair.forEach { item ->
                        HelpItemCard(item = item, modifier = Modifier.weight(1f))
                    }
                    if (pair.size == 1) {
                        androidx.compose.foundation.layout.Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MinimalButtonHelpItems.forEach { item ->
                HelpItemCard(item = item, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun HelpItemCard(
    item: ButtonHelpEntry,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = item.buttonName,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = item.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
