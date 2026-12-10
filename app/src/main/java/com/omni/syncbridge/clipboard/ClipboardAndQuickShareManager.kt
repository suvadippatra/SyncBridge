package com.omni.syncbridge.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.OpenableColumns
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.omni.syncbridge.ControlPacket
import com.omni.syncbridge.RemoteFileAndStreamServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import android.os.Environment
import android.util.Base64
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class ClipboardHistoryEntry(
    val clipId: String,
    val text: String,
    val sha256Hash: String,
    val sourceDeviceName: String,
    val isFromLocal: Boolean,
    val timestampMs: Long = System.currentTimeMillis()
) {
    val sha256Hex: String get() = sha256Hash
}

data class QuickShareHostedItem(
    val shareToken: String,
    val uri: Uri,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256Hex: String,
    val downloadUrl: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class ClipboardAndQuickShareUiState(
    val autoSyncClipboardEnabled: Boolean = true,
    val latestClipText: String = "",
    val clipboardHistory: List<ClipboardHistoryEntry> = emptyList(),
    val hostedQuickShareItems: List<QuickShareHostedItem> = emptyList(),
    val incomingQuickShareOffers: List<ControlPacket.QuickShareOfferPacket> = emptyList(),
    val activeQuickShareToken: String? = null,
    val quickDropPin: String = "",
    val quickDropAccessKey: String = "",
    val authenticatedWebDropUrl: String = "",
    val ftpServerState: StandaloneFtpServerState = StandaloneFtpServerState(),
    val statusNote: String = "Ready for Quick Share & Clipboard Sync"
) {
    val activeShareUrl: String
        get() = hostedQuickShareItems.firstOrNull { it.shareToken == activeQuickShareToken }?.downloadUrl
            ?: hostedQuickShareItems.firstOrNull()?.downloadUrl.orEmpty()

    val autoSyncClipboard: Boolean
        get() = autoSyncClipboardEnabled

    val lastStatusNote: String
        get() = statusNote

    val recentClips: List<ClipboardHistoryEntry>
        get() = clipboardHistory
}

object QuickShareUrlQrGenerator {
    fun generateUrlQrBitmap(url: String, sizePx: Int = 420): Bitmap? =
        ClipboardAndQuickShareManager.generateUrlQrBitmap(url, sizePx)
}

/**
 * SyncBridge Android-to-Android Clipboard Sync + SHA-256 Verified Quick File Share.
 * - Loop-guarded two-way clipboard sync (automatically pauses auto-listen when battery is low).
 * - One-step HTTP + QR Quick Share endpoint (`/quick/<token>`) with ephemeral 128-bit key,
 *   6-digit PIN gate, and 30-minute TTL requiring zero Call/SMS permissions.
 */
class ClipboardAndQuickShareManager(
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val localDeviceIdProvider: () -> String = { "node-local" },
    private val localDeviceNameProvider: () -> String = { "This Device" },
    private val localIpProvider: () -> String? = { null },
    private val localIpv4Provider: () -> String? = localIpProvider,
    private val httpPortProvider: () -> Int = { RemoteFileAndStreamServer.HTTP_PORT },
    private val isLowBatteryGatedProvider: () -> Boolean = { false },
    private val onSendPacket: (ControlPacket) -> Boolean = { false },
    private val onEnsureHttpServerStarted: () -> Unit = {},
    private val onLocalClipboardPushed: (String) -> Unit = {}
) {
    private val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    private val hostedByToken = ConcurrentHashMap<String, QuickShareHostedItem>()
    private val secureRandom = java.security.SecureRandom()

    @Volatile
    private var sessionQuickDropPin: String = generateSixDigitPin()

    @Volatile
    private var sessionQuickDropKey: String = generateAccessKeyHex()

    private val _state = MutableStateFlow(
        ClipboardAndQuickShareUiState(
            quickDropPin = sessionQuickDropPin,
            quickDropAccessKey = sessionQuickDropKey
        )
    )
    val state: StateFlow<ClipboardAndQuickShareUiState> = _state.asStateFlow()
    val uiState: StateFlow<ClipboardAndQuickShareUiState> get() = state

    val ftpServer: StandaloneFtpShareServer = StandaloneFtpShareServer(
        context = context.applicationContext,
        scope = scope,
        localIpv4Provider = { localIpv4Provider() ?: localIpProvider() },
        hostedItemsProvider = { _state.value.hostedQuickShareItems },
        sessionPinProvider = { sessionQuickDropPin }
    )

    init {
        refreshAuthenticatedWebDropUrl()
        scope.launch {
            ftpServer.state.collect { ftpSt ->
                _state.update { current ->
                    current.copy(
                        ftpServerState = ftpSt,
                        statusNote = if (ftpSt.statusMessage.isNotBlank() && ftpSt.isRunning) {
                            ftpSt.statusMessage
                        } else {
                            current.statusNote
                        }
                    )
                }
            }
        }
    }

    private fun generateSixDigitPin(): String =
        (100000 + secureRandom.nextInt(900000)).toString()

    private fun generateAccessKeyHex(): String {
        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun rotateQuickDropCredentials() {
        sessionQuickDropPin = generateSixDigitPin()
        sessionQuickDropKey = generateAccessKeyHex()
        refreshAuthenticatedWebDropUrl()
        ftpServer.refreshStateUrl()
    }

    fun validateQuickDropKeyOrPin(candidate: String?): Boolean {
        val clean = candidate?.trim()?.replace("-", "")?.replace(" ", "").orEmpty()
        if (clean.isEmpty()) return false
        val keyBytes = sessionQuickDropKey.toByteArray(Charsets.UTF_8)
        val pinBytes = sessionQuickDropPin.toByteArray(Charsets.UTF_8)
        val candBytes = clean.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(candBytes, keyBytes) ||
            MessageDigest.isEqual(candBytes, pinBytes)
    }

    fun refreshAuthenticatedWebDropUrl(): String {
        val hostIp = (localIpv4Provider() ?: localIpProvider())?.takeIf { it.isNotBlank() } ?: "192.168.49.1"
        val port = httpPortProvider()
        val url = "http://$hostIp:$port/drop?key=$sessionQuickDropKey"
        _state.update {
            it.copy(
                quickDropPin = sessionQuickDropPin,
                quickDropAccessKey = sessionQuickDropKey,
                authenticatedWebDropUrl = url
            )
        }
        return url
    }

    @Volatile
    private var lastAppliedClipHash: String = ""

    @Volatile
    private var listenerRegistered = false

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (!_state.value.autoSyncClipboardEnabled || isLowBatteryGatedProvider()) return@OnPrimaryClipChangedListener
        val text = readCurrentSystemClipboardText() ?: return@OnPrimaryClipChangedListener
        val hash = computeSha256Hex(text.toByteArray(Charsets.UTF_8))
        if (hash == lastAppliedClipHash) return@OnPrimaryClipChangedListener
        pushClipboardText(text, isAutoTriggered = true)
    }

    fun start() {
        if (listenerRegistered) return
        runCatching {
            clipboardManager?.addPrimaryClipChangedListener(clipListener)
            listenerRegistered = true
        }
    }

    fun stop() {
        ftpServer.stopServer()
        if (!listenerRegistered) return
        listenerRegistered = false
        runCatching {
            clipboardManager?.removePrimaryClipChangedListener(clipListener)
        }
    }

    fun toggleFtpServer(): Boolean {
        val active = ftpServer.toggleServer()
        if (active) {
            onEnsureHttpServerStarted()
        }
        return active
    }

    fun setFtpServerEnabled(enabled: Boolean): Boolean {
        return if (enabled) {
            onEnsureHttpServerStarted()
            ftpServer.startServer()
        } else {
            ftpServer.stopServer()
            false
        }
    }

    fun shareFilesViaBluetoothOpp(uris: List<Uri>): Boolean {
        val launched = StandaloneFtpShareServer.launchDirectBluetoothFileShare(context, uris)
        if (launched) {
            _state.update { it.copy(statusNote = "Opened Bluetooth OPP file transfer (${uris.size} file(s))") }
        }
        return launched
    }

    fun shareViaSystemAppChooser(uris: List<Uri> = emptyList(), text: String? = null): Boolean {
        val launched = StandaloneFtpShareServer.launchSystemAppToAppShare(context, uris, text)
        if (launched) {
            _state.update { it.copy(statusNote = "Opened Android App-to-App Share Sheet") }
        }
        return launched
    }

    fun setAutoSyncClipboardEnabled(enabled: Boolean) {
        _state.update {
            it.copy(
                autoSyncClipboardEnabled = enabled,
                statusNote = if (enabled) "Auto Clipboard Sync enabled" else "Manual Clipboard Sync only"
            )
        }
    }

    fun setAutoSyncClipboard(enabled: Boolean) = setAutoSyncClipboardEnabled(enabled)

    fun readCurrentSystemClipboardText(): String? = runCatching {
        val clip = clipboardManager?.primaryClip ?: return null
        if (clip.itemCount <= 0) return null
        clip.getItemAt(0)?.coerceToText(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    fun pushCurrentSystemClipboard(): Boolean {
        val text = readCurrentSystemClipboardText() ?: return false
        return pushClipboardText(text, isAutoTriggered = false)
    }

    fun pushClipboardText(rawText: String, isAutoTriggered: Boolean = false): Boolean {
        val clean = rawText.trim()
        if (clean.isEmpty()) return false
        val hash = computeSha256Hex(clean.toByteArray(Charsets.UTF_8))
        lastAppliedClipHash = hash

        val packet = ControlPacket.ClipboardSyncPacket(
            text = clean,
            sha256Hash = hash,
            sourceDeviceId = localDeviceIdProvider(),
            sourceDeviceName = localDeviceNameProvider()
        )
        val sent = onSendPacket(packet)
        runCatching { onLocalClipboardPushed(clean) }
        recordClipboardEntry(
            ClipboardHistoryEntry(
                clipId = packet.clipId,
                text = clean,
                sha256Hash = hash,
                sourceDeviceName = localDeviceNameProvider(),
                isFromLocal = true,
                timestampMs = packet.timestampMs
            )
        )
        _state.update {
            it.copy(
                latestClipText = clean,
                statusNote = if (sent) {
                    if (isAutoTriggered) "Clipboard auto-synced to peer" else "Clipboard sent to peer"
                } else {
                    "Clipboard saved locally (connect a peer to sync)"
                }
            )
        }
        return sent
    }

    fun onIncomingClipboardPacket(packet: ControlPacket.ClipboardSyncPacket) {
        val clean = packet.text.trim()
        if (clean.isEmpty()) return
        val hash = packet.sha256Hash.ifBlank { computeSha256Hex(clean.toByteArray(Charsets.UTF_8)) }
        if (hash == lastAppliedClipHash) return
        lastAppliedClipHash = hash

        runCatching {
            clipboardManager?.setPrimaryClip(ClipData.newPlainText(packet.label.ifBlank { "SyncBridge Clip" }, clean))
        }
        val sender = packet.sourceDeviceName.ifBlank { "Connected Peer" }
        recordClipboardEntry(
            ClipboardHistoryEntry(
                clipId = packet.clipId,
                text = clean,
                sha256Hash = hash,
                sourceDeviceName = sender,
                isFromLocal = false,
                timestampMs = packet.timestampMs
            )
        )
        _state.update {
            it.copy(
                latestClipText = clean,
                statusNote = "Copied clipboard from $sender"
            )
        }
    }

    /**
     * Applies clipboard text pushed from an authenticated AnyScreen Browser WebClient or Native Remote Viewer.
     */
    fun onExternalTextClipboardReceived(text: String, sourceLabel: String = "WebClient") {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val hash = computeSha256Hex(clean.toByteArray(Charsets.UTF_8))
        if (hash == lastAppliedClipHash) return
        lastAppliedClipHash = hash
        runCatching {
            clipboardManager?.setPrimaryClip(ClipData.newPlainText("SyncBridge $sourceLabel", clean))
        }
        recordClipboardEntry(
            ClipboardHistoryEntry(
                clipId = UUID.randomUUID().toString().take(8),
                text = clean,
                sha256Hash = hash,
                sourceDeviceName = sourceLabel,
                isFromLocal = false
            )
        )
        _state.update {
            it.copy(
                latestClipText = clean,
                statusNote = "Clipboard synced from $sourceLabel"
            )
        }
    }

    /**
     * Reassembles chunked base64 file drops arriving from authenticated AnyScreen WebClient
     * drag-and-drop and writes them strictly inside `Downloads/SyncBridge` with canonical path
     * confinement, size/concurrency caps, and mandatory SHA-256 rejection on mismatch.
     */
    private val pendingFileDrops = ConcurrentHashMap<String, PendingFileDrop>()

    private data class PendingFileDrop(
        val transferId: String,
        val ownerId: String,
        val fileName: String,
        val totalChunks: Int,
        val expectedSha256: String,
        val outputFile: File,
        val stream: FileOutputStream,
        val md: MessageDigest = MessageDigest.getInstance("SHA-256"),
        var receivedChunks: Int = 0,
        var receivedBytes: Long = 0L,
        var closed: Boolean = false
    )

    fun handleIncomingFileDropStart(
        transferId: String,
        fileName: String,
        totalChunks: Int,
        expectedSha256: String = "",
        ownerId: String = "default"
    ): Boolean = runCatching {
        val cleanId = transferId.trim()
        if (!SAFE_TRANSFER_ID_REGEX.matches(cleanId)) return false
        if (totalChunks !in 1..MAX_FILE_DROP_CHUNKS) return false
        val cleanSha = expectedSha256.trim().lowercase()
        if (cleanSha.isNotEmpty() && !SHA256_HEX_REGEX.matches(cleanSha)) return false

        val existing = pendingFileDrops[cleanId]
        if (existing == null && pendingFileDrops.size >= MAX_CONCURRENT_FILE_DROPS) {
            return false
        }
        if (existing != null && existing.ownerId != ownerId) {
            return false
        }

        val safeName = sanitizeDropFileName(fileName, cleanId)
        val baseDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "SyncBridge"
        ).let { dir ->
            if (dir.exists() || dir.mkdirs()) dir
            else File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "SyncBridge").apply { mkdirs() }
        }.canonicalFile

        val outFile = File(baseDir, safeName).canonicalFile
        val basePrefix = baseDir.path.let { if (it.endsWith(File.separator)) it else it + File.separator }
        if (!outFile.path.startsWith(basePrefix)) {
            return false
        }

        abortFileDrop(cleanId)
        pendingFileDrops[cleanId] = PendingFileDrop(
            transferId = cleanId,
            ownerId = ownerId,
            fileName = safeName,
            totalChunks = totalChunks,
            expectedSha256 = cleanSha,
            outputFile = outFile,
            stream = FileOutputStream(outFile)
        )
        _state.update { it.copy(statusNote = "Receiving dropped file: $safeName") }
        true
    }.getOrDefault(false)

    fun handleIncomingFileDropChunk(
        transferId: String,
        chunkBase64: String,
        ownerId: String = "default"
    ): Boolean {
        val drop = pendingFileDrops[transferId.trim()] ?: return false
        if (drop.ownerId != ownerId) return false
        if (chunkBase64.length > MAX_FILE_DROP_CHUNK_BASE64_LEN) {
            abortFileDrop(drop.transferId)
            return false
        }
        return synchronized(drop) {
            if (drop.closed) return@synchronized false
            runCatching {
                val bytes = Base64.decode(chunkBase64, Base64.DEFAULT)
                if (bytes.size > MAX_FILE_DROP_CHUNK_BYTES ||
                    drop.receivedChunks >= MAX_FILE_DROP_CHUNKS ||
                    drop.receivedBytes + bytes.size > MAX_FILE_DROP_BYTES
                ) {
                    abortFileDrop(drop.transferId)
                    return@synchronized false
                }
                drop.stream.write(bytes)
                drop.md.update(bytes)
                drop.receivedChunks++
                drop.receivedBytes += bytes.size
                true
            }.getOrElse {
                abortFileDrop(drop.transferId)
                false
            }
        }
    }

    fun handleIncomingFileDropComplete(
        transferId: String,
        ownerId: String = "default"
    ): File? {
        val cleanId = transferId.trim()
        val drop = pendingFileDrops[cleanId] ?: return null
        if (drop.ownerId != ownerId) return null
        pendingFileDrops.remove(cleanId, drop)
        return synchronized(drop) {
            if (drop.closed) return@synchronized null
            drop.closed = true
            runCatching {
                drop.stream.flush()
                drop.stream.close()
                val actualHex = drop.md.digest().joinToString("") { "%02x".format(it) }
                val verified = drop.expectedSha256.isBlank() ||
                    MessageDigest.isEqual(
                        drop.expectedSha256.toByteArray(Charsets.US_ASCII),
                        actualHex.toByteArray(Charsets.US_ASCII)
                    )
                if (!verified) {
                    runCatching { drop.outputFile.delete() }
                    _state.update {
                        it.copy(statusNote = "Rejected ${drop.fileName} (SHA-256 verification failed)")
                    }
                    return@synchronized null
                }
                _state.update {
                    it.copy(statusNote = "Saved ${drop.fileName} to Downloads/SyncBridge")
                }
                drop.outputFile
            }.getOrElse {
                runCatching { drop.stream.close() }
                runCatching { drop.outputFile.delete() }
                null
            }
        }
    }

    fun abortFileDrop(transferId: String) {
        val drop = pendingFileDrops.remove(transferId.trim()) ?: return
        synchronized(drop) {
            if (!drop.closed) {
                drop.closed = true
                runCatching { drop.stream.close() }
                runCatching { drop.outputFile.delete() }
            }
        }
    }

    fun abortFileDropsForOwner(ownerId: String) {
        val ids = pendingFileDrops.values.filter { it.ownerId == ownerId }.map { it.transferId }
        ids.forEach { abortFileDrop(it) }
    }

    fun abortAllPendingFileDrops() {
        val ids = pendingFileDrops.keys.toList()
        ids.forEach { abortFileDrop(it) }
    }

    private fun sanitizeDropFileName(rawName: String, cleanTransferId: String): String {
        val baseSegment = rawName.substringAfterLast('/').substringAfterLast('\\').trim()
        val stripped = baseSegment
            .replace(Regex("""[^a-zA-Z0-9._\- ]"""), "_")
            .trim()
            .trimStart('.')
            .take(120)
        return if (stripped.isBlank() || stripped == "." || stripped == "..") {
            "drop_${cleanTransferId.take(24)}.bin"
        } else {
            stripped
        }
    }

    fun copyHistoryEntryToSystemClipboard(entry: ClipboardHistoryEntry) {
        lastAppliedClipHash = entry.sha256Hash
        runCatching {
            clipboardManager?.setPrimaryClip(ClipData.newPlainText("SyncBridge Clip", entry.text))
        }
        _state.update {
            it.copy(
                latestClipText = entry.text,
                statusNote = "Copied to device clipboard"
            )
        }
    }

    fun copyHistoryItemToClipboard(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        lastAppliedClipHash = computeSha256Hex(clean.toByteArray(Charsets.UTF_8))
        runCatching {
            clipboardManager?.setPrimaryClip(ClipData.newPlainText("SyncBridge Clip", clean))
        }
        _state.update {
            it.copy(
                latestClipText = clean,
                statusNote = "Copied to device clipboard"
            )
        }
    }

    fun sendLocalClipboardToPeers(customText: String? = null): Boolean {
        return if (!customText.isNullOrBlank()) {
            pushClipboardText(customText, isAutoTriggered = false)
        } else {
            pushCurrentSystemClipboard()
        }
    }

    fun onRemoteClipboardPacketReceived(packet: ControlPacket.ClipboardSyncPacket) =
        onIncomingClipboardPacket(packet)

    fun hostQuickShareUris(uris: List<Uri>) {
        onEnsureHttpServerStarted()
        stageQuickShareUris(uris, broadcastOfferToPeers = true)
    }

    fun clearHostedQuickShareItems() {
        hostedByToken.clear()
        _state.update {
            it.copy(
                hostedQuickShareItems = emptyList(),
                activeQuickShareToken = null,
                statusNote = "Quick Share hosting stopped"
            )
        }
    }

    /**
     * Stages one or more [Uri]s for instant Quick Share over HTTP (`/quick/<token>`) + QR Code
     * and broadcasts a [ControlPacket.QuickShareOfferPacket] to any connected peers.
     */
    fun stageQuickShareUris(uris: List<Uri>, broadcastOfferToPeers: Boolean = true) {
        if (uris.isEmpty()) return
        scope.launch {
            val hostIp = (localIpv4Provider() ?: localIpProvider())?.takeIf { it.isNotBlank() } ?: "192.168.49.1"
            val port = httpPortProvider()
            val newlyCreated = mutableListOf<QuickShareHostedItem>()
            val webDropBundleUrl = refreshAuthenticatedWebDropUrl()

            uris.forEach { uri ->
                val meta = resolveUriMetadata(uri)
                val sha256 = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { computeStreamSha256(it) }
                }.getOrNull().orEmpty()
                val token = generateAccessKeyHex().take(24)
                val downloadUrl = if (uris.size > 1) {
                    webDropBundleUrl
                } else {
                    "http://$hostIp:$port/quick/$token?key=$sessionQuickDropKey"
                }
                val item = QuickShareHostedItem(
                    shareToken = token,
                    uri = uri,
                    fileName = meta.first,
                    mimeType = meta.second,
                    sizeBytes = meta.third,
                    sha256Hex = sha256,
                    downloadUrl = downloadUrl
                )
                hostedByToken[token] = item
                newlyCreated.add(item)

                if (broadcastOfferToPeers) {
                    onSendPacket(
                        ControlPacket.QuickShareOfferPacket(
                            shareToken = token,
                            fileName = item.fileName,
                            mimeType = item.mimeType,
                            sizeBytes = item.sizeBytes,
                            sha256Hex = item.sha256Hex,
                            downloadUrl = "http://$hostIp:$port/quick/$token?key=$sessionQuickDropKey",
                            sourceDeviceId = localDeviceIdProvider(),
                            sourceDeviceName = localDeviceNameProvider()
                        )
                    )
                }
            }

            val latestToken = newlyCreated.lastOrNull()?.shareToken
            _state.update { current ->
                val merged = (newlyCreated + current.hostedQuickShareItems)
                    .distinctBy { it.shareToken }
                    .take(20)
                current.copy(
                    hostedQuickShareItems = merged,
                    activeQuickShareToken = latestToken ?: current.activeQuickShareToken,
                    quickDropPin = sessionQuickDropPin,
                    quickDropAccessKey = sessionQuickDropKey,
                    authenticatedWebDropUrl = webDropBundleUrl,
                    statusNote = "Ready to share ${newlyCreated.size} file(s) · PIN $sessionQuickDropPin · 30m TTL"
                )
            }
            ftpServer.refreshStateUrl()
        }
    }

    fun onIncomingQuickShareOffer(packet: ControlPacket.QuickShareOfferPacket) {
        _state.update { current ->
            val updated = (listOf(packet) + current.incomingQuickShareOffers)
                .distinctBy { it.shareToken }
                .take(15)
            current.copy(
                incomingQuickShareOffers = updated,
                statusNote = "${packet.sourceDeviceName.ifBlank { "Peer" }} shared ${packet.fileName}"
            )
        }
    }

    fun onQuickShareOfferReceived(
        packet: ControlPacket.QuickShareOfferPacket,
        fallbackIp: String? = null
    ) {
        val resolvedUrl = if (packet.downloadUrl.isNotBlank()) {
            packet.downloadUrl
        } else {
            val host = fallbackIp?.takeIf { it.isNotBlank() } ?: "192.168.49.1"
            "http://$host:${httpPortProvider()}/quick/${packet.shareToken}"
        }
        onIncomingQuickShareOffer(packet.copy(downloadUrl = resolvedUrl))
    }

    fun resolveQuickShareToken(token: String): QuickShareHostedItem? {
        val item = hostedByToken[token] ?: return null
        val ageMs = System.currentTimeMillis() - item.createdAtMs
        if (ageMs > QUICK_SHARE_TOKEN_TTL_MS) {
            hostedByToken.remove(token)
            return null
        }
        return item
    }

    fun getHostedQuickShareItems(): List<QuickShareHostedItem> {
        val now = System.currentTimeMillis()
        return _state.value.hostedQuickShareItems.filter { now - it.createdAtMs <= QUICK_SHARE_TOKEN_TTL_MS }
    }

    fun selectActiveQuickShareToken(token: String) {
        if (hostedByToken.containsKey(token)) {
            _state.update { it.copy(activeQuickShareToken = token) }
        }
    }

    private fun recordClipboardEntry(entry: ClipboardHistoryEntry) {
        _state.update { current ->
            val updated = (listOf(entry) + current.clipboardHistory.filterNot { it.sha256Hash == entry.sha256Hash })
                .take(MAX_CLIPBOARD_HISTORY)
            current.copy(clipboardHistory = updated)
        }
    }

    private fun resolveUriMetadata(uri: Uri): Triple<String, String, Long> {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "shared_file_${System.currentTimeMillis()}"
        var size = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !c.isNull(nameIdx)) {
                        name = c.getString(nameIdx).takeIf { it.isNotBlank() } ?: name
                    }
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) {
                        size = c.getLong(sizeIdx)
                    }
                }
            }
        }
        return Triple(name, mime, size.coerceAtLeast(0L))
    }

    companion object {
        const val QUICK_SHARE_TOKEN_TTL_MS = 30L * 60L * 1000L
        private const val MAX_CLIPBOARD_HISTORY = 15
        private const val MAX_CONCURRENT_FILE_DROPS = 4
        private const val MAX_FILE_DROP_CHUNKS = 2048
        private const val MAX_FILE_DROP_CHUNK_BYTES = 128 * 1024
        private const val MAX_FILE_DROP_CHUNK_BASE64_LEN = 180 * 1024
        private const val MAX_FILE_DROP_BYTES = 100L * 1024L * 1024L
        private val SAFE_TRANSFER_ID_REGEX = Regex("^[a-zA-Z0-9_-]{1,64}$")
        private val SHA256_HEX_REGEX = Regex("^[0-9a-f]{64}$")

        fun computeSha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun sha256Hex(bytes: ByteArray): String = computeSha256Hex(bytes)

        fun computeStreamSha256(stream: InputStream): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = stream.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun generateUrlQrBitmap(url: String, sizePx: Int = 420): Bitmap? = runCatching {
            val hints = mapOf(
                EncodeHintType.MARGIN to 1,
                EncodeHintType.CHARACTER_SET to "UTF-8"
            )
            val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            for (x in 0 until sizePx) {
                for (y in 0 until sizePx) {
                    bmp.setPixel(x, y, if (matrix.get(x, y)) Color.BLACK else Color.WHITE)
                }
            }
            bmp
        }.getOrNull()
    }
}
