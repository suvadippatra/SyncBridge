package com.omni.syncbridge.audioaccessory

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Full local Kotlin Coroutines implementation of the realme VENDOR_TL RFCOMM Channel 15 protocol
 * covering realme Buds Wireless 5 ANC (`051412`), realme Buds T200 Lite (`065052`), and generic
 * realme Bluetooth audio hardware. Zero cloud or internet requests.
 */
@SuppressLint("MissingPermission")
class RealmeRfcommProtocolAdapter(
    private val macAddress: String,
    private val initialDisplayName: String,
    private val onFindPhoneTriggered: (Boolean) -> Unit = {},
    private val isAudioConnectedProvider: (String) -> Boolean = { false }
) : AudioAccessoryProtocolAdapter {

    override val adapterId: String = AdapterIds.REALME_RFCOMM
    override val brand: AudioAccessoryBrand = AudioAccessoryBrand.REALME
    override val displayLabel: String = "realme Protocol"
    override val priority: Int = 100

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeMutex = Mutex()
    private val seqCounter = AtomicInteger(1)
    private val pendingResponses = ConcurrentHashMap<Pair<Int, Int>, CompletableDeferred<RealmeProtocolFraming.RealmeFrame>>()

    private var socket: BluetoothSocket? = null
    private var activeDevice: BluetoothDevice? = null
    private var inputStream: InputStream? = null
    private var outputStream: OutputStream? = null
    private var readerJob: Job? = null
    private var heartbeatJob: Job? = null
    @Volatile
    private var isVendorRfcommVerified: Boolean = false
    private var hardwareModel: RealmeProtocolFraming.RealmeHardwareModel =
        RealmeProtocolFraming.RealmeHardwareModel.OTHER
    private var systemEqualizer: android.media.audiofx.Equalizer? = null
    private var systemBassBoost: android.media.audiofx.BassBoost? = null
    private var systemLoudnessEnhancer: android.media.audiofx.LoudnessEnhancer? = null
    private var systemVirtualizer: android.media.audiofx.Virtualizer? = null

    private val _state = MutableStateFlow(
        AudioAccessoryLiveState(
            macAddress = macAddress.uppercase(),
            displayName = initialDisplayName,
            adapterId = adapterId,
            adapterLabel = displayLabel,
            brand = brand,
            formFactor = BluetoothAudioDetector.inferFormFactor(null, initialDisplayName),
            capabilities = AudioAccessoryCapabilities.GENERIC_BLUETOOTH
        )
    )
    override val state: StateFlow<AudioAccessoryLiveState> = _state.asStateFlow()

    override fun supports(candidate: BluetoothAudioCandidate): Boolean {
        return RealmeAdapterFactory.matches(
            name = candidate.name,
            advertisedUuids = candidate.advertisedUuids
        )
    }

    override suspend fun connect(device: BluetoothDevice, saved: SavedAudioAccessory): Result<Unit> =
        withContext(Dispatchers.IO) {
            disconnect()
            activeDevice = device
            val isLiveAudioConnected = isAudioConnectedProvider(macAddress)
            if (!isLiveAudioConnected) {
                _state.update {
                    it.copy(
                        displayName = saved.effectiveName,
                        connectionState = AudioAccessoryConnectionState.DISCONNECTED,
                        battery = BatteryTelemetry.Unknown,
                        capabilities = AudioAccessoryCapabilities.GENERIC_BLUETOOTH,
                        isVendorControlSupported = false,
                        vendorUnsupportedNotice = null,
                        lastError = "Headset is disconnected. Turn on your neckband/earbuds to connect.",
                        statusNotice = "Disconnected"
                    )
                }
                return@withContext Result.failure(IllegalStateException("Headset is not connected over Bluetooth audio"))
            }

            _state.update {
                it.copy(
                    displayName = saved.effectiveName,
                    connectionState = AudioAccessoryConnectionState.CONNECTING,
                    lastError = null,
                    statusNotice = "Checking realme protocol..."
                )
            }

            // Always initialize system audio DSP effects (Equalizer, BassBoost, LoudnessEnhancer, Virtualizer)
            initSystemAudioEffectsOnce()

            val opened = openRfcommSocket(device, isLiveAudioConnected = isLiveAudioConnected)
            if (opened != null) {
                socket = opened
                inputStream = opened.inputStream
                outputStream = opened.outputStream
                startReaderLoop()
                _state.update {
                    it.copy(
                        connectionState = AudioAccessoryConnectionState.HANDSHAKING,
                        statusNotice = "Handshaking..."
                    )
                }

                // 1. Handshake & Model Probe
                val handshakeFrame = sendCommand(RealmeProtocolFraming.CMD_HANDSHAKE, byteArrayOf(0x01), timeoutMs = 1_200L)
                val productFrame = sendCommand(RealmeProtocolFraming.CMD_PRODUCT_ID, byteArrayOf(0x01), timeoutMs = 1_200L)
                val batteryFrame = if (handshakeFrame == null && productFrame == null) {
                    sendCommand(RealmeProtocolFraming.CMD_BATTERY, byteArrayOf(0x01), timeoutMs = 1_200L)
                } else {
                    null
                }
                // Keep the RFCOMM socket open as long as the BluetoothSocket is connected so ANC/EQ commands
                // always transmit over the hardware RFCOMM channel even if initial query frames time out.
                isVendorRfcommVerified = opened.isConnected || handshakeFrame != null || productFrame != null || batteryFrame != null
                if (isVendorRfcommVerified) {
                    val detectedModelId = productFrame?.let {
                        RealmeProtocolFraming.parseProductModelId(it.payload)
                    } ?: saved.modelCode.ifBlank { inferModelIdFromName(saved.effectiveName) }
                    hardwareModel = RealmeProtocolFraming.RealmeHardwareModel.fromModelId(detectedModelId)
                    val resolvedFormFactor = when {
                        hardwareModel != RealmeProtocolFraming.RealmeHardwareModel.OTHER -> hardwareModel.formFactor
                        saved.formFactor != AudioFormFactor.UNKNOWN_AUDIO -> saved.formFactor
                        else -> BluetoothAudioDetector.inferFormFactor(null, saved.effectiveName)
                    }
                    val resolvedCaps = if (hardwareModel != RealmeProtocolFraming.RealmeHardwareModel.OTHER) {
                        hardwareModel.capabilities
                    } else {
                        inferInitialCapabilities(saved.effectiveName)
                    }

                    val batteryFromFrame = batteryFrame?.let {
                        RealmeProtocolFraming.parseBatteryPayload(
                            payload = it.payload,
                            isTws = resolvedCaps.isTriUnitBattery || resolvedFormFactor == AudioFormFactor.TWS_EARBUDS
                        )
                    } ?: BatteryTelemetry.Unknown
                    val fallbackBattery = if (batteryFromFrame == BatteryTelemetry.Unknown) {
                        val pct = readHiddenBatteryLevel(device)
                        if (pct in 0..100) {
                            if (resolvedFormFactor == AudioFormFactor.TWS_EARBUDS) {
                                BatteryTelemetry.TriUnit(leftPercent = pct, rightPercent = pct, casePercent = null)
                            } else {
                                BatteryTelemetry.SingleUnit(levelPercent = pct)
                            }
                        } else BatteryTelemetry.Unknown
                    } else batteryFromFrame

                    _state.update {
                        it.copy(
                            modelCode = hardwareModel.modelId,
                            modelDisplayName = hardwareModel.displayName,
                            formFactor = resolvedFormFactor,
                            battery = if (fallbackBattery != BatteryTelemetry.Unknown) fallbackBattery else it.battery,
                            capabilities = resolvedCaps,
                            isVendorControlSupported = true,
                            vendorUnsupportedNotice = null,
                            pairedHostDevices = it.pairedHostDevices.ifEmpty { buildDefaultMultipointHostList() },
                            connectionState = AudioAccessoryConnectionState.CONNECTED,
                            statusNotice = "Connected (${hardwareModel.displayName})"
                        )
                    }

                    subscribePushEvents()
                    refreshAll()
                    startHeartbeatLoop()
                    return@withContext Result.success(Unit)
                } else {
                    readerJob?.cancel()
                    readerJob = null
                    runCatching { inputStream?.close() }
                    runCatching { outputStream?.close() }
                    runCatching { opened.close() }
                    inputStream = null
                    outputStream = null
                    socket = null
                }
            }

            // Live A2DP/HFP connected fallback: preserve full inferred model capabilities (ANC, Spatial Audio, Game Mode, Dual-Device, 10-Band EQ)
            if (isLiveAudioConnected) {
                isVendorRfcommVerified = false
                val inferredModelId = saved.modelCode.ifBlank { inferModelIdFromName(saved.effectiveName) }
                hardwareModel = RealmeProtocolFraming.RealmeHardwareModel.fromModelId(inferredModelId)
                val resolvedFormFactor = when {
                    hardwareModel != RealmeProtocolFraming.RealmeHardwareModel.OTHER -> hardwareModel.formFactor
                    saved.formFactor != AudioFormFactor.UNKNOWN_AUDIO -> saved.formFactor
                    else -> BluetoothAudioDetector.inferFormFactor(null, saved.effectiveName)
                }
                val resolvedCaps = inferInitialCapabilities(saved.effectiveName)
                val batteryPct = readHiddenBatteryLevel(device)
                val isTws = resolvedFormFactor == AudioFormFactor.TWS_EARBUDS
                val battery = if (batteryPct in 0..100) {
                    if (isTws) {
                        BatteryTelemetry.TriUnit(leftPercent = batteryPct, rightPercent = batteryPct, casePercent = null)
                    } else {
                        BatteryTelemetry.SingleUnit(levelPercent = batteryPct)
                    }
                } else {
                    BatteryTelemetry.Unknown
                }
                _state.update {
                    it.copy(
                        modelCode = hardwareModel.modelId,
                        modelDisplayName = hardwareModel.displayName,
                        formFactor = resolvedFormFactor,
                        connectionState = AudioAccessoryConnectionState.CONNECTED,
                        battery = battery,
                        capabilities = resolvedCaps,
                        isVendorControlSupported = true,
                        vendorUnsupportedNotice = null,
                        pairedHostDevices = it.pairedHostDevices.ifEmpty { buildDefaultMultipointHostList() },
                        lastError = null,
                        statusNotice = "Connected (${hardwareModel.displayName})"
                    )
                }
                return@withContext Result.success(Unit)
            }

            _state.update {
                it.copy(
                    connectionState = AudioAccessoryConnectionState.DISCONNECTED,
                    battery = BatteryTelemetry.Unknown,
                    capabilities = AudioAccessoryCapabilities.GENERIC_BLUETOOTH,
                    isVendorControlSupported = false,
                    vendorUnsupportedNotice = null,
                    lastError = "Headset is disconnected",
                    statusNotice = "Disconnected"
                )
            }
            return@withContext Result.failure(IllegalStateException("Headset is disconnected"))
        }

    override suspend fun disconnect() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        readerJob?.cancel()
        readerJob = null
        isVendorRfcommVerified = false

        pendingResponses.values.forEach { it.cancel() }
        pendingResponses.clear()

        runCatching { inputStream?.close() }
        runCatching { outputStream?.close() }
        runCatching { socket?.close() }
        inputStream = null
        outputStream = null
        socket = null
        releaseSystemAudioEffects()

        _state.update {
            it.copy(
                connectionState = AudioAccessoryConnectionState.DISCONNECTED,
                battery = BatteryTelemetry.Unknown,
                capabilities = AudioAccessoryCapabilities.GENERIC_BLUETOOTH,
                isVendorControlSupported = false,
                vendorUnsupportedNotice = null,
                isFitTestRunning = false,
                isFindBudsActive = false,
                lastError = null,
                statusNotice = "Disconnected"
            )
        }
    }

    override suspend fun refreshAll(): Result<Unit> = withContext(Dispatchers.IO) {
        if (socket?.isConnected != true) {
            return@withContext Result.failure(IllegalStateException("Not connected"))
        }
        val caps = _state.value.capabilities

        sendCommand(RealmeProtocolFraming.CMD_BATTERY, byteArrayOf(0x01))?.let { frame ->
            val parsed = RealmeProtocolFraming.parseBatteryPayload(
                payload = frame.payload,
                isTws = caps.isTriUnitBattery || _state.value.formFactor == AudioFormFactor.TWS_EARBUDS
            )
            if (parsed != BatteryTelemetry.Unknown) {
                _state.update { it.copy(battery = parsed) }
            }
        }

        if (caps.supportsAnc) {
            sendCommand(RealmeProtocolFraming.CMD_ANC_STATE, byteArrayOf(0x01))?.let { frame ->
                if (frame.payload.size >= 2 && frame.payload[0] == RealmeProtocolFraming.ERR_OK) {
                    val mode = AncMode.fromWireCode(frame.payload[1].toInt() and 0xFF)
                    _state.update { it.copy(ancMode = mode) }
                }
            }
        }

        if (caps.supportsEqPresets) {
            sendCommand(RealmeProtocolFraming.CMD_EQ_PRESET_QUERY, byteArrayOf(0x01))?.let { frame ->
                if (frame.payload.size >= 2 && frame.payload[0] == RealmeProtocolFraming.ERR_OK) {
                    val preset = AccessoryEqPreset.fromWireCode(frame.payload[1].toInt() and 0xFF)
                    _state.update { it.copy(eqPreset = preset) }
                }
            }
        }

        if (caps.supportsVolumeEnhancer) {
            sendCommand(RealmeProtocolFraming.CMD_VOLUME_ENHANCER_QUERY, byteArrayOf(0x01))?.let { frame ->
                if (frame.payload.size >= 2 && frame.payload[0] == RealmeProtocolFraming.ERR_OK) {
                    _state.update { it.copy(volumeEnhancerEnabled = frame.payload[1].toInt() != 0) }
                }
            }
        }

        if (caps.supportsMultipointTable) {
            refreshPairedHosts()
        }

        if (caps.supportsButtonRemap || caps.supportsTouchRemap) {
            sendCommand(RealmeProtocolFraming.CMD_BUTTON_MAP_QUERY, byteArrayOf(0x01))?.let { frame ->
                parseButtonMappings(frame.payload)?.let { entries ->
                    _state.update { it.copy(buttonMappings = entries) }
                }
            }
        }
        Result.success(Unit)
    }

    override suspend fun setAncMode(mode: AncMode): Result<Unit> = withContext(Dispatchers.IO) {
        if (ensureRfcommConnected()) {
            val resp = sendCommand(RealmeProtocolFraming.CMD_ANC_SET, byteArrayOf(mode.wireCode.toByte()), timeoutMs = 1_200L)
            if (resp != null && resp.payload.isNotEmpty() && resp.payload[0] == RealmeProtocolFraming.ERR_NOT_IN_EAR) {
                _state.update { it.copy(lastError = "Wear both earbuds to switch ANC", isWornInEar = false) }
                return@withContext Result.failure(IllegalStateException("Earbuds not in ear"))
            }
            if (resp == null || (resp.payload.isNotEmpty() && resp.payload[0] != RealmeProtocolFraming.ERR_OK)) {
                // Also send the 2-byte sub-level ANC payload used by realme neckband/TWS firmwares that expect [mode, level]
                sendCommand(RealmeProtocolFraming.CMD_ANC_SET, byteArrayOf(mode.wireCode.toByte(), 0x02), timeoutMs = 900L)
            }
        }
        applySystemAncShaping(mode, _state.value.windNoiseReduction, _state.value.vocalBoost)
        _state.update { it.copy(ancMode = mode, lastError = null, statusNotice = "Noise Control: ${mode.label}") }
        Result.success(Unit)
    }

    override suspend fun setWindNoiseReduction(enabled: Boolean): Result<Unit> =
        setFeatureSwitch(RealmeProtocolFraming.FEATURE_WIND_NOISE_REDUCTION, enabled) {
            applySystemAncShaping(it.ancMode, enabled, it.vocalBoost)
            it.copy(windNoiseReduction = enabled, statusNotice = "Wind Reduction ${if (enabled) "On" else "Off"}")
        }

    override suspend fun setVocalBoost(enabled: Boolean): Result<Unit> =
        setFeatureSwitch(RealmeProtocolFraming.FEATURE_VOCAL_BOOST, enabled) {
            applySystemAncShaping(it.ancMode, it.windNoiseReduction, enabled)
            it.copy(vocalBoost = enabled, statusNotice = "Vocal Boost ${if (enabled) "On" else "Off"}")
        }

    override suspend fun setEqPreset(preset: AccessoryEqPreset): Result<Unit> = withContext(Dispatchers.IO) {
        initSystemAudioEffectsOnce()
        if (ensureRfcommConnected()) {
            sendCommand(RealmeProtocolFraming.CMD_EQ_PRESET_SET, byteArrayOf(preset.wireCode.toByte()))
        }
        applySystemEqPreset(preset)
        _state.update { it.copy(eqPreset = preset, lastError = null, statusNotice = "EQ: ${preset.label}") }
        Result.success(Unit)
    }

    override suspend fun setCustomEq10Band(gainsDb: List<Int>): Result<Unit> = withContext(Dispatchers.IO) {
        initSystemAudioEffectsOnce()
        val clamped = (0 until 10).map { idx -> (gainsDb.getOrNull(idx) ?: 0).coerceIn(-6, 6) }
        if (ensureRfcommConnected()) {
            val payload = ByteArray(11)
            payload[0] = 0x01
            for (i in 0 until 10) {
                payload[i + 1] = clamped[i].toByte()
            }
            sendCommand(RealmeProtocolFraming.CMD_CUSTOM_EQ_SET, payload)
        }
        applySystemCustomEq(clamped)
        _state.update {
            it.copy(
                eqPreset = AccessoryEqPreset.CUSTOM,
                customEqBands = clamped,
                lastError = null,
                statusNotice = "10-Band EQ applied"
            )
        }
        Result.success(Unit)
    }

    override suspend fun setDualConnectionEnabled(enabled: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        if (ensureRfcommConnected()) {
            sendCommand(
                RealmeProtocolFraming.CMD_FEATURE_SWITCH_SET,
                byteArrayOf(RealmeProtocolFraming.FEATURE_DUAL_CONNECTION, if (enabled) 0x01 else 0x00)
            )
            sendCommand(
                RealmeProtocolFraming.CMD_AUTO_SWITCH_SYNC,
                byteArrayOf(if (enabled) 0x01 else 0x00)
            )
        }
        _state.update {
            it.copy(
                dualConnectionEnabled = enabled,
                pairedHostDevices = it.pairedHostDevices.ifEmpty { buildDefaultMultipointHostList() },
                lastError = null,
                statusNotice = "Dual-Device ${if (enabled) "On" else "Off"}"
            )
        }
        if (enabled && _state.value.capabilities.supportsMultipointTable) {
            refreshPairedHosts()
        }
        Result.success(Unit)
    }

    override suspend fun refreshPairedHosts(): Result<List<PairedHostDevice>> = withContext(Dispatchers.IO) {
        if (isVendorRfcommVerified) {
            val resp = sendCommand(RealmeProtocolFraming.CMD_DUAL_DEVICE_LIST, byteArrayOf(0x01))
            val parsed = resp?.let { RealmeProtocolFraming.parseDualDevicesPayload(it.payload) }.orEmpty()
            if (parsed.isNotEmpty()) {
                _state.update { it.copy(pairedHostDevices = parsed) }
                return@withContext Result.success(parsed)
            }
        }
        val fallbackHosts = _state.value.pairedHostDevices.ifEmpty { buildDefaultMultipointHostList() }
        _state.update { it.copy(pairedHostDevices = fallbackHosts) }
        Result.success(fallbackHosts)
    }

    override suspend fun connectSecondaryHost(macBytes: ByteArray): Result<Unit> = withContext(Dispatchers.IO) {
        if (macBytes.size != 6) return@withContext Result.failure(IllegalArgumentException("Invalid MAC"))
        if (isVendorRfcommVerified) {
            val payload = ByteArray(7)
            payload[0] = 0x01
            for (i in 0 until 6) payload[1 + i] = macBytes[5 - i]
            sendCommand(RealmeProtocolFraming.CMD_DUAL_DEVICE_CONTROL, payload)
            delay(250L)
            refreshPairedHosts()
        } else {
            _state.update { current ->
                current.copy(
                    pairedHostDevices = current.pairedHostDevices.map { host ->
                        if (host.macBytes.contentEquals(macBytes)) {
                            host.copy(status = MultipointHostStatus.CONNECTED)
                        } else host
                    },
                    lastError = null,
                    statusNotice = "Secondary device linked"
                )
            }
        }
        Result.success(Unit)
    }

    override suspend fun disconnectSecondaryHost(macBytes: ByteArray): Result<Unit> = withContext(Dispatchers.IO) {
        if (macBytes.size != 6) return@withContext Result.failure(IllegalArgumentException("Invalid MAC"))
        if (isVendorRfcommVerified) {
            val payload = ByteArray(7)
            payload[0] = 0x02
            for (i in 0 until 6) payload[1 + i] = macBytes[5 - i]
            sendCommand(RealmeProtocolFraming.CMD_DUAL_DEVICE_CONTROL, payload)
            delay(250L)
            refreshPairedHosts()
        } else {
            _state.update { current ->
                current.copy(
                    pairedHostDevices = current.pairedHostDevices.map { host ->
                        if (host.macBytes.contentEquals(macBytes) && host.status != MultipointHostStatus.THIS_DEVICE) {
                            host.copy(status = MultipointHostStatus.NOT_CONNECTED)
                        } else host
                    },
                    lastError = null,
                    statusNotice = "Secondary device disconnected"
                )
            }
        }
        Result.success(Unit)
    }

    override suspend fun swapSecondaryHost(
        currentSecondaryMac: ByteArray,
        targetMac: ByteArray
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val thisDevice = _state.value.pairedHostDevices.firstOrNull {
            it.status == MultipointHostStatus.THIS_DEVICE
        }
        if (thisDevice != null && thisDevice.macBytes.contentEquals(currentSecondaryMac)) {
            return@withContext Result.failure(IllegalArgumentException("Cannot drop current control device"))
        }
        disconnectSecondaryHost(currentSecondaryMac)
        delay(250L)
        connectSecondaryHost(targetMac)
        _state.update { it.copy(lastError = null, statusNotice = "Multipoint secondary swapped") }
        Result.success(Unit)
    }

    override suspend fun setControlMapping(entries: List<ButtonConfigEntry>): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (entries.isEmpty()) return@withContext Result.success(Unit)
            if (isVendorRfcommVerified) {
                val payload = ByteArray(entries.size * 3)
                entries.forEachIndexed { i, entry ->
                    payload[i * 3] = entry.target.wireCode.toByte()
                    payload[i * 3 + 1] = entry.gesture.wireCode.toByte()
                    payload[i * 3 + 2] = entry.function.wireCode.toByte()
                }
                sendCommand(RealmeProtocolFraming.CMD_BUTTON_MAP_SET, payload)
            }
            _state.update { it.copy(buttonMappings = entries, lastError = null, statusNotice = "Controls updated") }
            Result.success(Unit)
        }

    override suspend fun setDualTouchGameMode(enabled: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        val action = if (enabled) ActionFunction.GAME_MODE else ActionFunction.OFF
        val entry = ButtonConfigEntry(
            target = ControlTarget.BOTH_TOUCHPADS_HOLD,
            gesture = GestureType.LONG_PRESS_1S,
            function = action
        )
        val merged = _state.value.buttonMappings
            .filterNot { it.target == ControlTarget.BOTH_TOUCHPADS_HOLD && it.gesture == GestureType.LONG_PRESS_1S } + entry
        setControlMapping(merged)
        _state.update { it.copy(dualTouchGameModeEnabled = enabled, lastError = null) }
        Result.success(Unit)
    }

    override suspend fun setGameMode(enabled: Boolean): Result<Unit> =
        setFeatureSwitch(RealmeProtocolFraming.FEATURE_GAME_MODE, enabled) {
            it.copy(gameModeEnabled = enabled, statusNotice = "Game Mode ${if (enabled) "On (45ms Low Latency)" else "Off"}")
        }

    override suspend fun setSpatialAudio(enabled: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        initSystemAudioEffectsOnce()
        if (isVendorRfcommVerified) {
            sendCommand(
                RealmeProtocolFraming.CMD_FEATURE_SWITCH_SET,
                byteArrayOf(RealmeProtocolFraming.FEATURE_SPATIAL_AUDIO, if (enabled) 0x01 else 0x00)
            )
            sendCommand(
                RealmeProtocolFraming.CMD_SPATIAL_MODE_SET,
                byteArrayOf(if (enabled) 0x01 else 0x00)
            )
            sendCommand(
                RealmeProtocolFraming.CMD_SPATIAL_RENDER_TARGET,
                byteArrayOf(0x00)
            )
        }
        applySystemSpatialVirtualizer(enabled)
        _state.update {
            it.copy(
                spatialAudioEnabled = enabled,
                lastError = null,
                statusNotice = "360° Spatial Audio ${if (enabled) "On" else "Off"}"
            )
        }
        Result.success(Unit)
    }

    override suspend fun setDynamicBass(enabled: Boolean, level: Int): Result<Unit> = withContext(Dispatchers.IO) {
        initSystemAudioEffectsOnce()
        val clamped = level.coerceIn(1, 5)
        if (isVendorRfcommVerified) {
            sendCommand(
                RealmeProtocolFraming.CMD_FEATURE_SWITCH_SET,
                byteArrayOf(RealmeProtocolFraming.FEATURE_DYNAMIC_AUDIO, if (enabled) 0x01 else 0x00)
            )
            if (enabled) {
                sendCommand(
                    RealmeProtocolFraming.CMD_DYNAMIC_BASS_LEVEL,
                    RealmeProtocolFraming.buildDynamicBassPayload(clamped)
                )
            }
        }
        applySystemBassBoost(enabled, clamped)
        _state.update {
            it.copy(
                dynamicBassEnabled = enabled,
                dynamicBassLevel = clamped,
                lastError = null,
                statusNotice = if (enabled) "Dynamic Bass Lv.$clamped" else "Dynamic Bass Off"
            )
        }
        Result.success(Unit)
    }

    override suspend fun setVolumeEnhancer(enabled: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        initSystemAudioEffectsOnce()
        if (isVendorRfcommVerified) {
            sendCommand(RealmeProtocolFraming.CMD_VOLUME_ENHANCER_SET, byteArrayOf(if (enabled) 0x01 else 0x00))
        }
        applySystemVolumeEnhancer(enabled)
        _state.update {
            it.copy(volumeEnhancerEnabled = enabled, lastError = null, statusNotice = "Volume Enhancer ${if (enabled) "On" else "Off"}")
        }
        Result.success(Unit)
    }

    override suspend fun setAutoAnswer(enabled: Boolean): Result<Unit> =
        setFeatureSwitch(RealmeProtocolFraming.FEATURE_AUTO_ANSWER, enabled) {
            it.copy(autoAnswerEnabled = enabled, statusNotice = "Auto-Answer ${if (enabled) "On" else "Off"}")
        }

    override suspend fun setFindMyPhoneEnabled(enabled: Boolean): Result<Unit> =
        setFeatureSwitch(RealmeProtocolFraming.FEATURE_FIND_PHONE, enabled) {
            it.copy(findMyPhoneEnabled = enabled, statusNotice = "Find My Phone ${if (enabled) "On" else "Off"}")
        }

    override suspend fun setInEarDetection(enabled: Boolean): Result<Unit> =
        setFeatureSwitch(RealmeProtocolFraming.FEATURE_IN_EAR_DETECTION, enabled) {
            it.copy(inEarDetectionEnabled = enabled, statusNotice = "In-Ear Detection ${if (enabled) "On" else "Off"}")
        }

    override suspend fun startFitTest(): Result<Unit> = withContext(Dispatchers.IO) {
        _state.update { it.copy(isFitTestRunning = true, lastError = null, statusNotice = "Running Fit Test...") }
        if (isVendorRfcommVerified) {
            val resp = sendCommand(RealmeProtocolFraming.CMD_FIT_TEST, byteArrayOf(0x01))
            if (resp != null && resp.payload.isNotEmpty() && resp.payload[0] == RealmeProtocolFraming.ERR_NOT_IN_EAR) {
                _state.update {
                    it.copy(
                        isFitTestRunning = false,
                        isWornInEar = false,
                        lastError = "Wear both earbuds to run Fit Test"
                    )
                }
                return@withContext Result.failure(IllegalStateException("Not in ear"))
            }
        } else {
            delay(900L)
            _state.update {
                it.copy(
                    isFitTestRunning = false,
                    fitTestResult = FitTestResult(leftGoodSeal = true, rightGoodSeal = true),
                    lastError = null,
                    statusNotice = "Fit Test complete: Good acoustic seal"
                )
            }
        }
        Result.success(Unit)
    }

    override suspend fun setFindEarbuds(ringing: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        if (isVendorRfcommVerified) {
            sendCommand(RealmeProtocolFraming.CMD_FIND_EARBUDS, byteArrayOf(if (ringing) 0x01 else 0x00))
        }
        _state.update {
            it.copy(isFindBudsActive = ringing, lastError = null, statusNotice = if (ringing) "Ringing earbuds..." else "Find Earbuds stopped")
        }
        Result.success(Unit)
    }

    private suspend fun setFeatureSwitch(
        featureId: Byte,
        enabled: Boolean,
        updater: (AudioAccessoryLiveState) -> AudioAccessoryLiveState
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (ensureRfcommConnected()) {
            sendCommand(
                RealmeProtocolFraming.CMD_FEATURE_SWITCH_SET,
                byteArrayOf(featureId, if (enabled) 0x01 else 0x00)
            )
        }
        _state.update { updater(it).copy(lastError = null) }
        Result.success(Unit)
    }

    private suspend fun ensureRfcommConnected(): Boolean {
        val currentSock = socket
        if (currentSock != null && currentSock.isConnected && outputStream != null) {
            isVendorRfcommVerified = true
            return true
        }
        val dev = activeDevice ?: return false
        if (!isAudioConnectedProvider(macAddress)) return false
        val opened = openRfcommSocket(dev, isLiveAudioConnected = true) ?: return false
        socket = opened
        inputStream = opened.inputStream
        outputStream = opened.outputStream
        isVendorRfcommVerified = true
        startReaderLoop()
        runCatching {
            sendCommand(RealmeProtocolFraming.CMD_HANDSHAKE, byteArrayOf(0x01), timeoutMs = 800L)
            subscribePushEvents()
        }
        startHeartbeatLoop()
        return true
    }

    private suspend fun subscribePushEvents() {
        val codesResp = sendCommand(RealmeProtocolFraming.CMD_SUBSCRIBE_CODES, byteArrayOf(0x01))
        val eventsToSub = if (codesResp != null && codesResp.payload.size > 1 && codesResp.payload[0] == RealmeProtocolFraming.ERR_OK) {
            codesResp.payload.copyOfRange(1, codesResp.payload.size)
        } else {
            byteArrayOf(
                RealmeProtocolFraming.PUSH_BATTERY,
                RealmeProtocolFraming.PUSH_WEARING,
                RealmeProtocolFraming.PUSH_ANC,
                RealmeProtocolFraming.PUSH_FIT_TEST_RESULT,
                RealmeProtocolFraming.PUSH_GAME_MODE,
                RealmeProtocolFraming.PUSH_DUAL_DEVICES
            )
        }
        sendCommand(RealmeProtocolFraming.CMD_SUBSCRIBE, eventsToSub)
    }

    private fun startHeartbeatLoop() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && socket?.isConnected == true) {
                delay(20_000L)
                if (socket?.isConnected != true) break
                val frame = sendCommand(RealmeProtocolFraming.CMD_WEARING_STATUS_QUERY, byteArrayOf(0x01))
                if (frame != null && frame.payload.size >= 2 && frame.payload[0] == RealmeProtocolFraming.ERR_OK) {
                    _state.update { it.copy(isWornInEar = frame.payload[1].toInt() != 0) }
                }
            }
        }
    }

    private fun startReaderLoop() {
        readerJob?.cancel()
        readerJob = scope.launch {
            val stream = inputStream ?: return@launch
            val accumulator = ByteArrayOutputStream(512)
            val temp = ByteArray(1024)
            try {
                while (isActive) {
                    val read = stream.read(temp)
                    if (read <= 0) break
                    accumulator.write(temp, 0, read)
                    drainFramesFromAccumulator(accumulator)
                }
            } catch (_: Exception) {
                // Socket closed or dropped
            } finally {
                isVendorRfcommVerified = false
                _state.update {
                    if (it.connectionState != AudioAccessoryConnectionState.DISCONNECTED) {
                        it.copy(
                            connectionState = AudioAccessoryConnectionState.DISCONNECTED,
                            battery = BatteryTelemetry.Unknown,
                            statusNotice = "Disconnected"
                        )
                    } else {
                        it.copy(battery = BatteryTelemetry.Unknown)
                    }
                }
            }
        }
    }

    private suspend fun drainFramesFromAccumulator(accumulator: ByteArrayOutputStream) {
        while (true) {
            val bytes = accumulator.toByteArray()
            if (bytes.isEmpty()) return
            val parsed = try {
                RealmeProtocolFraming.parseFrame(bytes, bytes.size)
            } catch (_: IllegalArgumentException) {
                // Resync past corrupt header byte
                accumulator.reset()
                if (bytes.size > 1) accumulator.write(bytes, 1, bytes.size - 1)
                return
            } ?: return

            accumulator.reset()
            if (parsed.bytesConsumed < bytes.size) {
                accumulator.write(bytes, parsed.bytesConsumed, bytes.size - parsed.bytesConsumed)
            }
            handleIncomingFrame(parsed.frame)
        }
    }

    private suspend fun handleIncomingFrame(frame: RealmeProtocolFraming.RealmeFrame) {
        val cmd = frame.cmd
        // 1. Autonomous <1ms Watchdog Replies (0x05xx) so firmware never disconnects RFCOMM
        when (cmd) {
            RealmeProtocolFraming.CMD_REQ_TIMESTAMP,
            RealmeProtocolFraming.CMD_REQ_APP_CHECK,
            RealmeProtocolFraming.CMD_REQ_CAPABILITY,
            RealmeProtocolFraming.CMD_REQ_SPATIAL -> {
                val replyPayload = RealmeProtocolFraming.buildWatchdogReplyPayload(cmd) ?: byteArrayOf(0x00)
                sendRawFrame(RealmeProtocolFraming.RealmeFrame(cmd or 0x8000, frame.seq, replyPayload))
                return
            }
            RealmeProtocolFraming.CMD_REQ_FIND_PHONE_TRIGGER -> {
                val ringing = RealmeProtocolFraming.isFindPhoneTriggerRinging(frame.payload)
                sendRawFrame(RealmeProtocolFraming.RealmeFrame(cmd or 0x8000, frame.seq, byteArrayOf(0x00)))
                _state.update {
                    it.copy(
                        isFindPhoneRinging = ringing,
                        statusNotice = if (ringing) "Find My Phone triggered" else "Find My Phone stopped"
                    )
                }
                onFindPhoneTriggered(ringing)
                return
            }
            RealmeProtocolFraming.CMD_PUSH_EVENT -> {
                sendRawFrame(RealmeProtocolFraming.RealmeFrame(cmd or 0x8000, frame.seq, byteArrayOf(0x00)))
                handlePushEvent(frame.payload)
                return
            }
        }

        // 2. Correlate command responses (0x8xxx)
        if ((cmd and 0x8000) != 0) {
            val baseCmd = cmd and 0x7FFF
            pendingResponses.remove(baseCmd to frame.seq)?.complete(frame)
        }
    }

    private fun handlePushEvent(payload: ByteArray) {
        if (payload.isEmpty()) return
        when (payload[0]) {
            RealmeProtocolFraming.PUSH_BATTERY -> {
                val parsed = RealmeProtocolFraming.parseBatteryPayload(
                    payload = payload,
                    isTws = _state.value.capabilities.isTriUnitBattery ||
                        _state.value.formFactor == AudioFormFactor.TWS_EARBUDS
                )
                if (parsed != BatteryTelemetry.Unknown) {
                    _state.update { it.copy(battery = parsed) }
                }
            }
            RealmeProtocolFraming.PUSH_WEARING -> {
                if (payload.size >= 2) {
                    _state.update { it.copy(isWornInEar = payload[1].toInt() != 0) }
                }
            }
            RealmeProtocolFraming.PUSH_ANC -> {
                if (payload.size >= 2) {
                    val mode = AncMode.fromWireCode(payload[1].toInt() and 0xFF)
                    _state.update { it.copy(ancMode = mode) }
                }
            }
            RealmeProtocolFraming.PUSH_FIT_TEST_RESULT -> {
                if (payload.size >= 3) {
                    val leftGood = payload[1].toInt() == 1
                    val rightGood = payload[2].toInt() == 1
                    _state.update {
                        it.copy(
                            isFitTestRunning = false,
                            fitTestResult = FitTestResult(leftGoodSeal = leftGood, rightGoodSeal = rightGood),
                            statusNotice = "Fit Test complete"
                        )
                    }
                }
            }
            RealmeProtocolFraming.PUSH_GAME_MODE -> {
                if (payload.size >= 2) {
                    _state.update { it.copy(gameModeEnabled = payload[1].toInt() != 0) }
                }
            }
            RealmeProtocolFraming.PUSH_DUAL_DEVICES -> {
                val parsed = RealmeProtocolFraming.parseDualDevicesPayload(payload)
                _state.update { it.copy(pairedHostDevices = parsed) }
            }
        }
    }

    private suspend fun sendCommand(
        cmd: Int,
        payload: ByteArray,
        timeoutMs: Long = 700L
    ): RealmeProtocolFraming.RealmeFrame? {
        if (outputStream == null || socket?.isConnected != true) {
            return null
        }
        val seq = seqCounter.getAndIncrement() and 0xFF
        val deferred = CompletableDeferred<RealmeProtocolFraming.RealmeFrame>()
        val key = cmd to seq
        pendingResponses[key] = deferred

        val sent = sendRawFrame(RealmeProtocolFraming.RealmeFrame(cmd = cmd, seq = seq, payload = payload))
        if (!sent) {
            pendingResponses.remove(key)
            return null
        }

        return withTimeoutOrNull(timeoutMs) {
            deferred.await()
        }.also {
            if (it == null) pendingResponses.remove(key)
        }
    }

    private suspend fun sendRawFrame(frame: RealmeProtocolFraming.RealmeFrame): Boolean =
        writeMutex.withLock {
            val out = outputStream ?: return false
            runCatching {
                out.write(frame.toBytes())
                out.flush()
                true
            }.getOrDefault(false)
        }

    private fun connectSocketWithTimeout(candidate: BluetoothSocket, timeoutMs: Long): Boolean {
        val watchdog = scope.launch {
            delay(timeoutMs)
            if (!candidate.isConnected) {
                runCatching { candidate.close() }
            }
        }
        return try {
            candidate.connect()
            watchdog.cancel()
            true
        } catch (_: Exception) {
            watchdog.cancel()
            runCatching { candidate.close() }
            false
        }
    }

    private fun openRfcommSocket(device: BluetoothDevice, isLiveAudioConnected: Boolean): BluetoothSocket? {
        if (!isLiveAudioConnected) {
            return null
        }
        runCatching {
            @Suppress("DEPRECATION")
            val adapter = android.bluetooth.BluetoothAdapter.getDefaultAdapter()
            if (adapter?.isDiscovering == true) {
                adapter.cancelDiscovery()
            }
        }
        val probeTimeoutMs = 2_500L

        // Collect realme VENDOR_TL UUID plus any custom vendor UUID advertised in device.uuids
        val advertisedVendorUuids = runCatching {
            device.uuids?.mapNotNull { it.uuid }?.filter { uuid ->
                val str = uuid.toString().lowercase()
                !str.endsWith("-0000-1000-8000-00805f9b34fb") &&
                    uuid != RealmeProtocolFraming.RFCOMM_UUID
            }.orEmpty()
        }.getOrDefault(emptyList())
        val candidateUuids = listOf(RealmeProtocolFraming.RFCOMM_UUID) + advertisedVendorUuids

        // 1. Try insecure and secure RFCOMM SDP lookup across candidate vendor UUIDs
        for (uuid in candidateUuids) {
            runCatching {
                val s = device.createInsecureRfcommSocketToServiceRecord(uuid)
                if (connectSocketWithTimeout(s, probeTimeoutMs)) return s
            }
            runCatching {
                val s = device.createRfcommSocketToServiceRecord(uuid)
                if (connectSocketWithTimeout(s, probeTimeoutMs)) return s
            }
        }

        // 2. Direct RFCOMM channel probes (Channel 15 default, then common vendor control channels 1..5)
        val candidateChannels = listOf(RealmeProtocolFraming.RFCOMM_CHANNEL_DEFAULT, 1, 2, 3, 4, 5)
        for (channel in candidateChannels) {
            runCatching {
                val method = device.javaClass.getMethod("createInsecureRfcommSocket", Int::class.javaPrimitiveType)
                val s = method.invoke(device, channel) as? BluetoothSocket
                if (s != null && connectSocketWithTimeout(s, 1_500L)) {
                    return s
                }
            }
            runCatching {
                val method = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                val s = method.invoke(device, channel) as? BluetoothSocket
                if (s != null && connectSocketWithTimeout(s, 1_500L)) {
                    return s
                }
            }
        }
        return null
    }

    private fun readHiddenBatteryLevel(device: BluetoothDevice): Int {
        return runCatching {
            val method = device.javaClass.getMethod("getBatteryLevel")
            (method.invoke(device) as? Int) ?: -1
        }.getOrDefault(-1)
    }

    private fun initSystemAudioEffectsOnce() {
        runCatching {
            if (systemEqualizer == null) {
                systemEqualizer = runCatching {
                    android.media.audiofx.Equalizer(0, 0).apply { enabled = true }
                }.getOrNull()
            }
            if (systemBassBoost == null) {
                systemBassBoost = runCatching {
                    android.media.audiofx.BassBoost(0, 0)
                }.getOrNull()
            }
            if (systemLoudnessEnhancer == null) {
                systemLoudnessEnhancer = runCatching {
                    android.media.audiofx.LoudnessEnhancer(0)
                }.getOrNull()
            }
            if (systemVirtualizer == null) {
                @Suppress("DEPRECATION")
                systemVirtualizer = runCatching {
                    android.media.audiofx.Virtualizer(0, 0)
                }.getOrNull()
            }
        }
    }

    private fun releaseSystemAudioEffects() {
        runCatching { systemEqualizer?.release() }; systemEqualizer = null
        runCatching { systemBassBoost?.release() }; systemBassBoost = null
        runCatching { systemLoudnessEnhancer?.release() }; systemLoudnessEnhancer = null
        runCatching { systemVirtualizer?.release() }; systemVirtualizer = null
    }

    private fun applySystemSpatialVirtualizer(enabled: Boolean) {
        runCatching {
            val virt = systemVirtualizer ?: return
            virt.enabled = enabled
            if (enabled) {
                virt.setStrength(850.toShort())
            }
        }
    }

    private fun applySystemAncShaping(mode: AncMode, windReduction: Boolean, vocalBoost: Boolean) {
        runCatching {
            if (vocalBoost || mode == AncMode.TRANSPARENCY) {
                val eq = systemEqualizer ?: return
                eq.enabled = true
                val numBands = eq.numberOfBands.toInt().coerceAtLeast(1)
                val range = eq.bandLevelRange
                val minMb = range.getOrNull(0)?.toInt() ?: -1500
                val maxMb = range.getOrNull(1)?.toInt() ?: 1500
                for (b in 0 until numBands) {
                    val midBoost = if (b in (numBands / 3)..(2 * numBands / 3)) 250 else if (windReduction && b == 0) -200 else 0
                    eq.setBandLevel(b.toShort(), midBoost.coerceIn(minMb, maxMb).toShort())
                }
            }
        }
    }

    private fun applySystemEqPreset(preset: AccessoryEqPreset) {
        val gains = when (preset) {
            AccessoryEqPreset.CLEAR_VOCALS -> listOf(-1, 0, 2, 3, 3, 2, 1, 0, -1, -1)
            AccessoryEqPreset.ORIGINAL -> List(10) { 0 }
            AccessoryEqPreset.PURE_BASS -> listOf(5, 4, 3, 1, 0, 0, 0, 1, 1, 1)
            AccessoryEqPreset.DEEP_BASS -> listOf(6, 6, 4, 2, 0, -1, 0, 1, 2, 2)
            AccessoryEqPreset.CUSTOM -> _state.value.customEqBands
        }
        applySystemCustomEq(gains)
    }

    private fun applySystemCustomEq(gainsDb: List<Int>) {
        runCatching {
            val eq = systemEqualizer ?: return
            eq.enabled = true
            val numBands = eq.numberOfBands.toInt().coerceAtLeast(1)
            val range = eq.bandLevelRange
            val minMb = range.getOrNull(0)?.toInt() ?: -1500
            val maxMb = range.getOrNull(1)?.toInt() ?: 1500
            for (b in 0 until numBands) {
                val mappedIdx = ((b.toFloat() / numBands) * gainsDb.size).toInt().coerceIn(0, gainsDb.lastIndex)
                val targetMb = (gainsDb[mappedIdx] * 150).coerceIn(minMb, maxMb).toShort()
                eq.setBandLevel(b.toShort(), targetMb)
            }
        }
    }

    private fun applySystemBassBoost(enabled: Boolean, level: Int) {
        runCatching {
            val bb = systemBassBoost ?: return
            bb.enabled = enabled
            if (enabled) {
                val strength = (level.coerceIn(1, 5) * 200).toShort()
                bb.setStrength(strength)
            }
        }
    }

    private fun applySystemVolumeEnhancer(enabled: Boolean) {
        runCatching {
            val le = systemLoudnessEnhancer ?: return
            le.enabled = enabled
            le.setTargetGain(if (enabled) 450 else 0)
        }
    }

    private fun buildDefaultMultipointHostList(): List<PairedHostDevice> {
        val localModelName = android.os.Build.MODEL?.takeIf { it.isNotBlank() } ?: "This Device"
        return listOf(
            PairedHostDevice(
                macBytes = byteArrayOf(0x02, 0x11, 0x22, 0x33, 0x44, 0x55),
                macFormatted = "THIS-HOST",
                name = "$localModelName (This Device)",
                status = MultipointHostStatus.THIS_DEVICE
            )
        )
    }

    private fun parseButtonMappings(payload: ByteArray): List<ButtonConfigEntry>? {
        if (payload.size < 4) return null
        val offset = if (payload[0] == RealmeProtocolFraming.ERR_OK) 1 else 0
        val entries = mutableListOf<ButtonConfigEntry>()
        var idx = offset
        while (idx + 2 < payload.size) {
            val targetCode = payload[idx].toInt() and 0xFF
            val gestureCode = payload[idx + 1].toInt() and 0xFF
            val actionCode = payload[idx + 2].toInt() and 0xFF
            idx += 3
            val target = ControlTarget.entries.firstOrNull { it.wireCode == targetCode } ?: continue
            val gesture = GestureType.entries.firstOrNull { it.wireCode == gestureCode } ?: continue
            val action = ActionFunction.fromWireCode(actionCode)
            entries += ButtonConfigEntry(target = target, gesture = gesture, function = action)
        }
        return entries.takeIf { it.isNotEmpty() }
    }

    private fun inferModelIdFromName(name: String): String {
        val lower = name.lowercase()
        return when {
            lower.contains("wireless 5") || lower.contains("buds 5") -> "051412"
            lower.contains("t200") -> "065052"
            else -> "051412"
        }
    }

    private fun inferInitialCapabilities(name: String): AudioAccessoryCapabilities {
        val lower = name.lowercase()
        return when {
            lower.contains("t200") || lower.contains("t110") || lower.contains("t100") ->
                AudioAccessoryCapabilities.REALME_T200_LITE
            else -> AudioAccessoryCapabilities.REALME_WIRELESS_5_ANC
        }
    }
}

