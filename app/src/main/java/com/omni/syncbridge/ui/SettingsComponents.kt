package com.omni.syncbridge.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material.icons.automirrored.outlined.Message
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.HeadsetOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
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
import kotlin.math.roundToLong

@Composable
fun ConnectionAndRoleCategoryCard(
    formFactor: DeviceFormFactor,
    topologyMode: TopologyMode,
    connectionPriority: ConnectionPriority,
    hotspotAutoWakeEnabled: Boolean,
    allowHotspotPasswordSharing: Boolean = false,
    pauseForBankingAppsEnabled: Boolean = true,
    onTopologyModeChange: (TopologyMode) -> Unit,
    onConnectionPriorityChange: (ConnectionPriority) -> Unit,
    onHotspotAutoWakeChange: (Boolean) -> Unit,
    onAllowHotspotPasswordSharingChange: (Boolean) -> Unit = {},
    onPauseForBankingAppsChange: (Boolean) -> Unit = {}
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
            verticalArrangement = Arrangement.spacedBy(10.dp)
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
                AssistChip(
                    onClick = {},
                    shape = RoundedCornerShape(999.dp),
                    label = { Text(formFactor.label, maxLines = 1) },
                    modifier = Modifier.testTag("form_factor_chip")
                )
            }

            Text(
                text = "Device Role",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val modes = listOf(
                    Pair(TopologyMode.SIMULTANEOUS, "Simultaneous Mesh (Host + Receiver)"),
                    Pair(TopologyMode.HOST, "Primary Hub (SIM & Media Host)"),
                    Pair(TopologyMode.RECEIVER, "Secondary Companion")
                )
                modes.forEach { (mode, title) ->
                    MinimalistRadioRow(
                        title = title,
                        selected = topologyMode == mode,
                        onClick = { onTopologyModeChange(mode) },
                        modifier = Modifier.testTag("topology_mode_${mode.name.lowercase()}")
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            Text(
                text = "Transport Priority",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val priorities = listOf(
                    Pair(ConnectionPriority.WIFI_HOTSPOT_FIRST, "Wi-Fi / Hotspot First (Fastest)"),
                    Pair(ConnectionPriority.WIFI_DIRECT_FIRST, "Wi-Fi Direct P2P"),
                    Pair(ConnectionPriority.BLUETOOTH_LOW_POWER, "Bluetooth Only (Battery Saver)")
                )
                priorities.forEach { (priority, title) ->
                    MinimalistRadioRow(
                        title = title,
                        selected = connectionPriority == priority,
                        onClick = { onConnectionPriorityChange(priority) },
                        modifier = Modifier.testTag("connection_priority_${priority.name.lowercase()}")
                    )
                }
            }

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
                title = "Share Hotspot Password with Paired Devices",
                checked = allowHotspotPasswordSharing,
                onCheckedChange = onAllowHotspotPasswordSharingChange,
                switchTestTag = "allow_hotspot_password_sharing_switch"
            )

            MinimalistSwitchRow(
                icon = Icons.Default.Shield,
                title = "Pause Capture in Banking & UPI Apps",
                checked = pauseForBankingAppsEnabled,
                onCheckedChange = onPauseForBankingAppsChange,
                switchTestTag = "pause_for_banking_apps_switch"
            )
        }
    }
}

private data class HeadphoneRoutingOption(
    val mode: HeadphoneRoutingMode,
    val title: String,
    val icon: ImageVector
)

