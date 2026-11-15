package com.omni.syncbridge.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
 * Inline-embeddable System Readiness & Permissions Checklist.
 * Intentionally avoids nested scrollable lists so it renders inside Settings' LazyColumn
 * with single-layer horizontal padding and zero measurement conflicts.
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
    onRefresh: () -> Unit
) {
    val context = LocalContext.current

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "System Readiness",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                val readyCount = capabilities.count { it.isGranted }
                Text(
                    text = "$readyCount of ${capabilities.size} checks ready",
                    style = MaterialTheme.typography.bodySmall,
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
                    modifier = Modifier.testTag("grant_runtime_permissions_button")
                ) {
                    Text("Grant Runtime")
                }
            }
        }

        OutlinedCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("hotspot_auto_off_warning_card"),
            shape = MaterialTheme.shapes.medium
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = hotspotWarning,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    onClick = {
                        runCatching { context.startActivity(hotspotSettingsIntent) }
                        onRefresh()
                    },
                    modifier = Modifier.testTag("open_hotspot_settings_button")
                ) {
                    Text("Hotspot")
                }
            }
        }

        // Default Dialer / Default SMS Status Informational Card (Part 8)
        val isDefaultDialerGranted = capabilities.firstOrNull { it.id == "default_dialer" }?.isGranted == true
        OutlinedCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("default_dialer_sms_info_card"),
            shape = MaterialTheme.shapes.medium
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isDefaultDialerGranted) {
                                "Default Dialer / SMS Status: Optional Host Role Active"
                            } else {
                                "Default Dialer / SMS Status: System Apps Preserved"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Works WITHOUT being Default Dialer/SMS: Answering/Ending calls, Dialing, Reading/Sending SMS, OTP alerts & Caller ID notifications. Granting Default Dialer role on SIM Host is optional for hardware CallAudioState / DTMF extras.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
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
                        modifier = Modifier.testTag("optional_grant_default_role_button")
                    ) {
                        Text("Optional Default Role Settings")
                    }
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
                        onRequestRuntimePermissions = onRequestRuntimePermissions,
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
                                onRequestRuntimePermissions = onRequestRuntimePermissions,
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
    onRequestRuntimePermissions: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.testTag("capability_card_${cap.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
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
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (cap.isGranted) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "${cap.title} granted",
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier
                        .size(24.dp)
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
                    modifier = Modifier.testTag("configure_${cap.id}_button")
                ) {
                    Text(if (cap.id == "default_dialer") "Role" else "Grant")
                }
            } else {
                FilledTonalButton(
                    onClick = onRequestRuntimePermissions,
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
    "notif_listener",
    "accessibility",
    "all_files",
    "default_dialer",
    "dnd_policy"
)

private fun orderCapabilitiesForChecklist(capabilities: List<CapabilityStatus>): List<CapabilityStatus> {
    val rankMap = PriorityChecklistOrder.withIndex().associate { it.value to it.index }
    return capabilities.sortedBy { rankMap[it.id] ?: Int.MAX_VALUE }
}
