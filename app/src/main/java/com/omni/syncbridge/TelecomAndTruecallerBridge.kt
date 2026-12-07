package com.omni.syncbridge

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.TelecomManager
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.omni.syncbridge.service.BridgeInCallService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class CallBridgeState(
    val isTruecallerHarvesterEnabled: Boolean = true,
    val activeCall: ControlPacket.CallEventPacket? = null,
    val recentCalls: List<ControlPacket.CallEventPacket> = emptyList(),
    val selectedAudioRoute: AudioRouteTarget = AudioRouteTarget.AUTO,
    val selectedSimSlotIndex: Int = -1,
    val isMuted: Boolean = false,
    val isSpeakerphoneOn: Boolean = false,
    val isBluetoothScoOn: Boolean = false,
    val isOnHold: Boolean = false,
    val callDurationSec: Int = 0,
    val contactSourceName: String? = activeCall?.contactName,
    val cnapSourceName: String? = activeCall?.cnapName,
    val truecallerSourceName: String? = activeCall?.truecallerName,
    val truecallerSpamLabel: String? = if (activeCall?.isSpam == true) "SPAM WARNING" else null,
    val isSpamWarning: Boolean = activeCall?.isSpam == true,
    val isHostDefaultDialer: Boolean = activeCall?.isHostDefaultDialer ?: true,
    val lastHarvestSource: String? = null,
    val lastControlStatus: String = "Telecom bridge ready"
) {
    val activeAudioRoute: AudioRouteTarget get() = selectedAudioRoute
}

/**
 * Orchestrates Outgoing & Incoming Call Control, Dual-SIM account selection,
 * the 3-Source Caller Name Harvester (Contacts + Indian Telecom CNAP + Truecaller Lite + System Dialer scraping),
 * Android 8.0–15 non-root Call Answer/Hangup via cached Dialer Notification [android.app.PendingIntent]s,
 * live hardware state sync (Speaker/Bluetooth/Mute/Hold/Duration/DTMF), and 4-Mode Call Audio Routing.
 */
