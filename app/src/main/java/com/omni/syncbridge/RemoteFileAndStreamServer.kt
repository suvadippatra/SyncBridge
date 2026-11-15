package com.omni.syncbridge

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.util.Base64
import android.util.Log
import android.webkit.MimeTypeMap
import com.omni.syncbridge.files.AuthenticatedNanoHttpServer
import com.omni.syncbridge.files.WebpThumbnailEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

class PeerOfflineException(message: String = DEFAULT_MESSAGE) : IOException(message) {
    companion object { const val DEFAULT_MESSAGE = "Connect to a device to browse its files" }
}

@Serializable
data class RemoteFileEntry(val name: String, val path: String, val isDirectory: Boolean, val sizeBytes: Long, val lastModified: Long, val mimeType: String)

@Serializable
data class RemoteDirectoryListing(val currentPath: String, val parentPath: String?, val freeSpaceBytes: Long, val totalSpaceBytes: Long, val entries: List<RemoteFileEntry>)

@Serializable
data class UploadResultResponse(val status: String, val savedPath: String, val bytesWritten: Long)

data class FileExplorerUiState(
    val isServerRunning: Boolean = false, val isModuleEnabled: Boolean = true,
    val boundIpAddress: String? = null, val listeningPort: Int = RemoteFileAndStreamServer.HTTP_PORT,
    val serverPort: Int = RemoteFileAndStreamServer.HTTP_PORT, val selectedPeerHost: String? = null,
    val currentPath: String = "", val parentPath: String? = null,
    val freeSpaceBytes: Long = 0L, val totalSpaceBytes: Long = 0L,
    val entries: List<RemoteFileEntry> = emptyList(), val isLoading: Boolean = false,
    val isUploading: Boolean = false, val isDownloading: Boolean = false,
    val isTransportElevating: Boolean = false, val transferProgress: Float? = null,
    val transferLabel: String? = null, val activeStreamUrl: String? = null,
    val activeStreamTitle: String? = null, val activeStreamMimeType: String? = null,
    val activeVideoStreamUrl: String? = null, val activeVideoTitle: String? = null,
    val lastDownloadedFilePath: String? = null, val lastError: String? = null,
    val isBluetoothFallbackActive: Boolean = false,
    val sessionAuthToken: String? = null,
    val statusNote: String = PeerOfflineException.DEFAULT_MESSAGE
) {
    val activeTransfers: List<String>
        get() = if (isUploading || isDownloading || !activeStreamUrl.isNullOrBlank()) listOf("active") else emptyList()
}