@Composable
fun HeadphoneRoutingCategoryCard(
    handoffState: HeadphoneHandoffState,
    backpackSpeakerFirewallEnabled: Boolean,
    onRoutingModeChange: (HeadphoneRoutingMode) -> Unit,
    onSelectHeadphone: (String, String?) -> Unit,
    onRefreshHeadphones: () -> Unit,
    onBackpackFirewallChange: (Boolean) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("headphone_mode_card"),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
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
                    modifier = Modifier.testTag("refresh_headphones_button")
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh bonded headsets")
                }
            }

            val routingModes = listOf(
                HeadphoneRoutingOption(
                    mode = HeadphoneRoutingMode.MULTIPOINT,
                    title = "Multipoint Dual-Pairing",
                    icon = Icons.Default.BluetoothAudio
                ),
                HeadphoneRoutingOption(
                    mode = HeadphoneRoutingMode.SINGLE_POINT_BYPASS,
                    title = "Single-Point Auto-Handover Bypass",
                    icon = Icons.Default.Headset
                ),
                HeadphoneRoutingOption(
                    mode = HeadphoneRoutingMode.DISABLED,
                    title = "Disabled",
                    icon = Icons.Default.HeadsetOff
                )
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                routingModes.forEach { (mode, title, icon) ->
                    val selected = handoffState.routingMode == mode
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .clickable { onRoutingModeChange(mode) }
                            .testTag("headphone_mode_${mode.name.lowercase()}"),
                        shape = RoundedCornerShape(20.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                            }
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { onRoutingModeChange(mode) }
                            )
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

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
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Target Bluetooth Headphone",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "${handoffState.bondedAudioDevices.size} bonded",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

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
                title = "Backpack Mode Loudspeaker Guard",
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
        key = BridgeModuleKeys.AUDIO_ENGINE,
        title = "Multi-Speaker Audio Engine",
        icon = Icons.Outlined.GraphicEq
    ),
    SettingsModuleMeta(
        key = BridgeModuleKeys.FILE_SERVER,
        title = "Wireless File Server",
        icon = Icons.Outlined.FolderOpen
    ),
    SettingsModuleMeta(
        key = BridgeModuleKeys.TRUECALLER_SCRAPER,
        title = "Truecaller Caller ID Reader",
        icon = Icons.Outlined.Call
    ),
    SettingsModuleMeta(
        key = BridgeModuleKeys.SMS_SYNC,
        title = "Real-Time SMS & OTP Relay",
        icon = Icons.AutoMirrored.Outlined.Message
    ),
    SettingsModuleMeta(
        key = BridgeModuleKeys.HEARTBEAT_AUTO_HEAL,
        title = "Background Heartbeat Auto-Heal",
        icon = Icons.Outlined.Autorenew
    )
)

private fun moduleStateForKey(modules: PowerSavingModules, key: String): Boolean = when (key) {
    BridgeModuleKeys.AUDIO_ENGINE -> modules.isAudioEngineEnabled
    BridgeModuleKeys.FILE_SERVER -> modules.isFileServerEnabled
    BridgeModuleKeys.TRUECALLER_SCRAPER -> modules.isTruecallerScraperEnabled
    BridgeModuleKeys.SMS_SYNC -> modules.isSmsSyncEnabled
    BridgeModuleKeys.HEARTBEAT_AUTO_HEAL -> modules.isHeartbeatAutoHealEnabled
    else -> false
}

@Composable
fun PowerModulesCategoryCard(
    modules: PowerSavingModules,
    onToggleModule: (String, Boolean) -> Unit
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
            Text(
                text = "MODULAR BATTERY SWITCHES",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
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
    onMasterDelayChange: (Long) -> Unit,
    onActionDelayChange: (Long) -> Unit,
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "APPEARANCE & TYPOGRAPHY",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )

            Text(
                text = "Theme Mode",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val modes = AppThemeMode.entries
                modes.forEachIndexed { idx, mode ->
                    SegmentedButton(
                        selected = themeMode == mode,
                        onClick = { onThemeModeChange(mode) },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = modes.size),
                        modifier = Modifier.testTag("theme_mode_${mode.name.lowercase()}")
                    ) {
                        Text(mode.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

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
                    "Material You Dynamic Wallpaper Colors",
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

            Text(
                text = "Typography Style",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val presets = AppFontPreset.entries
                presets.forEachIndexed { idx, preset ->
                    SegmentedButton(
                        selected = fontPreset == preset,
                        onClick = { onFontPresetChange(preset) },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = presets.size),
                        modifier = Modifier.testTag("font_preset_${preset.name.lowercase()}")
                    ) {
                        Text(preset.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            Text(
                text = "Studio Sync Timing",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Action Lead Delay", style = MaterialTheme.typography.bodyMedium)
                Text("${audioState.actionDelayMs} ms", style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
            }
            Slider(
                value = audioState.actionDelayMs.toFloat(),
                onValueChange = { onActionDelayChange(it.roundToLong()) },
                valueRange = 50f..500f,
                modifier = Modifier.testTag("settings_action_delay_slider")
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Master Speaker Delay", style = MaterialTheme.typography.bodyMedium)
                Text("${audioState.masterSpeakerDelayMs} ms", style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
            }
            Slider(
                value = audioState.masterSpeakerDelayMs.toFloat(),
                onValueChange = { onMasterDelayChange(it.roundToLong()) },
                valueRange = 0f..500f,
                modifier = Modifier.testTag("settings_master_delay_slider")
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { onDismissPreFlightChange(!dismissedPreFlightBanner) },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Show Setup Reminder on Devices Tab",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = !dismissedPreFlightBanner,
                    onCheckedChange = { show -> onDismissPreFlightChange(!show) },
                    modifier = Modifier.testTag("show_preflight_banner_switch")
                )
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
private fun MinimalistRadioRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        RadioButton(
            selected = selected,
            onClick = onClick
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun MinimalistSwitchRow(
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
