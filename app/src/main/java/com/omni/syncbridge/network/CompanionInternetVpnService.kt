package com.omni.syncbridge.network

import android.content.Context
import android.content.Intent
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Companion Internet Sharing VPN & Proxy Bridge Service (Supports Android 8.0 API 26 through Android 15).
 *
 * - Exposes [pendingPrepareIntent] (`StateFlow<Intent?>`) whenever [VpnService.prepare] requires
 *   one-time user consent so `OmniSyncAppUI` can launch the Android VPN consent dialog and start
 *   the tunnel immediately upon approval!
 * - On Android 10+ (API 29+): Configures [VpnService.Builder.setHttpProxy] pointing to the Host's
 *   [InternetShareProxyServer] (`hostIp:45458`) AND runs a non-blocking TUN drain + UDP DNS relay
 *   loop so packets written to `tun0` are never blackholed.
 * - On Android 8.0 / 8.1 / 9.0 (API 26–28): Sets JVM HTTP/HTTPS proxy properties and runs a
 *   userspace TUN IPv4/UDP DNS forwarder (`startTunPacketRelayLoop`) to relay DNS lookups over
 *   the Host's proxy port (`45459`).
 */
class CompanionInternetVpnService : VpnService() {

    private val vpnScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var vpnInterface: ParcelFileDescriptor? = null
    private var tunRelayJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_VPN -> {
                stopTunnel()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val hostIp = intent?.getStringExtra(EXTRA_HOST_IP)?.takeIf { it.isNotBlank() } ?: "192.168.49.1"
                val proxyPort = intent?.getIntExtra(EXTRA_PROXY_PORT, InternetShareProxyServer.DEFAULT_PROXY_PORT)
                    ?: InternetShareProxyServer.DEFAULT_PROXY_PORT
                establishProxyTunnel(hostIp, proxyPort)
                return START_STICKY
            }
        }
    }

    private fun establishProxyTunnel(hostIp: String, proxyPort: Int) {
        stopTunnel()
        runCatching {
            // Configure JVM-level HTTP/HTTPS proxy properties for Android 8.0+ compatibility
            System.setProperty("http.proxyHost", hostIp)
            System.setProperty("http.proxyPort", proxyPort.toString())
            System.setProperty("https.proxyHost", hostIp)
            System.setProperty("https.proxyPort", proxyPort.toString())
            System.setProperty("http.nonProxyHosts", "localhost|127.0.0.1|192.168.49.*|192.168.43.*|$hostIp")

            val builder = Builder()
                .setSession("SyncBridge Internet Share ($hostIp)")
                .setMtu(1500)
                .addAddress("10.215.173.1", 30)
                .addDnsServer("8.8.8.8")
                .addDnsServer("1.1.1.1")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setHttpProxy(
                    ProxyInfo.buildDirectProxy(
                        hostIp,
                        proxyPort,
                        listOf("localhost", "127.0.0.1", "192.168.49.1", "192.168.43.1", hostIp)
                    )
                )
            } else {
                // On Android 8.0–9.0 (API 26–28), route only the virtual DNS endpoint (10.215.173.2)
                // into the TUN interface so regular LAN/Hotspot TCP sockets flow directly without blackholing!
                builder.addRoute("10.215.173.2", 32)
            }

            val pfd = builder.establish()
            vpnInterface = pfd
            _isTunnelActive.value = pfd != null
            _activeProxyEndpoint.value = "$hostIp:$proxyPort"
            if (pfd != null) {
                startTunPacketRelayLoop(pfd, hostIp, proxyPort + 1)
            }
        }.onFailure {
            _isTunnelActive.value = false
        }
    }

    /**
     * Reads packets from the TUN descriptor so the kernel buffer never stalls on Android 8–15,
     * and forwards any raw IPv4 UDP DNS queries (port 53) through a protected UDP socket to the
     * Host's DNS relay (`hostIp:45459`).
     */
    private fun startTunPacketRelayLoop(
        pfd: ParcelFileDescriptor,
        hostIp: String,
        dnsRelayPort: Int
    ) {
        tunRelayJob?.cancel()
        tunRelayJob = vpnScope.launch {
            val input = FileInputStream(pfd.fileDescriptor)
            val output = FileOutputStream(pfd.fileDescriptor)
            val packetBuf = ByteArray(32767)
            while (isActive) {
                val length = runCatching { input.read(packetBuf) }.getOrDefault(-1)
                if (length <= 0) break
                // Check if IPv4 UDP packet to port 53 (DNS)
                if (length > 28) {
                    val version = (packetBuf[0].toInt() ushr 4) and 0x0F
                    val ihl = (packetBuf[0].toInt() and 0x0F) * 4
                    val protocol = packetBuf[9].toInt() and 0xFF
                    if (version == 4 && protocol == 17 && length >= ihl + 8) {
                        val dstPort = ((packetBuf[ihl + 2].toInt() and 0xFF) shl 8) or (packetBuf[ihl + 3].toInt() and 0xFF)
                        if (dstPort == 53) {
                            val udpPayloadOffset = ihl + 8
                            val udpPayloadLen = length - udpPayloadOffset
                            if (udpPayloadLen > 0) {
                                val dnsPayload = packetBuf.copyOfRange(udpPayloadOffset, length)
                                val srcIp = packetBuf.copyOfRange(12, 16)
                                val dstIp = packetBuf.copyOfRange(16, 20)
                                val srcPortHi = packetBuf[ihl]
                                val srcPortLo = packetBuf[ihl + 1]
                                launch {
                                    runCatching {
                                        DatagramSocket().use { sock ->
                                            protect(sock)
                                            val hostAddr = InetAddress.getByName(hostIp)
                                            sock.soTimeout = 3_000
                                            sock.send(DatagramPacket(dnsPayload, dnsPayload.size, hostAddr, dnsRelayPort))
                                            val replyBuf = ByteArray(1500)
                                            val replyPkt = DatagramPacket(replyBuf, replyBuf.size)
                                            sock.receive(replyPkt)
                                            val ipv4Reply = buildIpv4UdpDnsReply(
                                                srcIp = dstIp,
                                                dstIp = srcIp,
                                                dstPortHi = srcPortHi,
                                                dstPortLo = srcPortLo,
                                                dnsReply = replyBuf.copyOfRange(0, replyPkt.length)
                                            )
                                            synchronized(output) {
                                                output.write(ipv4Reply)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun buildIpv4UdpDnsReply(
        srcIp: ByteArray,
        dstIp: ByteArray,
        dstPortHi: Byte,
        dstPortLo: Byte,
        dnsReply: ByteArray
    ): ByteArray {
        val udpLen = 8 + dnsReply.size
        val totalLen = 20 + udpLen
        val out = ByteArray(totalLen)
        out[0] = 0x45.toByte() // IPv4, IHL=5 (20 bytes)
        out[1] = 0
        out[2] = ((totalLen ushr 8) and 0xFF).toByte()
        out[3] = (totalLen and 0xFF).toByte()
        out[8] = 64 // TTL
        out[9] = 17 // UDP
        System.arraycopy(srcIp, 0, out, 12, 4)
        System.arraycopy(dstIp, 0, out, 16, 4)

        // Compute IPv4 header checksum
        var sum = 0
        for (i in 0 until 20 step 2) {
            val word = ((out[i].toInt() and 0xFF) shl 8) or (out[i + 1].toInt() and 0xFF)
            sum += word
        }
        while ((sum ushr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        val csum = sum.inv() and 0xFFFF
        out[10] = ((csum ushr 8) and 0xFF).toByte()
        out[11] = (csum and 0xFF).toByte()

        // UDP header (source port 53)
        out[20] = 0
        out[21] = 53
        out[22] = dstPortHi
        out[23] = dstPortLo
        out[24] = ((udpLen ushr 8) and 0xFF).toByte()
        out[25] = (udpLen and 0xFF).toByte()
        out[26] = 0
        out[27] = 0 // UDP checksum optional in IPv4
        System.arraycopy(dnsReply, 0, out, 28, dnsReply.size)
        return out
    }

    private fun stopTunnel() {
        tunRelayJob?.cancel()
        tunRelayJob = null
        runCatching {
            System.clearProperty("http.proxyHost")
            System.clearProperty("http.proxyPort")
            System.clearProperty("https.proxyHost")
            System.clearProperty("https.proxyPort")
        }
        runCatching { vpnInterface?.close() }
        vpnInterface = null
        _isTunnelActive.value = false
        _activeProxyEndpoint.value = null
    }

    override fun onDestroy() {
        stopTunnel()
        vpnScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START_VPN = "com.omni.syncbridge.action.START_COMPANION_VPN"
        const val ACTION_STOP_VPN = "com.omni.syncbridge.action.STOP_COMPANION_VPN"
        const val EXTRA_HOST_IP = "extra_host_ip"
        const val EXTRA_PROXY_PORT = "extra_proxy_port"

        private val _isTunnelActive = MutableStateFlow(false)
        val isTunnelActive: StateFlow<Boolean> = _isTunnelActive.asStateFlow()

        private val _activeProxyEndpoint = MutableStateFlow<String?>(null)
        val activeProxyEndpoint: StateFlow<String?> = _activeProxyEndpoint.asStateFlow()

        private val _pendingPrepareIntent = MutableStateFlow<Intent?>(null)
        val pendingPrepareIntent: StateFlow<Intent?> = _pendingPrepareIntent.asStateFlow()

        @Volatile
        private var pendingHostIp: String = "192.168.49.1"

        @Volatile
        private var pendingProxyPort: Int = InternetShareProxyServer.DEFAULT_PROXY_PORT

        fun startOrPrepare(context: Context, hostIp: String, proxyPort: Int = InternetShareProxyServer.DEFAULT_PROXY_PORT): Intent? {
            pendingHostIp = hostIp
            pendingProxyPort = proxyPort
            val prepareIntent = runCatching { VpnService.prepare(context) }.getOrNull()
            if (prepareIntent != null) {
                _pendingPrepareIntent.value = prepareIntent
                return prepareIntent
            }
            _pendingPrepareIntent.value = null
            val serviceIntent = Intent(context, CompanionInternetVpnService::class.java).apply {
                action = ACTION_START_VPN
                putExtra(EXTRA_HOST_IP, hostIp)
                putExtra(EXTRA_PROXY_PORT, proxyPort)
            }
            runCatching { context.startService(serviceIntent) }
            return null
        }

        fun onVpnConsentResult(context: Context, granted: Boolean) {
            _pendingPrepareIntent.value = null
            if (granted) {
                val serviceIntent = Intent(context, CompanionInternetVpnService::class.java).apply {
                    action = ACTION_START_VPN
                    putExtra(EXTRA_HOST_IP, pendingHostIp)
                    putExtra(EXTRA_PROXY_PORT, pendingProxyPort)
                }
                runCatching { context.startService(serviceIntent) }
            }
        }

        fun stop(context: Context) {
            _pendingPrepareIntent.value = null
            val intent = Intent(context, CompanionInternetVpnService::class.java).apply {
                action = ACTION_STOP_VPN
            }
            runCatching { context.startService(intent) }
        }
    }
}
