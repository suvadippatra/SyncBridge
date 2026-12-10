package com.omni.syncbridge.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets

/**
 * Built-in HTTP & HTTPS `CONNECT` Internet Relay Proxy Server on TCP port `45458`.
 *
 * Allows a Host phone to share its real SIM Mobile Data (`TRANSPORT_CELLULAR`) or upstream
 * Wi-Fi (`TRANSPORT_WIFI`) internet connection with connected Receiver tablets/phones over
 * **Wi-Fi Direct (`192.168.49.1`)**, **Local-Only Hotspot**, or **System Hotspot**, even when
 * Android blocks privileged OS-level tethering!
 *
 * Every outbound socket is explicitly bound to the Host's active internet-capable [Network]
 * via [Network.socketFactory] / [Network.bindSocket].
 */
class InternetShareProxyServer(
    private val context: Context,
    val listenPort: Int = DEFAULT_PROXY_PORT,
    private val authorizedClientIpValidator: (String) -> Boolean = { ip -> isAuthorizedPeerSubnetIp(ip) }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectivityManager: ConnectivityManager? =
        context.applicationContext.getSystemService(ConnectivityManager::class.java)

    @Volatile
    var isRunning: Boolean = false
        private set

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    fun start(): Boolean {
        if (isRunning) return true
        return runCatching {
            val server = ServerSocket()
            server.reuseAddress = true
            server.bind(InetSocketAddress("0.0.0.0", listenPort))
            serverSocket = server
            isRunning = true
            acceptJob = scope.launch {
                while (isActive && isRunning) {
                    val client = runCatching { server.accept() }.getOrNull() ?: break
                    client.tcpNoDelay = true
                    launch { handleProxyClient(client) }
                }
            }
            Log.i(TAG, "InternetShareProxyServer started on 0.0.0.0:$listenPort")
            true
        }.getOrElse { e ->
            Log.w(TAG, "Failed to start InternetShareProxyServer: ${e.message}")
            isRunning = false
            false
        }
    }

    fun stop() {
        isRunning = false
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun resolveUpstreamInternetNetwork(): Network? {
        val cm = connectivityManager ?: return null
        @Suppress("DEPRECATION")
        val networks = runCatching { cm.allNetworks.toList() }.getOrDefault(emptyList())
        // Prefer CELLULAR or validated INTERNET Wi-Fi network
        return networks.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@firstOrNull false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        } ?: networks.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@firstOrNull false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        } ?: runCatching { cm.activeNetwork }.getOrNull()
    }

    private fun openBoundUpstreamSocket(host: String, port: Int): Socket {
        if (isBlockedSsrfDestination(host, port)) {
            throw SecurityException("Blocked SSRF or internal proxy destination $host:$port")
        }
        val upstreamNet = resolveUpstreamInternetNetwork()
        val socket = upstreamNet?.socketFactory?.createSocket() ?: Socket()
        runCatching { upstreamNet?.bindSocket(socket) }
        socket.tcpNoDelay = true
        socket.soTimeout = 30_000
        socket.connect(InetSocketAddress(host, port), 10_000)
        return socket
    }

    private fun handleProxyClient(clientSocket: Socket) {
        var upstreamSocket: Socket? = null
        try {
            val remoteIp = clientSocket.inetAddress?.hostAddress.orEmpty()
            if (!authorizedClientIpValidator(remoteIp)) {
                Log.w(TAG, "Rejected unauthorized proxy client IP: $remoteIp")
                return
            }
            clientSocket.soTimeout = 30_000
            val clientIn = clientSocket.getInputStream()
            val clientOut = clientSocket.getOutputStream()
            val reader = BufferedReader(InputStreamReader(clientIn, StandardCharsets.ISO_8859_1))

            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val targetUri = parts[1]

            // Read headers
            val headers = mutableListOf<String>()
            var hostHeader: String? = null
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Host:", ignoreCase = true)) {
                    hostHeader = line.substringAfter(":").trim()
                }
                if (!line.startsWith("Proxy-Connection:", ignoreCase = true)) {
                    headers.add(line)
                }
            }

            if (method == "CONNECT") {
                val hostPort = targetUri.split(":")
                val targetHost = hostPort[0]
                val targetPort = hostPort.getOrNull(1)?.toIntOrNull() ?: 443
                if (isBlockedSsrfDestination(targetHost, targetPort)) {
                    clientOut.write("HTTP/1.1 403 Forbidden\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
                    clientOut.flush()
                    return
                }
                upstreamSocket = openBoundUpstreamSocket(targetHost, targetPort)

                clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
                clientOut.flush()

                val upIn = upstreamSocket.getInputStream()
                val upOut = upstreamSocket.getOutputStream()
                val job1 = scope.launch { pipeStreams(clientIn, upOut) }
                val job2 = scope.launch { pipeStreams(upIn, clientOut) }
                while (job1.isActive && job2.isActive && !clientSocket.isClosed && !upstreamSocket.isClosed) {
                    Thread.sleep(50)
                }
                job1.cancel()
                job2.cancel()
            } else {
                val resolvedHostPort = (hostHeader ?: targetUri.substringAfter("://").substringBefore("/")).split(":")
                val targetHost = resolvedHostPort[0]
                val targetPort = resolvedHostPort.getOrNull(1)?.toIntOrNull() ?: 80
                if (isBlockedSsrfDestination(targetHost, targetPort)) {
                    clientOut.write("HTTP/1.1 403 Forbidden\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
                    clientOut.flush()
                    return
                }
                val relativePath = if (targetUri.startsWith("http://", ignoreCase = true)) {
                    "/" + targetUri.substringAfter("://").substringAfter("/", "")
                } else {
                    targetUri
                }

                upstreamSocket = openBoundUpstreamSocket(targetHost, targetPort)
                val upOut = upstreamSocket.getOutputStream()
                val upIn = upstreamSocket.getInputStream()

                val forwardedRequest = buildString {
                    append("$method $relativePath ${parts.getOrElse(2) { "HTTP/1.1" }}\r\n")
                    headers.forEach { append("$it\r\n") }
                    append("Connection: close\r\n\r\n")
                }
                upOut.write(forwardedRequest.toByteArray(StandardCharsets.ISO_8859_1))
                upOut.flush()
                pipeStreams(upIn, clientOut)
            }
        } catch (_: Exception) {
        } finally {
            runCatching { upstreamSocket?.close() }
            runCatching { clientSocket.close() }
        }
    }

    private fun pipeStreams(input: InputStream, output: OutputStream) {
        try {
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                output.write(buf, 0, read)
                output.flush()
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val TAG = "InternetShareProxy"
        const val DEFAULT_PROXY_PORT = 45458
        private val INTERNAL_SYNCBRIDGE_PORTS = setOf(2121, 8765, 8766, 45454, 45455, 45456, 45457, 45458, 45459)

        fun isAuthorizedPeerSubnetIp(rawIp: String): Boolean {
            val ip = rawIp.trim().removePrefix("/")
            if (ip.isEmpty()) return false
            return ip == "127.0.0.1" ||
                ip == "::1" ||
                ip.startsWith("192.168.") ||
                ip.startsWith("10.") ||
                ip.startsWith("172.16.") ||
                ip.startsWith("172.17.") ||
                ip.startsWith("172.18.") ||
                ip.startsWith("172.19.") ||
                ip.startsWith("172.2") ||
                ip.startsWith("172.30.") ||
                ip.startsWith("172.31.")
        }

        fun isBlockedSsrfDestination(rawHost: String, port: Int): Boolean {
            val host = rawHost.trim().lowercase().removeSurrounding("[", "]")
            if (host.isEmpty()) return true
            if (port <= 0 || port > 65535 || port in INTERNAL_SYNCBRIDGE_PORTS) return true
            if (host == "localhost" ||
                host == "0.0.0.0" ||
                host == "::1" ||
                host == "0:0:0:0:0:0:0:1" ||
                host.startsWith("127.") ||
                host.startsWith("169.254.") ||
                host.endsWith(".local") ||
                host.endsWith(".internal")
            ) {
                return true
            }
            return false
        }
    }
}
