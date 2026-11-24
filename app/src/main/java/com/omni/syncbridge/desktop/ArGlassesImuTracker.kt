package com.omni.syncbridge.desktop

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class ImuQuaternion(
    val w: Float = 1f,
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f
) {
    fun normalized(): ImuQuaternion {
        val norm = sqrt(w * w + x * x + y * y + z * z)
        if (norm < 1e-6f) return ImuQuaternion()
        val inv = 1f / norm
        return ImuQuaternion(w * inv, x * inv, y * inv, z * inv)
    }

    fun conjugate(): ImuQuaternion = ImuQuaternion(w, -x, -y, -z)

    operator fun times(o: ImuQuaternion): ImuQuaternion = ImuQuaternion(
        w = w * o.w - x * o.x - y * o.y - z * o.z,
        x = w * o.x + x * o.w + y * o.z - z * o.y,
        y = w * o.y - x * o.z + y * o.w + z * o.x,
        z = w * o.z + x * o.y - y * o.x + z * o.w
    )

    fun toEulerDegrees(): Triple<Float, Float, Float> {
        val sinrCosp = 2f * (w * x + y * z)
        val cosrCosp = 1f - 2f * (x * x + y * y)
        val roll = atan2(sinrCosp, cosrCosp)

        val sinp = (2f * (w * y - z * x)).coerceIn(-1f, 1f)
        val pitch = asin(sinp)

        val sinyCosp = 2f * (w * z + x * y)
        val cosyCosp = 1f - 2f * (y * y + z * z)
        val yaw = atan2(sinyCosp, cosyCosp)

        val radToDeg = 57.29578f
        return Triple(yaw * radToDeg, pitch * radToDeg, roll * radToDeg)
    }

    /**
     * Computes the OpenGL column-major 4x4 camera view matrix `R(q)^-1 * T(0, 0, -distanceMeters)`
     * using the inverse orientation quaternion (`conjugate()`).
     */
    fun toColumnMajorViewMatrix(distanceMeters: Float = 0f): FloatArray {
        val q = conjugate().normalized()
        val xx = q.x * q.x
        val yy = q.y * q.y
        val zz = q.z * q.z
        val xy = q.x * q.y
        val xz = q.x * q.z
        val yz = q.y * q.z
        val wx = q.w * q.x
        val wy = q.w * q.y
        val wz = q.w * q.z

        return floatArrayOf(
            1f - 2f * (yy + zz), 2f * (xy + wz), 2f * (xz - wy), 0f,
            2f * (xy - wz), 1f - 2f * (xx + zz), 2f * (yz + wx), 0f,
            2f * (xz + wy), 2f * (yz - wx), 1f - 2f * (xx + yy), 0f,
            0f, 0f, -distanceMeters, 1f
        )
    }
}

/**
 * Pure-Kotlin 250Hz 3DoF Quaternion complementary IMU filter for USB-C AR Smart Glasses.
 * Guards near-zero angular norms (`< 1e-6f`), applies 0.015f gravity tilt SLERP when stationary,
 * and supports instant Recenter tare orientation.
 */
