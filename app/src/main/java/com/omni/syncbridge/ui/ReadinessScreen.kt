package com.omni.syncbridge.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Simplified System Readiness & Permissions Checklist (fixes Screenshot 5):
 * Replaces verbose multi-sentence explanations and long button labels with concise 1-line rows
 * and short 1-2 word buttons ("Grant All", "Hotspot", "Set Role").
 */
@Composable
fun ReadinessScreen(
    capabilities: List<CapabilityStatus>,
    hotspotWarning: String,
    batteryOptimizationIntent: Intent,
    hotspotSettingsIntent: Intent,
    dndPolicyIntent: Intent,
    isCompact: Boolean,
    onRequestRuntimePermissions: () -> Unit,
    onRequestCapabilityPermissions: (String) -> Unit = { onRequestRuntimePermissions() },
    onRefresh: () -> Unit
) {
    val context = LocalContext.current

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Permissions & System Check",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                val readyCount = capabilities.count { it.isGranted }
                Text(
                    text = if (capabilities.isEmpty()) "All core checks ready" else "$readyCount of ${capabilities.size} checks ready",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.testTag("refresh_readiness_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Refresh system readiness"
                    )
                }
                FilledTonalButton(
                    onClick = onRequestRuntimePermissions,
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("grant_runtime_permissions_button")
                ) {
                    Text("Grant All", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Compact 1-line Hotspot Idle Setting Row
        OutlinedCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("hotspot_auto_off_warning_card"),
            shape = RoundedCornerShape(18.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Keep Hotspot Active When Idle",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Prevents hotspot auto-off in backpack",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilledTonalButton(
                    onClick = {
                        runCatching { context.startActivity(hotspotSettingsIntent) }
                        onRefresh()
                    },
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("open_hotspot_settings_button")
                ) {
                    Text("Hotspot", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        // Compact 1-line Optional Default Phone Role Row (replaces 6-line paragraph from Screenshot 5)
        val isDefaultDialerGranted = capabilities.firstOrNull { it.id == "default_dialer" }?.isGranted == true
        OutlinedCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("default_dialer_sms_info_card"),
            shape = RoundedCornerShape(18.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isDefaultDialerGranted) "Default Phone Role Active" else "Optional Call Audio Role",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Calls & SMS work without changing default apps",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilledTonalButton(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            )
                        }
                        onRefresh()
                    },
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("optional_grant_default_role_button")
                ) {
                    Text("Set Role", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        val orderedCapabilities = orderCapabilitiesForChecklist(capabilities)
        if (isCompact) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                orderedCapabilities.forEach { cap ->
                    CapabilityChecklistItem(
                        cap = cap,
                        batteryOptimizationIntent = batteryOptimizationIntent,
                        hotspotSettingsIntent = hotspotSettingsIntent,
                        dndPolicyIntent = dndPolicyIntent,
                        onRequestCapabilityPermissions = { onRequestCapabilityPermissions(cap.id) },
                        onRefresh = onRefresh,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                orderedCapabilities.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        pair.forEach { cap ->
                            CapabilityChecklistItem(
                                cap = cap,
                                batteryOptimizationIntent = batteryOptimizationIntent,
                                hotspotSettingsIntent = hotspotSettingsIntent,
                                dndPolicyIntent = dndPolicyIntent,
                                onRequestCapabilityPermissions = { onRequestCapabilityPermissions(cap.id) },
                                onRefresh = onRefresh,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (pair.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CapabilityChecklistItem(
    cap: CapabilityStatus,
    batteryOptimizationIntent: Intent,
    hotspotSettingsIntent: Intent,
    dndPolicyIntent: Intent,
    onRequestCapabilityPermissions: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.testTag("capability_card_${cap.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = cap.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = cap.detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (cap.isGranted) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "${cap.title} granted",
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier
                        .size(22.dp)
                        .testTag("capability_granted_icon_${cap.id}")
                )
            } else if (cap.isSystemSetting) {
                FilledTonalButton(
                    onClick = {
                        val intent = when (cap.id) {
                            "battery_opt" -> batteryOptimizationIntent
                            "dnd_policy" -> dndPolicyIntent
                            "hotspot_auto_off" -> hotspotSettingsIntent
                            "all_files" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                Intent(
                                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:${context.packageName}")
                                )
                            } else {
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            }
                            "notif_listener" -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                            else -> Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                        }
                        runCatching { context.startActivity(intent) }
                        onRefresh()
                    },
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("configure_${cap.id}_button")
                ) {
                    Text(if (cap.id == "default_dialer") "Role" else "Grant")
                }
            } else {
                FilledTonalButton(
                    onClick = onRequestCapabilityPermissions,
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("grant_${cap.id}_button")
                ) {
                    Text("Grant")
                }
            }
        }
    }
}

private val PriorityChecklistOrder = listOf(
    "battery_opt",
    "hotspot_auto_off",
    "bt_wifi_runtime",
    "calls_sms_runtime",
    "all_files",
    "mic_camera_runtime",
    "post_notifications",
    "notif_listener",
    "dnd_policy",
    "accessibility",
    "default_dialer"
)

private fun orderCapabilitiesForChecklist(capabilities: List<CapabilityStatus>): List<CapabilityStatus> {
    val rankMap = PriorityChecklistOrder.withIndex().associate { it.value to it.index }
    return capabilities.sortedBy { rankMap[it.id] ?: Int.MAX_VALUE }
}
