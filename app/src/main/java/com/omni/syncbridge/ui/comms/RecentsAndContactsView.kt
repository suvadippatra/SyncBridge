package com.omni.syncbridge.ui.comms

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.CallLogEntryType
import com.omni.syncbridge.CallLogRecord
import com.omni.syncbridge.SyncedContactEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun RecentsListView(
    callLogs: List<CallLogRecord>,
    hasMore: Boolean,
    expandedCallLogId: Long?,
    onToggleExpand: (Long) -> Unit,
    onCallNumber: (String) -> Unit,
    onMessageNumber: (String, String?) -> Unit,
    onCopyNumber: (String) -> Unit,
    onSyncCallHistory: () -> Unit,
    onLoadOlder: () -> Unit
) {
    if (callLogs.isEmpty()) {
        EmptyCommsPlaceholder("No Recent Calls", "Sync your SIM device's call log to view and redial recent calls.", "Sync Call Log", "sync_call_log_button", onSyncCallHistory)
        return
    }

    val listState = rememberLazyListState()
    var lastTriggeredSize by remember { mutableIntStateOf(-1) }
    LaunchedEffect(hasMore, callLogs.size) {
        snapshotFlow {
            val total = listState.layoutInfo.totalItemsCount
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            hasMore && total > 0 && lastVisible >= total - 5
        }.collect { nearBottom ->
            if (nearBottom && lastTriggeredSize != callLogs.size) {
                lastTriggeredSize = callLogs.size
                onLoadOlder()
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag("recents_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(callLogs, key = { it.id }) { log ->
            val isMissed = log.callType == CallLogEntryType.MISSED || log.callType == CallLogEntryType.REJECTED
            val isExpanded = expandedCallLogId == log.id
            val displayName = if (!log.cachedName.isNullOrBlank()) log.cachedName else log.number
            val initial = displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "#"

            Card(
                modifier = Modifier.fillMaxWidth().clickable { onToggleExpand(log.id) }.testTag("call_log_${log.id}"),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.weight(1f)) {
                            Surface(
                                shape = CircleShape,
                                color = if (isMissed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.size(42.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = initial,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isMissed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = displayName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isMissed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(
                                        imageVector = when (log.callType) {
                                            CallLogEntryType.INCOMING -> Icons.AutoMirrored.Filled.CallReceived
                                            CallLogEntryType.OUTGOING -> Icons.AutoMirrored.Filled.CallMade
                                            CallLogEntryType.MISSED, CallLogEntryType.REJECTED -> Icons.AutoMirrored.Filled.CallMissed
                                            CallLogEntryType.OTHER -> Icons.Default.Call
                                        },
                                        contentDescription = log.callType.name,
                                        tint = if (isMissed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "${log.number} · ${formatShortTimestamp(log.timestampMs)} · ${log.durationSec}s",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        IconButton(onClick = { onCallNumber(log.number) }, modifier = Modifier.testTag("call_recent_${log.id}")) {
                            Icon(Icons.Default.Call, contentDescription = "Call $displayName", tint = MaterialTheme.colorScheme.primary)
                        }
                    }

                    AnimatedVisibility(visible = isExpanded) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = { onCallNumber(log.number) }, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Default.Call, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Call")
                            }
                            FilledTonalButton(onClick = { onMessageNumber(log.number, log.cachedName) }, modifier = Modifier.weight(1f)) {
                                Icon(Icons.AutoMirrored.Filled.Message, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("SMS")
                            }
                            FilledTonalButton(onClick = { onCopyNumber(log.number) }, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Copy")
                            }
                        }
                    }
                }
            }
        }

        if (hasMore) {
            item {
                OutlinedButton(
                    onClick = onLoadOlder,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("load_older_recents_button")
                ) { Text("Load Older Call History") }
            }
        }
    }
}

@Composable
fun ContactsListView(
    contacts: List<SyncedContactEntry>,
    hasMore: Boolean,
    peerName: String,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onCallNumber: (String) -> Unit,
    onMessageNumber: (String, String?) -> Unit,
    onSyncContacts: () -> Unit,
    onLoadOlder: () -> Unit
) {
    val filteredContacts = remember(contacts, searchQuery) {
        val sorted = contacts.sortedBy { c -> c.displayName.lowercase(Locale.getDefault()) }
        if (searchQuery.isBlank()) sorted
        else sorted.filter { c ->
            c.displayName.contains(searchQuery, ignoreCase = true) || c.phoneNumber.contains(searchQuery)
        }
    }

    val listState = rememberLazyListState()
    var lastTriggeredSize by remember { mutableIntStateOf(-1) }
    LaunchedEffect(hasMore, filteredContacts.size) {
        snapshotFlow {
            val total = listState.layoutInfo.totalItemsCount
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            hasMore && total > 0 && lastVisible >= total - 5
        }.collect { nearBottom ->
            if (nearBottom && lastTriggeredSize != filteredContacts.size) {
                lastTriggeredSize = filteredContacts.size
                onLoadOlder()
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            placeholder = { Text("Search contacts on $peerName...") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { onSearchQueryChange("") }) {
                        Icon(Icons.Default.Close, contentDescription = "Clear Search")
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(999.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("contacts_search_input")
        )

        if (filteredContacts.isEmpty()) {
            EmptyCommsPlaceholder(
                title = if (contacts.isEmpty()) "No Contacts Synced Yet" else "No Matching Contacts",
                subtitle = "Pull contacts from $peerName over Wi-Fi or Bluetooth RFCOMM.",
                actionLabel = "Sync Contacts",
                actionTag = "sync_contacts_button",
                onAction = onSyncContacts
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().testTag("contacts_list"),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredContacts, key = { it.contactId }) { contact ->
                    val initial = contact.displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "#"
                    Card(
                        modifier = Modifier.fillMaxWidth().testTag("contact_${contact.contactId}"),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.weight(1f)) {
                                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(42.dp)) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(text = initial, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(text = contact.displayName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(text = contact.phoneNumber, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                IconButton(onClick = { onMessageNumber(contact.phoneNumber, contact.displayName) }) {
                                    Icon(Icons.AutoMirrored.Filled.Message, contentDescription = "SMS ${contact.displayName}", tint = MaterialTheme.colorScheme.primary)
                                }
                                IconButton(onClick = { onCallNumber(contact.phoneNumber) }, modifier = Modifier.testTag("call_contact_${contact.contactId}")) {
                                    Icon(Icons.Default.Call, contentDescription = "Call ${contact.displayName}", tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }

                if (hasMore) {
                    item {
                        OutlinedButton(onClick = onLoadOlder, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("load_older_contacts_button")) {
                            Text("Load Older Contacts")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun EmptyCommsPlaceholder(
    title: String,
    subtitle: String,
    actionLabel: String,
    actionTag: String,
    onAction: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(text = title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(modifier = Modifier.height(6.dp))
        Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(modifier = Modifier.height(14.dp))
        FilledTonalButton(onClick = onAction, modifier = Modifier.testTag(actionTag)) {
            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(actionLabel)
        }
    }
}

fun formatShortTimestamp(timestampMs: Long): String {
    if (timestampMs <= 0L) return ""
    return try {
        SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()).format(Date(timestampMs))
    } catch (_: Exception) { "" }
}

fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
}