class ImuQuaternionFilter(
    private val gravityCorrectionGain: Float = 0.015f
) {
    private var orientation = ImuQuaternion()
    private var tareInverse = ImuQuaternion()

    fun reset() {
        orientation = ImuQuaternion()
        tareInverse = ImuQuaternion()
    }

    fun recenter() {
        tareInverse = orientation.conjugate().normalized()
    }

    fun update(
        gxRadPerSec: Float,
        gyRadPerSec: Float,
        gzRadPerSec: Float,
        axG: Float,
        ayG: Float,
        azG: Float,
        dtSeconds: Float
    ): ImuQuaternion {
        val dt = dtSeconds.coerceIn(0.0005f, 0.05f)
        val omegaNorm = sqrt(gxRadPerSec * gxRadPerSec + gyRadPerSec * gyRadPerSec + gzRadPerSec * gzRadPerSec)
        if (omegaNorm > 1e-6f) {
            val halfAngle = 0.5f * omegaNorm * dt
            val sinHalf = sin(halfAngle) / omegaNorm
            val dq = ImuQuaternion(
                w = cos(halfAngle),
                x = gxRadPerSec * sinHalf,
                y = gyRadPerSec * sinHalf,
                z = gzRadPerSec * sinHalf
            )
            orientation = (orientation * dq).normalized()
        }

        val accNorm = sqrt(axG * axG + ayG * ayG + azG * azG)
        if (accNorm in 0.85f..1.15f || accNorm in 8.5f..11.2f) {
            val invAcc = 1f / accNorm
            val nx = axG * invAcc
            val ny = ayG * invAcc
            val nz = azG * invAcc
            val targetPitch = asin((-nx).coerceIn(-1f, 1f))
            val targetRoll = atan2(ny, nz)
            val (_, currentPitchDeg, currentRollDeg) = orientation.toEulerDegrees()
            val degToRad = 0.017453292f
            val pitchErr = targetPitch - currentPitchDeg * degToRad
            val rollErr = targetRoll - currentRollDeg * degToRad
            val corr = ImuQuaternion(
                w = 1f,
                x = 0.5f * rollErr * gravityCorrectionGain,
                y = 0.5f * pitchErr * gravityCorrectionGain,
                z = 0f
            ).normalized()
            orientation = (orientation * corr).normalized()
        }

        return getTaredOrientation()
    }

    fun getTaredOrientation(): ImuQuaternion = (tareInverse * orientation).normalized()
}

data class ImuSixAxisSample(
    val gxRadPerSec: Float,
    val gyRadPerSec: Float,
    val gzRadPerSec: Float,
    val axG: Float,
    val ayG: Float,
    val azG: Float
)

data class ArGlassesUiState(
    val isHardwareDetected: Boolean = false,
    val hasUsbPermission: Boolean = false,
    val vendorName: String = "No AR Glasses Connected",
    val isTracking: Boolean = false,
    val yawDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
    val viewMatrix: List<Float> = IDENTITY_MATRIX_4X4,
    val sampleCount: Long = 0L,
    val statusMessage: String = "Plug in Viture (0x35CA) or XREAL (0x3318) USB-C glasses"
) {
    companion object {
        val IDENTITY_MATRIX_4X4: List<Float> = listOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f
        )
    }
}

/**
 * USB HID 3DoF IMU tracker for Viture (`0x35CA`) and XREAL (`0x3318`) smart glasses.
 * Manages runtime Android USB permission requests, attach/detach receivers, 250Hz interrupt HID reads,
 * and 4x4 spatial view matrix publication.
 */
