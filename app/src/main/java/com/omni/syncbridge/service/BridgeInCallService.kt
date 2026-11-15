package com.omni.syncbridge.service

import android.telecom.Call
import android.telecom.InCallService
import com.omni.syncbridge.CallSyncState
import com.omni.syncbridge.ControlPacket
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Telecom InCallService observing live cellular calls, CNAP caller display names,
 * and dispatching CallEventPacket snapshots to connected SyncBridge peers.
 */
class BridgeInCallService : InCallService() {

    private val activeCallCallbacks = mutableMapOf<Call, Call.Callback>()

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        super.onDestroy()
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        val callback = object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) {
                emitCallSnapshot(call, state)
            }

            override fun onDetailsChanged(call: Call, details: Call.Details) {
                emitCallSnapshot(call, call.details.state)
            }
        }
        activeCallCallbacks[call] = callback
        call.registerCallback(callback)
        currentPrimaryCall = call
        emitCallSnapshot(call, call.details.state)
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        activeCallCallbacks.remove(call)?.let { call.unregisterCallback(it) }
        if (currentPrimaryCall == call) {
            currentPrimaryCall = null
        }
        val packet = ControlPacket.CallEventPacket(
            state = CallSyncState.DISCONNECTED,
            phoneNumber = call.details?.handle?.schemeSpecificPart.orEmpty(),
            contactName = call.details?.contactDisplayName,
            cnapName = call.details?.callerDisplayName,
            callId = "call-${call.hashCode()}",
            timestampMs = System.currentTimeMillis()
        )
        _latestCallEvent.value = packet
        onCallSnapshotCallback?.invoke(packet)
    }

    private fun emitCallSnapshot(call: Call, telecomState: Int) {
        val number = call.details?.handle?.schemeSpecificPart.orEmpty()
        val cnap = call.details?.callerDisplayName
        val contact = call.details?.contactDisplayName
        val packet = ControlPacket.CallEventPacket(
            state = mapTelecomState(telecomState),
            phoneNumber = number,
            contactName = contact,
            cnapName = cnap,
            callId = "call-${call.hashCode()}",
            timestampMs = System.currentTimeMillis()
        )
        _latestCallEvent.value = packet
        onCallSnapshotCallback?.invoke(packet)
    }

    private fun mapTelecomState(state: Int): CallSyncState = when (state) {
        Call.STATE_RINGING -> CallSyncState.RINGING
        Call.STATE_DIALING, Call.STATE_CONNECTING -> CallSyncState.DIALING
        Call.STATE_ACTIVE -> CallSyncState.ACTIVE
        Call.STATE_HOLDING -> CallSyncState.HOLDING
        Call.STATE_DISCONNECTED, Call.STATE_DISCONNECTING -> CallSyncState.DISCONNECTED
        else -> CallSyncState.IDLE
    }

    companion object {
        @Volatile
        var activeInstance: BridgeInCallService? = null
            private set

        @Volatile
        var currentPrimaryCall: Call? = null
            private set

        @Volatile
        var onCallSnapshotCallback: ((ControlPacket.CallEventPacket) -> Unit)? = null

        private val _latestCallEvent = MutableStateFlow<ControlPacket.CallEventPacket?>(null)
        val latestCallEvent: StateFlow<ControlPacket.CallEventPacket?> = _latestCallEvent.asStateFlow()
    }
}
