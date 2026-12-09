package com.omni.syncbridge.ui.comms

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.PersonalDataSyncManager
import com.omni.syncbridge.PersonalDataUiState
import com.omni.syncbridge.SmsMessageEntry
import com.omni.syncbridge.SmsThreadSummary
import com.omni.syncbridge.ui.components.CompactSearchBar

fun resolveThreadMessages(
    personalData: PersonalDataUiState,
    threadId: Long?,
    address: String
): List<SmsMessageEntry> {
    if (threadId != null && threadId > 0L) {
        val byMap = personalData.threadMessagesByThreadId[threadId]
        if (!byMap.isNullOrEmpty()) return byMap.sortedBy { it.timestampMs }
    }
    if (personalData.activeThreadMessages.isNotEmpty()) {
        return personalData.activeThreadMessages.sortedBy { it.timestampMs }
    }
    val summary = personalData.smsThreads.firstOrNull {
        (threadId != null && it.threadId == threadId) || it.address == address
    }
    return summary?.recentMessages?.sortedBy { it.timestampMs } ?: emptyList()
}

/**
 * Strips raw carrier RCS/MMS MIME tags (such as `[MMS: application/vnd.gsma.botmessage.v1.0+json]`
 * or `application/vnd.wap.multipart.related`) and extracts human-readable text or a clean badge.
 */
fun formatCleanSmsOrRcsSnippet(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val withoutMmsMimeTag = trimmed
        .replace(Regex("""\[MMS:\s*application/[^\]]+\]""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""application/vnd\.gsma\.[a-zA-Z0-9._+-]+""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""application/vnd\.wap\.[a-zA-Z0-9._+-]+""", RegexOption.IGNORE_CASE), "")
        .trim()
    if (withoutMmsMimeTag.isNotEmpty()) {
        return withoutMmsMimeTag
    }
    return "📎 Rich Media / RCS Attachment"
}

