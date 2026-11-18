package com.omni.syncbridge.transport

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import com.omni.syncbridge.BluetoothRfcommTransport
import com.omni.syncbridge.TopologyMode
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/**
 * Decoded BLE Role Beacon payload emitted by a nearby device running SyncBridge.
 */
data class BleBeaconPeerInfo(
    val macAddress: String,
    val peerDeviceId: String,
    val deviceName: String,
    val role: TopologyMode,
    val isTablet: Boolean,
    val rssi: Int
)

/**
 * Broadcasts and scans lightweight BLE Role Beacons (`BluetoothLeAdvertiser` + `BluetoothLeScanner`)
 * so the Bluetooth connection page can instantly filter for nearby devices running SyncBridge in the
 * opposite role (`Host` vs `Receiver`) with real-time RSSI signal strength, without waiting 12 seconds
 * for Classic Bluetooth SDP queries or being blocked by Android `02:00:00:00:00:00` MAC masking.
 */
@SuppressLint("MissingPermission")
class BleRoleBeaconAndHandoverManager(
    private val context: Context,
    private val onBeaconPeerDiscovered: (BleBeaconPeerInfo) -> Unit
) {
    private val appContext = context.applicationContext
    private val bluetoothManager: BluetoothManager? =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter

    @Volatile
    private var isAdvertising = false

    @Volatile
    private var isScanning = false

    private var activeAdvertiser: BluetoothLeAdvertiser? = null
    private var activeScanner: BluetoothLeScanner? = null

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            isAdvertising = true
        }

        override fun onStartFailure(errorCode: Int) {
            isAdvertising = false
            Log.d(TAG, "BLE Role Beacon advertise failed with code=$errorCode")
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            result ?: return
            handleScanResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>?) {
            results?.forEach { handleScanResult(it) }
        }

        override fun onScanFailed(errorCode: Int) {
            isScanning = false
            Log.d(TAG, "BLE Role Beacon scan failed with code=$errorCode")
        }
    }

    fun startAdvertisingRole(
        localDeviceId: String,
        localDeviceName: String,
        role: TopologyMode,
        isTablet: Boolean
    ) {
        if (!hasAdvertisePermission()) return
        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled) return
        stopAdvertising()

        val advertiser = runCatching { adapter.bluetoothLeAdvertiser }.getOrNull() ?: return
        val payloadBytes = encodeServiceData(
            deviceId = localDeviceId,
            deviceName = localDeviceName,
            role = role,
            isTablet = isTablet
        )

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .build()

        val serviceUuid = ParcelUuid(BluetoothRfcommTransport.CONTROL_UUID)
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceData(serviceUuid, payloadBytes)
            .build()

        runCatching {
            advertiser.startAdvertising(settings, data, advertiseCallback)
            activeAdvertiser = advertiser
        }.onFailure { e ->
            Log.d(TAG, "Unable to start BLE Role Beacon advertising: ${e.message}")
        }
    }

    fun stopAdvertising() {
        val advertiser = activeAdvertiser ?: return
        runCatching {
            if (hasAdvertisePermission()) {
                advertiser.stopAdvertising(advertiseCallback)
            }
        }
        activeAdvertiser = null
        isAdvertising = false
    }

    fun startRoleFilteredScan() {
        if (!hasScanPermission()) return
        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled) return
        stopScanning()

        val scanner = runCatching { adapter.bluetoothLeScanner }.getOrNull() ?: return
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0L)
            .build()

        val filters = listOf(
            ScanFilter.Builder().build()
        )

        runCatching {
            scanner.startScan(filters, settings, scanCallback)
            activeScanner = scanner
            isScanning = true
        }.onFailure { e ->
            Log.d(TAG, "Unable to start BLE Role Beacon scan: ${e.message}")
        }
    }

    fun stopScanning() {
        val scanner = activeScanner ?: return
        runCatching {
            if (hasScanPermission()) {
                scanner.stopScan(scanCallback)
            }
        }
        activeScanner = null
        isScanning = false
    }

    fun stopAll() {
        stopScanning()
        stopAdvertising()
    }

    private fun handleScanResult(result: ScanResult) {
        val record = result.scanRecord ?: return
        val serviceUuid = ParcelUuid(BluetoothRfcommTransport.CONTROL_UUID)
        val rawData = record.getServiceData(serviceUuid) ?: return
        val mac = result.device?.address?.uppercase() ?: return
        val fallbackName = runCatching { result.device?.name }.getOrNull()
            ?: record.deviceName
            ?: mac
        val decoded = decodeServiceData(
            raw = rawData,
            macAddress = mac,
            fallbackName = fallbackName,
            rssi = result.rssi
        ) ?: return
        onBeaconPeerDiscovered(decoded)
    }

    private fun hasAdvertisePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_ADVERTISE
            ) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.BLUETOOTH_CONNECT
                ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_ADMIN
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun hasScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    companion object {
        private const val TAG = "BleRoleBeaconManager"
        private const val MAGIC_BYTE_0: Byte = 0x4F // 'O'
        private const val MAGIC_BYTE_1: Byte = 0x53 // 'S'

        /**
         * Encodes compact BLE Service Data (max 20 bytes) so it fits inside standard BLE 31-byte AD packets:
         * - [0..1]: Magic 'O', 'S'
         * - [2]: Role (0 = HOST, 1 = RECEIVER, 2 = SIMULTANEOUS) + bit 7 for isTablet
         * - [3..8]: 6-byte ASCII truncated deviceId
         * - [9..N]: Up to 10-byte UTF-8 short device name
         */
        fun encodeServiceData(
            deviceId: String,
            deviceName: String,
            role: TopologyMode,
            isTablet: Boolean
        ): ByteArray {
            val roleBits = when (role) {
                TopologyMode.HOST -> 0
                TopologyMode.RECEIVER -> 1
                TopologyMode.SIMULTANEOUS -> 2
            }
            val tabletBit = if (isTablet) 0x80 else 0x00
            val headerByte = (roleBits or tabletBit).toByte()

            val cleanId = deviceId.removePrefix("node-").padEnd(6, '0').take(6)
            val idBytes = cleanId.toByteArray(StandardCharsets.US_ASCII)
            val nameBytes = deviceName.trim().take(10).toByteArray(StandardCharsets.UTF_8)
            val cappedName = if (nameBytes.size > 10) nameBytes.copyOf(10) else nameBytes

            val buffer = ByteBuffer.allocate(3 + 6 + cappedName.size)
            buffer.put(MAGIC_BYTE_0)
            buffer.put(MAGIC_BYTE_1)
            buffer.put(headerByte)
            buffer.put(idBytes, 0, 6)
            buffer.put(cappedName)
            return buffer.array()
        }

        fun decodeServiceData(
            raw: ByteArray,
            macAddress: String,
            fallbackName: String,
            rssi: Int
        ): BleBeaconPeerInfo? {
            if (raw.size < 9) return null
            if (raw[0] != MAGIC_BYTE_0 || raw[1] != MAGIC_BYTE_1) return null

            val header = raw[2].toInt() and 0xFF
            val isTablet = (header and 0x80) != 0
            val role = when (header and 0x03) {
                0 -> TopologyMode.HOST
                1 -> TopologyMode.RECEIVER
                else -> TopologyMode.SIMULTANEOUS
            }
            val shortId = String(raw, 3, 6, StandardCharsets.US_ASCII).trim()
            val namePart = if (raw.size > 9) {
                String(raw, 9, raw.size - 9, StandardCharsets.UTF_8).trim()
            } else {
                ""
            }
            return BleBeaconPeerInfo(
                macAddress = macAddress.uppercase(),
                peerDeviceId = if (shortId.isNotBlank()) "node-$shortId" else "",
                deviceName = namePart.ifBlank { fallbackName },
                role = role,
                isTablet = isTablet,
                rssi = rssi
            )
        }
    }
}
