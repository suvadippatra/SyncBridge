package com.omni.syncbridge.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.outlined.Message
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.AudioEngineState
import com.omni.syncbridge.BridgeModuleKeys
import com.omni.syncbridge.HeadphoneHandoffState
import com.omni.syncbridge.HeadphoneRoutingMode
import com.omni.syncbridge.PowerSavingModules
import com.omni.syncbridge.TopologyMode
import com.omni.syncbridge.data.ConnectionPriority
import com.omni.syncbridge.data.DeviceFormFactor
import com.omni.syncbridge.ui.theme.AppFontPreset
import com.omni.syncbridge.ui.theme.AppThemeMode
import com.omni.syncbridge.ui.theme.MaterialThemePalette

/**
 * Reusable Popup Menu Selector Row for 3-4 option settings (Role, Transport, Headphones, Theme, Font).
 * Keeps the single-page Settings list compact and scannable.
 */
@Composable
fun <T> SettingsPopupMenuRow(
    title: String,
    selectedValue: T,
    selectedLabel: String,
    options: List<Pair<T, String>>,
    onOptionSelected: (T) -> Unit,
    rowTestTag: String,
    optionTagPrefix: String = ""
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable { menuExpanded = true }
            .padding(vertical = 4.dp)
            .testTag(rowTestTag),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Box {
            FilledTonalButton(
                onClick = { menuExpanded = true },
                shape = RoundedCornerShape(999.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    text = selectedLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Default.ArrowDropDown,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }

            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false }
            ) {
                options.forEach { (option, label) ->
                    val isSelected = option == selectedValue
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = label,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            )
                        },
                        leadingIcon = if (isSelected) {
                            {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        } else null,
                        onClick = {
                            onOptionSelected(option)
                            menuExpanded = false
                        },
                        modifier = if (optionTagPrefix.isNotBlank()) {
                            Modifier.testTag("${optionTagPrefix}_${option.toString().lowercase()}")
                        } else {
                            Modifier
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun ConnectionAndRoleCategoryCard(
    formFactor: DeviceFormFactor,
    topologyMode: TopologyMode,
    connectionPriority: ConnectionPriority,
    hotspotAutoWakeEnabled: Boolean,
    allowHotspotPasswordSharing: Boolean = false,
    pauseForBankingAppsEnabled: Boolean = true,
    allowReceiverStudioBroadcast: Boolean = false,
    autoCopyIncomingOtp: Boolean = true,
    twoWayNotificationDismissSync: Boolean = true,
    requireFileAcceptConfirmation: Boolean = false,
    autoPlayOpenGroupAudio: Boolean = true,
    onTopologyModeChange: (TopologyMode) -> Unit,
    onConnectionPriorityChange: (ConnectionPriority) -> Unit,
    onHotspotAutoWakeChange: (Boolean) -> Unit,
    onAllowHotspotPasswordSharingChange: (Boolean) -> Unit = {},
    onPauseForBankingAppsChange: (Boolean) -> Unit = {},
    onAllowReceiverStudioBroadcastChange: (Boolean) -> Unit = {},
    onAutoCopyIncomingOtpChange: (Boolean) -> Unit = {},
    onTwoWayNotificationDismissSyncChange: (Boolean) -> Unit = {},
    onRequireFileAcceptConfirmationChange: (Boolean) -> Unit = {},
    onAutoPlayOpenGroupAudioChange: (Boolean) -> Unit = {}
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_category_connection"),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "CONNECTION & ROLE",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.testTag("form_factor_chip")
                ) {
                    Text(
                        text = formFactor.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            val effectiveRole = if (topologyMode == TopologyMode.SIMULTANEOUS) TopologyMode.HOST else topologyMode
            SettingsPopupMenuRow(
                title = "Device Role",
                selectedValue = effectiveRole,
                selectedLabel = effectiveRole.label,
                options = listOf(
                    TopologyMode.HOST to "Host (Shares SIM & Media)",
                    TopologyMode.RECEIVER to "Receiver (Companion)"
                ),
                onOptionSelected = onTopologyModeChange,
                rowTestTag = "settings_popup_device_role",
                optionTagPrefix = "topology_mode"
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            MinimalistSwitchRow(
                icon = Icons.Default.WifiTethering,
                title = "Hotspot Auto-Wake via Bluetooth",
                checked = hotspotAutoWakeEnabled,
                onCheckedChange = onHotspotAutoWakeChange,
                switchTestTag = "hotspot_auto_wake_switch"
            )

            MinimalistSwitchRow(
                icon = Icons.Default.Shield,
                title = "Share Hotspot Password",
                checked = allowHotspotPasswordSharing,
                onCheckedChange = onAllowHotspotPasswordSharingChange,
                switchTestTag = "allow_hotspot_password_sharing_switch"
            )

            MinimalistSwitchRow(
                icon = Icons.Default.Shield,
                title = "Pause Capture in Banking Apps",
                checked = pauseForBankingAppsEnabled,
                onCheckedChange = onPauseForBankingAppsChange,
                switchTestTag = "pause_for_banking_apps_switch"
            )

            if (topologyMode == TopologyMode.HOST || topologyMode == TopologyMode.SIMULTANEOUS) {
                MinimalistSwitchRow(
                    icon = Icons.Default.GraphicEq,
                    title = "Allow Receivers to Start Broadcasts",
                    checked = allowReceiverStudioBroadcast,
                    onCheckedChange = onAllowReceiverStudioBroadcastChange,
                    switchTestTag = "allow_receiver_studio_broadcast_switch"
                )
            }

            MinimalistSwitchRow(
                icon = Icons.AutoMirrored.Filled.VolumeUp,
                title = "Auto-Play Open Group Audio",
                checked = autoPlayOpenGroupAudio,
                onCheckedChange = onAutoPlayOpenGroupAudioChange,
                switchTestTag = "auto_play_open_group_audio_switch"
            )

            MinimalistSwitchRow(
                icon = Icons.Default.ContentCopy,
                title = "Auto-Copy Incoming OTP to Clipboard",
                checked = autoCopyIncomingOtp,
                onCheckedChange = onAutoCopyIncomingOtpChange,
                switchTestTag = "auto_copy_incoming_otp_switch"
            )

            MinimalistSwitchRow(
                icon = Icons.Default.NotificationsOff,
                title = "2-Way Notification Dismiss Sync",
                checked = twoWayNotificationDismissSync,
                onCheckedChange = onTwoWayNotificationDismissSyncChange,
                switchTestTag = "two_way_notif_dismiss_sync_switch"
            )

            MinimalistSwitchRow(
                icon = Icons.Default.Folder,
                title = "Ask Confirmation Before Saving Files",
                checked = requireFileAcceptConfirmation,
                onCheckedChange = onRequireFileAcceptConfirmationChange,
                switchTestTag = "require_file_accept_confirmation_switch"
            )
        }
    }
}

@Composable
fun HeadphoneRoutingCategoryCard(
    handoffState: HeadphoneHandoffState,
    backpackSpeakerFirewallEnabled: Boolean,
    onRoutingModeChange: (HeadphoneRoutingMode) -> Unit,
    onSelectHeadphone: (String, String?) -> Unit,
    onRefreshHeadphones: () -> Unit,
    onBackpackFirewallChange: (Boolean) -> Unit
) {
    val currentLabel = when (handoffState.routingMode) {
        HeadphoneRoutingMode.MULTIPOINT -> "Multipoint"
        HeadphoneRoutingMode.SINGLE_POINT_BYPASS -> "Single-Point"
        HeadphoneRoutingMode.DISABLED -> "Disabled"
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("headphone_mode_card"),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "HEADPHONE & CALL ROUTING",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                IconButton(
                    onClick = onRefreshHeadphones,
                    modifier = Modifier
                        .size(32.dp)
                        .testTag("refresh_headphones_button")
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh headsets", modifier = Modifier.size(18.dp))
                }
            }

            SettingsPopupMenuRow(
                title = "Headphone Mode",
                selectedValue = handoffState.routingMode,
                selectedLabel = currentLabel,
                options = listOf(
                    HeadphoneRoutingMode.MULTIPOINT to "Multipoint Dual-Pairing",
                    HeadphoneRoutingMode.SINGLE_POINT_BYPASS to "Single-Point Auto-Handover",
                    HeadphoneRoutingMode.DISABLED to "Disabled"
                ),
                onOptionSelected = onRoutingModeChange,
                rowTestTag = "settings_popup_headphone_mode",
                optionTagPrefix = "headphone_mode"
            )

            AnimatedVisibility(
                visible = handoffState.routingMode == HeadphoneRoutingMode.SINGLE_POINT_BYPASS,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("target_headphone_picker")
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Target Bluetooth Headphone (${handoffState.bondedAudioDevices.size} bonded)",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (handoffState.bondedAudioDevices.isEmpty()) {
                            Text(
                                text = "No bonded Bluetooth audio devices detected.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            handoffState.bondedAudioDevices.forEach { dev ->
                                val isTarget = dev.macAddress == handoffState.targetHeadphoneMac
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable { onSelectHeadphone(dev.macAddress, dev.name) }
                                        .padding(vertical = 4.dp, horizontal = 4.dp)
                                        .testTag("bonded_headphone_${dev.macAddress}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    RadioButton(
                                        selected = isTarget,
                                        onClick = { onSelectHeadphone(dev.macAddress, dev.name) }
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = dev.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = dev.macAddress,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            MinimalistSwitchRow(
                icon = Icons.Default.Shield,
                title = "Backpack Loudspeaker Guard",
                checked = backpackSpeakerFirewallEnabled,
                onCheckedChange = onBackpackFirewallChange,
                switchTestTag = "backpack_speaker_firewall_switch"
            )
        }
    }
}

private data class SettingsModuleMeta(
    val key: String,
    val title: String,
    val icon: ImageVector
)

private val PowerModuleItems = listOf(
    SettingsModuleMeta(
        key = BridgeModuleKeys.TRUECALLER_SCRAPER,
        title = "Truecaller Caller ID Reader",
        icon = Icons.Outlined.Call
    )
)

private fun moduleStateForKey(modules: PowerSavingModules, key: String): Boolean = when (key) {
    BridgeModuleKeys.TRUECALLER_SCRAPER -> modules.isTruecallerScraperEnabled
    BridgeModuleKeys.SINGLE_HEADPHONE_BYPASS -> modules.isSingleHeadphoneBypassEnabled
    else -> false
}

@Composable
fun PowerModulesCategoryCard(
    modules: PowerSavingModules,
    onToggleModule: (String, Boolean) -> Unit,
    onOpenDedicatedPage: (() -> Unit)? = null,
    powerTaskGate: com.omni.syncbridge.power.PowerTaskGateState = com.omni.syncbridge.power.PowerTaskGateState(),
    osCapabilities: com.omni.syncbridge.power.AndroidOsCapabilityReport = com.omni.syncbridge.power.AndroidVersionCapabilityGate.evaluateCurrentDevice(),
    onToggleLowBatteryGate: (Boolean) -> Unit = {}
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_category_power_modules"),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "EXTRA CONTROLS & BATTERY GATE",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                if (onOpenDedicatedPage != null) {
                    AssistChip(
                        onClick = onOpenDedicatedPage,
                        shape = RoundedCornerShape(999.dp),
                        label = { Text("Dedicated Page") },
                        modifier = Modifier.testTag("open_power_modules_page_button")
                    )
                }
            }

            // Low-Battery Power Task Gate (<= 20% or System Battery Saver) — flat row without nested box
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { onToggleLowBatteryGate(!powerTaskGate.autoGateEnabled) }
                    .padding(vertical = 2.dp)
                    .testTag("low_battery_task_gate_card"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.BatterySaver,
                    contentDescription = "Low-Battery Sync Gate",
                    tint = if (powerTaskGate.autoGateEnabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                Text(
                    text = "Low-Battery Sync Gate (≤20%)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = powerTaskGate.autoGateEnabled,
                    onCheckedChange = onToggleLowBatteryGate,
                    modifier = Modifier.testTag("low_battery_gate_switch")
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))

            PowerModuleItems.forEachIndexed { index, item ->
                val enabled = moduleStateForKey(modules, item.key)
                if (index > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onToggleModule(item.key, !enabled) }
                        .padding(vertical = 2.dp)
                        .testTag("module_card_${item.key}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = item.title,
                        tint = if (enabled) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = enabled,
                        onCheckedChange = { checked -> onToggleModule(item.key, checked) },
                        modifier = Modifier.testTag("module_switch_${item.key}")
                    )
                }
            }
        }
    }
}