class TelecomAndTruecallerBridge(
    private val context: Context,
    private val headphoneController: HeadphoneMultipointController,
    private val onSendPacket: (ControlPacket) -> Boolean,
    private val onCallEnded: () -> Unit = {},
    private val onHostIncomingCallHook: (ControlPacket.CallEventPacket) -> Unit = {},
    private val onRemoteIncomingCallHook: (ControlPacket.CallEventPacket) -> Unit = {},
    private val onCallTerminatedHook: (String) -> Unit = {}
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val telecomManager: TelecomManager? =
        context.getSystemService(TelecomManager::class.java)

    private val audioManager: AudioManager? =
        context.getSystemService(AudioManager::class.java)

    private val _state = MutableStateFlow(CallBridgeState())
    val state: StateFlow<CallBridgeState> = _state.asStateFlow()

    private var harvestCollectorJob: Job? = null
    private var durationTickerJob: Job? = null

    @Volatile
    private var truecallerHarvesterEnabled: Boolean = true
    private var dtmfToneGenerator: ToneGenerator? = null
    private val dtmfLock = Any()

    private var phoneStateReceiverRegistered = false
    private val phoneStateReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != android.telephony.TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
            val stateStr = intent.getStringExtra(android.telephony.TelephonyManager.EXTRA_STATE)
            @Suppress("DEPRECATION")
            val incomingNumber = intent.getStringExtra(android.telephony.TelephonyManager.EXTRA_INCOMING_NUMBER)
                ?.trim()
                .orEmpty()
            val cur = _state.value.activeCall

            when (stateStr) {
                android.telephony.TelephonyManager.EXTRA_STATE_RINGING -> {
                    val number = incomingNumber.ifBlank { cur?.phoneNumber ?: "Incoming Call" }
                    val callId = cur?.callId ?: "ring-${System.currentTimeMillis()}"
                    handleLocalTelecomCallUpdate(
                        callId = callId,
                        callState = CallSyncState.RINGING,
                        phoneNumber = number,
                        cnapName = cur?.cnapName
                    )
                }
                android.telephony.TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                    val number = incomingNumber.ifBlank { cur?.phoneNumber ?: "Active Call" }
                    val callId = cur?.callId ?: "active-${System.currentTimeMillis()}"
                    handleLocalTelecomCallUpdate(
                        callId = callId,
                        callState = CallSyncState.ACTIVE,
                        phoneNumber = number,
                        cnapName = cur?.cnapName
                    )
                }
                android.telephony.TelephonyManager.EXTRA_STATE_IDLE -> {
                    if (cur != null) {
                        handleLocalTelecomCallUpdate(
                            callId = cur.callId,
                            callState = CallSyncState.DISCONNECTED,
                            phoneNumber = cur.phoneNumber
                        )
                    }
                }
            }
        }
    }

    fun start() {
        BridgeInCallService.onCallSnapshotCallback = { packet ->
            handleLocalTelecomCallUpdate(
                callId = packet.callId,
                callState = packet.state,
                phoneNumber = packet.phoneNumber,
                cnapName = packet.cnapName
            )
        }

        CallNotificationListener.onEventCallback = { event ->
            onTruecallerHarvested(event)
        }

        CallNotificationListener.onCallEndedCallback = {
            _state.value.activeCall?.let { cur ->
                handleLocalTelecomCallUpdate(
                    callId = cur.callId,
                    callState = CallSyncState.DISCONNECTED,
                    phoneNumber = cur.phoneNumber
                )
            }
        }

        if (!phoneStateReceiverRegistered) {
            runCatching {
                val filter = android.content.IntentFilter(android.telephony.TelephonyManager.ACTION_PHONE_STATE_CHANGED)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.registerReceiver(phoneStateReceiver, filter, Context.RECEIVER_EXPORTED)
                } else {
                    context.registerReceiver(phoneStateReceiver, filter)
                }
                phoneStateReceiverRegistered = true
            }
        }

        if (harvestCollectorJob?.isActive != true) {
            harvestCollectorJob = scope.launch {
                CallNotificationListener.harvestEvents.collect { event ->
                    onTruecallerHarvested(event)
                }
            }
        }
    }

    fun stop() {
        BridgeInCallService.onCallSnapshotCallback = null
        CallNotificationListener.onEventCallback = null
        CallNotificationListener.onCallEndedCallback = null
        if (phoneStateReceiverRegistered) {
            runCatching { context.unregisterReceiver(phoneStateReceiver) }
            phoneStateReceiverRegistered = false
        }
        harvestCollectorJob?.cancel()
        harvestCollectorJob = null
        stopDurationTicker()
    }

    fun destroy() {
        stop()
        synchronized(dtmfLock) {
            runCatching { dtmfToneGenerator?.release() }
            dtmfToneGenerator = null
        }
        scope.cancel()
    }

    fun setTruecallerHarvesterEnabled(enabled: Boolean) {
        truecallerHarvesterEnabled = enabled
        _state.value = _state.value.copy(
            isTruecallerHarvesterEnabled = enabled,
            lastControlStatus = if (enabled) {
                "Truecaller Harvester enabled"
            } else {
                "Truecaller Harvester paused by Power Saver"
            }
        )
    }

    fun setSelectedSimSlotIndex(slotIndex: Int) {
        _state.value = _state.value.copy(selectedSimSlotIndex = slotIndex.coerceIn(-1, 1))
    }

    // =========================================================================
    // 1. Outgoing & Incoming Call Control (SIM Host + Secondary Companion)
    // =========================================================================

    fun sendCallActionToHost(
        cmd: CallActionType,
        dialNumber: String? = null,
        audioRoute: AudioRouteTarget = _state.value.selectedAudioRoute,
        dtmfDigit: String? = null,
        simSlotIndex: Int = _state.value.selectedSimSlotIndex
    ): Boolean {
        val packet = ControlPacket.CallActionCommand(
            cmd = cmd,
            dialNumber = dialNumber,
            audioRoute = audioRoute,
            dtmfDigit = dtmfDigit,
            simSlotIndex = simSlotIndex
        )
        val sent = onSendPacket(packet)

        val currentCall = _state.value.activeCall
        val shouldClearLocalCall = (cmd == CallActionType.REJECT || cmd == CallActionType.HANGUP)
        val updatedRecent = if (shouldClearLocalCall && currentCall != null) {
            val disconnectedPacket = currentCall.copy(state = CallSyncState.DISCONNECTED)
            (listOf(disconnectedPacket) + _state.value.recentCalls).distinctBy { it.callId }.take(15)
        } else {
            _state.value.recentCalls
        }

        val nextMute = when (cmd) {
            CallActionType.MUTE -> true
            CallActionType.UNMUTE -> false
            else -> _state.value.isMuted
        }
        val nextHold = when (cmd) {
            CallActionType.HOLD -> true
            CallActionType.UNHOLD, CallActionType.ANSWER -> false
            else -> _state.value.isOnHold
        }
        val nextSpeaker = if (cmd == CallActionType.SWITCH_AUDIO_ROUTE) {
            audioRoute == AudioRouteTarget.SPEAKER
        } else {
            _state.value.isSpeakerphoneOn
        }
        val nextBtSco = if (cmd == CallActionType.SWITCH_AUDIO_ROUTE) {
            audioRoute == AudioRouteTarget.BLUETOOTH_HEADSET
        } else {
            _state.value.isBluetoothScoOn
        }

        val updatedActiveCall = when {
            shouldClearLocalCall -> null
            cmd == CallActionType.ANSWER && currentCall != null ->
                currentCall.copy(state = CallSyncState.ACTIVE, isOnHold = false)
            cmd == CallActionType.HOLD && currentCall != null ->
                currentCall.copy(state = CallSyncState.HOLDING, isOnHold = true)
            cmd == CallActionType.UNHOLD && currentCall != null ->
                currentCall.copy(state = CallSyncState.ACTIVE, isOnHold = false)
            else -> currentCall?.copy(
                isMuted = nextMute,
                isOnHold = nextHold,
                isSpeakerphoneOn = nextSpeaker,
                isBluetoothScoOn = nextBtSco
            )
        }

        if (shouldClearLocalCall) {
            stopDurationTicker()
        } else if (updatedActiveCall?.state == CallSyncState.ACTIVE) {
            ensureDurationTickerRunning()
        } else if (updatedActiveCall?.state == CallSyncState.HOLDING) {
            durationTickerJob?.cancel()
            durationTickerJob = null
        }

        _state.value = _state.value.copy(
            activeCall = updatedActiveCall,
            recentCalls = updatedRecent,
            selectedAudioRoute = audioRoute,
            isMuted = nextMute,
            isSpeakerphoneOn = nextSpeaker,
            isBluetoothScoOn = nextBtSco,
            isOnHold = nextHold,
            callDurationSec = if (shouldClearLocalCall) 0 else _state.value.callDurationSec,
            lastControlStatus = if (sent) {
                "Sent $cmd ${dialNumber ?: dtmfDigit.orEmpty()} to SIM Host".trim()
            } else {
                "In-App Remote Call $cmd ${dialNumber ?: dtmfDigit.orEmpty()} (awaiting SIM Host link)".trim()
            }
        )
        return sent
    }

    fun sendDtmfDigit(digit: Char): Boolean {
        val validDigits = "0123456789*#"
        if (digit !in validDigits) return false
        val primaryCall = BridgeInCallService.currentPrimaryCall
        if (primaryCall != null) {
            runCatching {
                primaryCall.playDtmfTone(digit)
                primaryCall.stopDtmfTone()
            }
            _state.value = _state.value.copy(lastControlStatus = "Sent DTMF '$digit'")
            return true
        }
        return sendCallActionToHost(
            cmd = CallActionType.SEND_DTMF,
            dtmfDigit = digit.toString()
        )
    }

    fun dialFromCompanion(
        rawNumber: String,
        audioRoute: AudioRouteTarget = _state.value.selectedAudioRoute,
        contactNameHint: String? = null,
        simSlotIndex: Int = _state.value.selectedSimSlotIndex
    ) {
        val cleaned = rawNumber.trim()
        if (cleaned.isEmpty()) return

        val callId = "dial-${System.currentTimeMillis()}"
        headphoneController.onCompanionOutgoingDial(callId = callId)

        val resolvedContact = contactNameHint?.takeIf { it.isNotBlank() } ?: lookupContactName(cleaned)
        val inAppDialPacket = ControlPacket.CallEventPacket(
            state = CallSyncState.DIALING,
            phoneNumber = cleaned,
            contactName = resolvedContact,
            cnapName = null,
            truecallerName = null,
            isSpam = false,
            callId = callId,
            timestampMs = System.currentTimeMillis(),
            simSlotIndex = simSlotIndex
        )

        val sentToRemote = sendCallActionToHost(
            cmd = CallActionType.DIAL,
            dialNumber = cleaned,
            audioRoute = audioRoute,
            simSlotIndex = simSlotIndex
        )

        _state.value = _state.value.copy(
            activeCall = inAppDialPacket,
            contactSourceName = resolvedContact,
            cnapSourceName = null,
            truecallerSourceName = null,
            isSpamWarning = false,
            truecallerSpamLabel = null,
            callDurationSec = 0,
            isOnHold = false,
            lastControlStatus = if (sentToRemote) {
                val simNote = if (simSlotIndex >= 0) " (SIM ${simSlotIndex + 1})" else ""
                "Remote dialing $cleaned$simNote on SIM Host"
            } else {
                "Remote dialing $cleaned (connect SIM Host over Bluetooth/Wi-Fi to place cellular call)"
            }
        )
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun handleIncomingCallAction(command: ControlPacket.CallActionCommand): Boolean {
        return when (command.cmd) {
            CallActionType.DIAL -> {
                val number = command.dialNumber?.trim().orEmpty()
                if (number.isEmpty()) return false
                if (command.audioRoute != AudioRouteTarget.AUTO) {
                    applyCallAudioRoute(command.audioRoute)
                }
                handleLocalTelecomCallUpdate(
                    callId = "sim-dial-${System.currentTimeMillis()}",
                    callState = CallSyncState.DIALING,
                    phoneNumber = number,
                    simSlotIndex = command.simSlotIndex
                )
                executeDialIntent(number, command.simSlotIndex)
            }

            CallActionType.ANSWER -> {
                CallNotificationListener.muteLocalRingerStream(context)
                val activeInCall = BridgeInCallService.currentPrimaryCall
                val answered = runCatching {
                    var ok = false
                    if (activeInCall != null) {
                        runCatching {
                            activeInCall.answer(Call.Details.CAPABILITY_SUPPORTS_VT_LOCAL_RX and 0)
                            ok = true
                        }
                    }
                    if (!ok && hasPermission(Manifest.permission.ANSWER_PHONE_CALLS)) {
                        runCatching {
                            telecomManager?.acceptRingingCall()
                            ok = true
                        }
                    }
                    if (!ok && CallNotificationListener.triggerCachedDialerAnswer()) {
                        ok = true
                    }
                    if (!ok && AutoBypassAccessibilityService.clickCallActionButton(isAnswer = true)) {
                        ok = true
                    }
                    if (!ok && dispatchMediaHeadsetHookKey()) {
                        ok = true
                    }
                    ok
                }.getOrDefault(false)

                if (command.audioRoute != AudioRouteTarget.AUTO) {
                    applyCallAudioRoute(command.audioRoute)
                }
                _state.value.activeCall?.let { current ->
                    handleLocalTelecomCallUpdate(
                        callId = current.callId,
                        callState = CallSyncState.ACTIVE,
                        phoneNumber = current.phoneNumber,
                        cnapName = current.cnapName
                    )
                }
                _state.value = _state.value.copy(
                    isOnHold = false,
                    lastControlStatus = if (answered) "Answered ringing call" else "Answer call dispatched"
                )
                answered
            }

            CallActionType.REJECT, CallActionType.HANGUP -> {
                CallNotificationListener.muteLocalRingerStream(context)
                val activeInCall = BridgeInCallService.currentPrimaryCall
                val ended = runCatching {
                    var ok = false
                    if (activeInCall != null) {
                        runCatching {
                            if (activeInCall.state == Call.STATE_RINGING) {
                                activeInCall.reject(false, null)
                            } else {
                                activeInCall.disconnect()
                            }
                            ok = true
                        }
                    }
                    if (!ok && (hasPermission(Manifest.permission.ANSWER_PHONE_CALLS) || Build.VERSION.SDK_INT < Build.VERSION_CODES.P)) {
                        ok = endCallCompat(telecomManager)
                    }
                    if (!ok && CallNotificationListener.triggerCachedDialerHangup()) {
                        ok = true
                    }
                    if (!ok && AutoBypassAccessibilityService.clickCallActionButton(isAnswer = false)) {
                        ok = true
                    }
                    ok
                }.getOrDefault(false)

                _state.value.activeCall?.let { current ->
                    handleLocalTelecomCallUpdate(
                        callId = current.callId,
                        callState = CallSyncState.DISCONNECTED,
                        phoneNumber = current.phoneNumber,
                        cnapName = current.cnapName
                    )
                }
                stopDurationTicker()
                _state.value = _state.value.copy(
                    activeCall = null,
                    isOnHold = false,
                    callDurationSec = 0,
                    lastControlStatus = if (ended) "Call terminated (${command.cmd})" else "End call dispatched"
                )
                ended
            }

            CallActionType.HOLD -> {
                val primaryCall = BridgeInCallService.currentPrimaryCall
                if (primaryCall != null) {
                    runCatching { primaryCall.hold() }
                } else {
                    CallNotificationListener.triggerCachedDialerHold()
                }
                durationTickerJob?.cancel()
                durationTickerJob = null
                _state.value = _state.value.copy(
                    isOnHold = true,
                    lastControlStatus = "Call placed on hold"
                )
                _state.value.activeCall?.let { current ->
                    handleLocalTelecomCallUpdate(
                        callId = current.callId,
                        callState = CallSyncState.HOLDING,
                        phoneNumber = current.phoneNumber,
                        cnapName = current.cnapName
                    )
                }
                true
            }

            CallActionType.UNHOLD -> {
                val primaryCall = BridgeInCallService.currentPrimaryCall
                if (primaryCall != null) {
                    runCatching { primaryCall.unhold() }
                } else {
                    CallNotificationListener.triggerCachedDialerHold()
                }
                _state.value = _state.value.copy(
                    isOnHold = false,
                    lastControlStatus = "Call resumed"
                )
                _state.value.activeCall?.let { current ->
                    handleLocalTelecomCallUpdate(
                        callId = current.callId,
                        callState = CallSyncState.ACTIVE,
                        phoneNumber = current.phoneNumber,
                        cnapName = current.cnapName
                    )
                }
                true
            }

            CallActionType.MUTE -> {
                if (_state.value.activeCall?.state == CallSyncState.RINGING) {
                    CallNotificationListener.muteLocalRingerStream(context)
                }
                setMicrophoneMuted(true)
                broadcastUpdatedHardwareFlags()
                true
            }

            CallActionType.UNMUTE -> {
                setMicrophoneMuted(false)
                broadcastUpdatedHardwareFlags()
                true
            }

            CallActionType.SWITCH_AUDIO_ROUTE -> {
                applyCallAudioRoute(command.audioRoute)
                broadcastUpdatedHardwareFlags()
                true
            }

            CallActionType.SEND_DTMF -> {
                val digit = command.dtmfDigit?.firstOrNull() ?: return false
                val primaryCall = BridgeInCallService.currentPrimaryCall
                if (primaryCall != null) {
                    runCatching {
                        primaryCall.playDtmfTone(digit)
                        primaryCall.stopDtmfTone()
                    }
                } else {
                    playLocalDtmfFeedback(digit)
                }
                _state.value = _state.value.copy(lastControlStatus = "DTMF '$digit' sent")
                true
            }
        }
    }

    private fun dispatchMediaHeadsetHookKey(): Boolean {
        val am = audioManager ?: return false
        return runCatching {
            val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_HEADSETHOOK)
            val up = KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_HEADSETHOOK)
            am.dispatchMediaKeyEvent(down)
            am.dispatchMediaKeyEvent(up)
            true
        }.getOrDefault(false)
    }

    private fun playLocalDtmfFeedback(digit: Char) {
        val toneType = when (digit) {
            '0' -> ToneGenerator.TONE_DTMF_0
            '1' -> ToneGenerator.TONE_DTMF_1
            '2' -> ToneGenerator.TONE_DTMF_2
            '3' -> ToneGenerator.TONE_DTMF_3
            '4' -> ToneGenerator.TONE_DTMF_4
            '5' -> ToneGenerator.TONE_DTMF_5
            '6' -> ToneGenerator.TONE_DTMF_6
            '7' -> ToneGenerator.TONE_DTMF_7
            '8' -> ToneGenerator.TONE_DTMF_8
            '9' -> ToneGenerator.TONE_DTMF_9
            '*' -> ToneGenerator.TONE_DTMF_S
            '#' -> ToneGenerator.TONE_DTMF_P
            else -> return
        }
        runCatching {
            synchronized(dtmfLock) {
                if (dtmfToneGenerator == null) {
                    dtmfToneGenerator = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 50)
                }
                dtmfToneGenerator?.startTone(toneType, 150)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun executeDialIntent(phoneNumber: String, simSlotIndex: Int = -1): Boolean {
        val cleaned = phoneNumber.trim()
        if (cleaned.isEmpty()) return false
        if (!hasPermission(Manifest.permission.CALL_PHONE)) {
            _state.value = _state.value.copy(
                lastControlStatus = "SIM Host requires CALL_PHONE permission to place call to $cleaned"
            )
            return false
        }
        return runCatching {
            val uri = Uri.fromParts("tel", cleaned, null)
            val tm = telecomManager
            if (tm != null) {
                val extras = Bundle()
                if (simSlotIndex >= 0 && hasPermission(Manifest.permission.READ_PHONE_STATE)) {
                    runCatching {
                        val accounts = tm.callCapablePhoneAccounts
                        val targetAccount = accounts.getOrNull(simSlotIndex)
                        if (targetAccount != null) {
                            extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, targetAccount)
                        }
                    }
                }
                tm.placeCall(uri, extras)
            } else {
                val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(cleaned)}")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (simSlotIndex >= 0) {
                        putExtra("com.android.phone.force.slot", true)
                        putExtra("com.android.phone.extra.slot", simSlotIndex)
                        putExtra("slot", simSlotIndex)
                        putExtra("simSlot", simSlotIndex)
                    }
                }
                context.startActivity(intent)
            }
            val simNote = if (simSlotIndex >= 0) " on SIM ${simSlotIndex + 1}" else ""
            _state.value = _state.value.copy(
                lastControlStatus = "SIM Host placing cellular call to $cleaned$simNote"
            )
            true
        }.getOrElse { e ->
            _state.value = _state.value.copy(
                lastControlStatus = "SIM Host dial error: ${e.message}"
            )
            false
        }
    }

    // =========================================================================
    // 2. 3-Source Caller Name Harvester (Contacts + Indian CNAP + Truecaller Lite)
    // =========================================================================

    fun lookupContactName(phoneNumber: String): String? {
        val cleaned = phoneNumber.trim()
        if (cleaned.isEmpty() || !hasPermission(Manifest.permission.READ_CONTACTS)) return null
        val lookupUri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(cleaned)
        )
        return runCatching {
            context.contentResolver.query(
                lookupUri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)?.takeIf { it.isNotBlank() }
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun readHardwareAudioFlags(): Triple<Boolean, Boolean, Boolean> {
        val am = audioManager ?: return Triple(
            _state.value.isSpeakerphoneOn,
            _state.value.isBluetoothScoOn,
            _state.value.isMuted
        )
        val inCallAudio = BridgeInCallService.activeInstance?.callAudioState
        val speaker = if (inCallAudio != null) {
            inCallAudio.route == CallAudioState.ROUTE_SPEAKER
        } else {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    am.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || am.isSpeakerphoneOn
                } else {
                    am.isSpeakerphoneOn
                }
            }.getOrDefault(_state.value.isSpeakerphoneOn)
        }
        val btSco = if (inCallAudio != null) {
            inCallAudio.route == CallAudioState.ROUTE_BLUETOOTH
        } else {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val type = am.communicationDevice?.type
                    type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        am.isBluetoothScoOn
                } else {
                    am.isBluetoothScoOn
                }
            }.getOrDefault(_state.value.isBluetoothScoOn)
        }
        val muted = runCatching {
            inCallAudio?.isMuted ?: am.isMicrophoneMute
        }.getOrDefault(_state.value.isMuted)
        return Triple(speaker, btSco, muted)
    }

    private fun broadcastUpdatedHardwareFlags() {
        val current = _state.value.activeCall ?: return
        val (speaker, btSco, muted) = readHardwareAudioFlags()
        val updated = current.copy(
            isSpeakerphoneOn = speaker,
            isBluetoothScoOn = btSco,
            isMuted = muted,
            isOnHold = _state.value.isOnHold,
            callDurationSec = _state.value.callDurationSec
        )
        onSendPacket(updated)
        _state.value = _state.value.copy(
            activeCall = updated,
            isSpeakerphoneOn = speaker,
            isBluetoothScoOn = btSco,
            isMuted = muted
        )
    }

    private fun ensureDurationTickerRunning() {
        if (durationTickerJob?.isActive == true) return
        durationTickerJob = scope.launch {
            while (isActive) {
                delay(1_000L)
                val currentCall = _state.value.activeCall
                if (currentCall == null || currentCall.state != CallSyncState.ACTIVE) {
                    break
                }
                val nextDuration = _state.value.callDurationSec + 1
                _state.value = _state.value.copy(
                    callDurationSec = nextDuration,
                    activeCall = currentCall.copy(callDurationSec = nextDuration)
                )
            }
        }
    }

    private fun stopDurationTicker() {
        durationTickerJob?.cancel()
        durationTickerJob = null
    }

    fun handleLocalTelecomCallUpdate(
        callId: String,
        callState: CallSyncState,
        phoneNumber: String,
        cnapName: String? = null,
        truecallerOverride: String? = null,
        isSpamOverride: Boolean? = null,
        simSlotIndex: Int = -1
    ): ControlPacket.CallEventPacket {
        val current = _state.value.activeCall
        val resolvedNumber = phoneNumber.ifBlank { current?.phoneNumber.orEmpty() }
        val contactName = lookupContactName(resolvedNumber) ?: current?.contactName
        val resolvedCnap = cnapName?.takeIf { it.isNotBlank() } ?: current?.cnapName
        val resolvedTruecaller = sanitizeTruecallerCandidateName(truecallerOverride)
            ?: current?.truecallerName
        val resolvedSpam = isSpamOverride ?: current?.isSpam ?: false

        val (speaker, btSco, muted) = readHardwareAudioFlags()
        val isOnHold = callState == CallSyncState.HOLDING
        val isEnded = callState == CallSyncState.IDLE || callState == CallSyncState.DISCONNECTED
        val durationSec = if (isEnded) 0 else _state.value.callDurationSec

        if (isEnded) {
            stopDurationTicker()
        } else if (callState == CallSyncState.ACTIVE) {
            ensureDurationTickerRunning()
        } else if (callState == CallSyncState.HOLDING) {
            durationTickerJob?.cancel()
            durationTickerJob = null
        }

        val packet = ControlPacket.CallEventPacket(
            state = callState,
            phoneNumber = resolvedNumber.ifBlank { "Unknown" },
            contactName = contactName,
            cnapName = resolvedCnap,
            truecallerName = resolvedTruecaller,
            isSpam = resolvedSpam,
            callId = callId.ifBlank { current?.callId ?: "call-${System.currentTimeMillis()}" },
            timestampMs = System.currentTimeMillis(),
            isSpeakerphoneOn = speaker,
            isBluetoothScoOn = btSco,
            isMuted = muted,
            isOnHold = isOnHold,
            callDurationSec = durationSec,
            simSlotIndex = if (simSlotIndex >= 0) simSlotIndex else (current?.simSlotIndex ?: -1)
        )

        onSendPacket(packet)
        headphoneController.onCallStateUpdated(packet.callId, callState)
        if (callState == CallSyncState.RINGING) {
            onHostIncomingCallHook(packet)
        } else if (isEnded) {
            onCallTerminatedHook(packet.callId)
        }

        val updatedRecent = if (isEnded) {
            onCallEnded()
            (listOf(packet) + _state.value.recentCalls).distinctBy { it.callId }.take(15)
        } else {
            _state.value.recentCalls
        }

        val harvestSource = when {
            !resolvedTruecaller.isNullOrBlank() -> "Source 3: Truecaller ($resolvedTruecaller)"
            !resolvedCnap.isNullOrBlank() -> "Source 2: Telecom CNAP ($resolvedCnap)"
            !contactName.isNullOrBlank() -> "Source 1: Contacts ($contactName)"
            else -> "Raw Number (${packet.phoneNumber})"
        }

        _state.value = _state.value.copy(
            activeCall = if (isEnded) null else packet,
            recentCalls = updatedRecent,
            isSpeakerphoneOn = speaker,
            isBluetoothScoOn = btSco,
            isMuted = muted,
            isOnHold = isOnHold,
            callDurationSec = durationSec,
            contactSourceName = contactName,
            cnapSourceName = resolvedCnap,
            truecallerSourceName = resolvedTruecaller,
            isSpamWarning = resolvedSpam,
            truecallerSpamLabel = if (resolvedSpam) "SPAM WARNING" else null,
            lastHarvestSource = harvestSource,
            lastControlStatus = "Call ${callState.name}: ${resolveBestDisplayName(packet)}"
        )

        return packet
    }

    fun onTruecallerHarvested(event: TruecallerHarvestEvent) {
        if (!truecallerHarvesterEnabled) return
        val rawCandidate = sanitizeTruecallerCandidateName(event.callerName)
        val isPhoneOnly = event.callerName.all { it.isDigit() || it == '+' || it == '-' || it == ' ' || it == '(' || it == ')' }
        val active = _state.value.activeCall
        val number = event.phoneNumber?.takeIf { it.isNotBlank() }
            ?: (if (isPhoneOnly) event.callerName.trim() else null)
            ?: active?.phoneNumber
            ?: "Unknown"

        val sanitizedCallerName = if (isPhoneOnly) null else rawCandidate
        val callId = active?.callId ?: "tc-${event.timestampMs}"
        val callState = event.detectedCallState.takeIf { it != CallSyncState.IDLE }
            ?: active?.state
            ?: CallSyncState.RINGING

        val resolvedContact = lookupContactName(number) ?: active?.contactName
        val (speaker, btSco, muted) = readHardwareAudioFlags()
        val updatedPacket = ControlPacket.CallEventPacket(
            state = callState,
            phoneNumber = number,
            contactName = resolvedContact,
            cnapName = active?.cnapName,
            truecallerName = sanitizedCallerName ?: active?.truecallerName,
            isSpam = event.isSpam || (active?.isSpam == true),
            callId = callId,
            timestampMs = event.timestampMs,
            isSpeakerphoneOn = speaker,
            isBluetoothScoOn = btSco,
            isMuted = muted,
            isOnHold = _state.value.isOnHold,
            callDurationSec = _state.value.callDurationSec,
            isHostDefaultDialer = event.isHostDefaultDialer && BridgeInCallService.activeInstance != null
        )

        onSendPacket(updatedPacket)
        if (callState == CallSyncState.RINGING) {
            onHostIncomingCallHook(updatedPacket)
        }

        _state.value = _state.value.copy(
            activeCall = updatedPacket,
            contactSourceName = resolvedContact,
            truecallerSourceName = updatedPacket.truecallerName,
            isSpamWarning = updatedPacket.isSpam,
            truecallerSpamLabel = if (updatedPacket.isSpam) "SPAM WARNING" else null,
            isHostDefaultDialer = updatedPacket.isHostDefaultDialer,
            lastHarvestSource = "Source 3 (${event.source}): ${updatedPacket.truecallerName ?: number}",
            lastControlStatus = if (updatedPacket.isSpam) {
                "Truecaller SPAM WARNING for ${updatedPacket.truecallerName ?: number}"
            } else {
                "Harvested Caller ID: ${updatedPacket.truecallerName ?: number}"
            }
        )
    }

    fun onRemoteCallEventReceived(packet: ControlPacket.CallEventPacket) {
        val isEnded = packet.state == CallSyncState.IDLE || packet.state == CallSyncState.DISCONNECTED
        headphoneController.onCallStateUpdated(packet.callId, packet.state)

        if (isEnded) {
            stopDurationTicker()
            cancelRemoteCallDndBypassNotification()
            onCallTerminatedHook(packet.callId)
        } else if (packet.state == CallSyncState.RINGING) {
            postRemoteCallDndBypassNotification(packet)
            onRemoteIncomingCallHook(packet)
        } else if (packet.state == CallSyncState.ACTIVE) {
            cancelRemoteCallDndBypassNotification()
            onCallTerminatedHook(packet.callId)
            ensureDurationTickerRunning()
        } else if (packet.state == CallSyncState.HOLDING) {
            durationTickerJob?.cancel()
            durationTickerJob = null
        }

        val updatedRecent = if (isEnded) {
            (listOf(packet) + _state.value.recentCalls).distinctBy { it.callId }.take(15)
        } else {
            _state.value.recentCalls
        }

        _state.value = _state.value.copy(
            activeCall = if (isEnded) null else packet,
            recentCalls = updatedRecent,
            isSpeakerphoneOn = if (isEnded) false else packet.isSpeakerphoneOn,
            isBluetoothScoOn = if (isEnded) false else packet.isBluetoothScoOn,
            isMuted = if (isEnded) false else packet.isMuted,
            isOnHold = if (isEnded) false else packet.isOnHold || packet.state == CallSyncState.HOLDING,
            callDurationSec = if (isEnded) 0 else maxOf(_state.value.callDurationSec, packet.callDurationSec),
            contactSourceName = if (isEnded) null else packet.contactName,
            cnapSourceName = if (isEnded) null else packet.cnapName,
            truecallerSourceName = if (isEnded) null else packet.truecallerName,
            isSpamWarning = if (isEnded) false else packet.isSpam,
            truecallerSpamLabel = if (!isEnded && packet.isSpam) "SPAM WARNING" else null,
            isHostDefaultDialer = packet.isHostDefaultDialer,
            lastHarvestSource = when {
                !packet.truecallerName.isNullOrBlank() -> "Truecaller: ${packet.truecallerName}"
                !packet.cnapName.isNullOrBlank() -> "CNAP: ${packet.cnapName}"
                !packet.contactName.isNullOrBlank() -> "Contacts: ${packet.contactName}"
                else -> packet.phoneNumber
            },
            lastControlStatus = "Remote Call ${packet.state.name}: ${resolveBestDisplayName(packet)}"
        )
    }

    @SuppressLint("MissingPermission")
    private fun postRemoteCallDndBypassNotification(packet: ControlPacket.CallEventPacket) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager ?: return
            val channelId = "omni_syncbridge_remote_calls_dnd_bypass"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = android.app.NotificationChannel(
                    channelId,
                    "Incoming Remote Calls (DND Bypass)",
                    android.app.NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "High-priority incoming call popup alerts that bypass Do Not Disturb"
                    setBypassDnd(true)
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                    enableVibration(true)
                }
                nm.createNotificationChannel(channel)
            }
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            }
            val pendingIntent = android.app.PendingIntent.getActivity(
                context,
                8811,
                openAppIntent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            val callerDisplay = resolveBestDisplayName(packet)
            val simSuffix = if (packet.simSlotIndex >= 0) " · SIM ${packet.simSlotIndex + 1}" else ""
            val notification = androidx.core.app.NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.sym_action_call)
                .setContentTitle("Incoming Call: $callerDisplay")
                .setContentText("${packet.phoneNumber}$simSuffix · Tap to answer or decline")
                .setPriority(androidx.core.app.NotificationCompat.PRIORITY_MAX)
                .setCategory(androidx.core.app.NotificationCompat.CATEGORY_CALL)
                .setVisibility(androidx.core.app.NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .setFullScreenIntent(pendingIntent, true)
                .build()
            nm.notify(8811, notification)
        }
    }

    private fun cancelRemoteCallDndBypassNotification() {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
            nm?.cancel(8811)
        }
    }

    // =========================================================================
    // 3. 4-Mode Call Audio Routing
    // =========================================================================

    @Suppress("DEPRECATION")
    fun applyCallAudioRoute(target: AudioRouteTarget) {
        val nextSpeaker = target == AudioRouteTarget.SPEAKER
        val nextBt = target == AudioRouteTarget.BLUETOOTH_HEADSET
        _state.value = _state.value.copy(
            selectedAudioRoute = target,
            isSpeakerphoneOn = nextSpeaker,
            isBluetoothScoOn = nextBt
        )

        val inCallService = BridgeInCallService.activeInstance
        if (inCallService != null) {
            val routeMask = when (target) {
                AudioRouteTarget.BLUETOOTH_HEADSET -> CallAudioState.ROUTE_BLUETOOTH
                AudioRouteTarget.SPEAKER -> CallAudioState.ROUTE_SPEAKER
                AudioRouteTarget.EARPIECE -> CallAudioState.ROUTE_WIRED_OR_EARPIECE
                AudioRouteTarget.BRIDGE_AUDIO_RELAY,
                AudioRouteTarget.AUTO -> CallAudioState.ROUTE_BLUETOOTH or CallAudioState.ROUTE_WIRED_OR_EARPIECE
            }
            runCatching { inCallService.setAudioRoute(routeMask) }
        }

        val am = audioManager ?: return
        runCatching {
            when (target) {
                AudioRouteTarget.SPEAKER -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val speaker = am.availableCommunicationDevices.firstOrNull {
                            it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                        }
                        if (speaker != null) am.setCommunicationDevice(speaker)
                    } else {
                        am.isSpeakerphoneOn = true
                    }
                }

                AudioRouteTarget.EARPIECE -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val earpiece = am.availableCommunicationDevices.firstOrNull {
                            it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                        }
                        if (earpiece != null) am.setCommunicationDevice(earpiece)
                    } else {
                        am.isSpeakerphoneOn = false
                        am.stopBluetoothSco()
                        am.isBluetoothScoOn = false
                    }
                }

                AudioRouteTarget.BLUETOOTH_HEADSET,
                AudioRouteTarget.AUTO,
                AudioRouteTarget.BRIDGE_AUDIO_RELAY -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val btDevice = am.availableCommunicationDevices.firstOrNull {
                            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                        }
                        if (btDevice != null) {
                            am.setCommunicationDevice(btDevice)
                        }
                    } else {
                        am.isSpeakerphoneOn = false
                        am.startBluetoothSco()
                        am.isBluetoothScoOn = true
                    }
                }
            }
        }
    }

    fun setMicrophoneMuted(muted: Boolean) {
        runCatching {
            val activeInCall = BridgeInCallService.activeInstance
            if (activeInCall != null) {
                activeInCall.setMuted(muted)
            } else {
                CallNotificationListener.triggerCachedDialerMute()
            }
            audioManager?.let { am ->
                if (am.mode != AudioManager.MODE_IN_CALL && am.mode != AudioManager.MODE_IN_COMMUNICATION) {
                    am.mode = AudioManager.MODE_IN_COMMUNICATION
                }
                am.isMicrophoneMute = muted
            }
        }
        _state.value = _state.value.copy(
            isMuted = muted,
            activeCall = _state.value.activeCall?.copy(isMuted = muted),
            lastControlStatus = if (muted) "Call microphone muted" else "Call microphone unmuted"
        )
    }

    @Suppress("DEPRECATION")
    private fun endCallCompat(telecom: TelecomManager?): Boolean {
        if (telecom == null) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { telecom.endCall() }.getOrDefault(false)
        } else {
            // Android 8.0/8.1 (API 26-27): Reflection fallback via ITelecomService / ITelephony
            runCatching {
                val getTelecomService = telecom.javaClass.getDeclaredMethod("getTelecomService")
                getTelecomService.isAccessible = true
                val iTelecomService = getTelecomService.invoke(telecom)
                if (iTelecomService != null) {
                    val endCallMethod = runCatching {
                        iTelecomService.javaClass.getDeclaredMethod("endCall", String::class.java)
                    }.getOrElse {
                        iTelecomService.javaClass.getDeclaredMethod("endCall")
                    }
                    endCallMethod.isAccessible = true
                    val res = if (endCallMethod.parameterTypes.size == 1) {
                        endCallMethod.invoke(iTelecomService, context.packageName)
                    } else {
                        endCallMethod.invoke(iTelecomService)
                    }
                    (res as? Boolean) ?: true
                } else false
            }.recoverCatching {
                val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
                if (tm != null) {
                    val getITelephony = tm.javaClass.getDeclaredMethod("getITelephony")
                    getITelephony.isAccessible = true
                    val iTelephony = getITelephony.invoke(tm)
                    if (iTelephony != null) {
                        val endCall = iTelephony.javaClass.getDeclaredMethod("endCall")
                        endCall.isAccessible = true
                        (endCall.invoke(iTelephony) as? Boolean) ?: true
                    } else false
                } else false
            }.getOrDefault(false)
        }
    }

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        private const val TONE_DTMF_3_SAFE = ToneGenerator.TONE_DTMF_3
        private const val TONE_DTME_3_SAFE = ToneGenerator.TONE_DTMF_3

        fun sanitizeTruecallerCandidateName(rawName: String?): String? {
            val trimmed = rawName?.trim() ?: return null
            val isPhoneOnly = trimmed.all { it.isDigit() || it == '+' || it == '-' || it == ' ' || it == '(' || it == ')' }
            if (isPhoneOnly && trimmed.filter { it.isDigit() }.length >= 5) {
                return trimmed
            }
            if (CallNotificationListener.isGenericNoiseLabel(trimmed)) return null
            return trimmed
        }

        fun resolveBestDisplayName(packet: ControlPacket.CallEventPacket): String {
            return packet.contactName?.takeIf { it.isNotBlank() }
                ?: packet.truecallerName?.takeIf { it.isNotBlank() }
                ?: packet.cnapName?.takeIf { it.isNotBlank() }
                ?: packet.phoneNumber.ifBlank { "Unknown Caller" }
        }
    }
}