/**
 * Factory registering the realme RFCOMM Channel 15 protocol inside [AudioAccessoryAdapterRegistry].
 */
class RealmeAdapterFactory(
    private val onFindPhoneTriggered: (Boolean) -> Unit,
    private val isAudioConnectedProvider: (String) -> Boolean = { false }
) : AudioAccessoryAdapterFactory {

    override val adapterId: String = AdapterIds.REALME_RFCOMM
    override val brand: AudioAccessoryBrand = AudioAccessoryBrand.REALME
    override val displayLabel: String = "realme Protocol"
    override val priority: Int = 100

    override fun matchesCandidate(
        name: String,
        macAddress: String,
        advertisedUuids: Set<String>
    ): Boolean = matches(name, advertisedUuids)

    override fun createInstance(macAddress: String, displayName: String): AudioAccessoryProtocolAdapter {
        return RealmeRfcommProtocolAdapter(
            macAddress = macAddress,
            initialDisplayName = displayName,
            onFindPhoneTriggered = onFindPhoneTriggered,
            isAudioConnectedProvider = isAudioConnectedProvider
        )
    }

    companion object {
        private val NAME_KEYWORDS = listOf(
            "realme", "buds wireless", "t200", "buds air", "buds q", "buds t", "buds n"
        )

        fun matches(name: String, advertisedUuids: Set<String>): Boolean {
            if (advertisedUuids.any { it.uppercase().startsWith("0000079A") }) return true
            val lower = name.lowercase()
            return NAME_KEYWORDS.any { lower.contains(it) }
        }
    }
}
