package com.omni.syncbridge.desktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PointF
import android.media.FaceDetector
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

data class SmartWebcamCameraUiState(
    val isActive: Boolean = false,
    val useFrontCamera: Boolean = true,
    val faceDetected: Boolean = false,
    val zoom: Float = 1.0f,
    val panX: Float = 0.5f,
    val panY: Float = 0.5f,
    val statusMessage: String = "Off"
)

/**
 * Real CameraX + [android.media.FaceDetector] engine feeding detected faces into [SmartWebcamTracker]
 * and applying smooth optical/digital zoom directly to [Camera.getCameraControl].
 */
class SmartWebcamCameraEngine(
    private val context: Context
) {
    private val tracker = SmartWebcamTracker()
    private val analyzerExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SyncBridge-SmartWebcam-Analyzer").apply { isDaemon = true }
    }

    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null
    private var cachedFaceDetector: FaceDetector? = null
    private var cachedDetectorWidth: Int = 0
    private var cachedDetectorHeight: Int = 0

    @Volatile
    private var lastAnalyzedAtMs: Long = 0L

    private val _state = MutableStateFlow(SmartWebcamCameraUiState())
    val state: StateFlow<SmartWebcamCameraUiState> = _state.asStateFlow()

    fun start(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        useFrontCamera: Boolean = _state.value.useFrontCamera
    ) {
        val future = ProcessCameraProvider.getInstance(context.applicationContext)
        future.addListener({
            runCatching {
                val provider = future.get()
                cameraProvider = provider
                provider.unbindAll()

                val selector = if (useFrontCamera) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }

                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }

                val resolutionSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(320, 240),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()

                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { useCase ->
                        useCase.setAnalyzer(analyzerExecutor) { imageProxy ->
                            processFrame(imageProxy, useFrontCamera)
                        }
                    }

                val camera = provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                boundCamera = camera
                val initial = tracker.reset()
                applyHardwareZoom(camera, initial.zoom)
                _state.value = SmartWebcamCameraUiState(
                    isActive = true,
                    useFrontCamera = useFrontCamera,
                    faceDetected = false,
                    zoom = initial.zoom,
                    panX = initial.panX,
                    panY = initial.panY,
                    statusMessage = "Auto-framing active"
                )
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        isActive = false,
                        statusMessage = "Camera unavailable: ${err.message ?: "error"}"
                    )
                }
            }
        }, ContextCompat.getMainExecutor(context.applicationContext))
    }

    fun resetFraming() {
        val reset = tracker.reset()
        boundCamera?.let { applyHardwareZoom(it, reset.zoom) }
        _state.update {
            it.copy(
                zoom = reset.zoom,
                panX = reset.panX,
                panY = reset.panY,
                faceDetected = false
            )
        }
    }

    fun stop() {
        runCatching { cameraProvider?.unbindAll() }
        boundCamera = null
        cachedFaceDetector = null
        cachedDetectorWidth = 0
        cachedDetectorHeight = 0
        val reset = tracker.reset()
        _state.update {
            it.copy(
                isActive = false,
                faceDetected = false,
                zoom = reset.zoom,
                panX = reset.panX,
                panY = reset.panY,
                statusMessage = "Off"
            )
        }
    }

    fun release() {
        stop()
        runCatching { analyzerExecutor.shutdownNow() }
    }

    private fun processFrame(imageProxy: ImageProxy, mirrorX: Boolean) {
        try {
            val now = System.currentTimeMillis()
            if (now - lastAnalyzedAtMs < ANALYZE_INTERVAL_MS) return
            lastAnalyzedAtMs = now

            val bitmap = imageProxy.toBitmap()
            val rotated = rotateAndConvertToRgb565(
                source = bitmap,
                rotationDegrees = imageProxy.imageInfo.rotationDegrees,
                mirrorX = mirrorX
            )
            bitmap.recycle()

            val faceBox = detectPrimaryFace(rotated)
            rotated.recycle()

            val transform = tracker.update(faceBox)
            boundCamera?.let { applyHardwareZoom(it, transform.zoom) }
            _state.update {
                it.copy(
                    faceDetected = transform.faceDetected,
                    zoom = transform.zoom,
                    panX = transform.panX,
                    panY = transform.panY,
                    statusMessage = if (transform.faceDetected) "Face locked" else "Searching face"
                )
            }
        } catch (_: Throwable) {
            // Skip transient frame conversion failures
        } finally {
            imageProxy.close()
        }
    }

    private fun rotateAndConvertToRgb565(
        source: Bitmap,
        rotationDegrees: Int,
        mirrorX: Boolean
    ): Bitmap {
        val matrix = Matrix().apply {
            if (rotationDegrees != 0) postRotate(rotationDegrees.toFloat())
            if (mirrorX) postScale(-1f, 1f)
        }
        val transformed = if (rotationDegrees != 0 || mirrorX) {
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, false)
        } else {
            source
        }
        // FaceDetector requires even width and RGB_565 config
        val evenWidth = (transformed.width and 1.inv()).coerceAtLeast(2)
        val height = transformed.height.coerceAtLeast(2)
        val cropped = if (evenWidth != transformed.width) {
            Bitmap.createBitmap(transformed, 0, 0, evenWidth, height)
        } else {
            transformed
        }
        val rgb565 = cropped.copy(Bitmap.Config.RGB_565, false)
        if (cropped !== transformed) cropped.recycle()
        if (transformed !== source) transformed.recycle()
        return rgb565
    }

    private fun detectPrimaryFace(rgb565: Bitmap): SmartWebcamFaceBox? {
        val faces = arrayOfNulls<FaceDetector.Face>(2)
        val detector = if (cachedFaceDetector != null &&
            cachedDetectorWidth == rgb565.width &&
            cachedDetectorHeight == rgb565.height
        ) {
            cachedFaceDetector!!
        } else {
            FaceDetector(rgb565.width, rgb565.height, faces.size).also {
                cachedFaceDetector = it
                cachedDetectorWidth = rgb565.width
                cachedDetectorHeight = rgb565.height
            }
        }
        val found = detector.findFaces(rgb565, faces)
        if (found <= 0) return null
        val best = faces.filterNotNull().maxByOrNull { it.confidence() } ?: return null
        if (best.confidence() < 0.35f) return null
        val mid = PointF()
        best.getMidPoint(mid)
        val eyeDist = best.eyesDistance().coerceAtLeast(8f)
        val faceW = (eyeDist * 2.4f) / rgb565.width.toFloat()
        val faceH = (eyeDist * 2.8f) / rgb565.height.toFloat()
        return SmartWebcamFaceBox(
            centerX = (mid.x / rgb565.width.toFloat()).coerceIn(0f, 1f),
            centerY = (mid.y / rgb565.height.toFloat()).coerceIn(0f, 1f),
            widthNorm = faceW.coerceIn(0.08f, 1f),
            heightNorm = faceH.coerceIn(0.08f, 1f)
        )
    }

    private fun applyHardwareZoom(camera: Camera, targetZoom: Float) {
        val zoomState = camera.cameraInfo.zoomState.value ?: return
        val clamped = targetZoom.coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio)
        runCatching { camera.cameraControl.setZoomRatio(clamped) }
    }

    companion object {
        private const val ANALYZE_INTERVAL_MS = 110L
    }
}
