package com.omni.syncbridge.ui

import androidx.compose.runtime.Composable
import com.omni.syncbridge.CallBridgeState
import com.omni.syncbridge.DataSyncScope
import com.omni.syncbridge.PersonalDataUiState
import com.omni.syncbridge.TopologyMode
import com.omni.syncbridge.ui.comms.CommsHubScreen as DelegateCommsHubScreen
import com.omni.syncbridge.ui.viewmodel.CommsSourceTarget

typealias CommsWorkspaceMode = com.omni.syncbridge.ui.comms.CommsWorkspaceMode

@Composable
fun CommsHubScreen(
    callState: CallBridgeState,
    personalData: PersonalDataUiState,
    peerName: String = "SIM Host",
    isExpanded: Boolean = false,
    workspaceMode: CommsWorkspaceMode = CommsWorkspaceMode.ALL,
    dismissedCapabilityNotice: Boolean = true,
    onDismissCapabilityNotice: () -> Unit = {},
    onDialNumber: (String) -> Unit,
    onSendSms: (String, String, Long?) -> Unit,
    onDialNumberWithSim: ((String, Int) -> Unit)? = null,
    onSendSmsWithSim: ((String, String, Long?, Int) -> Unit)? = null,
    onSelectSmsThread: (Long, String?) -> Unit = { _, _ -> },
    onSyncContacts: () -> Unit,
    onSyncCallHistory: () -> Unit,
    onSyncSmsThreads: () -> Unit,
    onLoadOlderPage: (DataSyncScope) -> Unit = {},
    onCopyOtp: (String) -> Unit = {},
    onSwitchToSmsTab: (() -> Unit)? = null,
    activeCommsSource: CommsSourceTarget = CommsSourceTarget.RemotePeer("", peerName),
    isLocalDefaultDialerOrSms: Boolean = false,
    topologyMode: TopologyMode = TopologyMode.SIMULTANEOUS,
    simSlotLabels: List<String> = emptyList(),
    selectedSimSlotIndex: Int = -1,
    preferredSimSlot: Int = selectedSimSlotIndex,
    onSelectSimSlotIndex: (Int) -> Unit = {},
    onSelectPreferredSimSlot: (Int) -> Unit = onSelectSimSlotIndex,
    onSelectCommsSource: (CommsSourceTarget) -> Unit = {}
) {
    val activeSlot = if (selectedSimSlotIndex != -1) selectedSimSlotIndex else preferredSimSlot
    DelegateCommsHubScreen(
        callState = callState,
        personalData = personalData,
        peerName = peerName,
        isExpanded = isExpanded,
        workspaceMode = workspaceMode,
        dismissedCapabilityNotice = dismissedCapabilityNotice,
        onDismissCapabilityNotice = onDismissCapabilityNotice,
        onDialNumber = { number ->
            if (onDialNumberWithSim != null) onDialNumberWithSim(number, activeSlot) else onDialNumber(number)
        },
        onSendSms = { addr, body, threadId ->
            if (onSendSmsWithSim != null) onSendSmsWithSim(addr, body, threadId, activeSlot) else onSendSms(addr, body, threadId)
        },
        onSelectSmsThread = onSelectSmsThread,
        onSyncContacts = onSyncContacts,
        onSyncCallHistory = onSyncCallHistory,
        onSyncSmsThreads = onSyncSmsThreads,
        onLoadOlderPage = onLoadOlderPage,
        onCopyOtp = onCopyOtp,
        onSwitchToSmsTab = onSwitchToSmsTab,
        activeCommsSource = activeCommsSource,
        isLocalDefaultDialerOrSms = isLocalDefaultDialerOrSms,
        topologyMode = topologyMode,
        simSlotLabels = simSlotLabels,
        selectedSimSlotIndex = activeSlot,
        onSelectSimSlotIndex = { slot ->
            onSelectSimSlotIndex(slot)
            onSelectPreferredSimSlot(slot)
        },
        onSelectCommsSource = onSelectCommsSource
    )
}
