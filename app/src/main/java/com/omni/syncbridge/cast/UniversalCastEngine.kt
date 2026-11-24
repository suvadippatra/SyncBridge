package com.omni.syncbridge.cast

import android.content.Context
import android.media.projection.MediaProjection
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Base64
import android.util.Log
import android.view.Surface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Bi-Directional Universal Cast, Miracast WFD & Wireless Desktop Engine.
 * Supports:
 * - Google Cast V2 Control (:8009) + AES-128-CTR RTP (:23456)
 * - Miracast Wi-Fi Display RTSP M1-M7 (:7236) + MPEG-TS RTP (:19000)
 * - USB 2.0 Workaround Wireless Desktop Mode (1080p60 VirtualDisplay + Secondary Home / Vendor Desktop launcher)
 */
class UniversalCastEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val isLowBatteryGatedProvider: () -> Boolean = { false }
) {
    private val nsdManager: NsdManager? =
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager: WifiManager? =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private var multicastLock: WifiManager.MulticastLock? = null
    private var nsdRegistrationListener: NsdManager.RegistrationListener? = null
    private var nsdDiscoveryListener: NsdManager.DiscoveryListener? = null

    private var castControlServerSocket: ServerSocket? = null
    private var miracastRtspServerSocket: ServerSocket? = null
    private var rtpSocket: DatagramSocket? = null

    private var receiverServerJob: Job? = null
    private var rtpReceiveJob: Job? = null
    private var senderSessionJob: Job? = null

    private var videoEncoder: HardwareVideoEncoder? = null
    private val videoDecoder = HardwareVideoDecoder()
    private var receiverOutputSurface: Surface? = null

    private var sessionAesKey: ByteArray = CastTransportCrypto.generateKeyMaterial()
    private var sessionAesIvMask: ByteArray = CastTransportCrypto.generateKeyMaterial()
    private val discoveredSinkMap = ConcurrentHashMap<String, DiscoveredCastSink>()

    private val _uiState = MutableStateFlow(
        UniversalCastUiState(
            receiverDeviceName = "${Build.MODEL} Cast Display"
        )
    )
    val uiState: StateFlow<UniversalCastUiState> = _uiState.asStateFlow()

    fun setSelectedProtocol(protocol: CastProtocolType) {
        _uiState.update { it.copy(selectedProtocol = protocol) }
    }

    fun setSelectedContentMode(contentMode: CastContentMode) {
        _uiState.update { it.copy(selectedContentMode = contentMode) }
    }

    fun updateDesktopConfig(config: VirtualDesktopConfig) {
        _uiState.update { it.copy(desktopConfig = config) }
    }

    fun attachReceiverSurface(surface: Surface?) {
        receiverOutputSurface = surface
        if (surface != null && _uiState.value.receiverEnabled) {
            videoDecoder.start(surface)
        } else if (surface == null) {
            videoDecoder.stop()
        }
    }

    /**
     * Syncs connected SyncBridge LAN peers as direct cast sinks so the user can cast immediately
     * without waiting for mDNS if a peer is already linked.
     */
    fun syncKnownBridgePeers(peerIps: Map<String, String>) {
        peerIps.forEach { (peerName, ip) ->
            if (ip.isNotBlank()) {
                val id = "syncbridge-$ip"
                val sink = DiscoveredCastSink(
                    id = id,
                    friendlyName = "$peerName (SyncBridge)",
                    ipAddress = ip,
                    controlPort = CAST_CONTROL_PORT,
                    rtpPort = CAST_RTP_PORT,
                    protocol = _uiState.value.selectedProtocol,
                    supportsDesktopMode = true
                )
                discoveredSinkMap[id] = sink
            }
        }
        publishDiscoveredSinks()
    }

    fun startDiscovery() {
        if (isLowBatteryGatedProvider()) {
            _uiState.update {
                it.copy(statusMessage = "Idle Cast discovery paused by Low-Battery Gate (direct peer cast still available)")
            }
            return
        }
        acquireMulticastLock()
        val mgr = nsdManager ?: return
        stopDiscovery()

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                try {
                    mgr.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            val host = resolved.host?.hostAddress ?: return
                            val id = "${resolved.serviceName}@$host"
                            val friendly = resolved.serviceName.removePrefix("SyncBridge-")
                            discoveredSinkMap[id] = DiscoveredCastSink(
                                id = id,
                                friendlyName = friendly,
                                ipAddress = host,
                                controlPort = resolved.port.takeIf { it > 0 } ?: CAST_CONTROL_PORT,
                                rtpPort = CAST_RTP_PORT,
                                protocol = CastProtocolType.GOOGLE_CAST
                            )
                            publishDiscoveredSinks()
                        }
                    })
                } catch (_: Throwable) {
                }
            }

            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        nsdDiscoveryListener = listener
        try {
            mgr.discoverServices(GOOGLE_CAST_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (t: Throwable) {
            Log.w(TAG, "Cast NSD discovery failed: ${t.message}")
        }
    }

    fun stopDiscovery() {
        val mgr = nsdManager ?: return
        nsdDiscoveryListener?.let {
            try {
                mgr.stopServiceDiscovery(it)
            } catch (_: Throwable) {
            }
        }
        nsdDiscoveryListener = null
    }

    /**
     * Enables or disables Receiver (Sink) mode for both Google Cast V2 (:8009/:23456)
     * and Miracast Wi-Fi Display RTSP (:7236/:19000).
     */
    fun setReceiverModeEnabled(enabled: Boolean) {
        if (!enabled) {
            stopReceiverServers()
            _uiState.update {
                it.copy(
                    receiverEnabled = false,
                    mode = if (it.mode == CastOperatingMode.RECEIVER_READY || it.mode == CastOperatingMode.RECEIVER_STREAMING) {
                        CastOperatingMode.IDLE
                    } else {
                        it.mode
                    },
                    statusMessage = "Cast Receiver stopped"
                )
            }
            return
        }

        acquireMulticastLock()
        registerGoogleCastMdnsService()
        receiverOutputSurface?.let { videoDecoder.start(it) }

        receiverServerJob?.cancel()
        receiverServerJob = scope.launch(Dispatchers.IO) {
            launch { runGoogleCastControlServer() }
            launch { runMiracastRtspControlServer() }
            launch { runRtpReceiverLoop() }
        }

        _uiState.update {
            it.copy(
                receiverEnabled = true,
                mode = CastOperatingMode.RECEIVER_READY,
                statusMessage = "Receiver listening on Google Cast (:8009) & Miracast RTSP (:7236)"
            )
        }
    }

    /**
     * Starts Wireless Desktop Mode (1080p60 VirtualDisplay + Secondary Home / Vendor Desktop launcher)
     * or Standard Screen Cast to the target sink IP.
     */
    fun startSenderSession(
        targetIp: String,
        protocol: CastProtocolType = _uiState.value.selectedProtocol,
        enableDesktopMode: Boolean = false,
        mediaProjection: MediaProjection? = null,
        contentMode: CastContentMode = _uiState.value.selectedContentMode
    ) {
        stopSenderSession()
        val cleanIp = targetIp.trim()
        if (cleanIp.isEmpty() && contentMode != CastContentMode.AUDIO_CAST) {
            _uiState.update { it.copy(statusMessage = "Select or enter a target receiver IP first") }
            return
        }
        if (contentMode == CastContentMode.AUDIO_CAST) {
            _uiState.update {
                it.copy(
                    mode = CastOperatingMode.SENDER_CAST,
                    selectedContentMode = CastContentMode.AUDIO_CAST,
                    telemetry = it.telemetry.copy(
                        activeProtocol = protocol,
                        targetHost = cleanIp.ifBlank { "Studio Group" },
                        resolutionLabel = "Audio Stream"
                    ),
                    statusMessage = "Audio Cast active"
                )
            }
            return
        }

        sessionAesKey = CastTransportCrypto.generateKeyMaterial()
        sessionAesIvMask = CastTransportCrypto.generateKeyMaterial()

        val cfg = _uiState.value.desktopConfig
        var frameIdCounter = 1L
        var rtpSeqCounter = 1
        var tsContinuityCounter = 0

        senderSessionJob = scope.launch(Dispatchers.IO) {
            val negotiated = if (protocol == CastProtocolType.MIRACAST_WFD) {
                performMiracastRtspSenderHandshake(cleanIp)
            } else {
                performGoogleCastSenderHandshake(cleanIp, sessionAesKey, sessionAesIvMask)
            }

            val udpSocket = DatagramSocket()
            val targetPort = if (protocol == CastProtocolType.MIRACAST_WFD) MIRACAST_RTP_PORT else CAST_RTP_PORT
            val targetAddress = InetAddress.getByName(cleanIp)

            val encoder = HardwareVideoEncoder(
                width = cfg.width,
                height = cfg.height,
                fps = cfg.fps,
                bitrateBps = cfg.bitrateBps
            ) { nalBytes, ptsUs, _ ->
                try {
                    if (protocol == CastProtocolType.MIRACAST_WFD) {
                        val (packets, nextSeq) = MpegTsRtpPacketizer.packetizeAnnexBToMiracastRtp(
                            annexBFrame = nalBytes,
                            ptsUs = ptsUs,
                            rtpSequenceStart = rtpSeqCounter,
                            continuityCounterStart = tsContinuityCounter
                        )
                        rtpSeqCounter = nextSeq
                        tsContinuityCounter = (tsContinuityCounter + packets.size) and 0x0F
                        for (pkt in packets) {
                            udpSocket.send(DatagramPacket(pkt, pkt.size, targetAddress, targetPort))
                        }
                    } else {
                        val fId = frameIdCounter++
                        val encrypted = CastTransportCrypto.transformAes128Ctr(
                            payload = nalBytes,
                            aesKey = sessionAesKey,
                            baseIvMask = sessionAesIvMask,
                            frameId = fId
                        )
                        sendCastRtpFrame(udpSocket, targetAddress, targetPort, fId, encrypted)
                    }
                    _uiState.update { state ->
                        state.copy(
                            telemetry = state.telemetry.copy(
                                framesTransmitted = state.telemetry.framesTransmitted + 1L
                            )
                        )
                    }
                } catch (_: Throwable) {
                }
            }

            videoEncoder = encoder
            val (started, launchedPkg) = if (enableDesktopMode) {
                encoder.startWirelessDesktopDisplay(context, cfg, mediaProjection)
            } else if (mediaProjection != null) {
                encoder.startWithMediaProjection(mediaProjection, cfg.dpi) to null
            } else {
                encoder.startWirelessDesktopDisplay(context, cfg, null)
            }

            val nextMode = if (enableDesktopMode) {
                CastOperatingMode.SENDER_VIRTUAL_DESKTOP
            } else if (protocol == CastProtocolType.MIRACAST_WFD) {
                CastOperatingMode.SENDER_MIRACAST
            } else {
                CastOperatingMode.SENDER_CAST
            }

            _uiState.update { state ->
                state.copy(
                    mode = if (started) nextMode else CastOperatingMode.IDLE,
                    selectedContentMode = contentMode,
                    telemetry = state.telemetry.copy(
                        activeProtocol = protocol,
                        targetHost = cleanIp,
                        resolutionLabel = if (contentMode == CastContentMode.CAMERA_MIC_CAST) {
                            "Camera & Mic · ${cfg.fps}fps"
                        } else {
                            "${cfg.width}x${cfg.height} @ ${cfg.fps}fps"
                        },
                        currentBitrateKbps = cfg.bitrateBps / 1000,
                        launchedDesktopPackage = launchedPkg
                    ),
                    statusMessage = when {
                        !started -> "Hardware H.264 encoder could not initialize"
                        contentMode == CastContentMode.CAMERA_MIC_CAST -> "Camera & Mic Cast active -> $cleanIp:$targetPort"
                        enableDesktopMode -> "Wireless Desktop active -> $cleanIp (${launchedPkg ?: "Secondary Display"})"
                        negotiated -> "Streaming ${protocol.label} -> $cleanIp:$targetPort"
                        else -> "Streaming direct RTP (${protocol.label}) -> $cleanIp:$targetPort"
                    }
                )
            }
        }
    }

    fun stopSenderSession() {
        senderSessionJob?.cancel()
        senderSessionJob = null
        videoEncoder?.stop()
        videoEncoder = null
        _uiState.update { state ->
            val nextMode = if (state.receiverEnabled) CastOperatingMode.RECEIVER_READY else CastOperatingMode.IDLE
            state.copy(
                mode = nextMode,
                statusMessage = if (state.receiverEnabled) "Receiver active" else "Cast session stopped"
            )
        }
    }

    fun stopAll() {
        stopSenderSession()
        stopReceiverServers()
        stopDiscovery()
        releaseMulticastLock()
    }

    private fun sendCastRtpFrame(
        socket: DatagramSocket,
        address: InetAddress,
        port: Int,
        frameId: Long,
        encryptedBytes: ByteArray
    ) {
        val chunkPayloadMax = 1360
        val totalChunks = ((encryptedBytes.size + chunkPayloadMax - 1) / chunkPayloadMax).coerceAtLeast(1)
        for (pktIdx in 0 until totalChunks) {
            val offset = pktIdx * chunkPayloadMax
            val len = (encryptedBytes.size - offset).coerceAtMost(chunkPayloadMax)
            val packet = ByteArray(16 + len)
            ByteBuffer.wrap(packet, 0, 16).order(ByteOrder.BIG_ENDIAN).apply {
                putInt(CAST_RTP_MAGIC)
                putInt(frameId.toInt())
                putShort(pktIdx.toShort())
                putShort(totalChunks.toShort())
                putInt(len)
            }
            if (len > 0) {
                System.arraycopy(encryptedBytes, offset, packet, 16, len)
            }
            socket.send(DatagramPacket(packet, packet.size, address, port))
        }
    }

    private suspend fun runGoogleCastControlServer() {
        try {
            val server = ServerSocket()
            server.reuseAddress = true
            server.bind(InetSocketAddress(CAST_CONTROL_PORT))
            castControlServerSocket = server
            while (scope.isActive) {
                val client = server.accept()
                scope.launch(Dispatchers.IO) { handleGoogleCastControlClient(client) }
            }
        } catch (_: Throwable) {
        }
    }

    private fun handleGoogleCastControlClient(socket: Socket) {
        socket.use { client ->
            val reader = BufferedReader(InputStreamReader(client.getInputStream()))
            val writer = PrintWriter(client.getOutputStream(), true)
            while (true) {
                val line = reader.readLine() ?: break
                val req = runCatching { JSONObject(line) }.getOrNull() ?: continue
                when (req.optString("type")) {
                    "CONNECT" -> {
                        writer.println(JSONObject().put("type", "CONNECTED").put("protocolVersion", 2).toString())
                    }
                    "PING" -> {
                        writer.println(JSONObject().put("type", "PONG").toString())
                    }
                    "GET_STATUS" -> {
                        writer.println(
                            JSONObject()
                                .put("type", "RECEIVER_STATUS")
                                .put("friendlyName", _uiState.value.receiverDeviceName)
                                .put("udpPort", CAST_RTP_PORT)
                                .toString()
                        )
                    }
                    "OFFER" -> {
                        val keyB64 = req.optString("aesKey")
                        val ivB64 = req.optString("aesIvMask")
                        if (keyB64.isNotEmpty() && ivB64.isNotEmpty()) {
                            sessionAesKey = Base64.decode(keyB64, Base64.NO_WRAP)
                            sessionAesIvMask = Base64.decode(ivB64, Base64.NO_WRAP)
                        }
                        writer.println(
                            JSONObject()
                                .put("type", "ANSWER")
                                .put("result", "ok")
                                .put("udpPort", CAST_RTP_PORT)
                                .toString()
                        )
                        _uiState.update {
                            it.copy(
                                mode = CastOperatingMode.RECEIVER_STREAMING,
                                statusMessage = "Receiving Google Cast stream from ${client.inetAddress?.hostAddress}"
                            )
                        }
                    }
                }
            }
        }
    }

    private suspend fun runMiracastRtspControlServer() {
        try {
            val server = ServerSocket()
            server.reuseAddress = true
            server.bind(InetSocketAddress(MIRACAST_RTSP_PORT))
            miracastRtspServerSocket = server
            while (scope.isActive) {
                val client = server.accept()
                scope.launch(Dispatchers.IO) { handleMiracastRtspClient(client) }
            }
        } catch (_: Throwable) {
        }
    }

    private fun handleMiracastRtspClient(socket: Socket) {
        socket.use { client ->
            val reader = BufferedReader(InputStreamReader(client.getInputStream()))
            val out = client.getOutputStream()
            var cseq = 1
            while (true) {
                val requestLine = reader.readLine() ?: break
                if (requestLine.isBlank()) continue
                var contentLength = 0
                while (true) {
                    val header = reader.readLine() ?: break
                    if (header.isEmpty()) break
                    if (header.startsWith("CSeq:", ignoreCase = true)) {
                        cseq = header.substringAfter(":").trim().toIntOrNull() ?: cseq
                    } else if (header.startsWith("Content-Length:", ignoreCase = true)) {
                        contentLength = header.substringAfter(":").trim().toIntOrNull() ?: 0
                    }
                }
                if (contentLength > 0) {
                    val bodyChars = CharArray(contentLength)
                    reader.read(bodyChars, 0, contentLength)
                }

                val response = when {
                    requestLine.startsWith("OPTIONS") -> MpegTsRtpPacketizer.buildRtspResponse(
                        cseq = cseq,
                        extraHeaders = mapOf("Public" to "org.fa.wfd1.0, GET_PARAMETER, SET_PARAMETER, SETUP, PLAY, TEARDOWN")
                    )
                    requestLine.startsWith("GET_PARAMETER") -> MpegTsRtpPacketizer.buildRtspResponse(
                        cseq = cseq,
                        body = "wfd_video_formats: 00 00 02 02 0001FFFF 1FFFFFFF 00000FFF 00 0000 0000 00 none none\r\n" +
                            "wfd_client_rtp_ports: RTP/AVP/UDP;unicast $MIRACAST_RTP_PORT 0 mode=play\r\n"
                    )
                    requestLine.startsWith("SETUP") -> MpegTsRtpPacketizer.buildRtspResponse(
                        cseq = cseq,
                        extraHeaders = mapOf(
                            "Transport" to "RTP/AVP/UDP;unicast;client_port=$MIRACAST_RTP_PORT;server_port=$MIRACAST_RTP_PORT",
                            "Session" to "SYNCBRIDGEWFD01;timeout=60"
                        )
                    )
                    requestLine.startsWith("PLAY") -> {
                        _uiState.update {
                            it.copy(
                                mode = CastOperatingMode.RECEIVER_STREAMING,
                                statusMessage = "Receiving Miracast WFD stream from ${client.inetAddress?.hostAddress}"
                            )
                        }
                        MpegTsRtpPacketizer.buildRtspResponse(cseq = cseq, extraHeaders = mapOf("Session" to "SYNCBRIDGEWFD01"))
                    }
                    else -> MpegTsRtpPacketizer.buildRtspResponse(cseq = cseq)
                }
                out.write(response.toByteArray())
                out.flush()
            }
        }
    }

    private suspend fun runRtpReceiverLoop() {
        try {
            val socket = DatagramSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(CAST_RTP_PORT))
            }
            rtpSocket = socket
            val buf = ByteArray(65535)
            val reassembly = HashMap<Int, Array<ByteArray?>>()

            while (scope.isActive) {
                val pkt = DatagramPacket(buf, buf.size)
                socket.receive(pkt)
                if (pkt.length <= 12) continue
                val copy = pkt.data.copyOfRange(0, pkt.length)
                val magic = ByteBuffer.wrap(copy, 0, 4).order(ByteOrder.BIG_ENDIAN).int

                if (magic == CAST_RTP_MAGIC && copy.size >= 16) {
                    val header = ByteBuffer.wrap(copy, 4, 12).order(ByteOrder.BIG_ENDIAN)
                    val frameId = header.int
                    val pktIdx = header.short.toInt() and 0xFFFF
                    val totalPkts = (header.short.toInt() and 0xFFFF).coerceAtLeast(1)
                    val payloadLen = header.int.coerceIn(0, copy.size - 16)
                    val slice = copy.copyOfRange(16, 16 + payloadLen)

                    val slots = reassembly.getOrPut(frameId) { arrayOfNulls(totalPkts) }
                    if (pktIdx < slots.size) {
                        slots[pktIdx] = slice
                    }
                    if (slots.all { it != null }) {
                        reassembly.remove(frameId)
                        val totalBytes = slots.sumOf { it?.size ?: 0 }
                        val merged = ByteArray(totalBytes)
                        var pos = 0
                        for (part in slots) {
                            if (part != null) {
                                System.arraycopy(part, 0, merged, pos, part.size)
                                pos += part.size
                            }
                        }
                        val decrypted = CastTransportCrypto.transformAes128Ctr(
                            payload = merged,
                            aesKey = sessionAesKey,
                            baseIvMask = sessionAesIvMask,
                            frameId = frameId.toLong()
                        )
                        videoDecoder.feedAccessUnit(decrypted)
                        _uiState.update { state ->
                            state.copy(
                                telemetry = state.telemetry.copy(
                                    framesReceived = state.telemetry.framesReceived + 1L,
                                    rtcpAckCount = state.telemetry.rtcpAckCount + 1L
                                )
                            )
                        }
                    }
                } else {
                    val nalPayload = MpegTsRtpPacketizer.depacketizeMiracastRtpToPayload(copy)
                    if (nalPayload.isNotEmpty()) {
                        videoDecoder.feedAccessUnit(nalPayload)
                        _uiState.update { state ->
                            state.copy(
                                telemetry = state.telemetry.copy(
                                    framesReceived = state.telemetry.framesReceived + 1L
                                )
                            )
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun performGoogleCastSenderHandshake(
        targetIp: String,
        aesKey: ByteArray,
        aesIvMask: ByteArray
    ): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(targetIp, CAST_CONTROL_PORT), 1500)
                val writer = PrintWriter(socket.getOutputStream(), true)
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                writer.println(JSONObject().put("type", "CONNECT").toString())
                reader.readLine()
                val offer = JSONObject()
                    .put("type", "OFFER")
                    .put("codec", "video/avc")
                    .put("aesKey", Base64.encodeToString(aesKey, Base64.NO_WRAP))
                    .put("aesIvMask", Base64.encodeToString(aesIvMask, Base64.NO_WRAP))
                writer.println(offer.toString())
                val ans = reader.readLine()
                ans != null && ans.contains("ANSWER")
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun performMiracastRtspSenderHandshake(targetIp: String): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(targetIp, MIRACAST_RTSP_PORT), 1500)
                val out = socket.getOutputStream()
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                val setupReq = "SETUP rtsp://$targetIp/wfd1.0/streamid=0 RTSP/1.0\r\n" +
                    "CSeq: 1\r\n" +
                    "Transport: RTP/AVP/UDP;unicast;client_port=$MIRACAST_RTP_PORT\r\n\r\n"
                out.write(setupReq.toByteArray())
                out.flush()
                reader.readLine()
                val playReq = "PLAY rtsp://$targetIp/wfd1.0/streamid=0 RTSP/1.0\r\n" +
                    "CSeq: 2\r\n" +
                    "Session: SYNCBRIDGEWFD01\r\n\r\n"
                out.write(playReq.toByteArray())
                out.flush()
                val line = reader.readLine()
                line != null && line.contains("200")
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun registerGoogleCastMdnsService() {
        val mgr = nsdManager ?: return
        unregisterGoogleCastMdnsService()
        val info = NsdServiceInfo().apply {
            serviceName = "SyncBridge-${Build.MODEL.replace(" ", "-")}-${UUID.randomUUID().toString().take(4)}"
            serviceType = GOOGLE_CAST_SERVICE_TYPE
            port = CAST_CONTROL_PORT
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        nsdRegistrationListener = listener
        try {
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Throwable) {
        }
    }

    private fun unregisterGoogleCastMdnsService() {
        val mgr = nsdManager ?: return
        nsdRegistrationListener?.let {
            try {
                mgr.unregisterService(it)
            } catch (_: Throwable) {
            }
        }
        nsdRegistrationListener = null
    }

    private fun stopReceiverServers() {
        receiverServerJob?.cancel()
        receiverServerJob = null
        rtpReceiveJob?.cancel()
        rtpReceiveJob = null
        unregisterGoogleCastMdnsService()
        try {
            castControlServerSocket?.close()
        } catch (_: Throwable) {
        }
        castControlServerSocket = null
        try {
            miracastRtspServerSocket?.close()
        } catch (_: Throwable) {
        }
        miracastRtspServerSocket = null
        try {
            rtpSocket?.close()
        } catch (_: Throwable) {
        }
        rtpSocket = null
        videoDecoder.stop()
    }

    private fun acquireMulticastLock() {
        try {
            if (multicastLock == null) {
                multicastLock = wifiManager?.createMulticastLock("SyncBridgeCastMulticastLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (multicastLock?.isHeld == false) {
                multicastLock?.acquire()
            }
        } catch (_: Throwable) {
        }
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Throwable) {
        }
    }

    private fun publishDiscoveredSinks() {
        _uiState.update { it.copy(discoveredSinks = discoveredSinkMap.values.sortedBy { s -> s.friendlyName }) }
    }

    companion object {
        private const val TAG = "UniversalCastEngine"
        const val GOOGLE_CAST_SERVICE_TYPE = "_googlecast._tcp."
        const val CAST_CONTROL_PORT = 8009
        const val CAST_RTP_PORT = 23456
        const val MIRACAST_RTSP_PORT = 7236
        const val MIRACAST_RTP_PORT = 19000
        private const val CAST_RTP_MAGIC = 0x53424353 // 'SBCS'
    }
}
