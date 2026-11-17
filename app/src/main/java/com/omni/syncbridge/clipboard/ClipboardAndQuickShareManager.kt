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
 * NectarLink-inspired Android-to-Android Clipboard Sync + SHA-256 Verified Quick File Share.
 * - Loop-guarded two-way clipboard sync (automatically pauses auto-listen when battery is low).
 * - One-step HTTP + QR Quick Share endpoint (`/quick/<token>`) requiring zero Call/SMS permissions.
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
    private val onEnsureHttpServerStarted: () -> Unit = {}
) {
    private val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    private val hostedByToken = ConcurrentHashMap<String, QuickShareHostedItem>()

    private val _state = MutableStateFlow(ClipboardAndQuickShareUiState())
    val state: StateFlow<ClipboardAndQuickShareUiState> = _state.asStateFlow()
    val uiState: StateFlow<ClipboardAndQuickShareUiState> get() = state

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
        if (!listenerRegistered) return
        listenerRegistered = false
        runCatching {
            clipboardManager?.removePrimaryClipChangedListener(clipListener)
        }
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

            uris.forEach { uri ->
                val meta = resolveUriMetadata(uri)
                val sha256 = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { computeStreamSha256(it) }
                }.getOrNull().orEmpty()
                val token = UUID.randomUUID().toString().replace("-", "").take(12)
                val downloadUrl = "http://$hostIp:$port/quick/$token"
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
                            downloadUrl = item.downloadUrl,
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
                    statusNote = "Ready to share ${newlyCreated.size} file(s) · SHA-256 verified"
                )
            }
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

    fun resolveQuickShareToken(token: String): QuickShareHostedItem? = hostedByToken[token]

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
        private const val MAX_CLIPBOARD_HISTORY = 15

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