@Composable
fun AppearanceAndAudioCategoryCard(
    themeMode: AppThemeMode,
    fontPreset: AppFontPreset,
    dynamicColor: Boolean,
    audioState: AudioEngineState,
    dismissedPreFlightBanner: Boolean,
    onThemeModeChange: (AppThemeMode) -> Unit,
    onFontPresetChange: (AppFontPreset) -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
    materialPalette: MaterialThemePalette = MaterialThemePalette.COBALT_BRIDGE,
    onMaterialPaletteChange: (MaterialThemePalette) -> Unit = {},
    onMasterDelayChange: (Long) -> Unit = {},
    onActionDelayChange: (Long) -> Unit = {},
    onDismissPreFlightChange: (Boolean) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_category_appearance"),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "APPEARANCE & MATERIAL THEME",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )

            SettingsPopupMenuRow(
                title = "Theme Mode",
                selectedValue = themeMode,
                selectedLabel = themeMode.label,
                options = AppThemeMode.entries.map { it to it.label },
                onOptionSelected = onThemeModeChange,
                rowTestTag = "settings_popup_theme_mode",
                optionTagPrefix = "theme_mode"
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            SettingsPopupMenuRow(
                title = "Typography Style",
                selectedValue = fontPreset,
                selectedLabel = fontPreset.label,
                options = AppFontPreset.entries.map { it to it.label },
                onOptionSelected = onFontPresetChange,
                rowTestTag = "settings_popup_font_preset",
                optionTagPrefix = "font_preset"
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { onDynamicColorChange(!dynamicColor) },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Material You (Wallpaper)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = dynamicColor,
                    onCheckedChange = onDynamicColorChange,
                    modifier = Modifier.testTag("dynamic_color_switch")
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .testTag("material_palette_picker_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                MaterialThemePalette.entries.forEach { palette ->
                    val isSelected = !dynamicColor && materialPalette == palette
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onMaterialPaletteChange(palette) }
                            .padding(horizontal = 4.dp, vertical = 4.dp)
                            .testTag("material_palette_${palette.name.lowercase()}")
                            .semantics { contentDescription = "${palette.label} Material palette" }
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .border(
                                    width = if (isSelected) 2.5.dp else 1.dp,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                                    },
                                    shape = CircleShape
                                )
                                .padding(4.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(palette.seedColor)
                            ) {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            text = palette.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ExpandableCategoryRowCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    badgeText: String? = null,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    rowTestTag: String,
    content: @Composable ColumnScope.() -> Unit
) {
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "expand_chevron"
    )

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 60.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .clickable { onToggleExpand() }
                    .padding(horizontal = 18.dp, vertical = 14.dp)
                    .testTag(rowTestTag),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (expanded) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = title,
                            tint = if (expanded) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (!badgeText.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                    modifier = Modifier.rotate(chevronRotation),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 18.dp, bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    content()
                }
            }
        }
    }
}