@Composable
fun SmsThreadsListView(
    smsThreads: List<SmsThreadSummary>,
    hasMore: Boolean,
    activeChatAddress: String?,
    onSelectThread: (SmsThreadSummary) -> Unit,
    onSyncSmsThreads: () -> Unit,
    onLoadOlder: () -> Unit
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val filteredThreads = remember(smsThreads, searchQuery) {
        val clean = searchQuery.trim()
        if (clean.isEmpty()) smsThreads
        else smsThreads.filter { thread ->
            (thread.contactName?.contains(clean, ignoreCase = true) == true) ||
                thread.address.contains(clean, ignoreCase = true) ||
                thread.snippet.contains(clean, ignoreCase = true)
        }
    }

    val listState = rememberLazyListState()
    var lastTriggeredSize by remember { mutableIntStateOf(-1) }
    LaunchedEffect(hasMore, filteredThreads.size) {
        snapshotFlow {
            val total = listState.layoutInfo.totalItemsCount
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            hasMore && total > 0 && lastVisible >= total - 5
        }.collect { nearBottom ->
            if (nearBottom && lastTriggeredSize != filteredThreads.size) {
                lastTriggeredSize = filteredThreads.size
                onLoadOlder()
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        CompactSearchBar(
            query = searchQuery,
            onQueryChange = { searchQuery = it },
            placeholder = "Search messages...",
            testTag = "messages_search_input",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
        )

        if (filteredThreads.isEmpty()) {
            EmptyCommsPlaceholder(
                title = if (smsThreads.isEmpty()) "No SMS Conversations Yet" else "No Matching Messages",
                subtitle = if (smsThreads.isEmpty()) {
                    "Sync SMS threads from your SIM Host to read and reply."
                } else {
                    "Try a different contact name, phone number, or keyword."
                },
                actionLabel = "Sync SMS Inbox",
                actionTag = "sync_sms_button",
                onAction = onSyncSmsThreads
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().testTag("sms_threads_list"),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredThreads, key = { it.threadId }) { thread ->
                    val displayName = if (!thread.contactName.isNullOrBlank()) thread.contactName else thread.address
                    val initial = displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "#"
                    val isSelected = activeChatAddress == thread.address
                    val cleanSnippet = remember(thread.snippet) { formatCleanSmsOrRcsSnippet(thread.snippet) }

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectThread(thread) }
                            .testTag("sms_item_${thread.threadId}"),
                        shape = RoundedCornerShape(18.dp),
                        color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.size(44.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = initial,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }

                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.weight(1f, fill = false)
                                    ) {
                                        Text(
                                            text = displayName,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (thread.hasMms) {
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = MaterialTheme.colorScheme.tertiaryContainer
                                            ) {
                                                Text(
                                                    text = "RCS/MMS",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = formatShortTimestamp(thread.lastTimestampMs),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = cleanSnippet,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            if (thread.unreadCount > 0) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = "${thread.unreadCount}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimary,
                                            fontWeight = FontWeight.Bold
                                        )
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
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                                .testTag("load_older_sms_button")
                        ) {
                            Text("Load Older Conversations", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DrillDownSmsChatThreadView(
    address: String,
    senderName: String?,
    messages: List<SmsMessageEntry>,
    draftBody: String,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onCallSender: () -> Unit,
    onBack: () -> Unit,
    showBackButton: Boolean,
    onCopyOtp: (String) -> Unit = {},
    activeSpeakingMessageId: Long? = null,
    onSpeakMessage: (messageId: Long, senderDisplayName: String, body: String) -> Unit = { _, _, _ -> },
    onStopSpeaking: () -> Unit = {}
) {
    val context = LocalContext.current
    val resolvedSenderLabel = if (!senderName.isNullOrBlank()) senderName else address
    // Verified OTP check on incoming messages
    val latestVerifiedOtp = remember(messages) {
        messages.lastOrNull { !it.isOutgoing }?.let { msg ->
            PersonalDataSyncManager.extractOtpCode(msg.body)
        }
    }
    val latestIncomingMessage = remember(messages) {
        messages.lastOrNull { !it.isOutgoing && it.body.isNotBlank() }
            ?: messages.lastOrNull { it.body.isNotBlank() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .testTag("sms_chat_thread_view")
    ) {
        // Chat Thread Top Bar
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    if (showBackButton) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("sms_chat_back_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    } else {
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = resolvedSenderLabel,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!senderName.isNullOrBlank() && senderName != address) {
                            Text(
                                text = address,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (latestIncomingMessage != null) {
                        val isThreadSpeaking = activeSpeakingMessageId != null
                        IconButton(
                            onClick = {
                                if (isThreadSpeaking) {
                                    onStopSpeaking()
                                } else {
                                    val speakerLabel = if (latestIncomingMessage.isOutgoing) "You" else resolvedSenderLabel
                                    onSpeakMessage(
                                        latestIncomingMessage.messageId,
                                        speakerLabel,
                                        formatCleanSmsOrRcsSnippet(latestIncomingMessage.body)
                                    )
                                }
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("sms_chat_speak_latest_button")
                        ) {
                            Icon(
                                imageVector = if (isThreadSpeaking) Icons.Default.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = if (isThreadSpeaking) "Stop voice read-aloud" else "Read latest SMS aloud",
                                tint = if (isThreadSpeaking) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    IconButton(
                        onClick = onCallSender,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("sms_chat_call_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Call,
                            contentDescription = "Call $address",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        // Verified Real OTP Banner (dismissible)
        var dismissedThreadOtp by remember(latestVerifiedOtp) { mutableStateOf(false) }
        if (!latestVerifiedOtp.isNullOrBlank() && !dismissedThreadOtp) {
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                copyToClipboard(context, "OTP", latestVerifiedOtp)
                                onCopyOtp(latestVerifiedOtp)
                            }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Key,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Verified OTP: $latestVerifiedOtp",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            maxLines = 1,
                            softWrap = false
                        )
                        Text(
                            text = "· Tap to Copy",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    IconButton(
                        onClick = { dismissedThreadOtp = true },
                        modifier = Modifier
                            .size(28.dp)
                            .testTag("dismiss_thread_otp_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Dismiss OTP banner",
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

        // Scrollable Message Bubble History
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(messages, key = { it.messageId }) { msg ->
                val isOutgoing = msg.isOutgoing
                val cleanBody = remember(msg.body) { formatCleanSmsOrRcsSnippet(msg.body) }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = if (isOutgoing) Arrangement.End else Arrangement.Start
                ) {
                    Surface(
                        shape = RoundedCornerShape(
                            topStart = 20.dp,
                            topEnd = 20.dp,
                            bottomStart = if (isOutgoing) 20.dp else 6.dp,
                            bottomEnd = if (isOutgoing) 6.dp else 20.dp
                        ),
                        color = if (isOutgoing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.widthIn(max = 310.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (msg.isMms && !msg.mmsSubject.isNullOrBlank()) {
                                Text(
                                    text = msg.mmsSubject,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isOutgoing) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (cleanBody.isNotBlank()) {
                                Text(
                                    text = cleanBody,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isOutgoing) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                                )
                            }
                            if (msg.mmsAttachments.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    msg.mmsAttachments.forEach { part ->
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerLow
                                        ) {
                                            Text(
                                                text = "📎 ${part.fileName ?: part.contentType}",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                }
                            }
                            val metadataLine = buildSmsMetadataCaption(msg)
                            val isMsgSpeaking = activeSpeakingMessageId == msg.messageId
                            Row(
                                modifier = Modifier.align(Alignment.End),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (cleanBody.isNotBlank()) {
                                    Surface(
                                        shape = CircleShape,
                                        color = if (isMsgSpeaking) {
                                            MaterialTheme.colorScheme.errorContainer
                                        } else {
                                            MaterialTheme.colorScheme.surface
                                        },
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clickable {
                                                val speakerLabel = if (isOutgoing) "You" else resolvedSenderLabel
                                                onSpeakMessage(msg.messageId, speakerLabel, cleanBody)
                                            }
                                            .testTag("sms_msg_speak_button_${msg.messageId}")
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = if (isMsgSpeaking) Icons.Default.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                                                contentDescription = if (isMsgSpeaking) "Stop speaking message" else "Read message aloud",
                                                tint = if (isMsgSpeaking) {
                                                    MaterialTheme.colorScheme.onErrorContainer
                                                } else {
                                                    if (isOutgoing) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                    }
                                }
                                if (msg.isMms) {
                                    Text(
                                        text = "RCS",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        softWrap = false,
                                        color = if (isOutgoing) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = metadataLine,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    color = if (msg.deliveryState == "FAILED") {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        if (isOutgoing) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Bottom Persistent Chat Input Bar
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = draftBody,
                    onValueChange = onDraftChange,
                    placeholder = { Text("Text message via SIM Host...") },
                    shape = RoundedCornerShape(24.dp),
                    maxLines = 4,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("sms_body_input")
                )
                FloatingActionButton(
                    onClick = onSend,
                    shape = CircleShape,
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("send_sms_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send SMS", modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

private fun buildSmsMetadataCaption(msg: SmsMessageEntry): String {
    val simSuffix = when {
        msg.simSlotLabel.isNotBlank() -> " · ${msg.simSlotLabel}"
        msg.simSlotIndex >= 0 -> " · SIM ${msg.simSlotIndex + 1}"
        else -> ""
    }
    return if (msg.isOutgoing) {
        val sentTs = if (msg.sentTimestampMs > 0L) msg.sentTimestampMs else msg.timestampMs
        val sentStr = formatShortTimestamp(sentTs)
        when (msg.deliveryState.uppercase()) {
            "DELIVERED" -> {
                val delivTs = if (msg.deliveredTimestampMs > 0L) msg.deliveredTimestampMs else sentTs
                val delivTimeOnly = formatTimeOnly(delivTs)
                "Sent $sentStr · Delivered $delivTimeOnly ✓✓$simSuffix"
            }
            "SENDING" -> "Sending $sentStr ⏳$simSuffix"
            "FAILED" -> "Failed $sentStr ⚠$simSuffix"
            else -> "Sent $sentStr ✓$simSuffix"
        }
    } else {
        val rxTs = if (msg.deliveredTimestampMs > 0L) msg.deliveredTimestampMs else msg.timestampMs
        "Received ${formatShortTimestamp(rxTs)}$simSuffix"
    }
}

private fun formatTimeOnly(timestampMs: Long): String {
    if (timestampMs <= 0L) return ""
    return try {
        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(timestampMs))
    } catch (_: Exception) {
        formatShortTimestamp(timestampMs)
    }
}
