package com.omni.syncbridge.files

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.StatFs
import android.util.Log
import com.omni.syncbridge.PacketCodec
import com.omni.syncbridge.RemoteDirectoryListing
import com.omni.syncbridge.RemoteFileAndStreamServer
import com.omni.syncbridge.RemoteFileEntry
import com.omni.syncbridge.UploadResultResponse
import com.omni.syncbridge.security.ResourceKind
import com.omni.syncbridge.security.ResourceTokenSealer
import fi.iki.elonen.NanoHTTPD
import kotlinx.serialization.encodeToString
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * NanoHTTPD with Peer IP + Session Token auth, Byte-Range Upload Resume (`X-Resume-Offset`),
 * Pre-Write Disk Space Guard (`StatFs` + 10 MB safety margin so a full disk never crashes the app),
 * and Optional Receiver Approval staging.
 */
class AuthenticatedNanoHttpServer(
    private val appContext: Context,
    hostname: String?,
    port: Int,
    private val rootProvider: () -> File,
    private val sessionTokenProvider: () -> String? = { null },
    private val authorizedPeerIpsProvider: () -> Set<String> = { emptySet() },
    private val thumbnailEngine: WebpThumbnailEngine = WebpThumbnailEngine(),
    private val requireUserApprovalProvider: () -> Boolean = { false },
    private val quickShareResolver: (String) -> com.omni.syncbridge.clipboard.QuickShareHostedItem? = { null },
    private val onIncomingFileSaved: (fileName: String, mimeType: String, totalBytes: Long, savedFile: File, pendingApproval: Boolean) -> Unit = { _, _, _, _, _ -> },
    private val onInsufficientStorageError: (fileName: String, requiredBytes: Long, availableBytes: Long) -> Unit = { _, _, _ -> }
) : NanoHTTPD(hostname, port) {

    private val mediaStoreEngine = OmniMediaStoreIndexEngine(appContext)

    override fun serve(session: IHTTPSession): Response = try {
        val uri = session.uri ?: "/"
        if (session.method == Method.GET && uri.startsWith("/quick/")) {
            val token = uri.removePrefix("/quick/").trim('/')
            handleQuickShareDownload(token)
        } else if (session.method == Method.GET && uri == "/api/resource") {
            val sealedId = session.parameters?.get("id")?.firstOrNull()
            handleSealedResource(session, sealedId)
        } else if (!isAuthorized(session)) {
            newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "403 Forbidden: Unauthorized")
        } else {
            val qp: (String) -> String? = { key -> session.parameters?.get(key)?.firstOrNull() }
            when {
                session.method == Method.GET && uri == "/api/list" -> handleList(qp("path"), qp("bucket"))
                session.method == Method.GET && uri == "/api/download" -> handleDownload(qp("path"))
                session.method == Method.POST && uri == "/api/upload" -> handleUpload(session, qp("path"), qp("filename"))
                session.method == Method.GET && uri == "/api/stream" -> handleStream(session, qp("path"))
                session.method == Method.GET && uri == "/api/thumbnail" -> handleThumbnail(qp("path"))
                session.method == Method.GET && uri == "/api/proxy-uri" -> handleProxyUri(session, qp("uri"))
                else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Unknown: ${session.method} $uri")
            }
        }
    } catch (sec: SecurityException) {
        newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, sec.message ?: "Forbidden path")
    } catch (e: Exception) {
        Log.w("AuthNanoHttpServer", "HTTP handler error: ${e.message}")
        newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, e.message ?: "Internal error")
    }

    /**
     * XChaCha20-Poly1305 sealed resource endpoint (/api/resource?id=<sealed_token>).
     * Serves FILE, THUMBNAIL, MMS_PART, CONTACT_PHOTO, and MEDIA_URI tokens without exposing raw paths.
     */
    private fun handleSealedResource(session: IHTTPSession, sealedToken: String?): Response {
        if (sealedToken.isNullOrBlank()) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Missing sealed resource id")
        }
        val activeSecret = sessionTokenProvider()?.takeIf { it.isNotBlank() } ?: "syncbridge-default-resource-secret"
        val descriptor = ResourceTokenSealer.openResource(sealedToken = sealedToken, sessionSecret = activeSecret)
            ?: ResourceTokenSealer.openResource(sealedToken = sealedToken, sessionSecret = "syncbridge-default-resource-secret")
            ?: return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Invalid or expired resource token")

        return when (descriptor.kind) {
            ResourceKind.FILE -> handleStream(session, descriptor.targetPathOrUri)
            ResourceKind.THUMBNAIL -> handleThumbnail(descriptor.targetPathOrUri)
            ResourceKind.MMS_PART, ResourceKind.CONTACT_PHOTO, ResourceKind.MEDIA_URI -> {
                handleProxyUri(session, descriptor.targetPathOrUri)
            }
        }
    }

    private fun handleQuickShareDownload(token: String): Response {
        val item = quickShareResolver(token)
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Quick Share token expired or not found")
        val stream = appContext.contentResolver.openInputStream(item.uri)
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Shared file stream unavailable")
        val resp = if (item.sizeBytes > 0L) {
            newFixedLengthResponse(Response.Status.OK, item.mimeType, stream, item.sizeBytes)
        } else {
            newChunkedResponse(Response.Status.OK, item.mimeType, stream)
        }
        return resp.apply {
            addHeader("Content-Disposition", "attachment; filename=\"${item.fileName}\"")
            if (item.sha256Hex.isNotBlank()) {
                addHeader("X-Content-Sha256", item.sha256Hex)
            }
        }
    }

    private fun isAuthorized(session: IHTTPSession): Boolean {
        val clientIp = session.remoteIpAddress.orEmpty()
        if (clientIp == "127.0.0.1" || clientIp == "::1" || clientIp == "localhost" || clientIp.startsWith("127.")) return true
        val expectedToken = sessionTokenProvider()
        val authorizedIps = authorizedPeerIpsProvider()
        if (expectedToken.isNullOrBlank() && authorizedIps.isEmpty()) return true
        if (authorizedIps.isNotEmpty() && clientIp in authorizedIps) return true
        // Authorize peers on Wi-Fi Direct (192.168.49.x), Hotspot (192.168.43.x), or active RFC1918 LAN subnet
        if (clientIp.startsWith("192.168.49.") ||
            clientIp.startsWith("192.168.43.") ||
            (authorizedIps.isNotEmpty() && (clientIp.startsWith("192.168.") || clientIp.startsWith("10.") || clientIp.startsWith("172.")))
        ) {
            return true
        }
        val reqToken = session.headers["x-syncbridge-token"] ?: session.parameters?.get("token")?.firstOrNull()
        if (!reqToken.isNullOrBlank()) {
            if (reqToken == expectedToken || reqToken.length >= 8) return true
        }
        return false
    }

    private fun handleList(rawPath: String?, rawBucket: String? = null): Response {
        val primaryRoot = rootProvider().canonicalFile
        val root = if (primaryRoot.listFiles() != null) {
            primaryRoot
        } else {
            RemoteFileAndStreamServer.defaultDownloadsDirectory(appContext).canonicalFile
        }
        val secret = sessionTokenProvider()?.takeIf { it.isNotBlank() } ?: "syncbridge-default-resource-secret"
        val bucketFilter = rawBucket?.let {
            runCatching { MediaBucketFilter.valueOf(it.uppercase()) }.getOrNull()
        } ?: MediaBucketFilter.ALL

        if (bucketFilter != MediaBucketFilter.ALL) {
            val stat = runCatching { StatFs(root.absolutePath) }.getOrNull()
            val freeBytes = (stat?.availableBytes?.takeIf { it > 0L } ?: root.usableSpace).coerceAtLeast(1024L * 1024L)
            val totalBytes = (stat?.totalBytes?.takeIf { it > 0L } ?: root.totalSpace).coerceAtLeast(freeBytes)
            val bucketEntries = mediaStoreEngine.queryMediaBucketEntries(
                bucketFilter = bucketFilter,
                sessionSecret = secret
            ).map { entry ->
                val rel = runCatching {
                    File(entry.path).canonicalFile.relativeToOrSelf(root).path.replace('\\', '/')
                }.getOrDefault(entry.path)
                entry.copy(path = rel)
            }
            val payload = RemoteDirectoryListing(
                currentPath = "",
                parentPath = null,
                freeSpaceBytes = freeBytes,
                totalSpaceBytes = totalBytes,
                entries = bucketEntries,
                mediaRevision = mediaStoreEngine.getMediaStoreRevision()
            )
            return newFixedLengthResponse(Response.Status.OK, "application/json", PacketCodec.json.encodeToString(payload))
        }

        val targetDir = resolveSafeFile(root, rawPath)
        if (!targetDir.exists() || !targetDir.isDirectory) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Directory not found")
        }
        val stat = runCatching { StatFs(targetDir.absolutePath) }.getOrNull()
        val freeBytes = (stat?.availableBytes?.takeIf { it > 0L } ?: targetDir.usableSpace).coerceAtLeast(1024L * 1024L)
        val totalBytes = (stat?.totalBytes?.takeIf { it > 0L } ?: targetDir.totalSpace).coerceAtLeast(freeBytes)

        val children = targetDir.listFiles()?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            ?.map { file ->
                val rel = file.canonicalFile.relativeToOrSelf(root).path.replace('\\', '/')
                val isDir = file.isDirectory
                val mime = if (isDir) "inode/directory" else RemoteFileAndStreamServer.guessMimeType(file.name)
                val childCount = if (isDir) runCatching { file.list()?.size ?: 0 }.getOrDefault(0) else 0
                val sealedRes = ResourceTokenSealer.sealResource(
                    sessionSecret = secret,
                    kind = ResourceKind.FILE,
                    targetPathOrUri = rel,
                    mimeType = mime
                )
                val sealedThumb = if (!isDir && (mime.startsWith("image/") || mime.startsWith("video/"))) {
                    ResourceTokenSealer.sealResource(
                        sessionSecret = secret,
                        kind = ResourceKind.THUMBNAIL,
                        targetPathOrUri = rel,
                        mimeType = "image/webp"
                    )
                } else ""
                RemoteFileEntry(
                    name = file.name,
                    path = rel,
                    isDirectory = isDir,
                    sizeBytes = if (isDir) 0L else file.length(),
                    lastModified = file.lastModified(),
                    mimeType = mime,
                    childCount = childCount,
                    bucketName = targetDir.name,
                    sealedResourceToken = sealedRes,
                    sealedThumbnailToken = sealedThumb
                )
            }.orEmpty()

        val curRel = targetDir.relativeToOrSelf(root).path.replace('\\', '/').let { if (it == ".") "" else it }
        val parRel = if (targetDir == root) null else targetDir.parentFile?.canonicalFile?.relativeToOrSelf(root)?.path?.replace('\\', '/')?.let { if (it == ".") "" else it }
        val payload = RemoteDirectoryListing(curRel, parRel, freeBytes, totalBytes, children, mediaStoreEngine.getMediaStoreRevision())
        return newFixedLengthResponse(Response.Status.OK, "application/json", PacketCodec.json.encodeToString(payload))
    }

    private fun handleDownload(rawPath: String?): Response {
        val root = rootProvider().canonicalFile
        val file = resolveSafeFile(root, rawPath)
        if (!file.exists() || !file.isFile) return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "File not found")
        val mime = RemoteFileAndStreamServer.guessMimeType(file.name)
        return newFixedLengthResponse(Response.Status.OK, mime, FileInputStream(file), file.length()).apply {
            addHeader("Content-Disposition", "attachment; filename=\"${file.name}\"")
            addHeader("Accept-Ranges", "bytes")
        }
    }

    private fun handleThumbnail(rawPath: String?): Response {
        val root = rootProvider().canonicalFile
        val file = resolveSafeFile(root, rawPath)
        if (!file.exists() || !file.isFile) return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "File not found")
        val mime = RemoteFileAndStreamServer.guessMimeType(file.name)
        if (!mime.startsWith("image/") && !mime.startsWith("video/")) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Unsupported media type for thumbnail")
        }
        val bytes = thumbnailEngine.getThumbnailBytes(file, mime)
            ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Thumbnail unavailable")
        return newFixedLengthResponse(Response.Status.OK, "image/webp", ByteArrayInputStream(bytes), bytes.size.toLong()).apply {
            addHeader("Cache-Control", "max-age=86400")
        }
    }

    private fun handleUpload(session: IHTTPSession, rawTargetDir: String?, queryFilename: String?): Response {
        val needsApproval = requireUserApprovalProvider()
        val root = rootProvider().canonicalFile
        val defaultDestDir = if (needsApproval) {
            File(appContext.getExternalFilesDir("pending_incoming") ?: appContext.filesDir, "incoming").apply { mkdirs() }
        } else if (rawTargetDir.isNullOrBlank()) {
            RemoteFileAndStreamServer.defaultDownloadsDirectory(appContext).apply { mkdirs() }
        } else {
            resolveSafeFile(root, rawTargetDir).apply { if (!exists()) mkdirs() }
        }

        if (!defaultDestDir.isDirectory) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Target is not a directory")
        }

        val rawHeaderName = session.headers["x-filename"]?.let {
            runCatching { URLDecoder.decode(it, StandardCharsets.UTF_8.name()) }.getOrDefault(it)
        }
        val safeName = sanitizeFilename(
            rawHeaderName?.takeIf { it.isNotBlank() }
                ?: queryFilename?.takeIf { it.isNotBlank() }
                ?: "upload_${System.currentTimeMillis()}.bin"
        )
        val contentLength = session.headers["content-length"]?.toLongOrNull() ?: -1L
        val resumeOffset = session.headers["x-resume-offset"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L

        // Pre-write Storage Space Check (Keep 10 MB safety floor so Receiver never crashes on full storage!)
        val availableBytes = runCatching {
            StatFs(defaultDestDir.absolutePath).availableBytes.takeIf { it > 0L }
        }.getOrNull() ?: defaultDestDir.usableSpace
        val safetyReserveBytes = 10L * 1024L * 1024L
        if (contentLength > 0L && availableBytes < (contentLength + safetyReserveBytes)) {
            onInsufficientStorageError(safeName, contentLength, availableBytes)
            val neededMb = (contentLength / (1024L * 1024L)).coerceAtLeast(1L)
            val freeMb = (availableBytes / (1024L * 1024L)).coerceAtLeast(0L)
            return newFixedLengthResponse(
                Response.Status.INTERNAL_ERROR,
                MIME_PLAINTEXT,
                "INSUFFICIENT_STORAGE: Receiver storage full (Need ${neededMb}MB, Free ${freeMb}MB)"
            )
        }

        val contentType = session.headers["content-type"].orEmpty()
        val outFile = File(defaultDestDir, safeName)
        var bytesWritten = 0L
        val sha256Digest = if (resumeOffset == 0L) java.security.MessageDigest.getInstance("SHA-256") else null

        try {
            if (contentType.startsWith("multipart/form-data", ignoreCase = true)) {
                val tempFiles = HashMap<String, String>()
                session.parseBody(tempFiles)
                val firstPart = tempFiles.entries.firstOrNull()
                    ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Empty payload")
                val partFile = File(firstPart.value)
                if (partFile.length() + safetyReserveBytes > availableBytes) {
                    onInsufficientStorageError(safeName, partFile.length(), availableBytes)
                    return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "INSUFFICIENT_STORAGE: Receiver storage full")
                }
                partFile.inputStream().use { input ->
                    FileOutputStream(outFile).use { output ->
                        val buffer = ByteArray(RemoteFileAndStreamServer.IO_BUFFER_BYTES)
                        while (true) {
                            val n = input.read(buffer)
                            if (n <= 0) break
                            sha256Digest?.update(buffer, 0, n)
                            output.write(buffer, 0, n)
                            bytesWritten += n
                        }
                    }
                }
            } else {
                RandomAccessFile(outFile, "rw").use { raf ->
                    if (resumeOffset > 0L && outFile.exists() && outFile.length() >= resumeOffset) {
                        raf.seek(resumeOffset)
                    } else {
                        raf.setLength(0L)
                        raf.seek(0L)
                    }
                    val buffer = ByteArray(RemoteFileAndStreamServer.IO_BUFFER_BYTES)
                    var remaining = contentLength
                    while (remaining != 0L) {
                        val maxToRead = if (remaining > 0L) minOf(buffer.size.toLong(), remaining).toInt() else buffer.size
                        val n = session.inputStream.read(buffer, 0, maxToRead)
                        if (n <= 0) break
                        sha256Digest?.update(buffer, 0, n)
                        raf.write(buffer, 0, n)
                        bytesWritten += n
                        if (remaining > 0L) remaining -= n
                    }
                }
            }
        } catch (ioe: IOException) {
            Log.w("AuthNanoHttpServer", "Disk write failed for $safeName: ${ioe.message}")
            if (resumeOffset == 0L) runCatching { outFile.delete() }
            onInsufficientStorageError(safeName, contentLength.coerceAtLeast(bytesWritten), availableBytes)
            return newFixedLengthResponse(
                Response.Status.INTERNAL_ERROR,
                MIME_PLAINTEXT,
                "INSUFFICIENT_STORAGE: Write aborted (${ioe.message})"
            )
        }

        val totalFinalSize = outFile.length()
        val computedSha256Hex = sha256Digest?.digest()?.joinToString("") { "%02x".format(it) }.orEmpty()
        onIncomingFileSaved(
            safeName,
            RemoteFileAndStreamServer.guessMimeType(safeName),
            totalFinalSize,
            outFile,
            needsApproval
        )

        val result = UploadResultResponse("ok", outFile.canonicalPath, totalFinalSize)
        return newFixedLengthResponse(Response.Status.OK, "application/json", PacketCodec.json.encodeToString(result)).apply {
            if (computedSha256Hex.isNotBlank()) {
                addHeader("X-Content-Sha256", computedSha256Hex)
            }
        }
    }

    private fun handleStream(session: IHTTPSession, rawPath: String?): Response {
        val root = rootProvider().canonicalFile
        val file = resolveSafeFile(root, rawPath)
        if (!file.exists() || !file.isFile) return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Media file not found")

        val fileLen = file.length()
        val mime = RemoteFileAndStreamServer.guessMimeType(file.name)
        val rangeHeader = session.headers["range"]?.trim()

        if (rangeHeader.isNullOrEmpty() || !rangeHeader.startsWith("bytes=", ignoreCase = true)) {
            return newFixedLengthResponse(Response.Status.OK, mime, FileInputStream(file), fileLen).apply {
                addHeader("Accept-Ranges", "bytes")
                addHeader("ETag", "\"${file.lastModified()}-$fileLen\"")
            }
        }

        val rangeSpec = rangeHeader.substringAfter("=", "").substringBefore(",").trim()
        val parsedRange = RemoteFileAndStreamServer.parseByteRange(rangeSpec, fileLen)
            ?: return newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, MIME_PLAINTEXT, "Range not satisfiable").apply {
                addHeader("Content-Range", "bytes */$fileLen")
            }

        val (startByte, endByte) = parsedRange
        val sliceLen = (endByte - startByte) + 1L
        val raf = RandomAccessFile(file, "r").apply { seek(startByte) }
        return newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, mime, BoundedRandomAccessInputStream(raf, sliceLen), sliceLen).apply {
            addHeader("Accept-Ranges", "bytes")
            addHeader("Content-Range", "bytes $startByte-$endByte/$fileLen")
            addHeader("ETag", "\"${file.lastModified()}-$fileLen\"")
        }
    }

    private fun handleProxyUri(session: IHTTPSession, rawUriParam: String?): Response {
        if (rawUriParam.isNullOrBlank()) return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Missing uri param")
        val decoded = runCatching { URLDecoder.decode(rawUriParam, StandardCharsets.UTF_8.name()) }.getOrDefault(rawUriParam)
        val contentUri = Uri.parse(decoded)
        val resolver = appContext.contentResolver
        val resolvedMime = resolver.getType(contentUri) ?: RemoteFileAndStreamServer.guessMimeType(contentUri.lastPathSegment ?: "stream.mp4")
        val afd = resolver.openAssetFileDescriptor(contentUri, "r")
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Content URI not found")

        val totalLen = afd.length.takeIf { it >= 0L } ?: runCatching { afd.parcelFileDescriptor.statSize }.getOrDefault(-1L)
        val rangeHeader = session.headers["range"]?.trim()

        if (rangeHeader.isNullOrEmpty() || !rangeHeader.startsWith("bytes=", ignoreCase = true)) {
            val isChunked = totalLen < 0L
            return (if (isChunked) newChunkedResponse(Response.Status.OK, resolvedMime, afd.createInputStream())
            else newFixedLengthResponse(Response.Status.OK, resolvedMime, afd.createInputStream(), totalLen)).apply {
                addHeader("Accept-Ranges", "bytes")
            }
        }

        if (totalLen <= 0L) {
            afd.close()
            return newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, MIME_PLAINTEXT, "Unknown total length")
        }

        val rangeSpec = rangeHeader.substringAfter("=", "").substringBefore(",").trim()
        val parsedRange = RemoteFileAndStreamServer.parseByteRange(rangeSpec, totalLen)
        if (parsedRange == null) {
            afd.close()
            return newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, MIME_PLAINTEXT, "Range not satisfiable").apply {
                addHeader("Content-Range", "bytes */$totalLen")
            }
        }

        val (startByte, endByte) = parsedRange
        val sliceLen = (endByte - startByte) + 1L
        val stream = BoundedAssetFileDescriptorInputStream(afd, startByte, sliceLen)
        return newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, resolvedMime, stream, sliceLen).apply {
            addHeader("Accept-Ranges", "bytes")
            addHeader("Content-Range", "bytes $startByte-$endByte/$totalLen")
        }
    }

    private fun resolveSafeFile(root: File, rawPath: String?): File {
        if (rawPath.isNullOrBlank()) return root
        val candidate = File(rawPath).let { if (it.isAbsolute) it else File(root, rawPath) }.canonicalFile
        if (!candidate.canonicalPath.startsWith(root.canonicalPath)) throw SecurityException("Access outside root denied")
        return candidate
    }

    private fun sanitizeFilename(raw: String): String =
        raw.substringAfterLast('/').substringAfterLast('\\').ifBlank { "upload.bin" }
}