class RemoteFileAndStreamServer(
    private val context: Context,
    private val port: Int = HTTP_PORT,
    private val storageRootProvider: () -> File = { defaultStorageRoot(context) },
    private val onRequestHighBandwidthElevation: () -> Unit = {},
    var sessionTokenProvider: () -> String? = { null },
    var authorizedPeerIpsProvider: () -> Set<String> = { emptySet() }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var embeddedServer: AuthenticatedNanoHttpServer? = null
    private var activePort: Int = port
    @Volatile private var moduleEnabled: Boolean = true
    private val thumbnailEngine = WebpThumbnailEngine()
    private val registeredProxyUris = ConcurrentHashMap.newKeySet<String>()
    private val btTransferBuffers = ConcurrentHashMap<String, MutableMap<Int, ByteArray>>()

    private val _state = MutableStateFlow(FileExplorerUiState(listeningPort = port))
    val state: StateFlow<FileExplorerUiState> = _state.asStateFlow()

    @Synchronized
    fun startServer(bindHost: String? = null): Boolean {
        if (!moduleEnabled) {
            _state.value = _state.value.copy(isServerRunning = false, statusNote = "File Server disabled")
            return false
        }
        if (embeddedServer?.isAlive == true) {
            val ip = bindHost ?: resolveLocalHighSpeedIpv4()
            _state.value = _state.value.copy(isServerRunning = true, boundIpAddress = ip, listeningPort = activePort)
            return true
        }
        val candidatePorts = if (port == HTTP_PORT) listOf(HTTP_PORT, 0) else listOf(port, 0)
        for (candidate in candidatePorts) {
            try {
                val server = AuthenticatedNanoHttpServer(
                    context.applicationContext, null, candidate, storageRootProvider,
                    sessionTokenProvider, authorizedPeerIpsProvider, thumbnailEngine
                )
                server.start(SOCKET_READ_TIMEOUT_MS, false)
                embeddedServer = server
                activePort = server.listeningPort
                val ip = bindHost ?: resolveLocalHighSpeedIpv4()
                _state.value = _state.value.copy(
                    isServerRunning = true,
                    boundIpAddress = ip,
                    listeningPort = activePort,
                    serverPort = activePort,
                    sessionAuthToken = sessionTokenProvider(),
                    lastError = null
                )
                return true
            } catch (e: IOException) {
                Log.w(TAG, "Port $candidate bind failed: ${e.message}")
            }
        }
        _state.value = _state.value.copy(isServerRunning = false, lastError = "Unable to bind port $port")
        return false
    }

    @Synchronized
    fun stopServer() {
        runCatching { embeddedServer?.stop() }
        embeddedServer = null
        _state.value = _state.value.copy(isServerRunning = false, statusNote = "HTTP File Server stopped")
    }

    fun destroy() { stopServer(); scope.cancel() }
    fun setModuleEnabled(enabled: Boolean) {
        moduleEnabled = enabled
        _state.value = _state.value.copy(isModuleEnabled = enabled)
        if (!enabled) stopServer() else startServer()
    }
    fun getListeningPort(): Int = activePort

    fun requireConnectedPeerEndpoint(peers: List<PeerDeviceState> = emptyList()): Result<Pair<String, Int>> {
        val selectedHost = _state.value.selectedPeerHost?.takeIf { it.isNotBlank() }
        if (selectedHost != null) {
            val peerPort = peers.firstOrNull { it.ipAddress == selectedHost }?.httpStreamPort?.takeIf { it > 0 } ?: activePort
            return Result.success(selectedHost to peerPort)
        }
        val highSpeedPeer = peers.firstOrNull { !it.ipAddress.isNullOrBlank() }
        return if (highSpeedPeer?.ipAddress != null) Result.success(highSpeedPeer.ipAddress to (highSpeedPeer.httpStreamPort.takeIf { it > 0 } ?: HTTP_PORT)) else Result.failure(PeerOfflineException())
    }

    fun onFileExplorerOpened(peers: List<PeerDeviceState>, health: TransportHealthState) {
        if (!moduleEnabled) {
            _state.value = _state.value.copy(statusNote = "Enable Remote File Server in Power Saver to browse or stream")
            return
        }
        if (embeddedServer?.isAlive != true) startServer(health.localIpv4)
        val highSpeedPeer = peers.firstOrNull { !it.ipAddress.isNullOrBlank() }
        val onlyBt = highSpeedPeer == null && (peers.any { it.activeTransport == TransportType.BLUETOOTH_RFCOMM } || health.bluetoothConnectedCount > 0)
        when {
            highSpeedPeer != null -> {
                val peerHost = highSpeedPeer.ipAddress!!
                val peerPort = if (highSpeedPeer.httpStreamPort > 0) highSpeedPeer.httpStreamPort else HTTP_PORT
                _state.value = _state.value.copy(
                    selectedPeerHost = peerHost,
                    sessionAuthToken = sessionTokenProvider(),
                    isTransportElevating = false,
                    lastError = null,
                    statusNote = "Connected to ${highSpeedPeer.deviceName}"
                )
                scope.launch { fetchRemoteDirectory(peerHost, peerPort, _state.value.currentPath) }
            }
            onlyBt -> {
                _state.value = _state.value.copy(selectedPeerHost = null, entries = emptyList(), isLoading = false, isTransportElevating = true, lastError = null, statusNote = "Bluetooth link — waking Wi-Fi Direct/Hotspot...")
                onRequestHighBandwidthElevation()
            }
            else -> _state.value = _state.value.copy(selectedPeerHost = null, currentPath = "", parentPath = null, entries = emptyList(), isLoading = false, isTransportElevating = false, lastError = null, statusNote = PeerOfflineException.DEFAULT_MESSAGE)
        }
    }

    suspend fun fetchRemoteDirectory(peerHost: String?, peerPort: Int = activePort, remotePath: String = ""): Result<RemoteDirectoryListing> = withContext(Dispatchers.IO) {
        val cleanHost = peerHost?.trim().orEmpty()
        if (cleanHost.isBlank()) {
            val err = PeerOfflineException()
            _state.value = _state.value.copy(selectedPeerHost = null, entries = emptyList(), isLoading = false, statusNote = err.message ?: PeerOfflineException.DEFAULT_MESSAGE)
            return@withContext Result.failure(err)
        }
        _state.value = _state.value.copy(isLoading = true, selectedPeerHost = cleanHost, lastError = null)
        runCatching {
            val enc = URLEncoder.encode(remotePath, StandardCharsets.UTF_8.name())
            val token = sessionTokenProvider()
            val tokenParam = if (!token.isNullOrBlank()) "&token=$token" else ""
            val conn = (URL("http://$cleanHost:$peerPort/api/list?path=$enc$tokenParam").openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000; readTimeout = 10_000
                if (!token.isNullOrBlank()) setRequestProperty("X-SyncBridge-Token", token)
            }
            try {
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) throw IOException("HTTP $code: $body")
                val listing = PacketCodec.json.decodeFromString<RemoteDirectoryListing>(body)
                _state.value = _state.value.copy(isLoading = false, isTransportElevating = false, selectedPeerHost = cleanHost, currentPath = listing.currentPath, parentPath = listing.parentPath, freeSpaceBytes = listing.freeSpaceBytes, totalSpaceBytes = listing.totalSpaceBytes, entries = listing.entries, lastError = null, statusNote = "Loaded ${listing.entries.size} items from $cleanHost")
                listing
            } finally { conn.disconnect() }
        }.onFailure { err -> _state.value = _state.value.copy(isLoading = false, lastError = err.message, statusNote = "Browse failed: ${err.message}") }
    }

    suspend fun downloadFile(peerHost: String?, peerPort: Int = activePort, remotePath: String, destinationFile: File): Result<File> = withContext(Dispatchers.IO) {
        val cleanHost = peerHost?.trim().orEmpty()
        if (cleanHost.isBlank()) return@withContext Result.failure(PeerOfflineException())
        _state.value = _state.value.copy(isDownloading = true, lastError = null)
        runCatching {
            val enc = URLEncoder.encode(remotePath, StandardCharsets.UTF_8.name())
            val token = sessionTokenProvider()
            val tokenParam = if (!token.isNullOrBlank()) "&token=$token" else ""
            val conn = (URL("http://$cleanHost:$peerPort/api/download?path=$enc$tokenParam").openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000; readTimeout = 30_000
                if (!token.isNullOrBlank()) setRequestProperty("X-SyncBridge-Token", token)
            }
            try {
                if (conn.responseCode !in 200..299) throw IOException("Download HTTP ${conn.responseCode}")
                destinationFile.parentFile?.mkdirs()
                BufferedInputStream(conn.inputStream).use { i -> BufferedOutputStream(FileOutputStream(destinationFile)).use { o -> i.copyTo(o, IO_BUFFER_BYTES); o.flush() } }
                _state.value = _state.value.copy(isDownloading = false, lastDownloadedFilePath = destinationFile.absolutePath, statusNote = "Saved ${destinationFile.name} (${formatSizeMb(destinationFile.length())})")
                destinationFile
            } finally { conn.disconnect() }
        }.onFailure { err -> _state.value = _state.value.copy(isDownloading = false, lastError = err.message) }
    }

    suspend fun uploadFile(peerHost: String?, peerPort: Int = activePort, remoteTargetDir: String, localFile: File): Result<UploadResultResponse> = withContext(Dispatchers.IO) {
        val cleanHost = peerHost?.trim().orEmpty()
        if (cleanHost.isBlank()) return@withContext Result.failure(PeerOfflineException())
        _state.value = _state.value.copy(isUploading = true, lastError = null)
        runCatching {
            val encDir = URLEncoder.encode(remoteTargetDir, StandardCharsets.UTF_8.name())
            val encName = URLEncoder.encode(localFile.name, StandardCharsets.UTF_8.name())
            val token = sessionTokenProvider()
            val tokenParam = if (!token.isNullOrBlank()) "&token=$token" else ""
            val conn = (URL("http://$cleanHost:$peerPort/api/upload?path=$encDir&filename=$encName$tokenParam").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; doOutput = true; connectTimeout = 8_000; readTimeout = 60_000
                setFixedLengthStreamingMode(localFile.length())
                setRequestProperty("Content-Type", "application/octet-stream")
                setRequestProperty("X-Filename", localFile.name)
                if (!token.isNullOrBlank()) setRequestProperty("X-SyncBridge-Token", token)
            }
            try {
                BufferedInputStream(FileInputStream(localFile)).use { i -> BufferedOutputStream(conn.outputStream).use { o -> i.copyTo(o, IO_BUFFER_BYTES); o.flush() } }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) throw IOException("Upload failed (HTTP $code): $body")
                val response = PacketCodec.json.decodeFromString<UploadResultResponse>(body)
                _state.value = _state.value.copy(isUploading = false, statusNote = "Uploaded ${localFile.name} (${formatSizeMb(response.bytesWritten)})")
                response
            } finally { conn.disconnect() }
        }.onFailure { err -> _state.value = _state.value.copy(isUploading = false, lastError = err.message) }
    }

    fun buildStreamUrl(peerHost: String, peerPort: Int = activePort, remotePath: String): String =
        "http://$peerHost:$peerPort/api/stream?path=" + URLEncoder.encode(remotePath, StandardCharsets.UTF_8.name()) + (sessionTokenProvider()?.takeIf { it.isNotBlank() }?.let { "&token=$it" } ?: "")

    fun buildThumbnailUrl(peerHost: String, peerPort: Int = activePort, remotePath: String): String =
        "http://$peerHost:$peerPort/api/thumbnail?path=" + URLEncoder.encode(remotePath, StandardCharsets.UTF_8.name()) + (sessionTokenProvider()?.takeIf { it.isNotBlank() }?.let { "&token=$it" } ?: "")

    fun registerProxyUri(contentUri: Uri, preferredHostIp: String? = null): String? {
        registeredProxyUris.add(contentUri.toString())
        if (embeddedServer?.isAlive != true) startServer(preferredHostIp)
        val host = preferredHostIp?.takeIf { it.isNotBlank() } ?: _state.value.boundIpAddress?.takeIf { it.isNotBlank() } ?: resolveLocalHighSpeedIpv4() ?: return null
        return buildProxyUriStreamUrl(host, activePort, contentUri)
    }

    fun isProxyUriRegistered(uriString: String): Boolean = registeredProxyUris.contains(uriString)

    fun buildProxyUriStreamUrl(peerHost: String, peerPort: Int = activePort, contentUri: Uri): String {
        registeredProxyUris.add(contentUri.toString())
        return "http://$peerHost:$peerPort/api/proxy-uri?uri=" + URLEncoder.encode(contentUri.toString(), StandardCharsets.UTF_8.name()) + (sessionTokenProvider()?.takeIf { it.isNotBlank() }?.let { "&token=$it" } ?: "")
    }

    fun setActiveStreamTarget(entry: RemoteFileEntry, peerHost: String = _state.value.selectedPeerHost.orEmpty(), peerPort: Int = activePort) {
        if (peerHost.isBlank()) {
            clearActiveStream()
            _state.value = _state.value.copy(statusNote = PeerOfflineException.DEFAULT_MESSAGE)
        } else {
            val url = buildStreamUrl(peerHost, peerPort, entry.path)
            _state.value = _state.value.copy(activeStreamUrl = url, activeStreamTitle = entry.name, activeStreamMimeType = entry.mimeType, activeVideoStreamUrl = url, activeVideoTitle = entry.name, statusNote = "Streaming ${entry.name}")
        }
    }

    fun clearActiveStream() {
        _state.value = _state.value.copy(activeStreamUrl = null, activeStreamTitle = null, activeStreamMimeType = null, activeVideoStreamUrl = null, activeVideoTitle = null)
    }

    fun buildLocalDirectoryListing(rawPath: String?): RemoteDirectoryListing {
        val root = storageRootProvider().canonicalFile
        val targetDir = runCatching {
            if (rawPath.isNullOrBlank()) root else {
                val c = File(rawPath).let { if (it.isAbsolute) it else File(root, rawPath) }.canonicalFile
                if (c.canonicalPath.startsWith(root.canonicalPath)) c else root
            }
        }.getOrDefault(root)
        val stat = runCatching { StatFs(targetDir.absolutePath) }.getOrNull()
        val freeBytes = (stat?.availableBytes?.takeIf { it > 0L } ?: targetDir.usableSpace).coerceAtLeast(1024L * 1024L)
        val totalBytes = (stat?.totalBytes?.takeIf { it > 0L } ?: targetDir.totalSpace).coerceAtLeast(freeBytes)
        val children = targetDir.listFiles()?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            ?.map { file ->
                val rel = file.canonicalFile.relativeToOrSelf(root).path.replace('\\', '/')
                RemoteFileEntry(file.name, rel, file.isDirectory, if (file.isDirectory) 0L else file.length(), file.lastModified(), if (file.isDirectory) "inode/directory" else guessMimeType(file.name))
            }.orEmpty()
        val curRel = targetDir.relativeToOrSelf(root).path.replace('\\', '/').let { if (it == ".") "" else it }
        val parRel = if (targetDir == root) null else targetDir.parentFile?.canonicalFile?.relativeToOrSelf(root)?.path?.replace('\\', '/')?.let { if (it == ".") "" else it }
        return RemoteDirectoryListing(curRel, parRel, freeBytes, totalBytes, children)
    }

    fun onBtDirectoryListingReceived(listing: RemoteDirectoryListing) {
        _state.value = _state.value.copy(isLoading = false, isBluetoothFallbackActive = true, currentPath = listing.currentPath, parentPath = listing.parentPath, freeSpaceBytes = listing.freeSpaceBytes, totalSpaceBytes = listing.totalSpaceBytes, entries = listing.entries, lastError = null, statusNote = "Bluetooth mode (${listing.entries.size} items)")
    }

    fun requestBtFileDownload(entry: RemoteFileEntry, onSendPacket: (ControlPacket) -> Boolean): Result<Unit> {
        if (entry.sizeBytes > MAX_BT_SMALL_FILE_BYTES) {
            val msg = "${entry.name} exceeds 5 MB Bluetooth limit. Enable Hotspot."
            _state.value = _state.value.copy(isDownloading = false, lastError = msg, statusNote = msg)
            return Result.failure(IOException(msg))
        }
        val req = ControlPacket.BtSmallFileTransferPacket(transferId = "bt-dl-${System.currentTimeMillis()}", fileName = entry.name, remotePath = entry.path, mimeType = entry.mimeType, totalSizeBytes = entry.sizeBytes, isDownloadRequest = true)
        _state.value = _state.value.copy(isDownloading = true, transferProgress = 0.05f, transferLabel = "Bluetooth: ${entry.name}", lastError = null, statusNote = "Requesting ${entry.name}...")
        return if (onSendPacket(req)) Result.success(Unit) else Result.failure(IOException("Bluetooth unavailable"))
    }

    fun sendSmallFileOverBluetooth(localFile: File, remoteTargetDir: String, onSendPacket: (ControlPacket) -> Boolean): Result<Unit> {
        val len = localFile.length()
        if (len > MAX_BT_SMALL_FILE_BYTES) {
            val msg = "${localFile.name} exceeds 5 MB Bluetooth limit. Enable Hotspot."
            _state.value = _state.value.copy(isUploading = false, lastError = msg, statusNote = msg)
            return Result.failure(IOException(msg))
        }
        return runCatching {
            val bytes = localFile.readBytes()
            val totalChunks = ((bytes.size + BT_CHUNK_BYTES - 1) / BT_CHUNK_BYTES).coerceAtLeast(1)
            val tid = "bt-ul-${System.currentTimeMillis()}"
            val mime = guessMimeType(localFile.name)
            _state.value = _state.value.copy(isUploading = true, transferProgress = 0f, transferLabel = "Bluetooth: ${localFile.name}")
            for (idx in 0 until totalChunks) {
                val start = idx * BT_CHUNK_BYTES
                val slice = bytes.copyOfRange(start, minOf(start + BT_CHUNK_BYTES, bytes.size))
                val b64 = Base64.encodeToString(slice, Base64.NO_WRAP)
                val pkt = ControlPacket.BtSmallFileTransferPacket(tid, localFile.name, remoteTargetDir, mime, len, idx, totalChunks, b64, false)
                if (!onSendPacket(pkt)) throw IOException("Bluetooth send failed at chunk ${idx + 1}")
                _state.value = _state.value.copy(transferProgress = (idx + 1).toFloat() / totalChunks.toFloat())
            }
            _state.value = _state.value.copy(isUploading = false, transferProgress = null, transferLabel = null, statusNote = "Uploaded ${localFile.name}")
        }
    }

    fun handleIncomingBtSmallFilePacket(packet: ControlPacket.BtSmallFileTransferPacket, onSendPacket: (ControlPacket) -> Boolean) {
        if (!packet.errorText.isNullOrBlank()) {
            btTransferBuffers.remove(packet.transferId)
            _state.value = _state.value.copy(isDownloading = false, isUploading = false, transferProgress = null, lastError = packet.errorText, statusNote = packet.errorText)
            return
        }
        if (packet.isDownloadRequest) {
            scope.launch {
                val root = storageRootProvider().canonicalFile
                val targetFile = runCatching {
                    val c = File(packet.remotePath).let { if (it.isAbsolute) it else File(root, packet.remotePath) }.canonicalFile
                    if (c.canonicalPath.startsWith(root.canonicalPath)) c else null
                }.getOrNull()
                if (targetFile == null || !targetFile.isFile) {
                    onSendPacket(packet.copy(isDownloadRequest = false, errorText = "File not found")); return@launch
                }
                if (targetFile.length() > MAX_BT_SMALL_FILE_BYTES) {
                    onSendPacket(packet.copy(isDownloadRequest = false, errorText = "File exceeds 5MB")); return@launch
                }
                val bytes = runCatching { targetFile.readBytes() }.getOrElse {
                    onSendPacket(packet.copy(isDownloadRequest = false, errorText = it.message)); return@launch
                }
                val totalChunks = ((bytes.size + BT_CHUNK_BYTES - 1) / BT_CHUNK_BYTES).coerceAtLeast(1)
                for (idx in 0 until totalChunks) {
                    val start = idx * BT_CHUNK_BYTES
                    val slice = bytes.copyOfRange(start, minOf(start + BT_CHUNK_BYTES, bytes.size))
                    onSendPacket(ControlPacket.BtSmallFileTransferPacket(packet.transferId, targetFile.name, "", guessMimeType(targetFile.name), bytes.size.toLong(), idx, totalChunks, Base64.encodeToString(slice, Base64.NO_WRAP), false))
                }
            }
            return
        }
        val chunkBytes = runCatching { Base64.decode(packet.base64Chunk, Base64.DEFAULT) }.getOrDefault(ByteArray(0))
        val chunkMap = btTransferBuffers.getOrPut(packet.transferId) { ConcurrentHashMap() }
        chunkMap[packet.chunkIndex] = chunkBytes
        val totalChunks = packet.totalChunks.coerceAtLeast(1)
        _state.value = _state.value.copy(isDownloading = true, transferProgress = chunkMap.size.toFloat() / totalChunks.toFloat(), transferLabel = "Receiving ${packet.fileName}")
        if (chunkMap.size >= totalChunks) {
            btTransferBuffers.remove(packet.transferId)
            scope.launch {
                runCatching {
                    val destDir = if (packet.transferId.startsWith("bt-ul-")) {
                        val root = storageRootProvider().canonicalFile
                        if (packet.remotePath.isBlank()) root else File(root, packet.remotePath).canonicalFile
                    } else context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
                    destDir.mkdirs()
                    val outFile = File(destDir, packet.fileName.substringAfterLast('/').substringAfterLast('\\').ifBlank { "bt_transfer.bin" })
                    FileOutputStream(outFile).use { out -> for (i in 0 until totalChunks) out.write(chunkMap[i] ?: ByteArray(0)); out.flush() }
                    _state.value = _state.value.copy(isDownloading = false, transferProgress = null, transferLabel = null, lastDownloadedFilePath = outFile.absolutePath, statusNote = "Saved ${outFile.name}")
                }.onFailure { err -> _state.value = _state.value.copy(isDownloading = false, transferProgress = null, lastError = err.message) }
            }
        }
    }

    companion object {
        private const val TAG = "RemoteFileServer"
        const val HTTP_PORT = 45457
        const val IO_BUFFER_BYTES = 64 * 1024
        const val MAX_BT_SMALL_FILE_BYTES = 5 * 1024 * 1024L
        const val BT_CHUNK_BYTES = 32 * 1024
        private const val SOCKET_READ_TIMEOUT_MS = 15_000

        fun defaultStorageRoot(context: Context): File = runCatching {
            Environment.getExternalStorageDirectory().takeIf { it.exists() && it.canRead() }
                ?: (context.getExternalFilesDir(null) ?: context.filesDir)
        }.getOrElse { context.filesDir }

        fun parseByteRange(spec: String, fileLength: Long): Pair<Long, Long>? {
            if (fileLength <= 0L || !spec.contains("-")) return null
            val dash = spec.indexOf('-')
            val startStr = spec.substring(0, dash).trim()
            val endStr = spec.substring(dash + 1).trim()
            return if (startStr.isEmpty()) {
                val suffix = endStr.toLongOrNull() ?: return null
                if (suffix <= 0L) return null
                (fileLength - suffix).coerceAtLeast(0L) to (fileLength - 1L)
            } else {
                val start = startStr.toLongOrNull() ?: return null
                val end = (endStr.toLongOrNull() ?: (fileLength - 1L)).coerceAtMost(fileLength - 1L)
                if (start < 0L || start >= fileLength || start > end) null else start to end
            }
        }

        fun guessMimeType(fileName: String): String = when (val ext = fileName.substringAfterLast('.', "").lowercase()) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "pdf" -> "application/pdf"
            "apk" -> "application/vnd.android.package-archive"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }

        fun resolveLocalHighSpeedIpv4(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces()?.asSequence()?.filter { it.isUp && !it.isLoopback }
                ?.flatMap { ni -> ni.inetAddresses.asSequence().filterIsInstance<Inet4Address>().map { it.hostAddress to ni.name.lowercase() } }
                ?.sortedByDescending { (_, name) -> name.startsWith("p2p") || name.startsWith("ap") || name.startsWith("wlan") }
                ?.firstOrNull()?.first
        }.getOrNull()

        fun formatSizeMb(bytes: Long): String = when {
            bytes >= 1024L * 1024L * 1024L -> String.format("%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
            bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
            else -> "${(bytes / 1024L).coerceAtLeast(1L)} KB"
        }
    }
}
