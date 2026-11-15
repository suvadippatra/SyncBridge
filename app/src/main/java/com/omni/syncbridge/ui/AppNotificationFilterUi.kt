package com.omni.syncbridge.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.InstalledAppEntry
import com.omni.syncbridge.data.NotificationFilterMode

/**
 * Expandable card: `Notification Sharing & App Filter (Host)`
 * - Master switch: `Share Notifications with Companion Devices`
 * - Mode selector: `Share All Apps (Except Hidden)` vs `Only Selected Apps`
 * - Searchable App List (`OutlinedTextField` search by app name) with Checkboxes
 */
@Composable
fun HostNotificationFilterCard(
    filterMode: NotificationFilterMode,
    installedApps: List<InstalledAppEntry>,
    allowedPackages: Set<String>,
    hiddenPackages: Set<String>,
    isListenerConnected: Boolean,
    isLoadingApps: Boolean,
    onLoadApps: () -> Unit,
    onSelectFilterMode: (NotificationFilterMode) -> Unit,
    onSetAppAllowed: (String, Boolean) -> Unit,
    onSetAppExcluded: (String, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var includeSystemApps by remember { mutableStateOf(false) }
    var showAllAppsDialog by remember { mutableStateOf(false) }

    val isMasterSharingEnabled = filterMode != NotificationFilterMode.DISABLED

    LaunchedEffect(Unit) {
        onLoadApps()
    }

    val filteredApps = remember(
        installedApps,
        searchQuery,
        includeSystemApps,
        allowedPackages,
        hiddenPackages
    ) {
        val cleanQuery = searchQuery.trim().lowercase()
        installedApps.filter { app ->
            val matchesType = includeSystemApps ||
                !app.isSystemApp ||
                allowedPackages.contains(app.packageName) ||
                hiddenPackages.contains(app.packageName) ||
                cleanQuery.isNotEmpty()
            val matchesQuery = cleanQuery.isEmpty() ||
                app.appName.lowercase().contains(cleanQuery) ||
                app.packageName.lowercase().contains(cleanQuery)
            matchesType && matchesQuery
        }
    }

    ElevatedCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("host_notification_filter_card"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Expandable Header Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .testTag("host_notification_filter_expand_toggle"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.NotificationsActive,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = "Notification Sharing & App Filter (Host)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (isMasterSharingEnabled) {
                                "${allowedPackages.size} allowed · ${hiddenPackages.size} hidden"
                            } else {
                                "Sharing paused"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand"
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                    // Master Switch: Share Notifications with Companion Devices
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Share Notifications with Companion Devices",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Mirror selected Host notifications and inline reply actions to connected peers",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = isMasterSharingEnabled,
                            onCheckedChange = { enabled ->
                                if (enabled) {
                                    onSelectFilterMode(NotificationFilterMode.CHOOSE_APPS)
                                } else {
                                    onSelectFilterMode(NotificationFilterMode.DISABLED)
                                }
                            },
                            modifier = Modifier.testTag("share_notifications_master_switch")
                        )
                    }

                    if (!isListenerConnected) {
                        Button(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                    )
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("grant_notification_listener_button")
                        ) {
                            Text("Grant Notification Access")
                        }
                    }

                    // Mode Selector: Share All Apps (Except Hidden) vs Only Selected Apps
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = filterMode == NotificationFilterMode.EXCLUDE_FROM_CHOSEN,
                            onClick = { onSelectFilterMode(NotificationFilterMode.EXCLUDE_FROM_CHOSEN) },
                            label = {
                                Text(
                                    text = "Share All Apps (Except Hidden)",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            leadingIcon = if (filterMode == NotificationFilterMode.EXCLUDE_FROM_CHOSEN) {
                                {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            } else null,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("notif_mode_exclude_from_chosen")
                        )

                        FilterChip(
                            selected = filterMode == NotificationFilterMode.CHOOSE_APPS,
                            onClick = { onSelectFilterMode(NotificationFilterMode.CHOOSE_APPS) },
                            label = {
                                Text(
                                    text = "Only Selected Apps",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            leadingIcon = if (filterMode == NotificationFilterMode.CHOOSE_APPS) {
                                {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            } else null,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("notif_mode_choose_apps")
                        )
                    }

                    if (isMasterSharingEnabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                singleLine = true,
                                placeholder = { Text("Search apps by name...") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Search,
                                        contentDescription = "Search apps"
                                    )
                                },
                                trailingIcon = {
                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(onClick = { searchQuery = "" }) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Clear search"
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("notif_app_search_input")
                            )

                            FilterChip(
                                selected = includeSystemApps,
                                onClick = { includeSystemApps = !includeSystemApps },
                                label = { Text("System") },
                                modifier = Modifier.testTag("notif_toggle_system_apps")
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        when {
                            isLoadingApps && installedApps.isEmpty() -> {
                                Text(
                                    text = "Loading installed apps...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 8.dp)
                                )
                            }

                            filteredApps.isEmpty() -> {
                                Text(
                                    text = if (searchQuery.isBlank()) "No apps loaded" else "No matching apps",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 8.dp)
                                )
                            }

                            else -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("notif_apps_lazy_list"),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    val topApps = filteredApps.take(25)
                                    topApps.forEach { app ->
                                        AppFilterRow(
                                            app = app,
                                            filterMode = filterMode,
                                            allowedPackages = allowedPackages,
                                            hiddenPackages = hiddenPackages,
                                            onSetAppAllowed = onSetAppAllowed,
                                            onSetAppExcluded = onSetAppExcluded
                                        )
                                    }

                                    if (filteredApps.size > 25) {
                                        OutlinedButton(
                                            onClick = { showAllAppsDialog = true },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(top = 6.dp)
                                                .testTag("notif_apps_show_all_button")
                                        ) {
                                            Text("Show All (${filteredApps.size}) Apps")
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.height(2.dp))
                    }
                }
            }
        }
    }

    if (showAllAppsDialog) {
        AlertDialog(
            onDismissRequest = { showAllAppsDialog = false },
            title = {
                Text(
                    text = "All Apps (${filteredApps.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    filteredApps.forEach { app ->
                        AppFilterRow(
                            app = app,
                            filterMode = filterMode,
                            allowedPackages = allowedPackages,
                            hiddenPackages = hiddenPackages,
                            onSetAppAllowed = onSetAppAllowed,
                            onSetAppExcluded = onSetAppExcluded
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAllAppsDialog = false }) {
                    Text("Done")
                }
            }
        )
    }
}

@Composable
private fun AppFilterRow(
    app: InstalledAppEntry,
    filterMode: NotificationFilterMode,
    allowedPackages: Set<String>,
    hiddenPackages: Set<String>,
    onSetAppAllowed: (String, Boolean) -> Unit,
    onSetAppExcluded: (String, Boolean) -> Unit
) {
    val isChecked = when (filterMode) {
        NotificationFilterMode.CHOOSE_APPS ->
            allowedPackages.contains(app.packageName) &&
                !hiddenPackages.contains(app.packageName)

        NotificationFilterMode.EXCLUDE_FROM_CHOSEN -> {
            val inChosen = allowedPackages.isEmpty() ||
                allowedPackages.contains(app.packageName)
            inChosen && !hiddenPackages.contains(app.packageName)
        }

        NotificationFilterMode.DISABLED -> false
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = app.appName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = app.packageName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.size(8.dp))
        Checkbox(
            checked = isChecked,
            onCheckedChange = { checked ->
                when (filterMode) {
                    NotificationFilterMode.CHOOSE_APPS ->
                        onSetAppAllowed(app.packageName, checked)

                    NotificationFilterMode.EXCLUDE_FROM_CHOSEN -> {
                        if (!checked) {
                            onSetAppExcluded(app.packageName, true)
                        } else {
                            onSetAppExcluded(app.packageName, false)
                            if (allowedPackages.isNotEmpty() &&
                                !allowedPackages.contains(app.packageName)
                            ) {
                                onSetAppAllowed(app.packageName, true)
                            }
                        }
                    }

                    NotificationFilterMode.DISABLED -> Unit
                }
            },
            modifier = Modifier.testTag("notif_app_toggle_${app.packageName}")
        )
    }
}