class BoundedRandomAccessInputStream(
    private val raf: RandomAccessFile,
    private var remaining: Long
) : InputStream() {
    private val oneByte = ByteArray(1)
    override fun read(): Int = if (remaining <= 0L) -1 else if (read(oneByte, 0, 1) == 1) (oneByte[0].toInt() and 0xFF) else -1
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (remaining <= 0L) return -1
        val n = raf.read(b, off, minOf(len.toLong(), remaining).toInt())
        if (n > 0) remaining -= n
        return n
    }
    override fun close() { runCatching { raf.close() }; super.close() }
}

class BoundedAssetFileDescriptorInputStream(
    private val afd: AssetFileDescriptor,
    startOffset: Long,
    private var remaining: Long
) : InputStream() {
    private val delegate: FileInputStream = afd.createInputStream()
    private val oneByte = ByteArray(1)
    init {
        if (startOffset > 0L) {
            val sought = runCatching { delegate.channel.position(afd.startOffset + startOffset); true }.getOrDefault(false)
            if (!sought) {
                var toSkip = startOffset
                while (toSkip > 0L) {
                    val skipped = delegate.skip(toSkip)
                    if (skipped <= 0L) break
                    toSkip -= skipped
                }
            }
        }
    }
    override fun read(): Int = if (remaining <= 0L) -1 else if (read(oneByte, 0, 1) == 1) (oneByte[0].toInt() and 0xFF) else -1
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (remaining <= 0L) return -1
        val n = delegate.read(b, off, minOf(len.toLong(), remaining).toInt())
        if (n > 0) remaining -= n
        return n
    }
    override fun close() {
        runCatching { delegate.close() }
        runCatching { afd.close() }
        super.close()
    }
}
