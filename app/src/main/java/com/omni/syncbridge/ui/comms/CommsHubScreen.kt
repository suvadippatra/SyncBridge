package com.omni.syncbridge.ui.comms

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.CallBridgeState
import com.omni.syncbridge.CallSyncState
import com.omni.syncbridge.ControlPacket
import com.omni.syncbridge.DataSyncScope
import com.omni.syncbridge.PersonalDataUiState
import com.omni.syncbridge.TopologyMode
import com.omni.syncbridge.ui.components.ResizableSplitPane
import com.omni.syncbridge.ui.viewmodel.CommsSourceTarget

enum class CommsWorkspaceMode {
    ALL,
    CALLS_ONLY,
    SMS_ONLY
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommsHubScreen(
    callState: CallBridgeState,
    personalData: PersonalDataUiState,
    peerName: String = "SIM Host",
    isExpanded: Boolean = false,
    workspaceMode: CommsWorkspaceMode = CommsWorkspaceMode.ALL,
    dismissedCapabilityNotice: Boolean = true,
    onDismissCapabilityNotice: () -> Unit = {},
    onDialNumber: (number: String, simSlotIndex: Int) -> Unit,
    onSendSms: (address: String, body: String, threadId: Long?, simSlotIndex: Int) -> Unit,
    onSelectSmsThread: (Long, String?) -> Unit = { _, _ -> },
    onSyncContacts: () -> Unit,
    onSyncCallHistory: () -> Unit,
    onSyncSmsThreads: () -> Unit,
    onLoadOlderPage: (DataSyncScope) -> Unit = {},
    onCopyOtp: (String) -> Unit = {},
    onMutateContact: (ControlPacket.RemoteContactMutationCommand) -> Unit = {},
    onDeleteCallLog: (Long) -> Unit = {},
    onSwitchToSmsTab: (() -> Unit)? = null,
    activeCommsSource: CommsSourceTarget = CommsSourceTarget.RemotePeer("", peerName),
    isLocalDefaultDialerOrSms: Boolean = false,
    topologyMode: TopologyMode = TopologyMode.SIMULTANEOUS,
    simSlotLabels: List<String> = emptyList(),
    selectedSimSlotIndex: Int = -1,
    onSelectSimSlotIndex: (Int) -> Unit = {},
    onSelectCommsSource: (CommsSourceTarget) -> Unit = {},
    meshState: com.omni.syncbridge.mesh.OfflineMeshUiState = com.omni.syncbridge.mesh.OfflineMeshUiState(),
    onSendMeshMessage: (String, String) -> Unit = { _, _ -> },
    onMeshTypingChanged: (Boolean) -> Unit = {},
    onSendMeshVoiceMarker: (String) -> Unit = {},
    onPlayMeshVoiceClip: (String) -> Unit = {},
    onSendDtmf: (Char) -> Unit = {},
    activeSpeakingSmsMessageId: Long? = null,
    onSpeakSmsMessage: (messageId: Long, senderDisplayName: String, body: String) -> Unit = { _, _, _ -> },
    onStopSpeakingSms: () -> Unit = {}
) {
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val isTabletLayout = isExpanded || config.smallestScreenWidthDp >= 600

    var selectedSection by remember(workspaceMode) {
        mutableIntStateOf(if (workspaceMode == CommsWorkspaceMode.SMS_ONLY) 2 else 0)
    }
    var dialInput by remember { mutableStateOf("") }
    var showDialpadSheet by remember { mutableStateOf(false) }

    var activeChatThreadId by remember { mutableStateOf<Long?>(null) }
    var activeChatAddress by remember { mutableStateOf<String?>(null) }
    var activeChatName by remember { mutableStateOf<String?>(null) }
    var showNewMessageDialog by remember { mutableStateOf(false) }
    var newMessageRecipient by remember { mutableStateOf("") }
    var smsDraftBody by remember { mutableStateOf("") }
    var otpBannerDismissed by remember(personalData.latestOtp?.code) { mutableStateOf(false) }
    var contactSearchQuery by remember { mutableStateOf("") }
    var expandedCallLogId by remember { mutableStateOf<Long?>(null) }

    // Dual-SIM "Ask Which SIM" popup state (Answer 5)
    var pendingSimPromptDialNumber by remember { mutableStateOf<String?>(null) }
    var pendingSimPromptSms by remember { mutableStateOf<Triple<String, String, Long?>?>(null) }
    val effectiveSimLabels = remember(simSlotLabels) {
        if (simSlotLabels.size >= 2) simSlotLabels else listOf("SIM 1", "SIM 2")
    }
    val isInCallActive = callState.activeCall != null &&
        callState.activeCall.state != CallSyncState.IDLE &&
        callState.activeCall.state != CallSyncState.DISCONNECTED

    // Automatically request call logs, contacts, and SMS threads on first mount if empty
    LaunchedEffect(peerName) {
        if (personalData.callHistory.isEmpty()) onSyncCallHistory()
        if (personalData.smsThreads.isEmpty()) onSyncSmsThreads()
        if (personalData.contacts.isEmpty()) onSyncContacts()
    }

    fun triggerDialWithSimCheck(number: String) {
        val clean = number.trim()
        if (clean.isEmpty()) return
        if (selectedSimSlotIndex == -1 && simSlotLabels.size >= 2) {
            pendingSimPromptDialNumber = clean
        } else {
            onDialNumber(clean, selectedSimSlotIndex)
        }
    }

    fun triggerSendSmsWithSimCheck(addr: String, body: String, tid: Long?) {
        if (body.isBlank()) return
        if (selectedSimSlotIndex == -1 && simSlotLabels.size >= 2) {
            pendingSimPromptSms = Triple(addr, body, tid)
        } else {
            onSendSms(addr, body, tid, selectedSimSlotIndex)
        }
    }

    if (!isTabletLayout && activeChatAddress != null && selectedSection == 2) {
        BackHandler {
            activeChatThreadId = null
            activeChatAddress = null
            activeChatName = null
        }
    } else if (!isTabletLayout && showDialpadSheet) {
        BackHandler { showDialpadSheet = false }
    }

    val latestOtp = personalData.latestOtp

    Box(modifier = Modifier.fillMaxSize().testTag("keypad_dialer_card")) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Dual-Persona Top Source Switcher: [📱 This Phone | 🔗 Peer Name]
            if (isLocalDefaultDialerOrSms || topologyMode == TopologyMode.SIMULTANEOUS) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("comms_source_switcher")
                ) {
                    Row(modifier = Modifier.padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        val isLocal = activeCommsSource is CommsSourceTarget.ThisDeviceLocalSim
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (isLocal) MaterialTheme.colorScheme.primary else Color.Transparent,
                            contentColor = if (isLocal) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f).clickable { onSelectCommsSource(CommsSourceTarget.ThisDeviceLocalSim) }
                        ) {
                            Text("📱 This Phone", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 6.dp))
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (!isLocal) MaterialTheme.colorScheme.primary else Color.Transparent,
                            contentColor = if (!isLocal) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f).clickable { onSelectCommsSource(CommsSourceTarget.RemotePeer("", peerName)) }
                        ) {
                            Text("🔗 $peerName", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(vertical = 6.dp))
                        }
                    }
                }
            }

            // Floating Copy OTP Chip
            if (latestOtp != null && latestOtp.code.isNotBlank() && !otpBannerDismissed) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = RoundedCornerShape(999.dp),
                    tonalElevation = 4.dp,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("live_otp_alert_banner")
                ) {
                    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f).clickable {
                                onCopyOtp(latestOtp.code)
                                copyToClipboard(context, "OTP", latestOtp.code)
                            }.testTag("copy_otp_button")
                        ) {
                            Icon(Icons.Default.Key, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.size(18.dp))
                            Text("Copy OTP: ${latestOtp.code}", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onTertiaryContainer)
                            Text("· ${latestOtp.sender}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { otpBannerDismissed = true }, modifier = Modifier.size(28.dp).testTag("dismiss_otp_button")) {
                            Icon(Icons.Default.Close, contentDescription = "Dismiss OTP", tint = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            // Notice Card
            if (!dismissedCapabilityNotice) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("comms_capability_notice_card")) {
                    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                        Icon(Icons.Default.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(18.dp))
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("System Dialer & SMS Stay Default", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSecondaryContainer)
                            Text("Answer/end calls, dial, read/send SMS, Caller ID & OTP stay bridged automatically.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                        }
                        IconButton(onClick = onDismissCapabilityNotice, modifier = Modifier.size(28.dp).testTag("dismiss_comms_capability_notice")) {
                            Icon(Icons.Default.Close, contentDescription = "Dismiss Notice", tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            // Equal-Weight Segmented Navigation Row ([Recents] [Contacts] [Messages])
            if (isTabletLayout || activeChatAddress == null || selectedSection != 2) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (workspaceMode != CommsWorkspaceMode.SMS_ONLY) {
                                CommsSegmentButton(
                                    label = "Recents",
                                    icon = Icons.Default.History,
                                    selected = selectedSection == 0,
                                    onClick = { selectedSection = 0 },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("comms_subtab_0")
                                )
                                CommsSegmentButton(
                                    label = "Contacts",
                                    icon = Icons.Default.Person,
                                    selected = selectedSection == 1,
                                    onClick = { selectedSection = 1 },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("comms_subtab_1")
                                )
                            }
                            if (workspaceMode != CommsWorkspaceMode.CALLS_ONLY) {
                                CommsSegmentButton(
                                    label = if (workspaceMode == CommsWorkspaceMode.SMS_ONLY) "SMS & OTP" else "Messages",
                                    icon = Icons.AutoMirrored.Filled.Message,
                                    selected = selectedSection == 2,
                                    onClick = { selectedSection = 2 },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("comms_subtab_2")
                                )
                                CommsSegmentButton(
                                    label = "Mesh",
                                    icon = Icons.Default.Lock,
                                    selected = selectedSection == 3,
                                    onClick = { selectedSection = 3 },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("comms_subtab_3")
                                )
                            }
                        }
                    }
                    IconButton(
                        onClick = {
                            when (selectedSection) {
                                0 -> onSyncCallHistory()
                                1 -> onSyncContacts()
                                2 -> onSyncSmsThreads()
                            }
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("comms_sync_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Sync,
                            contentDescription = "Sync Now",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // Main Content
            if (isTabletLayout) {
                if (selectedSection == 3) {
                    OfflineMeshChatView(
                        meshState = meshState,
                        onSendMessage = onSendMeshMessage,
                        onTypingChanged = onMeshTypingChanged,
                        onSendVoiceNoteMarker = onSendMeshVoiceMarker,
                        onPlayVoiceClip = onPlayMeshVoiceClip,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    ResizableSplitPane(
                        initialSplitFraction = 0.42f,
                        minSplitFraction = 0.26f,
                        maxSplitFraction = 0.68f,
                        splitKey = "tablet_comms_split_pane_$selectedSection",
                        modifier = Modifier.fillMaxSize().testTag("tablet_comms_split_pane"),
                        leftPane = {
                            when (selectedSection) {
                                0 -> RecentsListView(callLogs = personalData.callHistory, hasMore = personalData.hasMoreCallHistory, expandedCallLogId = expandedCallLogId, onToggleExpand = { id -> expandedCallLogId = if (expandedCallLogId == id) null else id }, onCallNumber = { triggerDialWithSimCheck(it) }, onMessageNumber = { num, name -> if (workspaceMode == CommsWorkspaceMode.CALLS_ONLY && onSwitchToSmsTab != null) { onSwitchToSmsTab() } else { selectedSection = 2; val t = personalData.smsThreads.firstOrNull { it.address == num }; activeChatThreadId = t?.threadId ?: 0L; activeChatAddress = num; activeChatName = name ?: t?.contactName; onSelectSmsThread(activeChatThreadId ?: 0L, num) } }, onCopyNumber = { copyToClipboard(context, "Phone Number", it) }, onDeleteCallLog = onDeleteCallLog, onSyncCallHistory = onSyncCallHistory, onLoadOlder = { onLoadOlderPage(DataSyncScope.CALL_HISTORY) })
                                1 -> ContactsListView(contacts = personalData.contacts, hasMore = personalData.hasMoreContacts, peerName = peerName, searchQuery = contactSearchQuery, onSearchQueryChange = { contactSearchQuery = it }, onCallNumber = { triggerDialWithSimCheck(it) }, onMessageNumber = { num, name -> selectedSection = 2; val t = personalData.smsThreads.firstOrNull { it.address == num }; activeChatThreadId = t?.threadId ?: 0L; activeChatAddress = num; activeChatName = name; onSelectSmsThread(activeChatThreadId ?: 0L, num) }, onMutateContact = onMutateContact, onSyncContacts = onSyncContacts, onLoadOlder = { onLoadOlderPage(DataSyncScope.CONTACTS) })
                                2 -> SmsThreadsListView(smsThreads = personalData.smsThreads, hasMore = personalData.hasMoreSmsThreads, activeChatAddress = activeChatAddress, onSelectThread = { t -> activeChatThreadId = t.threadId; activeChatAddress = t.address; activeChatName = t.contactName; onSelectSmsThread(t.threadId, t.address) }, onSyncSmsThreads = onSyncSmsThreads, onLoadOlder = { onLoadOlderPage(DataSyncScope.SMS_THREADS) })
                            }
                        },
                        rightPane = {
                            if (selectedSection == 2 && activeChatAddress != null) {
                                val messages = resolveThreadMessages(personalData, activeChatThreadId, activeChatAddress!!)
                                DrillDownSmsChatThreadView(
                                    address = activeChatAddress!!,
                                    senderName = activeChatName,
                                    messages = messages,
                                    draftBody = smsDraftBody,
                                    onDraftChange = { smsDraftBody = it },
                                    onSend = { if (smsDraftBody.isNotBlank()) { triggerSendSmsWithSimCheck(activeChatAddress!!, smsDraftBody, activeChatThreadId); smsDraftBody = "" } },
                                    onCallSender = { triggerDialWithSimCheck(activeChatAddress!!) },
                                    onBack = { activeChatThreadId = null; activeChatAddress = null; activeChatName = null },
                                    showBackButton = false,
                                    onCopyOtp = onCopyOtp,
                                    activeSpeakingMessageId = activeSpeakingSmsMessageId,
                                    onSpeakMessage = onSpeakSmsMessage,
                                    onStopSpeaking = onStopSpeakingSms
                                )
                            } else {
                                NativeT9DialpadView(
                                    dialInput = dialInput,
                                    contacts = personalData.contacts,
                                    peerName = peerName,
                                    onDialInputChange = { dialInput = it },
                                    onCallPressed = { if (dialInput.isNotBlank()) triggerDialWithSimCheck(dialInput) },
                                    isInCallDtmfMode = isInCallActive,
                                    onSendDtmf = onSendDtmf,
                                    simSlotLabels = simSlotLabels,
                                    selectedSimSlotIndex = selectedSimSlotIndex,
                                    onSelectSimSlotIndex = onSelectSimSlotIndex
                                )
                            }
                        }
                    )
                }
            } else {
                when (selectedSection) {
                    0 -> RecentsListView(callLogs = personalData.callHistory, hasMore = personalData.hasMoreCallHistory, expandedCallLogId = expandedCallLogId, onToggleExpand = { id -> expandedCallLogId = if (expandedCallLogId == id) null else id }, onCallNumber = { triggerDialWithSimCheck(it) }, onMessageNumber = { num, name -> selectedSection = 2; val t = personalData.smsThreads.firstOrNull { it.address == num }; activeChatThreadId = t?.threadId ?: 0L; activeChatAddress = num; activeChatName = name ?: t?.contactName; onSelectSmsThread(activeChatThreadId ?: 0L, num) }, onCopyNumber = { copyToClipboard(context, "Phone Number", it) }, onDeleteCallLog = onDeleteCallLog, onSyncCallHistory = onSyncCallHistory, onLoadOlder = { onLoadOlderPage(DataSyncScope.CALL_HISTORY) })
                    1 -> ContactsListView(contacts = personalData.contacts, hasMore = personalData.hasMoreContacts, peerName = peerName, searchQuery = contactSearchQuery, onSearchQueryChange = { contactSearchQuery = it }, onCallNumber = { triggerDialWithSimCheck(it) }, onMessageNumber = { num, name -> selectedSection = 2; val t = personalData.smsThreads.firstOrNull { it.address == num }; activeChatThreadId = t?.threadId ?: 0L; activeChatAddress = num; activeChatName = name; onSelectSmsThread(activeChatThreadId ?: 0L, num) }, onMutateContact = onMutateContact, onSyncContacts = onSyncContacts, onLoadOlder = { onLoadOlderPage(DataSyncScope.CONTACTS) })
                    2 -> {
                        if (activeChatAddress != null) {
                            val messages = resolveThreadMessages(personalData, activeChatThreadId, activeChatAddress!!)
                            DrillDownSmsChatThreadView(
                                address = activeChatAddress!!,
                                senderName = activeChatName,
                                messages = messages,
                                draftBody = smsDraftBody,
                                onDraftChange = { smsDraftBody = it },
                                onSend = { if (smsDraftBody.isNotBlank()) { triggerSendSmsWithSimCheck(activeChatAddress!!, smsDraftBody, activeChatThreadId); smsDraftBody = "" } },
                                onCallSender = { triggerDialWithSimCheck(activeChatAddress!!) },
                                onBack = { activeChatThreadId = null; activeChatAddress = null; activeChatName = null },
                                showBackButton = true,
                                onCopyOtp = onCopyOtp,
                                activeSpeakingMessageId = activeSpeakingSmsMessageId,
                                onSpeakMessage = onSpeakSmsMessage,
                                onStopSpeaking = onStopSpeakingSms
                            )
                        } else {
                            SmsThreadsListView(smsThreads = personalData.smsThreads, hasMore = personalData.hasMoreSmsThreads, activeChatAddress = null, onSelectThread = { t -> activeChatThreadId = t.threadId; activeChatAddress = t.address; activeChatName = t.contactName; onSelectSmsThread(t.threadId, t.address) }, onSyncSmsThreads = onSyncSmsThreads, onLoadOlder = { onLoadOlderPage(DataSyncScope.SMS_THREADS) })
                        }
                    }
                    3 -> {
                        OfflineMeshChatView(
                            meshState = meshState,
                            onSendMessage = onSendMeshMessage,
                            onTypingChanged = onMeshTypingChanged,
                            onSendVoiceNoteMarker = onSendMeshVoiceMarker,
                            onPlayVoiceClip = onPlayMeshVoiceClip,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }

        // Floating Action Buttons on Phone
        if (!isTabletLayout) {
            if (selectedSection == 0 || selectedSection == 1) {
                FloatingActionButton(onClick = { showDialpadSheet = true }, containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp).testTag("open_dialpad_fab")) {
                    Icon(Icons.Default.Dialpad, contentDescription = "Open Keypad")
                }
            } else if (selectedSection == 2 && activeChatAddress == null) {
                ExtendedFloatingActionButton(onClick = { showNewMessageDialog = true }, icon = { Icon(Icons.Default.Edit, contentDescription = null) }, text = { Text("New Message") }, containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp).testTag("new_sms_message_fab"))
            }
        }

        // Dialpad Bottom Sheet
        if (!isTabletLayout && showDialpadSheet) {
            NativeDialpadModalBottomSheet(
                dialInput = dialInput,
                contacts = personalData.contacts,
                peerName = peerName,
                onDialInputChange = { dialInput = it },
                onCallPressed = { if (dialInput.isNotBlank()) { triggerDialWithSimCheck(dialInput); showDialpadSheet = false } },
                onDismissRequest = { showDialpadSheet = false },
                isInCallDtmfMode = isInCallActive,
                onSendDtmf = onSendDtmf,
                simSlotLabels = simSlotLabels,
                selectedSimSlotIndex = selectedSimSlotIndex,
                onSelectSimSlotIndex = onSelectSimSlotIndex
            )
        }

        // New SMS Dialog Sheet
        if (showNewMessageDialog) {
            ModalBottomSheet(onDismissRequest = { showNewMessageDialog = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("New SMS Conversation", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    OutlinedTextField(value = newMessageRecipient, onValueChange = { newMessageRecipient = it }, label = { Text("Recipient Phone Number") }, singleLine = true, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().testTag("new_sms_recipient_input"))
                    Button(onClick = {
                        if (newMessageRecipient.isNotBlank()) {
                            val target = newMessageRecipient.trim()
                            activeChatThreadId = 0L
                            activeChatAddress = target
                            activeChatName = personalData.contacts.firstOrNull { c -> c.phoneNumber.contains(target) || target.contains(c.phoneNumber) }?.displayName
                            onSelectSmsThread(0L, target)
                            newMessageRecipient = ""
                            showNewMessageDialog = false
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("Start Chat") }
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }
        }

        // Dual-SIM "Ask Which SIM" Popup Dialog (Answer 5)
        if (pendingSimPromptDialNumber != null || pendingSimPromptSms != null) {
            AlertDialog(
                onDismissRequest = {
                    pendingSimPromptDialNumber = null
                    pendingSimPromptSms = null
                },
                title = { Text("Select SIM Card on $peerName", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = if (pendingSimPromptDialNumber != null) {
                                "Choose which SIM card to place the call to ${pendingSimPromptDialNumber}:"
                            } else {
                                "Choose which SIM card to send the SMS to ${pendingSimPromptSms?.first}:"
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                        Button(
                            onClick = {
                                onSelectSimSlotIndex(0)
                                pendingSimPromptDialNumber?.let { onDialNumber(it, 0) }
                                pendingSimPromptSms?.let { (addr, body, tid) -> onSendSms(addr, body, tid, 0) }
                                pendingSimPromptDialNumber = null
                                pendingSimPromptSms = null
                            },
                            modifier = Modifier.fillMaxWidth().testTag("prompt_select_sim_1")
                        ) {
                            Icon(Icons.Default.SimCard, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(effectiveSimLabels.getOrElse(0) { "SIM 1" }, maxLines = 1, softWrap = false)
                        }
                        FilledTonalButton(
                            onClick = {
                                onSelectSimSlotIndex(1)
                                pendingSimPromptDialNumber?.let { onDialNumber(it, 1) }
                                pendingSimPromptSms?.let { (addr, body, tid) -> onSendSms(addr, body, tid, 1) }
                                pendingSimPromptDialNumber = null
                                pendingSimPromptSms = null
                            },
                            modifier = Modifier.fillMaxWidth().testTag("prompt_select_sim_2")
                        ) {
                            Icon(Icons.Default.SimCard, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(effectiveSimLabels.getOrElse(1) { "SIM 2" }, maxLines = 1, softWrap = false)
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(
                        onClick = {
                            pendingSimPromptDialNumber = null
                            pendingSimPromptSms = null
                        }
                    ) {
                        Text("Cancel")
                    }
                }
            )
        }
    }
}

@Composable
private fun CommsSegmentButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(9.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.heightIn(min = 38.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
