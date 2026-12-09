package com.omni.syncbridge.service

import android.telecom.Call
import android.telecom.InCallService
import com.omni.syncbridge.CallSyncState
import com.omni.syncbridge.ControlPacket
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Telecom InCallService observing live cellular calls, multi-call states (Hold, Swap, Conference Merge),
 * CNAP caller display names, and dispatching CallEventPacket snapshots to connected SyncBridge peers.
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
        activeCalls.clear()
        currentPrimaryCall = null
        super.onDestroy()
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        if (!activeCalls.contains(call)) {
            activeCalls.add(call)
        }
        val callback = object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) {
                refreshPrimaryAndEmit(call, state)
            }

            override fun onDetailsChanged(call: Call, details: Call.Details) {
                refreshPrimaryAndEmit(call, call.details.state)
            }

            override fun onConferenceableCallsChanged(call: Call, conferenceableCalls: MutableList<Call>) {
                refreshPrimaryAndEmit(call, call.details.state)
            }
        }
        activeCallCallbacks[call] = callback
        call.registerCallback(callback)
        currentPrimaryCall = selectPrimaryCall() ?: call
        emitCallSnapshot(currentPrimaryCall ?: call, (currentPrimaryCall ?: call).details.state)
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        activeCallCallbacks.remove(call)?.let { call.unregisterCallback(it) }
        activeCalls.remove(call)
        val remainingPrimary = selectPrimaryCall()
        currentPrimaryCall = remainingPrimary
        if (remainingPrimary != null) {
            emitCallSnapshot(remainingPrimary, remainingPrimary.details.state)
            return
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

    private fun refreshPrimaryAndEmit(changedCall: Call, state: Int) {
        val primary = selectPrimaryCall() ?: changedCall
        currentPrimaryCall = primary
        emitCallSnapshot(primary, if (primary === changedCall) state else primary.details.state)
    }

    private fun selectPrimaryCall(): Call? {
        return activeCalls.firstOrNull { it.details?.state == Call.STATE_RINGING }
            ?: activeCalls.firstOrNull { it.details?.state == Call.STATE_DIALING || it.details?.state == Call.STATE_CONNECTING }
            ?: activeCalls.firstOrNull { it.details?.state == Call.STATE_ACTIVE }
            ?: activeCalls.firstOrNull { it.details?.state == Call.STATE_HOLDING }
            ?: activeCalls.lastOrNull()
    }

    private fun emitCallSnapshot(call: Call, telecomState: Int) {
        val isConf = call.details?.hasProperty(Call.Details.PROPERTY_CONFERENCE) == true ||
            call.children.isNotEmpty()
        val number = if (isConf) {
            "Conference (${maxOf(2, call.children.size)} calls)"
        } else {
            call.details?.handle?.schemeSpecificPart.orEmpty()
        }
        val cnap = call.details?.callerDisplayName
        val contact = if (isConf) "Conference Call" else call.details?.contactDisplayName
        val secondaryCall = activeCalls.firstOrNull { it !== call && it.details?.state != Call.STATE_DISCONNECTED }
        val secondaryNum = secondaryCall?.details?.handle?.schemeSpecificPart
        val secondaryDisplay = secondaryCall?.details?.contactDisplayName
            ?: secondaryCall?.details?.callerDisplayName
            ?: secondaryNum
        val canSwapNow = activeCalls.count {
            it.details?.state == Call.STATE_ACTIVE || it.details?.state == Call.STATE_HOLDING
        } >= 2
        val canMergeNow = canSwapNow || call.conferenceableCalls.isNotEmpty()

        val packet = ControlPacket.CallEventPacket(
            state = mapTelecomState(telecomState),
            phoneNumber = number,
            contactName = contact,
            cnapName = cnap,
            callId = "call-${call.hashCode()}",
            timestampMs = System.currentTimeMillis(),
            isOnHold = telecomState == Call.STATE_HOLDING,
            canSwap = canSwapNow,
            canMerge = canMergeNow,
            isConference = isConf,
            secondaryCallNumber = secondaryNum,
            secondaryCallName = secondaryDisplay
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

        val activeCalls = CopyOnWriteArrayList<Call>()

        @Volatile
        var onCallSnapshotCallback: ((ControlPacket.CallEventPacket) -> Unit)? = null

        private val _latestCallEvent = MutableStateFlow<ControlPacket.CallEventPacket?>(null)
        val latestCallEvent: StateFlow<ControlPacket.CallEventPacket?> = _latestCallEvent.asStateFlow()

        /**
         * Swaps between an active call and a held call.
         * In Android Telecom, unholding the held call automatically places the active call on hold,
         * or we explicitly hold the active call and unhold the held call.
         */
        fun swapActiveAndHeldCalls(): Boolean {
            val active = activeCalls.firstOrNull { it.details?.state == Call.STATE_ACTIVE }
            val held = activeCalls.firstOrNull { it.details?.state == Call.STATE_HOLDING }
            return when {
                held != null -> {
                    runCatching {
                        held.unhold()
                        currentPrimaryCall = held
                        true
                    }.getOrDefault(false)
                }
                active != null && activeCalls.size >= 2 -> {
                    val other = activeCalls.firstOrNull { it !== active }
                    runCatching {
                        active.hold()
                        other?.unhold()
                        if (other != null) currentPrimaryCall = other
                        true
                    }.getOrDefault(false)
                }
                else -> false
            }
        }

        /**
         * Merges two active/held calls into a cellular conference call.
         */
        fun mergeIntoConferenceCall(): Boolean {
            if (activeCalls.size < 2) return false
            // 1. Prefer any call that explicitly lists another active/held call in conferenceableCalls
            for (call in activeCalls) {
                val target = call.conferenceableCalls.firstOrNull { it !== call }
                if (target != null) {
                    val ok = runCatching {
                        call.conference(target)
                        true
                    }.getOrDefault(false)
                    if (ok) return true
                }
            }
            // 2. Try conferencing active call -> held call, then primary -> secondary
            val active = activeCalls.firstOrNull { it.details?.state == Call.STATE_ACTIVE }
                ?: currentPrimaryCall
                ?: activeCalls.firstOrNull()
                ?: return false
            val other = activeCalls.firstOrNull { it !== active && it.details?.state == Call.STATE_HOLDING }
                ?: activeCalls.firstOrNull { it !== active }
                ?: return false
            return runCatching {
                active.conference(other)
                true
            }.recoverCatching {
                other.conference(active)
                true
            }.getOrDefault(false)
        }
    }
}
