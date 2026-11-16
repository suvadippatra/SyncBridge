package com.omni.syncbridge.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.NotificationsActive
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
 * Compact Summary Launcher Card shown on the main Settings page (fixes Screenshot 4):
 * Never dumps the installed app list inline on the main Settings page; instead, opens the
 * dedicated full-screen [NotificationMirroringDedicatedPage].
 */
@Composable
fun NotificationMirroringSummaryCard(
    filterMode: NotificationFilterMode,
    allowedCount: Int,
    isListenerConnected: Boolean,
    onOpenDedicatedPage: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .clickable { onOpenDedicatedPage() }
            .testTag("host_notification_filter_card"),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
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
                Column {
                    Text(
                        text = "Notification Mirroring & App Filter",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = when {
                            !isListenerConnected -> "Listener access required · Tap to configure"
                            filterMode == NotificationFilterMode.DISABLED -> "Paused"
                            else -> "${filterMode.label} · $allowedCount Active"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            FilledTonalButton(
                onClick = onOpenDedicatedPage,
                shape = RoundedCornerShape(999.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = Modifier.testTag("open_notif_filter_page_button")
            ) {
                Text("Manage", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

/**
 * Dedicated Full-Screen Page for Notification Mirroring & App Filter (fixes Screenshot 4).
 */
@Composable
fun NotificationMirroringDedicatedPage(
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
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var includeSystemApps by rememberSaveable { mutableStateOf(false) }

    BackHandler { onBack() }

    LaunchedEffect(Unit) {
        if (installedApps.isEmpty() && !isLoadingApps) {
            onLoadApps()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("notification_mirroring_dedicated_page"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Dedicated Page Header with Back Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("notif_page_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back to Settings"
                    )
                }
                Column {
                    Text(
                        text = "Notification Mirroring",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${allowedPackages.size} Active Apps",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            IconButton(
                onClick = onLoadApps,
                modifier = Modifier.testTag("refresh_notif_apps_button")
            ) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh Apps")
            }
        }

        if (!isListenerConnected) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.75f),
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
                        .padding(horizontal = 16.dp, vertical = 12.dp),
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

        // Filter Mode Popup Row (3 choices -> Popup Menu) + System Apps Switch
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SettingsPopupMenuRow(
                    title = "Mirroring Mode",
                    selectedValue = filterMode,
                    selectedLabel = filterMode.label,
                    options = listOf(
                        NotificationFilterMode.CHOOSE_APPS to "Choose Apps",
                        NotificationFilterMode.EXCLUDE_FROM_CHOSEN to "Exclude Apps",
                        NotificationFilterMode.DISABLED to "Paused"
                    ),
                    onOptionSelected = onSelectFilterMode,
                    rowTestTag = "notif_filter_mode_popup",
                    optionTagPrefix = "notif_filter_mode"
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Include System Apps",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Switch(
                        checked = includeSystemApps,
                        onCheckedChange = { includeSystemApps = it },
                        modifier = Modifier.testTag("notif_include_system_apps_chip")
                    )
                }
            }
        }

        if (filterMode != NotificationFilterMode.DISABLED) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("notification_filter_search_input"),
                placeholder = {
                    Text("Search apps by name or package...", maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                shape = RoundedCornerShape(999.dp)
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
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                }
            } else if (visibleApps.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No matching apps found",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(visibleApps, key = { it.packageName }) { app ->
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
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = app.appName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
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
