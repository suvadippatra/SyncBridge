package com.omni.syncbridge.ui.comms

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderSpecial
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.omni.syncbridge.DiscoveredBtDevice
import com.omni.syncbridge.DiscoveredLanPeer
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.RemoteFileAndStreamServer
import com.omni.syncbridge.SavedPeerRecord
import com.omni.syncbridge.WifiDirectPeerInfo
import android.util.LruCache
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import com.omni.syncbridge.data.DeviceChatDeliveryStatus
import com.omni.syncbridge.data.DeviceChatFilter
import com.omni.syncbridge.data.DeviceChatHubUiState
import com.omni.syncbridge.data.DeviceChatItem
import com.omni.syncbridge.data.DeviceChatItemKind
import com.omni.syncbridge.data.PendingExternalShareRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private object ChatPreviewBitmapCache {
    private val cache = object : LruCache<String, ImageBitmap>(32) {}
    val decodeSemaphore = Semaphore(3)

    fun get(path: String): ImageBitmap? = synchronized(cache) { cache.get(path) }
    fun put(path: String, bmp: ImageBitmap) = synchronized(cache) { cache.put(path, bmp) }

    fun decodeDownsampled(filePath: String, maxDimensionPx: Int = 480): ImageBitmap? {
        get(filePath)?.let { return it }
        val file = File(filePath)
        if (!file.exists() || file.length() <= 0L) return null
        return runCatching {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
            val srcW = boundsOpts.outWidth
            val srcH = boundsOpts.outHeight
            if (srcW <= 0 || srcH <= 0) return null
            var sampleSize = 1
            while ((srcW / sampleSize) > maxDimensionPx * 2 || (srcH / sampleSize) > maxDimensionPx * 2) {
                sampleSize *= 2
            }
            if ((srcW / sampleSize) > maxDimensionPx || (srcH / sampleSize) > maxDimensionPx) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize.coerceAtLeast(1)
                inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
            }
            val bmp = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)?.asImageBitmap()
            if (bmp != null) {
                put(filePath, bmp)
            }
            bmp
        }.getOrNull()
    }
}

/**
 * Special Quick-Access Card placed right on each connected Device Page.
 * Lets the user paste clipboard text in 1 tap, type a direct message, drop a file/media,
 * record a voice memo, or open the full Direct Chat & Common Media Hub tab.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DevicePageChatAndMediaHubSpecialCard(
    peerId: String,
    peerDisplayName: String,
    chatHubState: DeviceChatHubUiState,
    onReadClipboard: () -> String,
    onSendText: (String) -> Unit,
    onAttachUri: (android.net.Uri) -> Unit,
    onOpenFullChatHub: () -> Unit,
    modifier: Modifier = Modifier
) {
    var quickText by remember(peerId) { mutableStateOf("") }
    val items = remember(chatHubState.threadsByPeerId, peerId) {
        chatHubState.itemsForPeer(peerId, DeviceChatFilter.ALL)
    }
    val latestItem = items.lastOrNull()
    val mediaCount = remember(items) { items.count { it.kind != DeviceChatItemKind.TEXT } }
    val queuedCount = remember(items) { items.count { it.status == DeviceChatDeliveryStatus.QUEUED_OFFLINE } }

    val attachLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        uris.forEach { uri -> onAttachUri(uri) }
    }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .testTag("device_page_chat_media_special_card")
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.FolderSpecial,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Column {
                        Text(
                            text = "Direct Chat & Media Hub",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (queuedCount > 0) {
                            Text(
                                text = "$queuedCount queued · $mediaCount media items",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else if (latestItem != null) {
                            Text(
                                text = when (latestItem.kind) {
                                    DeviceChatItemKind.TEXT -> latestItem.textBody
                                    else -> "${latestItem.kind.label}: ${latestItem.fileName}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                FilledTonalButton(
                    onClick = onOpenFullChatHub,
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("open_full_chat_media_hub_button")
                ) {
                    Text("Open Hub (${items.size})")
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = quickText,
                    onValueChange = { quickText = it },
                    placeholder = { Text("Paste text or message $peerDisplayName...") },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("special_card_quick_chat_input")
                )
                FilledTonalIconButton(
                    onClick = {
                        val clip = onReadClipboard()
                        if (clip.isNotBlank()) {
                            quickText = if (quickText.isBlank()) clip else "$quickText $clip"
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("special_card_paste_button")
                ) {
                    Icon(Icons.Default.ContentPaste, contentDescription = "Paste from Clipboard")
                }
                FilledTonalIconButton(
                    onClick = { attachLauncher.launch("*/*") },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("special_card_attach_button")
                ) {
                    Icon(Icons.Default.AttachFile, contentDescription = "Share Media or File")
                }
                FilledIconButton(
                    onClick = {
                        val body = quickText.trim().ifBlank { onReadClipboard() }
                        if (body.isNotBlank()) {
                            onSendText(body)
                            quickText = ""
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("special_card_send_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                }
            }
        }
    }
}

