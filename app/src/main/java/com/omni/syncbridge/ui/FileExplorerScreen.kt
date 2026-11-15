package com.omni.syncbridge.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.exoplayer.ExoPlayer
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.omni.syncbridge.FileExplorerUiState
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.RemoteFileEntry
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
    onCastEntryToStudio: (RemoteFileEntry) -> Unit = {}
) {
    var previewLocalStorageWhenDisconnected by remember { mutableStateOf(false) }
    var selectedOtherFileForDownload by remember { mutableStateOf<RemoteFileEntry?>(null) }
    var isDraggingStreamSlider by remember { mutableStateOf(false) }
    var streamScrubProgress by remember { mutableFloatStateOf(0f) }

    val primaryPeer = peers.firstOrNull()
    val hasRemotePeer = peers.isNotEmpty() || fileState.selectedPeerHost != null

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("file_explorer_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Clean Toolbar & Breadcrumbs (Zero Text Clipping!)
        item {
            CleanFilesToolbarAndBreadcrumbsCard(
                currentPath = fileState.currentPath,
                freeSpaceBytes = fileState.freeSpaceBytes,
                totalSpaceBytes = fileState.totalSpaceBytes,
                peerLabel = primaryPeer?.deviceName ?: "Remote Tablet",
                onOpenDirectory = onOpenDirectory,
                onNavigateUp = onNavigateUp,
                onRefreshDirectory = onRefreshDirectory,
                onRequestUploadFile = onRequestUploadFile
            )
        }

        // 2. Single Sleek Animated Auto-Elevation Progress Banner when Connected via Bluetooth Only
        if (fileState.isTransportElevating || fileState.isBluetoothFallbackActive) {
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
                ElevatedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("active_stream_player_card"),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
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

        // 4. Non-Media Preview Bar & Download Progress Banner (360dp Fix: Filename Stacked Above Action Buttons)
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
                            // Top Row: Full Filename + File Size + Close Icon (Never clipped by action buttons on 360dp!)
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
                                        text = "${formatBytes(fileForDownload.sizeBytes)} · Never downloaded automatically",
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

                            // Bottom Row: Action Buttons Stacked Below Filename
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

        // 5. Connection Empty State OR File & Folder List (3-Column Grid on Tablet, List on Phone)
        if (!hasRemotePeer && !fileState.isTransportElevating && !previewLocalStorageWhenDisconnected) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("files_not_connected_card"),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.size(64.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.CloudOff,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(30.dp)
                                )
                            }
                        }
                        Text(
                            text = "Not connected to a remote device",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Link your bagged Tablet or Phone to browse, upload, and stream 2GB+ movies with zero local storage usage.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = onGoToDevicesTab,
                                modifier = Modifier.testTag("go_to_devices_button")
                            ) {
                                Text("Go to Devices")
                            }
                            OutlinedButton(
                                onClick = {
                                    previewLocalStorageWhenDisconnected = true
                                    onRefreshDirectory()
                                },
                                modifier = Modifier.testTag("browse_local_storage_button")
                            ) {
                                Text("Local Storage")
                            }
                        }
                    }
                }
            }
        } else if (fileState.entries.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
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
                            text = "Folder is empty",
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
                            Text("Reload Directory")
                        }
                    }
                }
            }
        } else if (isExpanded) {
            // 3-Column Grid on Tablet
            items(fileState.entries.chunked(3), key = { chunk -> chunk.first().path }) { rowEntries ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tablet_files_grid_row"),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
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
                    repeat(3 - rowEntries.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        } else {
            items(fileState.entries, key = { it.path }) { entry ->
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

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("file_explorer_toolbar_card"),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Row 1: Scrollable Breadcrumb Chips (Internal Storage > Download > Movies)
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

            // Row 2: Storage Usage Bar on Left + Crisp Icon Buttons (Up Folder, Refresh, Upload) on Right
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
    sessionToken: String? = null,
    onOpenFolder: () -> Unit,
    onPlayMedia: () -> Unit,
    onSelectOtherFile: () -> Unit,
    onDownloadDirect: () -> Unit
) {
    val lowerName = entry.name.lowercase(Locale.getDefault())
    val isImageOrVideo = !entry.isDirectory && (
        entry.mimeType.startsWith("image/") ||
            entry.mimeType.startsWith("video/") ||
            lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") ||
            lowerName.endsWith(".png") || lowerName.endsWith(".webp") ||
            lowerName.endsWith(".mp4") || lowerName.endsWith(".mkv") ||
            lowerName.endsWith(".mov") || lowerName.endsWith(".webm")
        )
    val isStreamableMedia = !entry.isDirectory && (
        entry.mimeType.startsWith("video/") ||
            entry.mimeType.startsWith("audio/") ||
            lowerName.endsWith(".mp4") ||
            lowerName.endsWith(".mkv") ||
            lowerName.endsWith(".mov") ||
            lowerName.endsWith(".webm") ||
            lowerName.endsWith(".mp3") ||
            lowerName.endsWith(".wav") ||
            lowerName.endsWith(".flac")
        )

    val thumbnailUrl = remember(peerHost, peerPort, entry.path, isImageOrVideo, sessionToken) {
        if (!isImageOrVideo || peerHost.isNullOrBlank()) null
        else {
            val encoded = URLEncoder.encode(entry.path, StandardCharsets.UTF_8.name())
            val tokenParam = sessionToken?.takeIf { it.isNotBlank() }?.let { "&token=$it" } ?: ""
            "http://$peerHost:$peerPort/api/thumbnail?path=$encoded$tokenParam"
        }
    }
    var thumbnailBitmap by remember(thumbnailUrl) {
        mutableStateOf(thumbnailUrl?.let { RemoteThumbnailMemoryCache.lru.get(it) })
    }
    LaunchedEffect(thumbnailUrl) {
        if (thumbnailUrl != null && thumbnailBitmap == null) {
            val fetched = withContext(Dispatchers.IO) {
                runCatching {
                    val conn = (URL(thumbnailUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        sessionToken?.takeIf { it.isNotBlank() }?.let {
                            setRequestProperty("x-syncbridge-token", it)
                        }
                        connectTimeout = 4_000
                        readTimeout = 6_000
                    }
                    try {
                        if (conn.responseCode in 200..299) {
                            val bytes = conn.inputStream.use { it.readBytes() }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                        } else {
                            null
                        }
                    } finally {
                        conn.disconnect()
                    }
                }.getOrNull()
            }
            if (fetched != null) {
                RemoteThumbnailMemoryCache.lru.put(thumbnailUrl, fetched)
                thumbnailBitmap = fetched
            }
        }
    }

    val (iconVector, iconBgColor, iconTint) = remember(entry.name, entry.isDirectory, entry.mimeType) {
        resolveFileVisuals(entry)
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

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (entry.isDirectory) {
                            "Folder · ${formatFileDate(entry.lastModified)}"
                        } else {
                            "${formatBytes(entry.sizeBytes)} · ${formatFileDate(entry.lastModified)}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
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
