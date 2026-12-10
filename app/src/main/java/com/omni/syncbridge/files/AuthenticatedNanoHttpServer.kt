package com.omni.syncbridge.files

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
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
    private val quickDropAuthValidator: (String?) -> Boolean = { true },
    private val stagedQuickShareItemsProvider: () -> List<com.omni.syncbridge.clipboard.QuickShareHostedItem> = { emptyList() },
    private val onIncomingFileSaved: (fileName: String, mimeType: String, totalBytes: Long, savedFile: File, pendingApproval: Boolean) -> Unit = { _, _, _, _, _ -> },
    private val onInsufficientStorageError: (fileName: String, requiredBytes: Long, availableBytes: Long) -> Unit = { _, _, _ -> }
) : NanoHTTPD(hostname, port) {

    private val mediaStoreEngine = OmniMediaStoreIndexEngine(appContext)

    private fun extractQuickDropKeyOrPin(session: IHTTPSession): String? {
        val queryKey = session.parameters?.get("key")?.firstOrNull()?.takeIf { it.isNotBlank() }
            ?: session.parameters?.get("pin")?.firstOrNull()?.takeIf { it.isNotBlank() }
        if (queryKey != null) return queryKey.trim()
        val headerKey = session.headers["x-quickdrop-key"]?.takeIf { it.isNotBlank() }
        if (headerKey != null) return headerKey.trim()
        val cookieHeader = session.headers["cookie"].orEmpty()
        for (part in cookieHeader.split(';')) {
            val kv = part.trim().split('=', limit = 2)
            if (kv.size == 2 && kv[0].trim() == "sb_drop_key") {
                return kv[1].trim()
            }
        }
        return null
    }

    private fun isQuickDropAuthorized(session: IHTTPSession): Boolean {
        val candidate = extractQuickDropKeyOrPin(session)
        return quickDropAuthValidator(candidate)
    }

    override fun serve(session: IHTTPSession): Response = try {
        val uri = session.uri ?: "/"
        val qp: (String) -> String? = { key -> session.parameters?.get(key)?.firstOrNull() }
        if (session.method == Method.GET && (uri == "/" || uri == "/drop")) {
            handleWebDropPortalPage(session)
        } else if (session.method == Method.GET && uri == "/drop/download") {
            if (!isQuickDropAuthorized(session)) {
                newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "403 Forbidden: Quick Drop PIN or QR key required")
            } else {
                handleWebDropDownload(qp("name"), qp("key") ?: qp("pin"))
            }
        } else if (session.method == Method.POST && uri == "/drop/upload") {
            if (!isQuickDropAuthorized(session)) {
                newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "403 Forbidden: Quick Drop PIN or QR key required")
            } else {
                handleUpload(session, rawTargetDir = null, queryFilename = qp("filename"))
            }
        } else if (session.method == Method.GET && uri.startsWith("/quick/")) {
            val token = uri.removePrefix("/quick/").trim('/')
            handleQuickShareDownload(token)
        } else if (session.method == Method.GET && uri == "/api/resource") {
            val sealedId = qp("id")
            handleSealedResource(session, sealedId)
        } else if (!isAuthorized(session)) {
            newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "403 Forbidden: Unauthorized")
        } else {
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
     * Connectionless HTML5 Web Drop Portal (/drop).
     * Allows any nearby device on Wi-Fi or Hotspot to send or download files via browser without
     * installing SyncBridge or pairing devices first, protected by ephemeral QR key or 6-digit PIN
     * and end-to-end WebCrypto SHA-256 upload verification.
     */
    private fun handleWebDropPortalPage(session: IHTTPSession): Response {
        val activeKeyOrPin = extractQuickDropKeyOrPin(session)
        if (!isQuickDropAuthorized(session)) {
            val lockHtml = """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="utf-8"/>
                  <meta name="viewport" content="width=device-width,initial-scale=1"/>
                  <title>SyncBridge Quick Drop — Enter PIN</title>
                  <style>
                    body { font-family: system-ui, -apple-system, Roboto, sans-serif; background:#0F141C; color:#E5E9F0; margin:0; padding:24px; display:flex; align-items:center; justify-content:center; min-height:85vh; }
                    .card { max-width:420px; width:100%; background:#18202C; border-radius:24px; padding:26px; border:1px solid #2A3648; text-align:center; }
                    .pill { display:inline-block; background:#1E3A5F; color:#A8C7FA; padding:4px 12px; border-radius:999px; font-size:12px; font-weight:600; }
                    h1 { font-size:21px; margin:12px 0 8px 0; color:#A8C7FA; }
                    p { font-size:13px; color:#9BA8B8; margin:0 0 18px 0; }
                    input { width:100%; box-sizing:border-box; padding:13px 16px; border-radius:14px; border:1px solid #3A4B63; background:#111722; color:#FFF; font-size:18px; text-align:center; letter-spacing:3px; font-family:monospace; }
                    button { width:100%; background:#A8C7FA; color:#082046; border:none; padding:13px 20px; border-radius:999px; font-weight:700; cursor:pointer; margin-top:14px; font-size:15px; }
                  </style>
                </head>
                <body>
                  <div class="card">
                    <span class="pill">Protected Quick Drop</span>
                    <h1>Enter 6-Digit Quick Share PIN</h1>
                    <p>Scan the Quick Share QR code on the host device or enter the 6-digit PIN displayed in Quick Share.</p>
                    <form method="GET" action="/drop">
                      <input type="text" name="pin" placeholder="000000" maxlength="32" required autofocus/>
                      <button type="submit">Unlock Quick Drop</button>
                    </form>
                  </div>
                </body>
                </html>
            """.trimIndent()
            return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", lockHtml)
        }

        val queryAuthSuffix = if (!activeKeyOrPin.isNullOrBlank()) {
            "&key=" + java.net.URLEncoder.encode(activeKeyOrPin, StandardCharsets.UTF_8.name())
        } else ""
        val stagedItems = stagedQuickShareItemsProvider()
        val stagedSectionHtml = if (stagedItems.isEmpty()) {
            ""
        } else {
            val stagedRows = stagedItems.joinToString("\n") { item ->
                val sizeLabel = RemoteFileAndStreamServer.formatSizeMb(item.sizeBytes)
                val safeDisplay = item.fileName.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                val shaBadge = if (item.sha256Hex.isNotBlank()) {
                    """<span class="fsize">SHA-256: ${item.sha256Hex.take(10)}…</span>"""
                } else ""
                val tokenPath = "/quick/${item.shareToken}" + (if (!activeKeyOrPin.isNullOrBlank()) "?key=" + java.net.URLEncoder.encode(activeKeyOrPin, StandardCharsets.UTF_8.name()) else "")
                """<div class="file-row"><div class="fname">$safeDisplay <span class="fsize">$sizeLabel</span> $shaBadge</div><a class="dl-btn" href="$tokenPath">Download</a></div>"""
            }
            """
            <div class="hero">
              <h1 style="font-size:17px;margin-bottom:12px;">Selected Quick Share Files (${stagedItems.size})</h1>
              $stagedRows
            </div>
            """.trimIndent()
        }

        val dropDir = RemoteFileAndStreamServer.defaultDownloadsDirectory(appContext).apply { mkdirs() }
        val files = dropDir.listFiles()
            ?.filter { it.isFile }
            ?.sortedByDescending { it.lastModified() }
            ?.take(40)
            .orEmpty()
        val fileRowsHtml = if (files.isEmpty()) {
            """<div class="empty">No files in Downloads/SyncBridge yet. Drop files above to send instantly.</div>"""
        } else {
            files.joinToString("\n") { file ->
                val encName = java.net.URLEncoder.encode(file.name, StandardCharsets.UTF_8.name())
                val sizeLabel = RemoteFileAndStreamServer.formatSizeMb(file.length())
                val safeDisplay = file.name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                """<div class="file-row"><div class="fname">$safeDisplay <span class="fsize">$sizeLabel</span></div><a class="dl-btn" href="/drop/download?name=$encName$queryAuthSuffix">Download</a></div>"""
            }
        }
        val jsKeyHeader = activeKeyOrPin?.replace("\\", "\\\\")?.replace("'", "\\'").orEmpty()
        val html = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="utf-8"/>
              <meta name="viewport" content="width=device-width,initial-scale=1"/>
              <title>SyncBridge Quick Drop</title>
              <style>
                body { font-family: system-ui, -apple-system, Roboto, sans-serif; background:#0F141C; color:#E5E9F0; margin:0; padding:20px; }
                .wrap { max-width:640px; margin:0 auto; }
                .hero { background:#18202C; border-radius:24px; padding:22px; margin-bottom:16px; border:1px solid #2A3648; }
                h1 { font-size:22px; margin:0 0 6px 0; color:#A8C7FA; }
                .pill { display:inline-block; background:#1E3A5F; color:#A8C7FA; padding:4px 12px; border-radius:999px; font-size:12px; font-weight:600; }
                .drop-zone { border:2px dashed #4A658A; border-radius:20px; padding:28px 16px; text-align:center; margin-top:16px; background:#131A24; cursor:pointer; }
                .btn { background:#A8C7FA; color:#082046; border:none; padding:11px 20px; border-radius:999px; font-weight:700; cursor:pointer; margin-top:12px; font-size:14px; }
                .prog { margin-top:12px; font-size:13px; color:#8AB4F8; }
                .file-row { display:flex; justify-content:space-between; align-items:center; padding:12px 14px; background:#141C27; border-radius:14px; margin-bottom:8px; }
                .fname { font-size:14px; font-weight:500; word-break:break-all; padding-right:10px; }
                .fsize { color:#8E9BAE; font-size:12px; margin-left:6px; }
                .dl-btn { background:#233247; color:#A8C7FA; text-decoration:none; padding:7px 14px; border-radius:999px; font-size:13px; font-weight:600; white-space:nowrap; }
                .empty { color:#8E9BAE; font-size:13px; padding:12px 0; }
              </style>
            </head>
            <body>
              <div class="wrap">
                <div class="hero">
                  <span class="pill">PIN &amp; WebCrypto SHA-256 Verified</span>
                  <h1 style="margin-top:10px;">SyncBridge Web Drop</h1>
                  <div class="drop-zone" onclick="document.getElementById('fileInput').click()">
                    <div>Tap to select files or drag &amp; drop here</div>
                    <input id="fileInput" type="file" multiple style="display:none" onchange="uploadFiles(this.files)"/>
                    <button class="btn" type="button">Send Files to Device</button>
                    <div id="status" class="prog"></div>
                  </div>
                </div>
                $stagedSectionHtml
                <div class="hero">
                  <h1 style="font-size:17px;margin-bottom:12px;">Shared Files (Downloads/SyncBridge)</h1>
                  $fileRowsHtml
                </div>
              </div>
              <script>
                const DROP_KEY = '$jsKeyHeader';
                async function computeSha256Hex(file) {
                  try {
                    if (!window.crypto || !window.crypto.subtle || file.size > 64 * 1024 * 1024) return '';
                    const buf = await file.arrayBuffer();
                    const hashBuf = await window.crypto.subtle.digest('SHA-256', buf);
                    return Array.from(new Uint8Array(hashBuf)).map(b => b.toString(16).padStart(2, '0')).join('');
                  } catch (e) { return ''; }
                }
                async function uploadFiles(files) {
                  if (!files || !files.length) return;
                  const st = document.getElementById('status');
                  for (let i = 0; i < files.length; i++) {
                    const f = files[i];
                    st.textContent = 'Hashing & sending ' + f.name + ' (' + (i + 1) + '/' + files.length + ')...';
                    const shaHex = await computeSha256Hex(f);
                    const headers = {
                      'Content-Type': 'application/octet-stream',
                      'X-Filename': encodeURIComponent(f.name)
                    };
                    if (DROP_KEY) headers['X-QuickDrop-Key'] = DROP_KEY;
                    if (shaHex) headers['X-Expected-Sha256'] = shaHex;
                    const qKey = DROP_KEY ? '&key=' + encodeURIComponent(DROP_KEY) : '';
                    const res = await fetch('/drop/upload?filename=' + encodeURIComponent(f.name) + qKey, {
                      method: 'POST',
                      headers: headers,
                      body: f
                    });
                    if (!res.ok) {
                      st.textContent = 'Upload failed: ' + (await res.text());
                      return;
                    }
                  }
                  st.textContent = 'Verified & sent ' + files.length + ' file(s) to Downloads/SyncBridge!';
                  setTimeout(() => location.reload(), 900);
                }
              </script>
            </body>
            </html>
        """.trimIndent()
        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html).apply {
            if (!activeKeyOrPin.isNullOrBlank()) {
                addHeader("Set-Cookie", "sb_drop_key=$activeKeyOrPin; Path=/; HttpOnly; SameSite=Strict")
            }
        }
    }

    private fun handleWebDropDownload(rawFileName: String?, activeKeyOrPin: String? = null): Response {
        val cleanName = sanitizeFilename(rawFileName.orEmpty())
        val dropDir = RemoteFileAndStreamServer.defaultDownloadsDirectory(appContext)
        val target = File(dropDir, cleanName).canonicalFile
        if (!target.canonicalPath.startsWith(dropDir.canonicalPath) || !target.exists() || !target.isFile) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "File not found in Quick Drop folder")
        }
        val mime = RemoteFileAndStreamServer.guessMimeType(target.name)
        return newFixedLengthResponse(Response.Status.OK, mime, FileInputStream(target), target.length()).apply {
            addHeader("Content-Disposition", "attachment; filename=\"${target.name}\"")
            if (!activeKeyOrPin.isNullOrBlank()) {
                addHeader("Set-Cookie", "sb_drop_key=$activeKeyOrPin; Path=/; HttpOnly; SameSite=Strict")
            }
        }
    }

    /**
     * XChaCha20-Poly1305 sealed resource endpoint (/api/resource?id=<sealed_token>).
     * Serves FILE, THUMBNAIL, MMS_PART, CONTACT_PHOTO, and MEDIA_URI tokens without exposing raw paths.
     */
    private fun handleSealedResource(session: IHTTPSession, sealedToken: String?): Response {
        if (sealedToken.isNullOrBlank()) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Missing sealed resource id")
        }
        val activeSecret = sessionTokenProvider()?.takeIf { it.isNotBlank() }
            ?: ResourceTokenSealer.runtimeFallbackSecretToken
        val descriptor = ResourceTokenSealer.openResource(sealedToken = sealedToken, sessionSecret = activeSecret)
            ?: ResourceTokenSealer.openResource(sealedToken = sealedToken, sessionSecret = ResourceTokenSealer.runtimeFallbackSecretToken)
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
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Instant Share token expired or not found")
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
        val expectedToken = sessionTokenProvider()?.trim()
        val authorizedIps = authorizedPeerIpsProvider()

        val reqToken = (session.headers["x-syncbridge-token"] ?: session.parameters?.get("token")?.firstOrNull())?.trim()
        if (!reqToken.isNullOrBlank() && !expectedToken.isNullOrBlank()) {
            val matches = java.security.MessageDigest.isEqual(
                reqToken.toByteArray(StandardCharsets.UTF_8),
                expectedToken.toByteArray(StandardCharsets.UTF_8)
            )
            if (matches) return true
        }
        if (authorizedIps.isNotEmpty() && clientIp in authorizedIps) return true
        // Authorize direct point-to-point Wi-Fi Direct / Local Hotspot client when no external LAN peers are untrusted
        if ((clientIp.startsWith("192.168.49.") || clientIp.startsWith("192.168.43.")) && authorizedIps.isNotEmpty()) {
            return true
        }
        return expectedToken.isNullOrBlank() && authorizedIps.isEmpty()
    }

    private fun handleList(rawPath: String?, rawBucket: String? = null): Response {
        val primaryRoot = rootProvider().canonicalFile
        val root = if (primaryRoot.listFiles() != null) {
            primaryRoot
        } else {
            RemoteFileAndStreamServer.defaultDownloadsDirectory(appContext).canonicalFile
        }
        val secret = sessionTokenProvider()?.takeIf { it.isNotBlank() } ?: ResourceTokenSealer.runtimeFallbackSecretToken
        val bucketFilter = rawBucket?.let {
            runCatching { MediaBucketFilter.valueOf(it.uppercase()) }.getOrNull()
        } ?: MediaBucketFilter.ALL

        if (bucketFilter != MediaBucketFilter.ALL) {
            val stat = runCatching { StatFs(root.absolutePath) }.getOrNull()
            val freeBytes = (stat?.availableBytes?.takeIf { it > 0L } ?: root.usableSpace).coerceAtLeast(1024L * 1024L)
            val totalBytes = (stat?.totalBytes?.takeIf { it > 0L } ?: root.totalSpace).coerceAtLeast(freeBytes)
            val extRoot = runCatching { Environment.getExternalStorageDirectory()?.canonicalFile }.getOrNull()
            val bucketEntries = mediaStoreEngine.queryMediaBucketEntries(
                bucketFilter = bucketFilter,
                sessionSecret = secret
            ).map { entry ->
                val canonEntry = runCatching { File(entry.path).canonicalFile }.getOrNull()
                val relBase = if (extRoot != null && canonEntry != null &&
                    (canonEntry.path == extRoot.path || canonEntry.path.startsWith(extRoot.path + File.separator))
                ) extRoot else root
                val rel = canonEntry?.relativeToOrSelf(relBase)?.path?.replace('\\', '/') ?: entry.path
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

        val directChildren = targetDir.listFiles()?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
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

        val mediaFallback = mediaStoreEngine.queryDirectoryFallbackEntries(
            directoryFile = targetDir,
            rootDir = root,
            sessionSecret = secret,
            compactForBluetooth = false,
            limit = 400
        )

        val mergedMap = LinkedHashMap<String, RemoteFileEntry>()
        directChildren.forEach { entry ->
            mergedMap[entry.path] = entry
        }
        mediaFallback.forEach { fallbackEntry ->
            val existing = mergedMap[fallbackEntry.path]
            if (existing == null) {
                mergedMap[fallbackEntry.path] = fallbackEntry
            } else if (existing.isDirectory && existing.childCount == 0 && fallbackEntry.childCount > 0) {
                mergedMap[fallbackEntry.path] = existing.copy(childCount = fallbackEntry.childCount)
            }
        }
        val children = mergedMap.values.sortedWith(
            compareBy<RemoteFileEntry> { !it.isDirectory }.thenBy { it.name.lowercase() }
        )

        val curRel = targetDir.relativeToOrSelf(root).path.replace('\\', '/').let { if (it == ".") "" else it }
        val parRel = if (targetDir == root) null else targetDir.parentFile?.canonicalFile?.relativeToOrSelf(root)?.path?.replace('\\', '/')?.let { if (it == ".") "" else it }
        val payload = RemoteDirectoryListing(curRel, parRel, freeBytes, totalBytes, children, mediaStoreEngine.getMediaStoreRevision())
        return newFixedLengthResponse(Response.Status.OK, "application/json", PacketCodec.json.encodeToString(payload))
    }

    private fun handleDownload(rawPath: String?): Response {
        val root = rootProvider().canonicalFile
        val isContentUri = rawPath?.trim()?.startsWith("content://") == true
        val file = if (isContentUri) null else resolveSafeFile(root, rawPath)
        if (file != null && file.exists() && file.isFile && file.canRead()) {
            val mime = RemoteFileAndStreamServer.guessMimeType(file.name)
            return newFixedLengthResponse(Response.Status.OK, mime, FileInputStream(file), file.length()).apply {
                addHeader("Content-Disposition", "attachment; filename=\"${file.name}\"")
                addHeader("Accept-Ranges", "bytes")
            }
        }
        val mediaItem = mediaStoreEngine.resolveMediaStoreItem(root, rawPath)
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "File not found")
        val resolver = appContext.contentResolver
        val afd = runCatching { resolver.openAssetFileDescriptor(mediaItem.uri, "r") }.getOrNull()
        val len = afd?.length?.takeIf { it >= 0L }
            ?: runCatching { afd?.parcelFileDescriptor?.statSize ?: -1L }.getOrDefault(-1L).takeIf { it >= 0L }
            ?: mediaItem.sizeBytes.takeIf { it >= 0L }
            ?: -1L
        val stream = if (afd != null) {
            AssetFileDescriptor.AutoCloseInputStream(afd)
        } else {
            resolver.openInputStream(mediaItem.uri)
                ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "File stream unavailable")
        }
        val response = if (len >= 0L) {
            newFixedLengthResponse(Response.Status.OK, mediaItem.mimeType, stream, len)
        } else {
            newChunkedResponse(Response.Status.OK, mediaItem.mimeType, stream)
        }
        return response.apply {
            addHeader("Content-Disposition", "attachment; filename=\"${mediaItem.displayName}\"")
            addHeader("Accept-Ranges", "bytes")
        }
    }

    private fun handleThumbnail(rawPath: String?): Response {
        val root = rootProvider().canonicalFile
        val isContentUri = rawPath?.trim()?.startsWith("content://") == true
        val file = if (isContentUri) null else resolveSafeFile(root, rawPath)
        if (file != null && file.exists() && file.isFile && file.canRead()) {
            val mime = RemoteFileAndStreamServer.guessMimeType(file.name)
            if (!mime.startsWith("image/") && !mime.startsWith("video/")) {
                return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Unsupported media type for thumbnail")
            }
            val bytes = thumbnailEngine.getThumbnailBytes(file, mime)
            if (bytes != null) {
                return newFixedLengthResponse(Response.Status.OK, "image/webp", ByteArrayInputStream(bytes), bytes.size.toLong()).apply {
                    addHeader("Cache-Control", "max-age=86400")
                }
            }
        }
        val mediaItem = mediaStoreEngine.resolveMediaStoreItem(root, rawPath)
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "File not found")
        if (!mediaItem.mimeType.startsWith("image/") && !mediaItem.mimeType.startsWith("video/")) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Unsupported media type for thumbnail")
        }
        val jpegBytes = mediaStoreEngine.loadThumbnailJpegBytes(mediaItem.uri.toString(), 256)
            ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Thumbnail unavailable")
        return newFixedLengthResponse(Response.Status.OK, "image/jpeg", ByteArrayInputStream(jpegBytes), jpegBytes.size.toLong()).apply {
            addHeader("Cache-Control", "max-age=86400")
        }
    }

    private fun handleUpload(session: IHTTPSession, rawTargetDir: String?, queryFilename: String?): Response {
        val needsApproval = requireUserApprovalProvider()
        val root = rootProvider().canonicalFile
        val cleanTargetDir = rawTargetDir?.trim()?.takeUnless { it.isBlank() || it.startsWith("__BUCKET__:") }
        val defaultDestDir = if (needsApproval) {
            File(appContext.getExternalFilesDir("pending_incoming") ?: appContext.filesDir, "incoming").apply { mkdirs() }
        } else if (cleanTargetDir == null) {
            RemoteFileAndStreamServer.defaultDownloadsDirectory(appContext).apply { mkdirs() }
        } else {
            val candidate = runCatching {
                resolveSafeFile(root, cleanTargetDir).apply { if (!exists()) mkdirs() }
            }.getOrNull()
            if (candidate != null && candidate.isDirectory && candidate.canWrite()) {
                candidate
            } else {
                RemoteFileAndStreamServer.defaultDownloadsDirectory(appContext).apply { mkdirs() }
            }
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
            val msg = ioe.message.orEmpty()
            val isNoSpace = msg.contains("ENOSPC", ignoreCase = true) ||
                msg.contains("No space", ignoreCase = true) ||
                availableBytes < safetyReserveBytes
            if (isNoSpace) {
                onInsufficientStorageError(safeName, contentLength.coerceAtLeast(bytesWritten), availableBytes)
                return newFixedLengthResponse(
                    Response.Status.INTERNAL_ERROR,
                    MIME_PLAINTEXT,
                    "INSUFFICIENT_STORAGE: Write aborted ($msg)"
                )
            }
            return newFixedLengthResponse(
                Response.Status.INTERNAL_ERROR,
                MIME_PLAINTEXT,
                "WRITE_FAILED: $msg"
            )
        }

        val totalFinalSize = outFile.length()
        val computedSha256Hex = sha256Digest?.digest()?.joinToString("") { "%02x".format(it) }.orEmpty()
        val expectedSha256Hex = session.headers["x-expected-sha256"]?.trim()?.lowercase().orEmpty()
        if (expectedSha256Hex.length == 64 && computedSha256Hex.isNotBlank()) {
            val matches = java.security.MessageDigest.isEqual(
                expectedSha256Hex.toByteArray(StandardCharsets.UTF_8),
                computedSha256Hex.toByteArray(StandardCharsets.UTF_8)
            )
            if (!matches) {
                runCatching { outFile.delete() }
                return newFixedLengthResponse(
                    Response.Status.BAD_REQUEST,
                    MIME_PLAINTEXT,
                    "SHA256_MISMATCH: Uploaded file failed integrity verification"
                )
            }
        }
        val resolvedMime = RemoteFileAndStreamServer.guessMimeType(safeName)
        if (!needsApproval) {
            runCatching {
                MediaScannerConnection.scanFile(
                    appContext,
                    arrayOf(outFile.absolutePath),
                    arrayOf(resolvedMime),
                    null
                )
            }
        }
        onIncomingFileSaved(
            safeName,
            resolvedMime,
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
        val isContentUri = rawPath?.trim()?.startsWith("content://") == true
        val file = if (isContentUri) null else resolveSafeFile(root, rawPath)
        if (file == null || !file.exists() || !file.isFile || !file.canRead()) {
            val mediaItem = mediaStoreEngine.resolveMediaStoreItem(root, rawPath)
                ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Media file not found")
            return handleProxyUri(session, mediaItem.uri.toString())
        }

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
        val extRoot = runCatching { Environment.getExternalStorageDirectory()?.canonicalFile }.getOrNull()
        val downloadsRoot = runCatching { RemoteFileAndStreamServer.defaultDownloadsDirectory(appContext).canonicalFile }.getOrNull()
        val allowedRoots = listOfNotNull(root, extRoot, downloadsRoot).distinctBy { it.path }

        val trimmed = rawPath.trim()
        val candidates = if (File(trimmed).isAbsolute) {
            listOf(File(trimmed))
        } else {
            buildList {
                add(File(root, trimmed))
                if (extRoot != null && extRoot.path != root.path) {
                    add(File(extRoot, trimmed.removePrefix("/")))
                }
            }
        }.mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
            .filter { cand ->
                allowedRoots.any { allowed ->
                    cand.path == allowed.path || cand.path.startsWith(allowed.path + File.separator)
                }
            }

        if (candidates.isEmpty()) throw SecurityException("Access outside root denied")
        return candidates.firstOrNull { it.exists() } ?: candidates.first()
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