/**
 * Full Per-Device Direct Chat & Common Media Hub view inside each connected device workspace.
 */
@Composable
fun DeviceChatAndMediaHubView(
    peerId: String,
    peerDisplayName: String,
    chatHubState: DeviceChatHubUiState,
    onSelectFilter: (DeviceChatFilter) -> Unit,
    onReadClipboard: () -> String,
    onCopyText: (String) -> Unit,
    onSendText: (String) -> Unit,
    onAttachUris: (List<android.net.Uri>) -> Unit,
    onStartVoiceRecording: () -> Unit,
    onStopVoiceRecording: (Boolean) -> Unit,
    onTogglePlayVoiceOrAudio: (DeviceChatItem) -> Unit,
    onSaveToDownloads: (DeviceChatItem) -> Unit,
    onRequestForwardItem: (DeviceChatItem) -> Unit,
    onDeleteItem: (String) -> Unit,
    onDismissStatusBanner: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var draftText by remember(peerId) { mutableStateOf("") }
    val items = remember(chatHubState.threadsByPeerId, peerId, chatHubState.activeFilter) {
        chatHubState.itemsForPeer(peerId, chatHubState.activeFilter)
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isNotEmpty()) {
            onAttachUris(uris)
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) onStartVoiceRecording()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Filter chips row: All | Text | Media | Docs | Voice
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(DeviceChatFilter.entries) { filter ->
                FilterChip(
                    selected = chatHubState.activeFilter == filter,
                    onClick = { onSelectFilter(filter) },
                    shape = RoundedCornerShape(999.dp),
                    label = { Text(filter.label) },
                    modifier = Modifier.testTag("chat_hub_filter_${filter.name.lowercase()}")
                )
            }
        }

        AnimatedVisibility(visible = !chatHubState.statusBannerText.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = chatHubState.statusBannerText.orEmpty(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onDismissStatusBanner,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        if (items.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                Card(
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    modifier = Modifier.widthIn(max = 420.dp)
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Icon(
                            Icons.Default.FolderSpecial,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp)
                        )
                        Text(
                            text = "Direct Chat & Common Media Hub",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(
                                onClick = {
                                    val clip = onReadClipboard()
                                    if (clip.isNotBlank()) onSendText(clip)
                                },
                                shape = RoundedCornerShape(999.dp),
                                modifier = Modifier.testTag("chat_empty_paste_send_button")
                            ) {
                                Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Paste & Send")
                            }
                            OutlinedButton(
                                onClick = { filePickerLauncher.launch("*/*") },
                                shape = RoundedCornerShape(999.dp),
                                modifier = Modifier.testTag("chat_empty_attach_button")
                            ) {
                                Icon(Icons.Default.AttachFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Share Media")
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 6.dp),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("device_chat_timeline_list")
            ) {
                items(items, key = { it.messageId }) { item ->
                    DeviceChatBubbleCard(
                        item = item,
                        isPlayingAudio = chatHubState.playingMessageId == item.messageId,
                        onCopyText = { onCopyText(item.textBody) },
                        onTogglePlayAudio = { onTogglePlayVoiceOrAudio(item) },
                        onSaveToDownloads = { onSaveToDownloads(item) },
                        onForward = { onRequestForwardItem(item) },
                        onOpenFile = { openLocalChatMediaFile(context, item) },
                        onDelete = { onDeleteItem(item.messageId) }
                    )
                }
            }
        }

        // Voice recording active bar
        AnimatedVisibility(visible = chatHubState.isRecordingVoice) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    val sec = (chatHubState.recordingElapsedMs / 1000L).toInt()
                    Text(
                        text = String.format(Locale.US, "Recording voice note · %02d:%02d", sec / 60, sec % 60),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { onStopVoiceRecording(false) },
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Text("Cancel")
                        }
                        Button(
                            onClick = { onStopVoiceRecording(true) },
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.testTag("chat_send_voice_note_button")
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Send Voice")
                        }
                    }
                }
            }
        }

        // Bottom Composer Row
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                IconButton(
                    onClick = {
                        val clip = onReadClipboard()
                        if (clip.isNotBlank()) {
                            draftText = if (draftText.isBlank()) clip else "$draftText\n$clip"
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("chat_composer_paste_button")
                ) {
                    Icon(Icons.Default.ContentPaste, contentDescription = "Paste Clipboard")
                }

                IconButton(
                    onClick = { filePickerLauncher.launch("*/*") },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("chat_composer_attach_button")
                ) {
                    Icon(Icons.Default.AttachFile, contentDescription = "Attach Media or File")
                }

                OutlinedTextField(
                    value = draftText,
                    onValueChange = { draftText = it },
                    placeholder = { Text("Paste text or message $peerDisplayName...") },
                    maxLines = 4,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chat_composer_input")
                )

                if (draftText.isBlank()) {
                    FilledTonalIconButton(
                        onClick = {
                            val hasMic = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED
                            if (hasMic) {
                                onStartVoiceRecording()
                            } else {
                                micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("chat_composer_mic_button")
                    ) {
                        Icon(Icons.Default.Mic, contentDescription = "Record Voice Message")
                    }
                }

                FilledIconButton(
                    onClick = {
                        val clean = draftText.trim()
                        if (clean.isNotBlank()) {
                            onSendText(clean)
                            draftText = ""
                        }
                    },
                    enabled = draftText.isNotBlank(),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("chat_composer_send_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send Message")
                }
            }
        }
    }
}