class ArGlassesImuTracker(
    private val context: Context
) {
    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as? UsbManager
    private val filter = ImuQuaternionFilter()
    private val running = AtomicBoolean(false)

    private var connection: UsbDeviceConnection? = null
    private var hidInterface: UsbInterface? = null
    private var readThread: Thread? = null
    private var permissionReceiverRegistered = false
    private var usbEventsReceiverRegistered = false

    private val _state = MutableStateFlow(ArGlassesUiState())
    val state: StateFlow<ArGlassesUiState> = _state.asStateFlow()

    private val usbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != ACTION_USB_PERMISSION) return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            val device: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
            if (granted && device != null) {
                _state.update {
                    it.copy(
                        isHardwareDetected = true,
                        hasUsbPermission = true,
                        statusMessage = "USB permission granted"
                    )
                }
                startTracking()
            } else {
                _state.update {
                    it.copy(
                        hasUsbPermission = false,
                        statusMessage = "USB permission denied"
                    )
                }
            }
        }
    }

    private val usbDeviceEventsReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> scanAttachedGlasses()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val detached: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    }
                    if (detached == null || detached.vendorId == VENDOR_VITURE || detached.vendorId == VENDOR_XREAL) {
                        stopTracking()
                        scanAttachedGlasses()
                    }
                }
            }
        }
    }

    fun startMonitoring() {
        if (!permissionReceiverRegistered) {
            runCatching {
                val filter = IntentFilter(ACTION_USB_PERMISSION)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appContext.registerReceiver(usbPermissionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    appContext.registerReceiver(usbPermissionReceiver, filter)
                }
                permissionReceiverRegistered = true
            }
        }
        if (!usbEventsReceiverRegistered) {
            runCatching {
                val filter = IntentFilter().apply {
                    addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                    addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appContext.registerReceiver(usbDeviceEventsReceiver, filter, Context.RECEIVER_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    appContext.registerReceiver(usbDeviceEventsReceiver, filter)
                }
                usbEventsReceiverRegistered = true
            }
        }
    }

    fun stopMonitoring() {
        stopTracking()
        if (permissionReceiverRegistered) {
            runCatching { appContext.unregisterReceiver(usbPermissionReceiver) }
            permissionReceiverRegistered = false
        }
        if (usbEventsReceiverRegistered) {
            runCatching { appContext.unregisterReceiver(usbDeviceEventsReceiver) }
            usbEventsReceiverRegistered = false
        }
    }

    fun scanAttachedGlasses(): UsbDevice? {
        startMonitoring()
        val devices = runCatching { usbManager?.deviceList?.values?.toList().orEmpty() }.getOrDefault(emptyList())
        val match = devices.firstOrNull { it.vendorId == VENDOR_VITURE || it.vendorId == VENDOR_XREAL }
        val permitted = match != null && runCatching { usbManager?.hasPermission(match) == true }.getOrDefault(false)
        val label = when (match?.vendorId) {
            VENDOR_VITURE -> "Viture AR Glasses (${match.productName ?: "USB HID"})"
            VENDOR_XREAL -> "XREAL AR Glasses (${match.productName ?: "USB HID"})"
            else -> "No AR Glasses Connected"
        }
        _state.update {
            it.copy(
                isHardwareDetected = match != null,
                hasUsbPermission = permitted,
                vendorName = label,
                statusMessage = when {
                    match == null -> "Plug in Viture or XREAL USB-C glasses"
                    permitted -> "Detected $label (USB Ready)"
                    else -> "Detected $label (Tap Track to grant USB access)"
                }
            )
        }
        return match
    }

    fun requestUsbPermission(): Boolean {
        startMonitoring()
        val device = scanAttachedGlasses() ?: return false
        val mgr = usbManager ?: return false
        if (mgr.hasPermission(device)) return true
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val permIntent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
        val pendingIntent = PendingIntent.getBroadcast(appContext, 0, permIntent, flags)
        return runCatching {
            mgr.requestPermission(device, pendingIntent)
            _state.update { it.copy(statusMessage = "Requesting USB permission...") }
            true
        }.getOrDefault(false)
    }

    fun startTracking(): Boolean {
        val device = scanAttachedGlasses() ?: return false
        val mgr = usbManager ?: return false
        if (!mgr.hasPermission(device)) {
            requestUsbPermission()
            return false
        }
        stopTracking()

        var targetIf: UsbInterface? = null
        var inEndpoint: UsbEndpoint? = null
        for (i in 0 until device.interfaceCount) {
            val usbIf = device.getInterface(i)
            if (usbIf.interfaceClass == UsbConstants.USB_CLASS_HID) {
                for (e in 0 until usbIf.endpointCount) {
                    val ep = usbIf.getEndpoint(e)
                    if (ep.direction == UsbConstants.USB_DIR_IN && ep.type == UsbConstants.USB_ENDPOINT_XFER_INT) {
                        targetIf = usbIf
                        inEndpoint = ep
                        break
                    }
                }
            }
            if (inEndpoint != null) break
        }
        if (targetIf == null || inEndpoint == null) {
            _state.update { it.copy(statusMessage = "No HID interrupt IMU endpoint found") }
            return false
        }

        val conn = mgr.openDevice(device) ?: return false
        if (!conn.claimInterface(targetIf, true)) {
            conn.close()
            return false
        }
        connection = conn
        hidInterface = targetIf
        filter.reset()
        running.set(true)

        _state.update {
            it.copy(
                isTracking = true,
                hasUsbPermission = true,
                statusMessage = "Tracking 3DoF @ 250Hz"
            )
        }
        val endpoint = inEndpoint
        val vendorId = device.vendorId
        readThread = Thread({
            val packet = ByteArray(64)
            var lastNs = System.nanoTime()
            while (running.get()) {
                val len = conn.bulkTransfer(endpoint, packet, packet.size, 25)
                val sample = decodeHidImuSample(vendorId, packet, len) ?: continue
                val nowNs = System.nanoTime()
                val dt = ((nowNs - lastNs) / 1_000_000_000.0f).coerceIn(0.001f, 0.05f)
                lastNs = nowNs
                val q = filter.update(
                    sample.gxRadPerSec,
                    sample.gyRadPerSec,
                    sample.gzRadPerSec,
                    sample.axG,
                    sample.ayG,
                    sample.azG,
                    dt
                )
                val (yaw, pitch, roll) = q.toEulerDegrees()
                val matrix = q.toColumnMajorViewMatrix(DEFAULT_SPATIAL_ANCHOR_DISTANCE_M).toList()
                _state.update {
                    it.copy(
                        yawDeg = yaw,
                        pitchDeg = pitch,
                        rollDeg = roll,
                        viewMatrix = matrix,
                        sampleCount = it.sampleCount + 1L
                    )
                }
            }
        }, "SyncBridge-AR-IMU").apply {
            isDaemon = true
            start()
        }
        return true
    }

    fun recenter() {
        filter.recenter()
        val tared = filter.getTaredOrientation()
        val (yaw, pitch, roll) = tared.toEulerDegrees()
        _state.update {
            it.copy(
                yawDeg = yaw,
                pitchDeg = pitch,
                rollDeg = roll,
                viewMatrix = tared.toColumnMajorViewMatrix(DEFAULT_SPATIAL_ANCHOR_DISTANCE_M).toList()
            )
        }
    }

    fun stopTracking() {
        running.set(false)
        runCatching { readThread?.join(200L) }
        readThread = null
        runCatching { hidInterface?.let { connection?.releaseInterface(it) } }
        runCatching { connection?.close() }
        hidInterface = null
        connection = null
        _state.update { it.copy(isTracking = false) }
    }

    companion object {
        const val VENDOR_VITURE = 0x35CA
        const val VENDOR_XREAL = 0x3318
        const val DEFAULT_SPATIAL_ANCHOR_DISTANCE_M = 1.5f
        const val ACTION_USB_PERMISSION = "com.omni.syncbridge.USB_AR_GLASSES_PERMISSION"

        /**
         * Parses 6-axis IEEE-754 Little-Endian gyro/accel HID reports from Viture / XREAL glasses.
         * Returns null on short or malformed packets containing NaN/Infinite readings.
         */
        fun decodeHidImuSample(vendorId: Int, packet: ByteArray, length: Int): ImuSixAxisSample? {
            if (length < 28 || packet.size < 28) return null
            val offset = when (vendorId) {
                VENDOR_XREAL -> if (length >= 32 && packet[0] == 0x01.toByte()) 8 else 4
                else -> 4
            }
            if (offset + 24 > length || offset + 24 > packet.size) return null
            val bb = ByteBuffer.wrap(packet, offset, 24).order(ByteOrder.LITTLE_ENDIAN)
            val gx = bb.float
            val gy = bb.float
            val gz = bb.float
            val ax = bb.float
            val ay = bb.float
            val az = bb.float
            val values = floatArrayOf(gx, gy, gz, ax, ay, az)
            if (values.any { !it.isFinite() }) return null
            return ImuSixAxisSample(gx, gy, gz, ax, ay, az)
        }
    }
}