@Composable
fun MinimalistSwitchRow(
    icon: ImageVector,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    switchTestTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            tint = if (checked) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(switchTestTag)
        )
    }
}

/**
 * Google Pixel Settings-style clean single-line category row (Icon + Title).
 */
@Composable
fun PixelSettingsCategoryRow(
    title: String,
    icon: ImageVector,
    selected: Boolean = false,
    onClick: () -> Unit,
    rowTestTag: String
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .clickable(onClick = onClick)
            .testTag(rowTestTag),
        shape = RoundedCornerShape(24.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 58.dp)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                modifier = Modifier.size(38.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = title,
                        tint = if (selected) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
fun NetworkAndHotspotSettingsCard(
    hotspotAutoWakeEnabled: Boolean,
    allowHotspotPasswordSharing: Boolean,
    backgroundAutoReconnectDefault: Boolean = true,
    wakeOnDemandCommandsEnabled: Boolean = true,
    showDeviceLatencyTelemetry: Boolean = false,
    onHotspotAutoWakeChange: (Boolean) -> Unit,
    onAllowHotspotPasswordSharingChange: (Boolean) -> Unit,
    onBackgroundAutoReconnectChange: (Boolean) -> Unit = {},
    onWakeOnDemandCommandsChange: (Boolean) -> Unit = {},
    onShowDeviceLatencyTelemetryChange: (Boolean) -> Unit = {}
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_subpage_network"),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {

            MinimalistSwitchRow(
                icon = Icons.Default.Timeline,
                title = "Show Device Latency",
                checked = showDeviceLatencyTelemetry,
                onCheckedChange = onShowDeviceLatencyTelemetryChange,
                switchTestTag = "show_device_latency_telemetry_switch"
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            MinimalistSwitchRow(
                icon = Icons.Outlined.Autorenew,
                title = "Auto-Reconnect Default Device",
                checked = backgroundAutoReconnectDefault,
                onCheckedChange = onBackgroundAutoReconnectChange,
                switchTestTag = "background_auto_reconnect_default_switch"
            )

            MinimalistSwitchRow(
                icon = Icons.Outlined.Call,
                title = "Wake & Queue Calls, SMS & Files",
                checked = wakeOnDemandCommandsEnabled,
                onCheckedChange = onWakeOnDemandCommandsChange,
                switchTestTag = "wake_on_demand_commands_switch"
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            MinimalistSwitchRow(
                icon = Icons.Default.WifiTethering,
                title = "Hotspot Auto-Wake via Bluetooth",
                checked = hotspotAutoWakeEnabled,
                onCheckedChange = onHotspotAutoWakeChange,
                switchTestTag = "hotspot_auto_wake_switch"
            )

            MinimalistSwitchRow(
                icon = Icons.Default.Shield,
                title = "Share Hotspot Password",
                checked = allowHotspotPasswordSharing,
                onCheckedChange = onAllowHotspotPasswordSharingChange,
                switchTestTag = "allow_hotspot_password_sharing_switch"
            )
        }
    }
}

@Composable
fun NotificationsAndOtpSettingsCard(
    autoCopyIncomingOtp: Boolean,
    twoWayNotificationDismissSync: Boolean,
    onAutoCopyIncomingOtpChange: (Boolean) -> Unit,
    onTwoWayNotificationDismissSyncChange: (Boolean) -> Unit,
    onOpenAppFilterPage: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_subpage_notifications"),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MinimalistSwitchRow(
                icon = Icons.Default.ContentCopy,
                title = "Auto-Copy Incoming OTP",
                checked = autoCopyIncomingOtp,
                onCheckedChange = onAutoCopyIncomingOtpChange,
                switchTestTag = "auto_copy_incoming_otp_switch"
            )

            MinimalistSwitchRow(
                icon = Icons.Default.NotificationsOff,
                title = "2-Way Notification Dismiss",
                checked = twoWayNotificationDismissSync,
                onCheckedChange = onTwoWayNotificationDismissSyncChange,
                switchTestTag = "two_way_notif_dismiss_sync_switch"
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { onOpenAppFilterPage() }
                    .padding(vertical = 4.dp)
                    .testTag("open_notif_app_filter_button"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "App Notification Filter",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                FilledTonalButton(
                    onClick = onOpenAppFilterPage,
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text("Configure", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun ProAdvancedSettingsCard(
    pauseForBankingAppsEnabled: Boolean,
    allowReceiverStudioBroadcast: Boolean,
    requireFileAcceptConfirmation: Boolean,
    onPauseForBankingAppsChange: (Boolean) -> Unit,
    onAllowReceiverStudioBroadcastChange: (Boolean) -> Unit,
    onRequireFileAcceptConfirmationChange: (Boolean) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_subpage_pro_security"),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {

            MinimalistSwitchRow(
                icon = Icons.Default.Shield,
                title = "Pause Capture in Banking Apps",
                checked = pauseForBankingAppsEnabled,
                onCheckedChange = onPauseForBankingAppsChange,
                switchTestTag = "pause_for_banking_apps_switch"
            )

            MinimalistSwitchRow(
                icon = Icons.Default.GraphicEq,
                title = "Allow Receivers to Start Broadcasts",
                checked = allowReceiverStudioBroadcast,
                onCheckedChange = onAllowReceiverStudioBroadcastChange,
                switchTestTag = "allow_receiver_studio_broadcast_switch"
            )

            MinimalistSwitchRow(
                icon = Icons.Default.Folder,
                title = "Confirm Before Saving Files",
                checked = requireFileAcceptConfirmation,
                onCheckedChange = onRequireFileAcceptConfirmationChange,
                switchTestTag = "require_file_accept_confirmation_switch"
            )
        }
    }
}

@Composable
fun VoiceAnnouncementSettingsCard(
    announceCallerIdOnReceiver: Boolean,
    announceCallerIdOnHostAccessories: Boolean,
    autoReadIncomingSmsAloud: Boolean,
    onAnnounceCallerIdOnReceiverChange: (Boolean) -> Unit,
    onAnnounceCallerIdOnHostAccessoriesChange: (Boolean) -> Unit,
    onAutoReadIncomingSmsAloudChange: (Boolean) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_category_voice_announcements"),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "CALLER ID & SMS VOICE ANNOUNCEMENTS",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )

            MinimalistSwitchRow(
                icon = Icons.Outlined.RecordVoiceOver,
                title = "Announce Caller ID on Receiver Devices",
                checked = announceCallerIdOnReceiver,
                onCheckedChange = onAnnounceCallerIdOnReceiverChange,
                switchTestTag = "announce_caller_id_receiver_switch"
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            MinimalistSwitchRow(
                icon = Icons.AutoMirrored.Filled.VolumeUp,
                title = "Announce Caller ID on Host Audio Accessories",
                checked = announceCallerIdOnHostAccessories,
                onCheckedChange = onAnnounceCallerIdOnHostAccessoriesChange,
                switchTestTag = "announce_caller_id_host_accessories_switch"
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            MinimalistSwitchRow(
                icon = Icons.AutoMirrored.Outlined.Message,
                title = "Convert Incoming SMS & Texts to Voice",
                checked = autoReadIncomingSmsAloud,
                onCheckedChange = onAutoReadIncomingSmsAloudChange,
                switchTestTag = "auto_read_incoming_sms_aloud_switch"
            )
        }
    }
}