@Composable
private fun DeviceChatBubbleCard(
    item: DeviceChatItem,
    isPlayingAudio: Boolean,
    onCopyText: () -> Unit,
    onTogglePlayAudio: () -> Unit,
    onSaveToDownloads: () -> Unit,
    onForward: () -> Unit,
    onOpenFile: () -> Unit,
    onDelete: () -> Unit
) {
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val alignment = if (item.isOutgoing) Alignment.CenterEnd else Alignment.CenterStart
    val containerColor = if (item.isOutgoing) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val shape = if (item.isOutgoing) {
        RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp)
    } else {
        RoundedCornerShape(22.dp, 22.dp, 22.dp, 6.dp)
    }

    Box(
        contentAlignment = alignment,
        modifier = Modifier.fillMaxWidth()
    ) {
        Surface(
            shape = shape,
            color = containerColor,
            tonalElevation = 1.dp,
            modifier = Modifier
                .widthIn(max = 360.dp)
                .testTag("chat_bubble_${item.messageId}")
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(14.dp)
            ) {
                if (item.forwardedFromDeviceName.isNotBlank()) {
                    Text(
                        text = "Forwarded from ${item.forwardedFromDeviceName}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                when (item.kind) {
                    DeviceChatItemKind.TEXT -> {
                        Text(
                            text = item.textBody,
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                    DeviceChatItemKind.IMAGE -> {
                        val previewBitmap by produceState<ImageBitmap?>(
                            initialValue = item.localFilePath.takeIf { it.isNotBlank() }?.let { ChatPreviewBitmapCache.get(it) },
                            key1 = item.localFilePath,
                            key2 = item.status
                        ) {
                            val path = item.localFilePath
                            if (path.isBlank()) {
                                value = null
                                return@produceState
                            }
                            ChatPreviewBitmapCache.get(path)?.let {
                                value = it
                                return@produceState
                            }
                            value = withContext(Dispatchers.IO) {
                                ChatPreviewBitmapCache.decodeSemaphore.withPermit {
                                    ChatPreviewBitmapCache.decodeDownsampled(path)
                                }
                            }
                        }
                        val bmp = previewBitmap
                        if (bmp != null) {
                            Image(
                                bitmap = bmp,
                                contentDescription = item.fileName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 120.dp, max = 210.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { onOpenFile() }
                            )
                        } else {
                            MediaFileHeaderRow(icon = Icons.Default.Image, item = item, onClick = onOpenFile)
                        }
                        if (item.textBody.isNotBlank()) {
                            Text(item.textBody, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    DeviceChatItemKind.VOICE -> {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(10.dp)
                            ) {
                                FilledTonalIconButton(
                                    onClick = onTogglePlayAudio,
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isPlayingAudio) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = if (isPlayingAudio) "Pause Voice" else "Play Voice"
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.fileName.ifBlank { "Voice Note" },
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val durSec = (item.voiceDurationMs / 1000L).coerceAtLeast(1L)
                                    Text(
                                        text = "${durSec}s · ${RemoteFileAndStreamServer.formatSizeMb(item.fileSizeBytes)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                    DeviceChatItemKind.VIDEO -> {
                        MediaFileHeaderRow(icon = Icons.Default.Videocam, item = item, onClick = onOpenFile)
                    }
                    DeviceChatItemKind.DOCUMENT -> {
                        MediaFileHeaderRow(icon = Icons.Default.Description, item = item, onClick = onOpenFile)
                    }
                }

                if (item.status == DeviceChatDeliveryStatus.SENDING || item.status == DeviceChatDeliveryStatus.DOWNLOADING) {
                    LinearProgressIndicator(
                        progress = { item.progressFraction.coerceIn(0.05f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Metadata + Action Row (Copy / Save to Downloads / Forward / Open / Delete)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "${timeFmt.format(Date(item.timestampMs))} · ${item.status.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (item.textBody.isNotBlank()) {
                            IconButton(
                                onClick = onCopyText,
                                modifier = Modifier.size(32.dp).testTag("chat_action_copy_${item.messageId}")
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "Copy", modifier = Modifier.size(16.dp))
                            }
                        }
                        if (item.kind != DeviceChatItemKind.TEXT && item.localFilePath.isNotBlank()) {
                            IconButton(
                                onClick = onSaveToDownloads,
                                modifier = Modifier.size(32.dp).testTag("chat_action_save_${item.messageId}")
                            ) {
                                Icon(
                                    imageVector = if (item.savedToDownloads) Icons.Default.Check else Icons.Default.Download,
                                    contentDescription = "Save to Downloads",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            IconButton(
                                onClick = onOpenFile,
                                modifier = Modifier.size(32.dp).testTag("chat_action_open_${item.messageId}")
                            ) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open File", modifier = Modifier.size(16.dp))
                            }
                        }
                        IconButton(
                            onClick = onForward,
                            modifier = Modifier.size(32.dp).testTag("chat_action_forward_${item.messageId}")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Forward, contentDescription = "Forward to Another Device", modifier = Modifier.size(16.dp))
                        }
                        IconButton(
                            onClick = onDelete,
                            modifier = Modifier.size(32.dp).testTag("chat_action_delete_${item.messageId}")
                        ) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = "Delete", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaFileHeaderRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    item: DeviceChatItem,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(12.dp)
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.fileName.ifBlank { item.kind.label },
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = RemoteFileAndStreamServer.formatSizeMb(item.fileSizeBytes),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Modal Bottom Sheet for:
 * 1. Forwarding a chat message or media file to any connected or offline saved/available device
 *    (continuing background discovery automatically when forwarding to a non-connected device).
 * 2. Routing external Share Sheet (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`) files or text to one or
 *    more selected devices (sending immediately if connected, or queueing in the device's chat thread if offline).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceChatForwardAndExternalShareSheet(
    forwardCandidate: DeviceChatItem?,
    pendingExternalShare: PendingExternalShareRequest?,
    connectedPeers: List<PeerDeviceState>,
    savedPeers: List<SavedPeerRecord>,
    discoveredBtDevices: List<DiscoveredBtDevice>,
    discoveredLanPeers: List<DiscoveredLanPeer>,
    discoveredWifiDirectPeers: List<WifiDirectPeerInfo>,
    onConfirmForwardToPeer: (targetPeerId: String, targetDisplayName: String) -> Unit,
    onConfirmExternalShareToPeers: (List<Pair<String, String>>) -> Unit,
    onDismiss: () -> Unit
) {
    if (forwardCandidate == null && pendingExternalShare == null) return

    data class ShareTargetOption(
        val peerId: String,
        val displayName: String,
        val statusLabel: String,
        val isConnected: Boolean
    )

    val targets = remember(connectedPeers, savedPeers, discoveredBtDevices, discoveredLanPeers, discoveredWifiDirectPeers) {
        val map = LinkedHashMap<String, ShareTargetOption>()
        connectedPeers.forEach { p ->
            val id = p.deviceId.trim()
            if (id.isNotBlank()) {
                map[id] = ShareTargetOption(
                    peerId = id,
                    displayName = p.customAliasName?.takeIf { it.isNotBlank() } ?: p.deviceName,
                    statusLabel = "Connected · Instant Transfer",
                    isConnected = true
                )
            }
        }
        savedPeers.forEach { s ->
            val id = s.deviceId.trim()
            if (id.isNotBlank() && !map.containsKey(id)) {
                map[id] = ShareTargetOption(
                    peerId = id,
                    displayName = s.customName?.takeIf { it.isNotBlank() } ?: id,
                    statusLabel = "Saved (Offline) · Queue & Auto-Send on Connect",
                    isConnected = false
                )
            }
        }
        discoveredLanPeers.forEach { lan ->
            val id = lan.deviceId.ifBlank { lan.host }
            if (id.isNotBlank() && !map.containsKey(id)) {
                map[id] = ShareTargetOption(
                    peerId = id,
                    displayName = lan.deviceName.ifBlank { lan.host },
                    statusLabel = "Available Nearby (Wi-Fi) · Auto-Connect & Send",
                    isConnected = false
                )
            }
        }
        discoveredWifiDirectPeers.forEach { p2p ->
            val id = p2p.peerDeviceId.ifBlank { p2p.deviceAddress }
            if (id.isNotBlank() && !map.containsKey(id)) {
                map[id] = ShareTargetOption(
                    peerId = id,
                    displayName = p2p.deviceName.ifBlank { id },
                    statusLabel = "Available Nearby (Wi-Fi Direct) · Auto-Connect & Send",
                    isConnected = false
                )
            }
        }
        discoveredBtDevices.filter { it.deviceClass != com.omni.syncbridge.BtDeviceClassIcon.AUDIO }.forEach { bt ->
            val id = bt.peerDeviceId.ifBlank { bt.macAddress }
            if (id.isNotBlank() && !map.containsKey(id)) {
                map[id] = ShareTargetOption(
                    peerId = id,
                    displayName = bt.name.ifBlank { bt.macAddress },
                    statusLabel = "Available Nearby (Bluetooth ${bt.rssi} dBm) · Auto-Connect & Send",
                    isConnected = false
                )
            }
        }
        map.values.toList()
    }

    val selectedTargetIds = remember(targets) {
        mutableStateListOf<String>().apply {
            targets.firstOrNull { it.isConnected }?.peerId?.let { add(it) }
                ?: targets.firstOrNull()?.peerId?.let { add(it) }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Default.Share, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = if (forwardCandidate != null) {
                        "Forward to Device Chat"
                    } else {
                        val fileCount = pendingExternalShare?.uris?.size ?: 0
                        if (fileCount > 0) "Share $fileCount File(s) to Device(s)" else "Share Text to Device(s)"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (targets.isEmpty()) {
                Text(
                    text = "Searching nearby devices in the background... Pair or turn on a device to send.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.heightIn(max = 320.dp)
                ) {
                    items(targets, key = { it.peerId }) { option ->
                        val isSelected = selectedTargetIds.contains(option.peerId)
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (forwardCandidate != null) {
                                        onConfirmForwardToPeer(option.peerId, option.displayName)
                                    } else {
                                        if (isSelected) selectedTargetIds.remove(option.peerId)
                                        else selectedTargetIds.add(option.peerId)
                                    }
                                }
                                .testTag("share_target_${option.peerId}")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = option.displayName,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = option.statusLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (pendingExternalShare != null) {
                                    Checkbox(
                                        checked = isSelected,
                                        onCheckedChange = { checked ->
                                            if (checked && !selectedTargetIds.contains(option.peerId)) {
                                                selectedTargetIds.add(option.peerId)
                                            } else if (!checked) {
                                                selectedTargetIds.remove(option.peerId)
                                            }
                                        }
                                    )
                                } else {
                                    Icon(
                                        Icons.AutoMirrored.Filled.Forward,
                                        contentDescription = "Forward"
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (pendingExternalShare != null && targets.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = {
                            val chosen = targets.filter { selectedTargetIds.contains(it.peerId) }
                                .map { it.peerId to it.displayName }
                            if (chosen.isNotEmpty()) {
                                onConfirmExternalShareToPeers(chosen)
                            }
                        },
                        enabled = selectedTargetIds.isNotEmpty(),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.weight(1f).testTag("confirm_external_share_button")
                    ) {
                        Text("Send / Queue (${selectedTargetIds.size})")
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

private fun openLocalChatMediaFile(context: Context, item: DeviceChatItem) {
    if (item.localFilePath.isBlank()) return
    val file = File(item.localFilePath)
    if (!file.exists()) return
    runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val mime = item.mimeType.ifBlank { RemoteFileAndStreamServer.guessMimeType(file.name) }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
