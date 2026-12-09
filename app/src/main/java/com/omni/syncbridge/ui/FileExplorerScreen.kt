package com.omni.syncbridge.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import com.omni.syncbridge.FileExplorerUiState
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.RemoteFileEntry
import com.omni.syncbridge.files.FileTransferRecord
import com.omni.syncbridge.files.MediaBucketFilter
import com.omni.syncbridge.files.QueuedTransferStatus
import com.omni.syncbridge.files.TransferDirection
import com.omni.syncbridge.ui.components.CompactSearchBar
import com.omni.syncbridge.ui.components.ResizableSplitPane
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private object RemoteThumbnailMemoryCache {
    val lru = LruCache<String, ImageBitmap>(120)
}

@Composable
fun FileExplorerScreen(
    fileState: FileExplorerUiState,
    peers: List<PeerDeviceState>,
    isExpanded: Boolean = false,
    exoPlayer: ExoPlayer? = null,
    playbackProgressFraction: Float = 0f,
    onRefreshDirectory: () -> Unit,
    onOpenDirectory: (String) -> Unit,
    onNavigateUp: () -> Unit,
    onPlayStreamEntry: (RemoteFileEntry) -> Unit,
    onCloseStreamEntry: () -> Unit,
    onDownloadEntry: (RemoteFileEntry) -> Unit,
    onRequestUploadFile: () -> Unit,
    onTriggerTransportElevation: () -> Unit,
    onGoToDevicesTab: () -> Unit = {},
    onCastEntryToStudio: (RemoteFileEntry) -> Unit = {},
    onToggleRequireFileAcceptConfirmation: (Boolean) -> Unit = {},
    onApproveIncomingTransfer: (String) -> Unit = {},
    onCancelOrRemoveTransfer: (String) -> Unit = {},
    onClearCompletedTransfers: () -> Unit = {},
    onRequestHostStorageAccess: () -> Unit = onRefreshDirectory,
    onSelectBucketFilter: (MediaBucketFilter) -> Unit = {},
    dismissedFilesStorageNotice: Boolean = false,
    onDismissFilesStorageNotice: () -> Unit = {}
) {
    var selectedOtherFileForDownload by remember { mutableStateOf<RemoteFileEntry?>(null) }
    var isDraggingStreamSlider by remember { mutableStateOf(false) }
    var streamScrubProgress by remember { mutableFloatStateOf(0f) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var localDismissedStorageNotice by rememberSaveable { mutableStateOf(false) }
    var dismissedSlowBtNotice by rememberSaveable { mutableStateOf(false) }
    var dismissedElevationBanner by rememberSaveable { mutableStateOf(false) }

    val primaryPeer = peers.firstOrNull()
    val hasRemotePeer = peers.isNotEmpty() || fileState.selectedPeerHost != null
    val hasStorageAccess = hasRemotePeer && (primaryPeer?.capabilities?.hasStoragePermission != false)

    // Auto-elevate Bluetooth connection to Wi-Fi Direct P2P automatically whenever the Files tab opens
    LaunchedEffect(hasRemotePeer, fileState.isBluetoothFallbackActive, primaryPeer?.deviceId) {
        if (hasRemotePeer) {
            onRefreshDirectory()
            if (fileState.isBluetoothFallbackActive && !fileState.isTransportElevating) {
                onTriggerTransportElevation()
            }
        }
    }

    // Only show offline card when NO device is connected at all
    if (!hasRemotePeer) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp)
                    .testTag("files_not_connected_card"),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.size(56.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.CloudOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }
                    Text(
                        text = "No Device Connected",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Button(
                        onClick = onGoToDevicesTab,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("go_to_devices_button")
                    ) {
                        Text("Connect a Device", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
        return
    }

    var fileSortMode by rememberSaveable { mutableStateOf("NAME") } // NAME, NEWEST, LARGEST

    val filteredEntries = remember(fileState.entries, searchQuery, fileSortMode) {
        val clean = searchQuery.trim()
        val base = if (clean.isEmpty()) fileState.entries
        else fileState.entries.filter { entry ->
            entry.name.contains(clean, ignoreCase = true)
        }
        when (fileSortMode) {
            "NEWEST" -> base.sortedWith(compareBy<RemoteFileEntry> { !it.isDirectory }.thenByDescending { it.lastModified })
            "LARGEST" -> base.sortedWith(compareBy<RemoteFileEntry> { !it.isDirectory }.thenByDescending { it.sizeBytes })
            else -> base.sortedWith(compareBy<RemoteFileEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
        }
    }

    val showTransfersCard = fileState.transferRecords.isNotEmpty() ||
        (!fileState.lastError.isNullOrBlank() && fileState.lastError.contains("storage", ignoreCase = true))

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("file_explorer_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Clean Toolbar & Breadcrumbs (always visible when a device is connected)
        item {
            CleanFilesToolbarAndBreadcrumbsCard(
                currentPath = fileState.currentPath,
                freeSpaceBytes = fileState.freeSpaceBytes,
                totalSpaceBytes = fileState.totalSpaceBytes,
                peerLabel = primaryPeer?.deviceName ?: "Saved Device",
                onOpenDirectory = onOpenDirectory,
                onNavigateUp = onNavigateUp,
                onRefreshDirectory = onRefreshDirectory,
                onRequestUploadFile = onRequestUploadFile
            )
        }

        // 1A. Universal Compact Search Bar for Files
        item {
            CompactSearchBar(
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                placeholder = "Search files...",
                testTag = "files_search_input"
            )
        }

        // 1A-2. Indexed MediaStore Bucket Filter Row (All Files, Images, Videos, Audio, Documents)
        item {
            MediaBucketFilterRow(
                selectedFilter = fileState.activeBucketFilter,
                onSelectFilter = onSelectBucketFilter
            )
        }

        // 1A-2B. Quick Folder Jumps & Sort Selector Row
        item {
            val quickFolders = remember {
                listOf(
                    "Root" to "",
                    "Download" to "Download",
                    "DCIM" to "DCIM",
                    "Pictures" to "Pictures",
                    "Documents" to "Documents",
                    "Movies" to "Movies",
                    "Music" to "Music"
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    quickFolders.forEach { (label, folderPath) ->
                        val isSelected = fileState.activeBucketFilter == MediaBucketFilter.ALL &&
                            fileState.currentPath.equals(folderPath, ignoreCase = true)
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            modifier = Modifier
                                .clickable {
                                    if (fileState.activeBucketFilter != MediaBucketFilter.ALL) {
                                        onSelectBucketFilter(MediaBucketFilter.ALL)
                                    }
                                    onOpenDirectory(folderPath)
                                }
                                .testTag("quick_folder_${label.lowercase()}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Folder,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SwapVert,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        listOf("NAME" to "Name", "NEWEST" to "Newest", "LARGEST" to "Largest").forEach { (mode, label) ->
                            val active = fileSortMode == mode
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                                modifier = Modifier
                                    .clickable { fileSortMode = mode }
                                    .testTag("files_sort_${mode.lowercase()}")
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    color = if (active) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }

                    Text(
                        text = "${filteredEntries.size} items",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        // 1A-3. Non-blocking Inline Host Storage Permission Banner (dismissible, clean wrapping)
        if (!hasStorageAccess && !dismissedFilesStorageNotice && !localDismissedStorageNotice) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("files_storage_permission_card")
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
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Storage,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Grant host storage permission for non-media files",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        FilledTonalButton(
                            onClick = onRequestHostStorageAccess,
                            modifier = Modifier.testTag("request_host_storage_access_button"),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text("Grant on Host", maxLines = 1, softWrap = false)
                        }
                        IconButton(
                            onClick = {
                                localDismissedStorageNotice = true
                                onDismissFilesStorageNotice()
                            },
                            modifier = Modifier
                                .size(32.dp)
                                .testTag("dismiss_files_storage_notice_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Dismiss storage notice",
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }

        // 1A-4. Slow Bluetooth Transfer Speed Watchdog Prompt ("Switch to Wi-Fi Direct?")
        if (fileState.isBtTransferSlowPromptVisible && !dismissedSlowBtNotice) {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bt_slow_transfer_switch_wifi_banner")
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
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Storage,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Slow over Bluetooth — switch to Wi-Fi Direct?",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Button(
                            onClick = onTriggerTransportElevation,
                            modifier = Modifier.testTag("switch_slow_bt_to_wifi_button"),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text("Switch to Wi-Fi", maxLines = 1, softWrap = false)
                        }
                        IconButton(
                            onClick = { dismissedSlowBtNotice = true },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Dismiss slow Bluetooth notice",
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }

        // 1B. Active Transfers Card (only shown when active/queued transfers or storage errors exist)
        if (showTransfersCard) {
            item {
                TransfersAndOfflineQueueCard(
                    transferRecords = fileState.transferRecords,
                    requireConfirmation = fileState.requireFileAcceptConfirmation,
                    lastError = fileState.lastError,
                    onToggleRequireConfirmation = onToggleRequireFileAcceptConfirmation,
                    onApproveTransfer = onApproveIncomingTransfer,
                    onCancelTransfer = onCancelOrRemoveTransfer,
                    onClearCompleted = onClearCompletedTransfers,
                    onQueueNewFile = onRequestUploadFile
                )
            }
        }

        // 2. Single Sleek Animated Auto-Elevation Progress Banner when Connected via Bluetooth Only
        if ((fileState.isTransportElevating || fileState.isBluetoothFallbackActive) && !dismissedElevationBanner) {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("transport_elevation_banner")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Speed,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Boosting speed to Wi-Fi Direct / Hotspot...",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                    Text(
                                        text = "Bluetooth browsing & small files (<= 5 MB) ready now",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                                    )
                                }
                            }
                            FilledTonalButton(
                                onClick = onTriggerTransportElevation,
                                modifier = Modifier.testTag("boost_transport_button")
                            ) {
                                Text("Boost Now", maxLines = 1)
                            }
                            IconButton(
                                onClick = { dismissedElevationBanner = true },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Dismiss boost banner",
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        if (fileState.isTransportElevating) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(999.dp))
                            )
                        }
                    }
                }
            }
        }

        // 3. Expandable Media3 ExoPlayer Sheet when a Video or Audio File is Tapped
        if (!fileState.activeStreamUrl.isNullOrBlank()) {
            item {
                val streamTitle = fileState.activeStreamTitle ?: "Remote Media Stream"
                val streamMime = fileState.activeStreamMimeType ?: "video/mp4"
                val isVideo = streamMime.startsWith("video/")
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("active_stream_player_card"),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = if (isVideo) Icons.Default.Movie else Icons.Default.Audiotrack,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = streamTitle,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "HTTP 206 Byte-Range Stream · Zero Local Storage",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
                                    )
                                }
                            }
                            IconButton(
                                onClick = onCloseStreamEntry,
                                modifier = Modifier.testTag("close_stream_player_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Close Stream Player"
                                )
                            }
                        }

                        if (isVideo) {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(190.dp)
                                    .testTag("remote_video_surface_container"),
                                shape = RoundedCornerShape(14.dp),
                                color = Color.Black
                            ) {
                                com.omni.syncbridge.audio.ProportionalPlayerView(
                                    exoPlayer = exoPlayer,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .aspectRatio(16f / 9f)
                                )
                            }
                        }

                        // Scrub / Seek Bar
                        Slider(
                            value = if (isDraggingStreamSlider) streamScrubProgress else playbackProgressFraction,
                            onValueChange = { fraction ->
                                isDraggingStreamSlider = true
                                streamScrubProgress = fraction
                                val dur = exoPlayer?.duration ?: 0L
                                if (dur > 0L) {
                                    exoPlayer?.seekTo((dur * fraction).toLong())
                                }
                            },
                            onValueChangeFinished = {
                                isDraggingStreamSlider = false
                            },
                            valueRange = 0f..1f,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("remote_stream_scrub_slider")
                        )

                        // Cast to Multi-Speaker Studio action button
                        Button(
                            onClick = {
                                val matchingEntry = fileState.entries.firstOrNull { e ->
                                    e.name == streamTitle
                                } ?: RemoteFileEntry(
                                    name = streamTitle,
                                    path = fileState.currentPath + "/" + streamTitle,
                                    isDirectory = false,
                                    sizeBytes = 0L,
                                    lastModified = System.currentTimeMillis(),
                                    mimeType = streamMime
                                )
                                onCastEntryToStudio(matchingEntry)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cast_to_studio_button"),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Cast,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Cast to Multi-Speaker Studio")
                        }
                    }
                }
            }
        }

        // 4. Non-Media Preview Bar & Download Progress Banner
        val progress = fileState.transferProgress ?: 0f
        if (progress > 0f || selectedOtherFileForDownload != null) {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("non_media_preview_bar")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val fileForDownload = selectedOtherFileForDownload
                        if (fileForDownload != null && progress <= 0f) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = fileForDownload.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${formatBytes(fileForDownload.sizeBytes)} · Saves to Downloads/SyncBridge",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = { selectedOtherFileForDownload = null }) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Cancel"
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = {
                                        onDownloadEntry(fileForDownload)
                                        selectedOtherFileForDownload = null
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("confirm_download_file_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Download to This Device", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }

                                OutlinedButton(
                                    onClick = {
                                        onCastEntryToStudio(fileForDownload)
                                        selectedOtherFileForDownload = null
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("cast_selected_file_to_studio_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Cast,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Cast to Studio Group", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        } else {
                            Text(
                                text = fileState.transferLabel ?: fileState.statusNote,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            LinearProgressIndicator(
                                progress = { progress.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(999.dp))
                            )
                        }
                    }
                }
            }
        }

        // 5. File & Folder List (3-Column Grid on Tablet, Minimalist Single-Line List on Phone)
        if (filteredEntries.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (fileState.entries.isEmpty()) "Folder is empty" else "No matching files",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        FilledTonalButton(onClick = onRefreshDirectory) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Reload")
                        }
                    }
                }
            }
        } else if (isExpanded) {
            item {
                val folders = remember(filteredEntries) { filteredEntries.filter { it.isDirectory } }
                val files = remember(filteredEntries) { filteredEntries.filter { !it.isDirectory } }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(460.dp)
                        .testTag("tablet_files_split_pane")
                ) {
                    ResizableSplitPane(
                        initialSplitFraction = 0.34f,
                        minSplitFraction = 0.22f,
                        maxSplitFraction = 0.56f,
                        splitKey = "tablet_files_folders_vs_items",
                        leftPane = {
                            Card(
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                ),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    item {
                                        Text(
                                            text = "Folders (${folders.size})",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                    if (folders.isEmpty()) {
                                        item {
                                            Text(
                                                text = "No subfolders in current path",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    } else {
                                        items(folders, key = { it.path }) { folderEntry ->
                                            GoogleFilesStyleEntryRow(
                                                entry = folderEntry,
                                                peerHost = fileState.selectedPeerHost,
                                                peerPort = fileState.listeningPort,
                                                sessionToken = fileState.sessionAuthToken,
                                                onOpenFolder = { onOpenDirectory(folderEntry.path) },
                                                onPlayMedia = { onPlayStreamEntry(folderEntry) },
                                                onSelectOtherFile = { selectedOtherFileForDownload = folderEntry },
                                                onDownloadDirect = { onDownloadEntry(folderEntry) }
                                            )
                                        }
                                    }
                                }
                            }
                        },
                        rightPane = {
                            Card(
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                ),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                val rightList = if (files.isNotEmpty()) files else filteredEntries
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    item {
                                        Text(
                                            text = "Files (${files.size})",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                    items(rightList.chunked(2), key = { chunk -> chunk.first().path }) { rowEntries ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("tablet_files_grid_row"),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            rowEntries.forEach { entry ->
                                                Box(modifier = Modifier.weight(1f)) {
                                                    GoogleFilesStyleEntryRow(
                                                        entry = entry,
                                                        peerHost = fileState.selectedPeerHost,
                                                        peerPort = fileState.listeningPort,
                                                        sessionToken = fileState.sessionAuthToken,
                                                        onOpenFolder = { onOpenDirectory(entry.path) },
                                                        onPlayMedia = { onPlayStreamEntry(entry) },
                                                        onSelectOtherFile = { selectedOtherFileForDownload = entry },
                                                        onDownloadDirect = { onDownloadEntry(entry) }
                                                    )
                                                }
                                            }
                                            if (rowEntries.size == 1) {
                                                Spacer(modifier = Modifier.weight(1f))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    )
                }
            }
        } else {
            items(filteredEntries, key = { it.path }) { entry ->
                GoogleFilesStyleEntryRow(
                    entry = entry,
                    peerHost = fileState.selectedPeerHost,
                    peerPort = fileState.listeningPort,
                    sessionToken = fileState.sessionAuthToken,
                    onOpenFolder = { onOpenDirectory(entry.path) },
                    onPlayMedia = { onPlayStreamEntry(entry) },
                    onSelectOtherFile = { selectedOtherFileForDownload = entry },
                    onDownloadDirect = { onDownloadEntry(entry) }
                )
            }
        }
    }
}

@Composable
private fun TransfersAndOfflineQueueCard(
    transferRecords: List<FileTransferRecord>,
    requireConfirmation: Boolean,
    lastError: String?,
    onToggleRequireConfirmation: (Boolean) -> Unit,
    onApproveTransfer: (String) -> Unit,
    onCancelTransfer: (String) -> Unit,
    onClearCompleted: () -> Unit,
    onQueueNewFile: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("transfers_and_offline_queue_card"),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.SwapVert,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(
                            text = "Transfers & Offline Queue",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Saved in Downloads/SyncBridge",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (transferRecords.any { it.status == QueuedTransferStatus.COMPLETED }) {
                    TextButton(
                        onClick = onClearCompleted,
                        modifier = Modifier.testTag("clear_completed_transfers_button")
                    ) {
                        Text("Clear Done", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            // Privacy Switch: Ask confirmation before accepting incoming files (Off by default per user request)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Ask confirmation before saving received files (Privacy)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = requireConfirmation,
                    onCheckedChange = onToggleRequireConfirmation,
                    modifier = Modifier.testTag("require_file_accept_confirmation_switch")
                )
            }

            if (!lastError.isNullOrBlank() && lastError.contains("storage", ignoreCase = true)) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = lastError,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            if (transferRecords.isEmpty()) {
                Text(
                    text = "No queued or recent file transfers. Tap Upload to send now or queue for next connect.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                transferRecords.take(6).forEach { item ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("transfer_record_${item.fileName}")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${if (item.direction == TransferDirection.OUTGOING_SEND) "↑ " else "↓ "}${item.fileName}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${formatBytes(item.totalBytes)} · ${item.errorNote ?: item.status.label}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (item.status == QueuedTransferStatus.FAILED_NO_SPACE) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (item.status == QueuedTransferStatus.PENDING_USER_APPROVAL) {
                                        FilledTonalButton(
                                            onClick = { onApproveTransfer(item.transferId) },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                            modifier = Modifier.height(30.dp)
                                        ) {
                                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(14.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Accept", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                    IconButton(
                                        onClick = { onCancelTransfer(item.transferId) },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Remove transfer",
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            }
                            if (item.status == QueuedTransferStatus.TRANSFERRING) {
                                LinearProgressIndicator(
                                    progress = { item.progressFraction },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CleanFilesToolbarAndBreadcrumbsCard(
    currentPath: String,
    freeSpaceBytes: Long,
    totalSpaceBytes: Long,
    peerLabel: String,
    onOpenDirectory: (String) -> Unit,
    onNavigateUp: () -> Unit,
    onRefreshDirectory: () -> Unit,
    onRequestUploadFile: () -> Unit
) {
    val breadcrumbs = remember(currentPath) {
        buildBreadcrumbs(currentPath)
    }
    val usedFraction = remember(freeSpaceBytes, totalSpaceBytes) {
        if (totalSpaceBytes <= 0L) 0.25f
        else ((totalSpaceBytes - freeSpaceBytes).toFloat() / totalSpaceBytes.toFloat()).coerceIn(0.05f, 0.98f)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("file_explorer_toolbar_card"),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                breadcrumbs.forEachIndexed { index, (label, path) ->
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (index == breadcrumbs.lastIndex) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { onOpenDirectory(path) }
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (index == breadcrumbs.lastIndex) FontWeight.Bold else FontWeight.Medium,
                            color = if (index == breadcrumbs.lastIndex) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                    if (index < breadcrumbs.lastIndex) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Storage,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "${formatBytes(freeSpaceBytes)} free on $peerLabel",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    LinearProgressIndicator(
                        progress = { usedFraction },
                        modifier = Modifier
                            .fillMaxWidth(0.85f)
                            .height(5.dp)
                            .clip(RoundedCornerShape(999.dp))
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    IconButton(
                        onClick = onNavigateUp,
                        modifier = Modifier.testTag("file_nav_up_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ArrowUpward,
                            contentDescription = "Up Folder"
                        )
                    }
                    IconButton(
                        onClick = onRefreshDirectory,
                        modifier = Modifier.testTag("file_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh Folder"
                        )
                    }
                    FilledTonalButton(
                        onClick = onRequestUploadFile,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.testTag("file_upload_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Upload,
                            contentDescription = "Upload File",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Upload",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GoogleFilesStyleEntryRow(
    entry: RemoteFileEntry,
    peerHost: String?,
    peerPort: Int,
    sessionToken: String?,
    onOpenFolder: () -> Unit,
    onPlayMedia: () -> Unit,
    onSelectOtherFile: () -> Unit,
    onDownloadDirect: () -> Unit
) {
    val isStreamableMedia = entry.mimeType.startsWith("video/") || entry.mimeType.startsWith("audio/")
    val isThumbnailSupported = !entry.isDirectory &&
        (entry.mimeType.startsWith("image/") || entry.mimeType.startsWith("video/"))

    val (iconVector, iconBgColor, iconTint) = resolveFileVisuals(entry)
    var thumbnailBitmap by remember(entry.path, peerHost) {
        val key = "${peerHost.orEmpty()}:${entry.path}"
        mutableStateOf(RemoteThumbnailMemoryCache.lru.get(key))
    }

    if (isThumbnailSupported && !peerHost.isNullOrBlank() && thumbnailBitmap == null) {
        LaunchedEffect(entry.path, peerHost, peerPort, sessionToken) {
            val cacheKey = "$peerHost:${entry.path}"
            val cached = RemoteThumbnailMemoryCache.lru.get(cacheKey)
            if (cached != null) {
                thumbnailBitmap = cached
                return@LaunchedEffect
            }
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val tokenParam = if (!sessionToken.isNullOrBlank()) "&token=$sessionToken" else ""
                    val url = if (entry.sealedThumbnailToken.isNotBlank()) {
                        val encId = URLEncoder.encode(entry.sealedThumbnailToken, StandardCharsets.UTF_8.name())
                        URL("http://$peerHost:$peerPort/api/resource?id=$encId$tokenParam")
                    } else {
                        val encPath = URLEncoder.encode(entry.path, StandardCharsets.UTF_8.name())
                        URL("http://$peerHost:$peerPort/api/thumbnail?path=$encPath$tokenParam")
                    }
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        connectTimeout = 3_500
                        readTimeout = 5_000
                        if (!sessionToken.isNullOrBlank()) {
                            setRequestProperty("X-SyncBridge-Token", sessionToken)
                        }
                    }
                    try {
                        if (conn.responseCode in 200..299) {
                            conn.inputStream.use { stream ->
                                BitmapFactory.decodeStream(stream)?.asImageBitmap()
                            }
                        } else {
                            null
                        }
                    } finally {
                        conn.disconnect()
                    }
                }.getOrNull()
            }
            if (loaded != null) {
                RemoteThumbnailMemoryCache.lru.put(cacheKey, loaded)
                thumbnailBitmap = loaded
            }
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                when {
                    entry.isDirectory -> onOpenFolder()
                    isStreamableMedia -> onPlayMedia()
                    else -> onSelectOtherFile()
                }
            }
            .testTag("file_entry_${entry.name}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = iconBgColor,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .testTag("file_thumbnail_box_${entry.name}")
                ) {
                    val loadedBmp = thumbnailBitmap
                    if (loadedBmp != null) {
                        Image(
                            bitmap = loadedBmp,
                            contentDescription = "${entry.name} thumbnail",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = iconVector,
                                contentDescription = null,
                                tint = iconTint,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (entry.isDirectory && entry.childCount > 0) {
                        Text(
                            text = "${entry.childCount} items",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false
                        )
                    } else if (!entry.isDirectory && entry.sizeBytes > 0L) {
                        Text(
                            text = formatBytes(entry.sizeBytes),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            if (!entry.isDirectory) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isStreamableMedia) {
                        IconButton(
                            onClick = onPlayMedia,
                            modifier = Modifier.testTag("stream_file_${entry.name}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = "Stream ${entry.name}",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    IconButton(
                        onClick = onDownloadDirect,
                        modifier = Modifier.testTag("download_file_${entry.name}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = "Download ${entry.name}",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "Open Folder",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun resolveFileVisuals(entry: RemoteFileEntry): Triple<ImageVector, Color, Color> {
    val lower = entry.name.lowercase(Locale.getDefault())
    return when {
        entry.isDirectory -> Triple(
            Icons.Default.Folder,
            Color(0xFFFEF3C7),
            Color(0xFFD97706)
        )
        entry.mimeType.startsWith("video/") || lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".webm") -> Triple(
            Icons.Default.Movie,
            Color(0xFFEDE9FE),
            Color(0xFF7C3AED)
        )
        entry.mimeType.startsWith("audio/") || lower.endsWith(".mp3") || lower.endsWith(".flac") || lower.endsWith(".wav") -> Triple(
            Icons.Default.Audiotrack,
            Color(0xFFDBEAFE),
            Color(0xFF2563EB)
        )
        entry.mimeType.startsWith("image/") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp") -> Triple(
            Icons.Default.Image,
            Color(0xFFD1FAE5),
            Color(0xFF059669)
        )
        lower.endsWith(".pdf") -> Triple(
            Icons.Default.Description,
            Color(0xFFFEE2E2),
            Color(0xFFDC2626)
        )
        lower.endsWith(".apk") -> Triple(
            Icons.Default.Android,
            Color(0xFFDCFCE7),
            Color(0xFF16A34A)
        )
        else -> Triple(
            Icons.AutoMirrored.Filled.InsertDriveFile,
            Color(0xFFE2E8F0),
            Color(0xFF475569)
        )
    }
}

private fun buildBreadcrumbs(rawPath: String): List<Pair<String, String>> {
    val clean = rawPath.trim()
    if (clean.isEmpty() || clean == "/") {
        return listOf("Internal Storage" to "/storage/emulated/0")
    }
    val rootPrefix = "/storage/emulated/0"
    if (clean.startsWith(rootPrefix)) {
        val result = mutableListOf("Internal Storage" to rootPrefix)
        val remainder = clean.removePrefix(rootPrefix).trim('/')
        if (remainder.isNotEmpty()) {
            var running = rootPrefix
            remainder.split('/').forEach { segment ->
                running = "$running/$segment"
                result.add(segment to running)
            }
        }
        return result
    }
    val segments = clean.trim('/').split('/').filter { it.isNotBlank() }
    val result = mutableListOf<Pair<String, String>>()
    var running = ""
    segments.forEach { seg ->
        running = "$running/$seg"
        result.add(seg to running)
    }
    return if (result.isEmpty()) listOf("Internal Storage" to clean) else result
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format(Locale.US, "%.1f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.US, "%.1f KB", bytes / kb)
        else -> "$bytes B"
    }
}

private fun formatFileDate(timestampMs: Long): String {
    if (timestampMs <= 0L) return "Recent"
    return try {
        SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(timestampMs))
    } catch (_: Exception) {
        "Recent"
    }
}
