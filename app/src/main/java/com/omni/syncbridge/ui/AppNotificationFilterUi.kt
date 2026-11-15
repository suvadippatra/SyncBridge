package com.omni.syncbridge.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.InstalledAppEntry
import com.omni.syncbridge.data.NotificationFilterMode

/**
 * Minimalist Google Wallet / Pixel-style Host App Notification Filter Card.
 * Uses a pill-rounded search bar (`RoundedCornerShape(999.dp)`), a spacious FlowRow for
 * filter mode pills so labels are never cramped or clipped, and clean single-line app rows.
 */
@OptIn(ExperimentalLayoutApi::class)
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
    onSetAppExcluded: (String, Boolean) -> Unit
) {
    val context = LocalContext.current
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var includeSystemApps by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (installedApps.isEmpty() && !isLoadingApps) {
            onLoadApps()
        }
    }

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("host_notification_filter_card"),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Minimalist Header
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.NotificationsActive,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Text(
                        text = "Notification Mirroring",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = "${allowedPackages.size} Active",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                    IconButton(
                        onClick = onLoadApps,
                        modifier = Modifier
                            .size(36.dp)
                            .testTag("refresh_notif_apps_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh Apps",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (!isListenerConnected) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .clickable {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                )
                            }
                        }
                        .testTag("notif_listener_status_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Notification Listener access required",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "Enable",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // Spacious Pill Mode Selector (FlowRow prevents cramped text on phones & split panes)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val modes = listOf(
                    Triple(NotificationFilterMode.CHOOSE_APPS, "Choose Apps", Icons.Default.CheckCircle),
                    Triple(NotificationFilterMode.EXCLUDE_FROM_CHOSEN, "Exclude Apps", Icons.Default.Block),
                    Triple(NotificationFilterMode.DISABLED, "Paused", Icons.Default.NotificationsOff)
                )
                modes.forEach { (mode, label, icon) ->
                    val selected = filterMode == mode
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectFilterMode(mode) },
                        shape = RoundedCornerShape(999.dp),
                        label = {
                            Text(
                                text = label,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (selected) Icons.Default.Check else icon,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        modifier = Modifier.testTag("notif_filter_mode_${mode.name.lowercase()}")
                    )
                }

                FilterChip(
                    selected = includeSystemApps,
                    onClick = { includeSystemApps = !includeSystemApps },
                    shape = RoundedCornerShape(999.dp),
                    label = {
                        Text(
                            text = "System Apps",
                            fontWeight = if (includeSystemApps) FontWeight.Bold else FontWeight.Medium
                        )
                    },
                    modifier = Modifier.testTag("notif_include_system_apps_chip")
                )
            }

            if (filterMode != NotificationFilterMode.DISABLED) {
                // Google Wallet-style Pill Search Bar
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("notification_filter_search_input"),
                    placeholder = {
                        Text(
                            text = "Search apps by name or package...",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = {
                        Icon(Icons.Default.Search, contentDescription = "Search Apps")
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Clear, contentDescription = "Clear Search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(999.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    )
                )

                val visibleApps = remember(
                    installedApps,
                    searchQuery,
                    includeSystemApps,
                    allowedPackages,
                    hiddenPackages
                ) {
                    val clean = searchQuery.trim().lowercase()
                    installedApps.filter { app ->
                        val matchesSystem = includeSystemApps ||
                            !app.isSystemApp ||
                            allowedPackages.contains(app.packageName) ||
                            hiddenPackages.contains(app.packageName) ||
                            clean.isNotEmpty()
                        val matchesQuery = clean.isEmpty() ||
                            app.appName.lowercase().contains(clean) ||
                            app.packageName.lowercase().contains(clean)
                        matchesSystem && matchesQuery
                    }
                }

                if (isLoadingApps && visibleApps.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 2.5.dp)
                    }
                } else if (visibleApps.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No matching apps found",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(visibleApps.take(60), key = { it.packageName }) { app ->
                            val isChecked = if (filterMode == NotificationFilterMode.EXCLUDE_FROM_CHOSEN) {
                                hiddenPackages.contains(app.packageName)
                            } else {
                                allowedPackages.contains(app.packageName)
                            }

                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(20.dp))
                                    .clickable {
                                        if (filterMode == NotificationFilterMode.EXCLUDE_FROM_CHOSEN) {
                                            onSetAppExcluded(app.packageName, !isChecked)
                                        } else {
                                            onSetAppAllowed(app.packageName, !isChecked)
                                        }
                                    }
                                    .testTag("app_filter_row_${app.packageName}"),
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primaryContainer),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = app.appName.take(1).uppercase(),
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                        }
                                        Text(
                                            text = app.appName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Switch(
                                        checked = isChecked,
                                        onCheckedChange = { checked ->
                                            if (filterMode == NotificationFilterMode.EXCLUDE_FROM_CHOSEN) {
                                                onSetAppExcluded(app.packageName, checked)
                                            } else {
                                                onSetAppAllowed(app.packageName, checked)
                                            }
                                        },
                                        modifier = Modifier.testTag("app_filter_switch_${app.packageName}")
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
