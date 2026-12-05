package com.omni.syncbridge

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom

typealias QrPairingManager = WifiDirectQrPairingManager

/**
 * Dedicated Wi-Fi Direct P2P QR Pairing Manager & Live Camera2 Viewfinder Scanner (< 400 lines):
 * - Bluetooth is Tap-to-Connect ONLY; Bluetooth MAC is completely excluded from the QR workflow.
 * - Opening `Show My QR` automatically calls `wifiP2pManager.createGroup()` + `requestGroupInfo()`
 *   to obtain the autonomous Wi-Fi Direct group `networkName (SSID)`, `passphrase`, and Group Owner IP
 *   (`192.168.49.1`), plus a random 16-char `sessionAuthToken`, encoding [ControlPacket.QrPairingPayload]
 *   into a sharp ZXing [ImageBitmap].
 * - Fixes the Blind Camera Bug by attaching both `previewSurface` (from a live [TextureView]) and
 *   `imageReader.surface` into `CameraDevice.createCaptureSession(listOf(previewSurface, imageReader.surface), ...)`.
 */
class WifiDirectQrPairingManager(context: Context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val wifiP2pManager = appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private val connectivityManager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var p2pChannel: WifiP2pManager.Channel? = null

    private val _isScanningCamera = MutableStateFlow(false)
    val isScanningCamera: StateFlow<Boolean> = _isScanningCamera.asStateFlow()

    private val _lastScanStatus = MutableStateFlow("Point camera at peer Wi-Fi Direct QR code")
    val lastScanStatus: StateFlow<String> = _lastScanStatus.asStateFlow()

    private val _activeGroupPayload = MutableStateFlow<ControlPacket.QrPairingPayload?>(null)
    val activeGroupPayload: StateFlow<ControlPacket.QrPairingPayload?> = _activeGroupPayload.asStateFlow()

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var activePreviewSurface: Surface? = null
    private var activePreviewTextureView: TextureView? = null
    private var activeScanCallback: ((ControlPacket.QrPairingPayload) -> Unit)? = null
    private var clientWifiDirectCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var localSessionAuthToken: String = generateSessionAuthToken()

    fun getOrCreateSessionAuthToken(): String {
        if (localSessionAuthToken.length < 16) localSessionAuthToken = generateSessionAuthToken()
        return localSessionAuthToken
    }

    @SuppressLint("MissingPermission")
    fun prepareWifiDirectGroupForQr(
        basePayload: ControlPacket.QrPairingPayload,
        onPayloadUpdated: (ControlPacket.QrPairingPayload) -> Unit = {}
    ) {
        val token = basePayload.sessionAuthToken.takeIf { it.length >= 16 } ?: getOrCreateSessionAuthToken()
        val initial = basePayload.copy(
            btMac = "",
            groupOwnerIp = basePayload.groupOwnerIp.ifBlank { DEFAULT_GROUP_OWNER_IP },
            controlPort = LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT,
            sessionAuthToken = token
        )
        _activeGroupPayload.value = initial
        onPayloadUpdated(initial)

        val manager = wifiP2pManager ?: return
        val channel = p2pChannel ?: runCatching {
            manager.initialize(appContext, Looper.getMainLooper(), null)
        }.getOrNull()?.also { p2pChannel = it } ?: return

        val queryGroupInfo: () -> Unit = {
            runCatching {
                manager.requestGroupInfo(channel) { group: WifiP2pGroup? ->
                    if (group != null && !group.networkName.isNullOrBlank()) {
                        val updated = initial.copy(
                            btMac = "",
                            wifiDirectSsid = group.networkName.orEmpty(),
                            wifiDirectPassphrase = group.passphrase.orEmpty(),
                            groupOwnerIp = DEFAULT_GROUP_OWNER_IP,
                            controlPort = LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT,
                            sessionAuthToken = token
                        )
                        _activeGroupPayload.value = updated
                        onPayloadUpdated(updated)
                    }
                }
            }
        }

        runCatching {
            manager.requestGroupInfo(channel) { existingGroup ->
                if (existingGroup != null && !existingGroup.networkName.isNullOrBlank()) {
                    queryGroupInfo()
                } else {
                    createGroupWith5GhzFallback(manager, channel, queryGroupInfo)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun joinScannedWifiDirectGroup(
        payload: ControlPacket.QrPairingPayload,
        onGroupJoined: (groupOwnerIp: String, controlPort: Int) -> Unit
    ) {
        val targetIp = payload.groupOwnerIp.ifBlank { DEFAULT_GROUP_OWNER_IP }
        val targetPort = if (payload.controlPort > 0) payload.controlPort else LanDiscoveryAndTcpTransport.TCP_CONTROL_PORT
        val ssid = payload.wifiDirectSsid.trim()
        val passphrase = payload.wifiDirectPassphrase.trim()

        if (ssid.isBlank() || passphrase.length < 8) {
            onGroupJoined(targetIp, targetPort)
            return
        }

        val cm = connectivityManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && cm != null) {
            releaseClientWifiDirectCallback()
            val specifier = WifiNetworkSpecifier.Builder().setSsid(ssid).setWpa2Passphrase(passphrase).build()
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifier)
                .build()

            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    runCatching { cm.bindProcessToNetwork(network) }
                    mainHandler.post { onGroupJoined(targetIp, targetPort) }
                }
                override fun onLost(network: Network) {
                    runCatching { cm.bindProcessToNetwork(null) }
                }
                override fun onUnavailable() {
                    runCatching { cm.bindProcessToNetwork(null) }
                    joinViaWifiP2pConfigFallback(ssid, passphrase, targetIp, targetPort, onGroupJoined)
                }
            }
            clientWifiDirectCallback = callback
            runCatching {
                cm.requestNetwork(request, callback, 12_000)
            }.onFailure {
                joinViaWifiP2pConfigFallback(ssid, passphrase, targetIp, targetPort, onGroupJoined)
            }
        } else {
            joinViaWifiP2pConfigFallback(ssid, passphrase, targetIp, targetPort, onGroupJoined)
        }
    }

    @SuppressLint("MissingPermission")
    private fun joinViaWifiP2pConfigFallback(
        ssid: String,
        passphrase: String,
        targetIp: String,
        targetPort: Int,
        onGroupJoined: (String, Int) -> Unit
    ) {
        val manager = wifiP2pManager
        val channel = p2pChannel ?: manager?.initialize(appContext, Looper.getMainLooper(), null)?.also { p2pChannel = it }
        if (manager != null && channel != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val config5G = runCatching {
                WifiP2pConfig.Builder()
                    .setNetworkName(ssid)
                    .setPassphrase(passphrase)
                    .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ)
                    .build()
            }.getOrNull()
            if (config5G != null) {
                manager.connect(channel, config5G, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() { mainHandler.postDelayed({ onGroupJoined(targetIp, targetPort) }, 600L) }
                    override fun onFailure(reason: Int) {
                        Log.d("WifiDirectQrPairing", "connect 5GHz failed ($reason) — retrying with GROUP_OWNER_BAND_AUTO")
                        val configAuto = runCatching {
                            WifiP2pConfig.Builder()
                                .setNetworkName(ssid)
                                .setPassphrase(passphrase)
                                .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_AUTO)
                                .build()
                        }.getOrNull()
                        if (configAuto != null) {
                            manager.connect(channel, configAuto, object : WifiP2pManager.ActionListener {
                                override fun onSuccess() { mainHandler.postDelayed({ onGroupJoined(targetIp, targetPort) }, 600L) }
                                override fun onFailure(rAuto: Int) { mainHandler.post { onGroupJoined(targetIp, targetPort) } }
                            })
                        } else {
                            mainHandler.post { onGroupJoined(targetIp, targetPort) }
                        }
                    }
                })
                return
            }
        } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            runCatching {
                val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
                if (wm != null) {
                    @Suppress("DEPRECATION")
                    val wifiConfig = android.net.wifi.WifiConfiguration().apply {
                        SSID = "\"$ssid\""
                        preSharedKey = "\"$passphrase\""
                    }
                    @Suppress("DEPRECATION")
                    val netId = wm.addNetwork(wifiConfig)
                    if (netId != -1) {
                        @Suppress("DEPRECATION")
                        wm.disconnect()
                        @Suppress("DEPRECATION")
                        wm.enableNetwork(netId, true)
                        @Suppress("DEPRECATION")
                        wm.reconnect()
                    }
                }
            }
        }
        mainHandler.post { onGroupJoined(targetIp, targetPort) }
    }

    @SuppressLint("MissingPermission")
    private fun createGroupWith5GhzFallback(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
        onComplete: () -> Unit
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val config5G = runCatching {
                WifiP2pConfig.Builder()
                    .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ)
                    .build()
            }.getOrNull()

            if (config5G != null) {
                manager.createGroup(channel, config5G, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        mainHandler.postDelayed({ onComplete() }, 350L)
                    }

                    override fun onFailure(reason: Int) {
                        Log.d("WifiDirectQrPairing", "createGroup 5GHz failed ($reason) — retrying with GROUP_OWNER_BAND_AUTO")
                        val configAuto = runCatching {
                            WifiP2pConfig.Builder()
                                .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_AUTO)
                                .build()
                        }.getOrNull()

                        if (configAuto != null) {
                            manager.createGroup(channel, configAuto, object : WifiP2pManager.ActionListener {
                                override fun onSuccess() { mainHandler.postDelayed({ onComplete() }, 350L) }
                                override fun onFailure(rAuto: Int) {
                                    manager.createGroup(channel, object : WifiP2pManager.ActionListener {
                                        override fun onSuccess() { mainHandler.postDelayed({ onComplete() }, 350L) }
                                        override fun onFailure(rLegacy: Int) { onComplete() }
                                    })
                                }
                            })
                        } else {
                            manager.createGroup(channel, object : WifiP2pManager.ActionListener {
                                override fun onSuccess() { mainHandler.postDelayed({ onComplete() }, 350L) }
                                override fun onFailure(rLegacy: Int) { onComplete() }
                            })
                        }
                    }
                })
                return
            }
        }

        manager.createGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { mainHandler.postDelayed({ onComplete() }, 350L) }
            override fun onFailure(reason: Int) { onComplete() }
        })
    }

    private var negotiatedCaptureWidth: Int = 1280
    private var negotiatedCaptureHeight: Int = 720
    private var sensorOrientationDegrees: Int = 90

    @SuppressLint("MissingPermission")
    fun startCameraQrScanner(
        previewTextureView: TextureView? = activePreviewTextureView,
        onPayloadScanned: (ControlPacket.QrPairingPayload) -> Unit
    ): Boolean {
        activeScanCallback = onPayloadScanned
        if (previewTextureView != null) activePreviewTextureView = previewTextureView
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            _lastScanStatus.value = "Camera permission required to scan QR code"
            _isScanningCamera.value = false
            return false
        }

        val textureView = activePreviewTextureView
        if (textureView == null || !textureView.isAvailable) {
            _isScanningCamera.value = true
            _lastScanStatus.value = "Initializing live camera preview..."
            if (textureView != null) {
                textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                        applyCenterCropTransform(textureView, width, height)
                        openCameraWithPreview(textureView, onPayloadScanned)
                    }
                    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                        applyCenterCropTransform(textureView, width, height)
                    }
                    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                }
            }
            return true
        }
        applyCenterCropTransform(textureView, textureView.width, textureView.height)
        return openCameraWithPreview(textureView, onPayloadScanned)
    }

    private fun applyCenterCropTransform(textureView: TextureView, viewWidth: Int, viewHeight: Int) {
        if (viewWidth <= 0 || viewHeight <= 0) return
        mainHandler.post {
            runCatching {
                val matrix = android.graphics.Matrix()
                val centerX = viewWidth / 2f
                val centerY = viewHeight / 2f
                val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
                @Suppress("DEPRECATION")
                val displayRotation = wm?.defaultDisplay?.rotation ?: Surface.ROTATION_0
                val displayDeg = when (displayRotation) {
                    Surface.ROTATION_90 -> 90
                    Surface.ROTATION_180 -> 180
                    Surface.ROTATION_270 -> 270
                    else -> 0
                }
                // Effective rotation between camera buffer and current display orientation
                val relRotation = (sensorOrientationDegrees - displayDeg + 360) % 360
                val bufferRotatedPortrait = relRotation == 90 || relRotation == 270
                val effectiveW = if (bufferRotatedPortrait) negotiatedCaptureHeight.toFloat() else negotiatedCaptureWidth.toFloat()
                val effectiveH = if (bufferRotatedPortrait) negotiatedCaptureWidth.toFloat() else negotiatedCaptureHeight.toFloat()
                val bufferAspect = (effectiveW / effectiveH.coerceAtLeast(1f)).coerceAtLeast(0.1f)
                val viewAspect = viewWidth.toFloat() / viewHeight.toFloat()
                val scaleX: Float
                val scaleY: Float
                if (viewAspect > bufferAspect) {
                    scaleX = 1f
                    scaleY = viewAspect / bufferAspect
                } else {
                    scaleX = bufferAspect / viewAspect
                    scaleY = 1f
                }
                matrix.setScale(scaleX, scaleY, centerX, centerY)
                textureView.setTransform(matrix)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCameraWithPreview(
        textureView: TextureView?,
        onPayloadScanned: (ControlPacket.QrPairingPayload) -> Unit
    ): Boolean {
        stopCameraResourcesOnly()
        val cameraManager = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
        val cameraId = runCatching {
            cameraManager.cameraIdList.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: cameraManager.cameraIdList.firstOrNull()
        }.getOrNull() ?: return false

        val characteristics = runCatching { cameraManager.getCameraCharacteristics(cameraId) }.getOrNull()
        sensorOrientationDegrees = characteristics?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val streamMap = characteristics?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val supportedYuvSizes = streamMap?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
        val bestSize = supportedYuvSizes
            .filter { it.width in 640..1920 && it.height in 480..1080 }
            .minByOrNull { kotlin.math.abs(it.width - 1280) + kotlin.math.abs(it.height - 720) }
            ?: supportedYuvSizes.firstOrNull { it.width >= 640 && it.height >= 480 }
            ?: supportedYuvSizes.firstOrNull()
        negotiatedCaptureWidth = bestSize?.width ?: 1280
        negotiatedCaptureHeight = bestSize?.height ?: 720

        val thread = HandlerThread("WifiDirectQrCamThread").apply { start() }
        val handler = Handler(thread.looper)
        cameraThread = thread
        cameraHandler = handler

        val reader = ImageReader.newInstance(
            negotiatedCaptureWidth,
            negotiatedCaptureHeight,
            ImageFormat.YUV_420_888,
            2
        )
        imageReader = reader
        reader.setOnImageAvailableListener({ ir ->
            val image = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                val plane = image.planes.firstOrNull() ?: return@setOnImageAvailableListener
                val buf = plane.buffer
                val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                val decoded = decodeQrPayloadFromLuminance(bytes, image.width, image.height, plane.rowStride)
                if (decoded != null) {
                    _lastScanStatus.value = "Scanned QR: ${decoded.deviceName}"
                    stopCameraQrScanner()
                    mainHandler.post { onPayloadScanned(decoded) }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { image.close() }
            }
        }, handler)

        return runCatching {
            _isScanningCamera.value = true
            _lastScanStatus.value = "Point camera at SyncBridge QR code..."
            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) { cameraDevice = camera; startCaptureSession(camera, textureView, reader, handler) }
                override fun onDisconnected(camera: CameraDevice) { runCatching { camera.close() }; stopCameraQrScanner() }
                override fun onError(camera: CameraDevice, error: Int) { runCatching { camera.close() }; _lastScanStatus.value = "Camera error ($error)"; stopCameraQrScanner() }
            }, handler)
            true
        }.getOrElse { e ->
            Log.w(TAG, "Unable to open camera for QR scan: ${e.message}")
            stopCameraQrScanner()
            false
        }
    }

    private fun startCaptureSession(
        camera: CameraDevice,
        textureView: TextureView?,
        reader: ImageReader,
        handler: Handler
    ) {
        runCatching {
            val targets = mutableListOf<Surface>(reader.surface)
            val surfaceTexture = textureView?.surfaceTexture
            if (surfaceTexture != null && textureView != null) {
                surfaceTexture.setDefaultBufferSize(negotiatedCaptureWidth, negotiatedCaptureHeight)
                applyCenterCropTransform(textureView, textureView.width, textureView.height)
                val previewSurface = Surface(surfaceTexture)
                activePreviewSurface = previewSurface
                targets.add(0, previewSurface)
            }
            val reqBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                targets.forEach { addTarget(it) }
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }
            @Suppress("DEPRECATION")
            camera.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) { captureSession = session; runCatching { session.setRepeatingRequest(reqBuilder.build(), null, handler) } }
                override fun onConfigureFailed(session: CameraCaptureSession) { _lastScanStatus.value = "Camera preview configuration failed" }
            }, handler)
        }
    }

    fun bindPreviewTextureView(textureView: TextureView) {
        if (activePreviewTextureView === textureView && cameraDevice != null) return
        activePreviewTextureView = textureView
        val cb = activeScanCallback
        if (_isScanningCamera.value && cb != null) startCameraQrScanner(textureView, cb)
    }

    fun stopCameraQrScanner() {
        stopCameraResourcesOnly()
        _isScanningCamera.value = false
    }

    private fun stopCameraResourcesOnly() {
        runCatching { captureSession?.close() }; captureSession = null
        runCatching { cameraDevice?.close() }; cameraDevice = null
        runCatching { imageReader?.close() }; imageReader = null
        runCatching { activePreviewSurface?.release() }; activePreviewSurface = null
        runCatching { cameraThread?.quitSafely() }; cameraThread = null; cameraHandler = null
    }

    fun releaseClientWifiDirectCallback() {
        val cb = clientWifiDirectCallback
        if (cb != null) {
            runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
            clientWifiDirectCallback = null
        }
        runCatching { connectivityManager?.bindProcessToNetwork(null) }
    }

    fun cleanup() {
        stopCameraQrScanner()
        releaseClientWifiDirectCallback()
    }

    companion object {
        private const val TAG = "WifiDirectQrPairing"
        const val DEFAULT_GROUP_OWNER_IP = "192.168.49.1"
        private const val TOKEN_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
        private val secureRandom = SecureRandom()

        fun generateSessionAuthToken(length: Int = 16): String = buildString(length) {
            repeat(length) { append(TOKEN_ALPHABET[secureRandom.nextInt(TOKEN_ALPHABET.length)]) }
        }

        fun generateQrBitmap(payload: ControlPacket.QrPairingPayload, sizePx: Int = 512): Bitmap {
            val normalizedPayload = if (payload.qrTransportMode == QrTransportMode.BLUETOOTH) {
                payload
            } else {
                payload.copy(btMac = "")
            }
            val jsonPayload = PacketCodec.encodePacket(normalizedPayload)
            val hints = mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 1)
            val matrix = QRCodeWriter().encode(jsonPayload, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val pixels = IntArray(sizePx * sizePx)
            for (y in 0 until sizePx) {
                val offset = y * sizePx
                for (x in 0 until sizePx) pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
            return Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply { setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx) }
        }

        fun generateQrImageBitmap(payload: ControlPacket.QrPairingPayload, sizePx: Int = 512): ImageBitmap =
            generateQrBitmap(payload, sizePx).asImageBitmap()

        fun decodeQrPayloadFromBitmap(bitmap: Bitmap): ControlPacket.QrPairingPayload? {
            val (w, h) = bitmap.width to bitmap.height
            val pixels = IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h) }
            val bin = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, pixels)))
            val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.CHARACTER_SET to "UTF-8", DecodeHintType.TRY_HARDER to true)
            return runCatching { parseDecodedQrString(MultiFormatReader().decode(bin, hints).text) }.getOrNull()
        }

        fun decodeQrPayloadFromLuminance(yBytes: ByteArray, width: Int, height: Int, rowStride: Int = width): ControlPacket.QrPairingPayload? {
            val effectiveStride = rowStride.coerceAtLeast(width)
            val minRequiredSize = (height - 1) * effectiveStride + width
            if (width <= 0 || height <= 0 || yBytes.size < minRequiredSize) return null
            val packed = if (effectiveStride == width && yBytes.size >= width * height) {
                yBytes
            } else {
                ByteArray(width * height).also { out ->
                    for (row in 0 until height) {
                        System.arraycopy(yBytes, row * effectiveStride, out, row * width, width)
                    }
                }
            }
            val hints = mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.CHARACTER_SET to "UTF-8",
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.ALSO_INVERTED to true
            )
            val reader = MultiFormatReader()
            val direct = runCatching {
                val bin = BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(packed, width, height, 0, 0, width, height, false)))
                parseDecodedQrString(reader.decode(bin, hints).text)
            }.getOrNull()
            if (direct != null) return direct

            // Fallback: 90-degree clockwise rotation for portrait camera orientation
            return runCatching {
                val rotated = ByteArray(width * height)
                for (y in 0 until height) {
                    val rowOffset = y * width
                    for (x in 0 until width) {
                        rotated[x * height + (height - 1 - y)] = packed[rowOffset + x]
                    }
                }
                val rotatedBin = BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(rotated, height, width, 0, 0, height, width, false)))
                parseDecodedQrString(reader.decode(rotatedBin, hints).text)
            }.getOrNull()
        }

        fun parseDecodedQrString(rawText: String): ControlPacket.QrPairingPayload? {
            val trimmed = rawText.trim()
            if (trimmed.isEmpty()) return null
            val decoded = runCatching { PacketCodec.decodePacket(trimmed) as? ControlPacket.QrPairingPayload }.getOrNull()
                ?: runCatching { PacketCodec.json.decodeFromString<ControlPacket.QrPairingPayload>(trimmed) }.getOrNull()
                ?: return null
            return if (decoded.qrTransportMode == QrTransportMode.BLUETOOTH) {
                decoded
            } else {
                decoded.copy(btMac = "")
            }
        }
    }
}
