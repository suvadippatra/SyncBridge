package com.omni.syncbridge.clipboard

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

data class StandaloneFtpServerState(
    val isRunning: Boolean = false,
    val ftpUrl: String = "",
    val listenPort: Int = StandaloneFtpShareServer.DEFAULT_FTP_PORT,
    val activeClients: Int = 0,
    val sharedFilesCount: Int = 0,
    val sessionPin: String = "",
    val statusMessage: String = "FTP Server Standby"
)

/**
 * Embedded user-space RFC-959 FTP server on port 2121 (`ftp://<local-ip>:2121/`) +
 * connectionless Bluetooth OPP and native Android App-to-App share launcher.
 * Enables full file sharing and downloads from any browser, desktop file manager,
 * or mobile device on the network even when zero SyncBridge peers are paired.
 */
class StandaloneFtpShareServer(
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val localIpv4Provider: () -> String? = { null },
    private val hostedItemsProvider: () -> List<QuickShareHostedItem> = { emptyList() },
    private val sessionPinProvider: () -> String = { "" },
    var allowAnonymousUploads: Boolean = true
) {
    private val _state = MutableStateFlow(StandaloneFtpServerState())
    val state: StateFlow<StandaloneFtpServerState> = _state.asStateFlow()

    private var controlServerSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val connectedClientCount = AtomicInteger(0)

    private fun buildFtpDisplayUrl(ip: String, port: Int, pin: String): String {
        return if (pin.isNotBlank()) {
            "ftp://syncbridge:$pin@$ip:$port/"
        } else {
            "ftp://$ip:$port/"
        }
    }

    fun startServer(port: Int = DEFAULT_FTP_PORT): Boolean {
        if (_state.value.isRunning && controlServerSocket?.isClosed == false) {
            refreshStateUrl()
            return true
        }
        stopServer()
        return runCatching {
            val server = ServerSocket(port).apply {
                reuseAddress = true
            }
            controlServerSocket = server
            val ip = resolveBestLocalIp()
            val sharedDir = resolveSharedRootDirectory()
            val count = countAvailableFiles(sharedDir)
            val pin = sessionPinProvider().trim()
            val url = buildFtpDisplayUrl(ip, port, pin)
            _state.value = StandaloneFtpServerState(
                isRunning = true,
                ftpUrl = url,
                listenPort = port,
                activeClients = 0,
                sharedFilesCount = count,
                sessionPin = pin,
                statusMessage = if (pin.isNotBlank()) {
                    "FTP active on ftp://$ip:$port/ (User: syncbridge · PIN: $pin)"
                } else {
                    "FTP active on ftp://$ip:$port/ (Anonymous login enabled)"
                }
            )
            acceptJob = scope.launch {
                while (isActive && !server.isClosed) {
                    val client = runCatching { server.accept() }.getOrNull() ?: break
                    launch { handleFtpClient(client, sharedDir) }
                }
            }
            true
        }.getOrElse { err ->
            _state.update {
                it.copy(
                    isRunning = false,
                    statusMessage = "FTP bind failed: ${err.message ?: "port busy"}"
                )
            }
            false
        }
    }

    fun stopServer() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { controlServerSocket?.close() }
        controlServerSocket = null
        connectedClientCount.set(0)
        _state.value = StandaloneFtpServerState(
            isRunning = false,
            ftpUrl = "",
            statusMessage = "FTP Server Stopped"
        )
    }

    fun toggleServer(): Boolean {
        return if (_state.value.isRunning) {
            stopServer()
            false
        } else {
            startServer()
        }
    }

    fun refreshStateUrl() {
        if (!_state.value.isRunning) return
        val ip = resolveBestLocalIp()
        val port = _state.value.listenPort
        val count = countAvailableFiles(resolveSharedRootDirectory())
        val pin = sessionPinProvider().trim()
        val url = buildFtpDisplayUrl(ip, port, pin)
        _state.update {
            it.copy(
                ftpUrl = url,
                sharedFilesCount = count,
                sessionPin = pin,
                statusMessage = if (pin.isNotBlank()) {
                    "FTP active on ftp://$ip:$port/ ($count file(s) · PIN: $pin)"
                } else {
                    "FTP active on ftp://$ip:$port/ ($count file(s) ready)"
                }
            )
        }
    }

    private fun countAvailableFiles(rootDir: File): Int {
        val dirCount = rootDir.listFiles()?.count { it.isFile } ?: 0
        val hostedCount = hostedItemsProvider().size
        return dirCount + hostedCount
    }

    private fun resolveBestLocalIp(): String {
        val provided = localIpv4Provider()?.trim()
        if (!provided.isNullOrBlank() && provided != "0.0.0.0" && provided != "127.0.0.1") {
            return provided
        }
        return runCatching {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    val host = addr.hostAddress ?: continue
                    if (!addr.isLoopbackAddress && host.indexOf(':') < 0) {
                        return@runCatching host
                    }
                }
            }
            "192.168.43.1"
        }.getOrDefault("192.168.43.1")
    }

    private fun resolveSharedRootDirectory(): File {
        val pubDownloads = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "SyncBridge"
        )
        return if (pubDownloads.exists() || pubDownloads.mkdirs()) {
            pubDownloads
        } else {
            File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "SyncBridge").apply {
                mkdirs()
            }
        }
    }

    private fun handleFtpClient(socket: Socket, rootDir: File) {
        val activeNow = connectedClientCount.incrementAndGet()
        _state.update { it.copy(activeClients = activeNow) }
        var passiveServer: ServerSocket? = null

        try {
            val remoteIp = socket.inetAddress?.hostAddress.orEmpty()
            if (!com.omni.syncbridge.network.InternetShareProxyServer.isAuthorizedPeerSubnetIp(remoteIp)) {
                return
            }
            socket.soTimeout = 120_000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val writer = PrintWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8), true)

            fun reply(code: Int, text: String) {
                writer.print("$code $text\r\n")
                writer.flush()
            }

            val expectedPin = sessionPinProvider().trim()
            var isAuthenticated = expectedPin.isEmpty()
            var pendingUsername = ""

            reply(220, "SyncBridge Standalone FTP Server Ready")
            var currentDir = rootDir

            while (!socket.isClosed) {
                val rawLine = reader.readLine() ?: break
                val parts = rawLine.trim().split(" ", limit = 2)
                val cmd = parts.firstOrNull()?.uppercase(Locale.US).orEmpty()
                val arg = parts.getOrNull(1)?.trim().orEmpty()

                if (!isAuthenticated && cmd !in setOf("USER", "PASS", "SYST", "FEAT", "OPTS", "QUIT", "NOOP", "AUTH")) {
                    reply(530, "Please log in with USER syncbridge and PASS <6-digit-PIN>")
                    continue
                }

                when (cmd) {
                    "USER" -> {
                        pendingUsername = arg
                        if (expectedPin.isEmpty()) {
                            isAuthenticated = true
                            reply(230, "Anonymous user logged in")
                        } else if (arg.equals(expectedPin, ignoreCase = true)) {
                            isAuthenticated = true
                            reply(230, "PIN login successful")
                        } else {
                            reply(331, "User name okay, enter 6-digit Quick Share PIN as password")
                        }
                    }
                    "PASS" -> {
                        if (expectedPin.isEmpty() ||
                            java.security.MessageDigest.isEqual(
                                arg.replace("-", "").trim().toByteArray(Charsets.UTF_8),
                                expectedPin.toByteArray(Charsets.UTF_8)
                            ) ||
                            java.security.MessageDigest.isEqual(
                                pendingUsername.replace("-", "").trim().toByteArray(Charsets.UTF_8),
                                expectedPin.toByteArray(Charsets.UTF_8)
                            )
                        ) {
                            isAuthenticated = true
                            reply(230, "Login successful")
                        } else {
                            reply(530, "Invalid Quick Share PIN")
                        }
                    }
                    "SYST" -> reply(215, "UNIX Type: L8")
                    "FEAT" -> {
                        writer.print("211-Features:\r\n UTF8\r\n EPSV\r\n PASV\r\n SIZE\r\n211 End\r\n")
                        writer.flush()
                    }
                    "OPTS" -> reply(200, "UTF8 mode enabled")
                    "PWD", "XPWD" -> reply(257, "\"/\" is current directory")
                    "TYPE" -> reply(200, "Type set to $arg")
                    "CWD", "XCWD" -> {
                        currentDir = rootDir
                        reply(250, "Directory changed to /")
                    }
                    "CDUP", "XCUP" -> {
                        currentDir = rootDir
                        reply(250, "Directory changed to /")
                    }
                    "NOOP" -> reply(200, "OK")
                    "PASV" -> {
                        runCatching { passiveServer?.close() }
                        val pasv = ServerSocket(0)
                        passiveServer = pasv
                        val localAddr = socket.localAddress?.hostAddress
                            ?.takeIf { it.isNotBlank() && !it.contains(':') && it != "0.0.0.0" }
                            ?: resolveBestLocalIp()
                        val ipParts = localAddr.split('.').mapNotNull { it.toIntOrNull() }
                        val p1 = (pasv.localPort shr 8) and 0xFF
                        val p2 = pasv.localPort and 0xFF
                        if (ipParts.size == 4) {
                            reply(227, "Entering Passive Mode (${ipParts[0]},${ipParts[1]},${ipParts[2]},${ipParts[3]},$p1,$p2)")
                        } else {
                            reply(227, "Entering Passive Mode (127,0,0,1,$p1,$p2)")
                        }
                    }
                    "EPSV" -> {
                        runCatching { passiveServer?.close() }
                        val pasv = ServerSocket(0)
                        passiveServer = pasv
                        reply(229, "Entering Extended Passive Mode (|||${pasv.localPort}|)")
                    }
                    "LIST", "NLST" -> {
                        val pasv = passiveServer
                        if (pasv == null) {
                            reply(425, "Use PASV or EPSV first")
                        } else {
                            reply(150, "Opening data connection for directory list")
                            pasv.soTimeout = 15_000
                            runCatching {
                                pasv.accept().use { dataSocket ->
                                    val dataOut = PrintWriter(OutputStreamWriter(dataSocket.getOutputStream(), Charsets.UTF_8), true)
                                    val dateFmt = SimpleDateFormat("MMM dd HH:mm", Locale.US)
                                    val hosted = hostedItemsProvider()
                                    hosted.forEach { item ->
                                        val size = item.sizeBytes.coerceAtLeast(1024L)
                                        val dateStr = dateFmt.format(Date(item.createdAtMs))
                                        if (cmd == "NLST") {
                                            dataOut.print("${item.fileName}\r\n")
                                        } else {
                                            dataOut.print("-rw-r--r-- 1 syncbridge syncbridge $size $dateStr ${item.fileName}\r\n")
                                        }
                                    }
                                    val hostedNames = hosted.map { it.fileName }.toSet()
                                    currentDir.listFiles()?.filter { it.isFile && !hostedNames.contains(it.name) }?.forEach { file ->
                                        val dateStr = dateFmt.format(Date(file.lastModified()))
                                        if (cmd == "NLST") {
                                            dataOut.print("${file.name}\r\n")
                                        } else {
                                            dataOut.print("-rw-r--r-- 1 syncbridge syncbridge ${file.length()} $dateStr ${file.name}\r\n")
                                        }
                                    }
                                    dataOut.flush()
                                }
                            }
                            runCatching { pasv.close() }
                            passiveServer = null
                            reply(226, "Transfer complete")
                        }
                    }
                    "SIZE" -> {
                        val cleanName = arg.trimStart('/')
                        val hosted = hostedItemsProvider().firstOrNull { it.fileName.equals(cleanName, ignoreCase = true) }
                        val localFile = File(currentDir, cleanName)
                        when {
                            hosted != null -> reply(213, hosted.sizeBytes.coerceAtLeast(0L).toString())
                            localFile.exists() && localFile.isFile -> reply(213, localFile.length().toString())
                            else -> reply(550, "File not found")
                        }
                    }
                    "RETR" -> {
                        val pasv = passiveServer
                        val cleanName = arg.trimStart('/').substringAfterLast('/')
                        val hosted = hostedItemsProvider().firstOrNull { it.fileName.equals(cleanName, ignoreCase = true) }
                        val localFile = File(currentDir, cleanName)
                        if (pasv == null) {
                            reply(425, "Use PASV or EPSV first")
                        } else if (hosted == null && (!localFile.exists() || !localFile.isFile)) {
                            runCatching { pasv.close() }
                            passiveServer = null
                            reply(550, "File not found")
                        } else {
                            reply(150, "Opening binary data connection for $cleanName")
                            pasv.soTimeout = 20_000
                            runCatching {
                                pasv.accept().use { dataSocket ->
                                    val out = dataSocket.getOutputStream()
                                    if (hosted != null) {
                                        context.contentResolver.openInputStream(hosted.uri)?.use { input ->
                                            input.copyTo(out, 32 * 1024)
                                        }
                                    } else {
                                        FileInputStream(localFile).use { input ->
                                            input.copyTo(out, 32 * 1024)
                                        }
                                    }
                                    out.flush()
                                }
                            }
                            runCatching { pasv.close() }
                            passiveServer = null
                            _state.update { it.copy(statusMessage = "FTP sent $cleanName") }
                            reply(226, "Transfer complete")
                        }
                    }
                    "STOR" -> {
                        val pasv = passiveServer
                        if (!allowAnonymousUploads) {
                            runCatching { pasv?.close() }
                            passiveServer = null
                            reply(550, "Uploads disabled in read-only FTP mode")
                        } else {
                            val safeName = arg.substringAfterLast('/').substringAfterLast('\\')
                                .replace(Regex("""[^a-zA-Z0-9._\- ]"""), "_")
                                .trimStart('.')
                                .ifBlank { "ftp_upload_${System.currentTimeMillis()}.bin" }
                            if (pasv == null) {
                                reply(425, "Use PASV or EPSV first")
                            } else {
                                val targetFile = File(currentDir, safeName)
                                reply(150, "Ready to receive $safeName")
                                pasv.soTimeout = 20_000
                                runCatching {
                                    pasv.accept().use { dataSocket ->
                                        FileOutputStream(targetFile).use { fileOut ->
                                            val input = dataSocket.getInputStream()
                                            val buf = ByteArray(32 * 1024)
                                            var totalBytes = 0L
                                            while (true) {
                                                val read = input.read(buf)
                                                if (read <= 0) break
                                                totalBytes += read
                                                if (totalBytes > MAX_FTP_UPLOAD_BYTES) {
                                                    throw SecurityException("FTP upload exceeded max allowed size")
                                                }
                                                fileOut.write(buf, 0, read)
                                            }
                                            fileOut.flush()
                                        }
                                    }
                                }
                                runCatching { pasv.close() }
                                passiveServer = null
                                refreshStateUrl()
                                _state.update { it.copy(statusMessage = "FTP received $safeName into Downloads/SyncBridge") }
                                reply(226, "Upload complete")
                            }
                        }
                    }
                    "QUIT" -> {
                        reply(221, "Goodbye")
                        break
                    }
                    else -> reply(502, "Command not implemented")
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { passiveServer?.close() }
            runCatching { socket.close() }
            val remaining = connectedClientCount.decrementAndGet().coerceAtLeast(0)
            _state.update { it.copy(activeClients = remaining) }
        }
    }

    companion object {
        const val DEFAULT_FTP_PORT = 2121
        const val MAX_FTP_UPLOAD_BYTES = 512L * 1024L * 1024L

        /**
         * Launches connectionless Bluetooth OPP file transfer (`com.android.bluetooth`) for one or
         * more URIs without requiring prior SyncBridge pairing. Falls back gracefully to the system
         * share sheet if the OEM Bluetooth package uses a custom package name.
         */
        fun launchDirectBluetoothFileShare(context: Context, uris: List<Uri>): Boolean {
            if (uris.isEmpty()) return false
            return runCatching {
                val baseIntent = if (uris.size == 1) {
                    Intent(Intent.ACTION_SEND).apply {
                        type = context.contentResolver.getType(uris.first()) ?: "*/*"
                        putExtra(Intent.EXTRA_STREAM, uris.first())
                        clipData = ClipData.newRawUri("SyncBridge BT Share", uris.first())
                    }
                } else {
                    Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                        type = "*/*"
                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                    }
                }.apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }

                val btIntent = Intent(baseIntent).apply {
                    setPackage("com.android.bluetooth")
                }
                val pm = context.packageManager
                if (btIntent.resolveActivity(pm) != null) {
                    context.startActivity(btIntent)
                } else {
                    val chooser = Intent.createChooser(baseIntent, "Share via Bluetooth or Nearby").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(chooser)
                }
                true
            }.getOrDefault(false)
        }

        /**
         * Launches native Android App-to-App system share sheet for files or text without requiring
         * any connected SyncBridge device.
         */
        fun launchSystemAppToAppShare(
            context: Context,
            uris: List<Uri> = emptyList(),
            text: String? = null
        ): Boolean {
            return runCatching {
                val shareIntent = when {
                    uris.size == 1 -> Intent(Intent.ACTION_SEND).apply {
                        type = context.contentResolver.getType(uris.first()) ?: "*/*"
                        putExtra(Intent.EXTRA_STREAM, uris.first())
                        if (!text.isNullOrBlank()) putExtra(Intent.EXTRA_TEXT, text)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    uris.size > 1 -> Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                        type = "*/*"
                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                        if (!text.isNullOrBlank()) putExtra(Intent.EXTRA_TEXT, text)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    !text.isNullOrBlank() -> Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, text)
                    }
                    else -> return false
                }
                val chooser = Intent.createChooser(shareIntent, "Share with App").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
                true
            }.getOrDefault(false)
        }
    }
}
