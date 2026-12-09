package com.omni.syncbridge.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.CallMerge
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.SwapCalls
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.AudioRouteTarget
import com.omni.syncbridge.CallBridgeState
import com.omni.syncbridge.CallSyncState
import com.omni.syncbridge.SmsThreadSummary
import kotlinx.coroutines.delay
import java.util.Locale

private val DtmfGridRows = listOf(
    listOf('1' to "", '2' to "ABC", '3' to "DEF"),
    listOf('4' to "GHI", '5' to "JKL", '6' to "MNO"),
    listOf('7' to "PQRS", '8' to "TUV", '9' to "WXYZ"),
    listOf('*' to "", '0' to "+", '#' to "")
)

/**
 * Floating Top Call Popup Banner with Answer, Decline/Hangup, Hold, Swap, Conference Merge,
 * Mute, Speaker, live MM:SS duration timer, and an expandable In-Call Keypad & Controls Sheet.
 * Used as the primary compact call popup on secondary devices (never full-screen) and as the
 * minimized floating call bar on Host devices.
 */
@Composable
fun FloatingCallBannerAndSheet(
    callState: CallBridgeState,
    onAnswer: () -> Unit,
    onRejectOrHangup: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleHold: () -> Unit,
    onSwapCalls: () -> Unit = {},
    onMergeConference: () -> Unit = {},
    onAddCall: ((String) -> Unit)? = null,
    onSelectAudioRoute: (AudioRouteTarget) -> Unit,
    onSendDtmf: (Char) -> Unit,
    onOpenFullOverlay: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val activeCall = callState.activeCall ?: return
    if (activeCall.state == CallSyncState.IDLE || activeCall.state == CallSyncState.DISCONNECTED) return

    var isKeypadSheetExpanded by rememberSaveable { mutableStateOf(false) }
    var showAddCallInput by rememberSaveable { mutableStateOf(false) }
    var addCallNumberInput by rememberSaveable { mutableStateOf("") }
    var dtmfSequence by rememberSaveable(activeCall.phoneNumber, activeCall.timestampMs) { mutableStateOf("") }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(activeCall.state, activeCall.timestampMs) {
        while (activeCall.state == CallSyncState.ACTIVE || activeCall.state == CallSyncState.DIALING) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    val elapsedSeconds = remember(nowMs, activeCall.timestampMs, activeCall.state, callState.callDurationSec) {
        if (callState.callDurationSec > 0) {
            callState.callDurationSec.toLong()
        } else if (activeCall.state == CallSyncState.ACTIVE && activeCall.timestampMs > 0L) {
            ((nowMs - activeCall.timestampMs) / 1000L).coerceAtLeast(0L)
        } else {
            0L
        }
    }

    val durationText = remember(elapsedSeconds, activeCall.state, callState.isOnHold, callState.isConference) {
        val confPrefix = if (callState.isConference || activeCall.isConference) "Conference · " else ""
        when {
            callState.isOnHold || activeCall.isOnHold -> "${confPrefix}On Hold · ${formatCallTimer(elapsedSeconds)}"
            activeCall.state == CallSyncState.RINGING -> "Incoming Call"
            activeCall.state == CallSyncState.DIALING -> "Dialing..."
            activeCall.state == CallSyncState.ACTIVE -> "$confPrefix${formatCallTimer(elapsedSeconds)}"
            else -> activeCall.state.name
        }
    }

    val displayName = activeCall.contactName?.takeIf { it.isNotBlank() }
        ?: activeCall.truecallerName?.takeIf { it.isNotBlank() }
        ?: activeCall.cnapName?.takeIf { it.isNotBlank() }
        ?: activeCall.phoneNumber.ifBlank { "Unknown Caller" }
    val secondaryNumber = activeCall.phoneNumber.takeIf {
        it.isNotBlank() && it != displayName
    }
    val heldPeerLabel = callState.secondaryCallName?.takeIf { it.isNotBlank() }
        ?: callState.secondaryCallNumber?.takeIf { it.isNotBlank() }
        ?: activeCall.secondaryCallName?.takeIf { it.isNotBlank() }
        ?: activeCall.secondaryCallNumber?.takeIf { it.isNotBlank() }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.TopCenter
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 760.dp)
                .testTag("floating_top_call_banner"),
            shape = RoundedCornerShape(24.dp),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            color = if (activeCall.state == CallSyncState.RINGING) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHighest
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Top Row: Caller Info + SIM badge + Live Timer + Action Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = if (activeCall.state == CallSyncState.RINGING) {
                                Color(0xFF16A34A)
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            modifier = Modifier.size(42.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Call,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = displayName,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (callState.selectedSimSlotIndex >= 0 || activeCall.simSlotIndex >= 0) {
                                    val simIdx = if (activeCall.simSlotIndex >= 0) activeCall.simSlotIndex else callState.selectedSimSlotIndex
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = MaterialTheme.colorScheme.secondaryContainer
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.SimCard,
                                                contentDescription = null,
                                                modifier = Modifier.size(11.dp),
                                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                                            )
                                            Text(
                                                text = "SIM ${simIdx + 1}",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = durationText,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                if (secondaryNumber != null) {
                                    Text(
                                        text = "• $secondaryNumber",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            if (!heldPeerLabel.isNullOrBlank()) {
                                Text(
                                    text = "On Hold: $heldPeerLabel",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.tertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Action Buttons: Answer (when ringing), Hold, Mute, Speaker, Keypad toggle, Decline/End
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (activeCall.state == CallSyncState.RINGING) {
                            Button(
                                onClick = onAnswer,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF16A34A),
                                    contentColor = Color.White
                                ),
                                shape = RoundedCornerShape(999.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                modifier = Modifier.testTag("floating_call_answer_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Call,
                                    contentDescription = "Answer Call",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Answer", maxLines = 1, softWrap = false, fontWeight = FontWeight.Bold)
                            }
                        } else {
                            // Hold / Resume toggle button directly on banner
                            val isHeld = callState.isOnHold || activeCall.isOnHold
                            FilledIconButton(
                                onClick = onToggleHold,
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = if (isHeld) {
                                        MaterialTheme.colorScheme.tertiaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    }
                                ),
                                modifier = Modifier
                                    .size(38.dp)
                                    .testTag("floating_call_hold_button")
                            ) {
                                Icon(
                                    imageVector = if (isHeld) Icons.Default.PlayArrow else Icons.Default.Pause,
                                    contentDescription = if (isHeld) "Resume Call" else "Hold Call",
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            // Mute toggle
                            FilledIconButton(
                                onClick = onToggleMute,
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = if (callState.isMuted) {
                                        MaterialTheme.colorScheme.errorContainer
                                    } else {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    }
                                ),
                                modifier = Modifier
                                    .size(38.dp)
                                    .testTag("floating_call_mute_button")
                            ) {
                                Icon(
                                    imageVector = if (callState.isMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                    contentDescription = if (callState.isMuted) "Unmute" else "Mute",
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            // Speaker toggle
                            val isSpeakerOn = callState.isSpeakerphoneOn || callState.activeAudioRoute == AudioRouteTarget.SPEAKER
                            FilledIconButton(
                                onClick = {
                                    val nextRoute = if (isSpeakerOn) {
                                        AudioRouteTarget.EARPIECE
                                    } else {
                                        AudioRouteTarget.SPEAKER
                                    }
                                    onSelectAudioRoute(nextRoute)
                                },
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = if (isSpeakerOn) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    },
                                    contentColor = if (isSpeakerOn) {
                                        MaterialTheme.colorScheme.onPrimary
                                    } else {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    }
                                ),
                                modifier = Modifier
                                    .size(38.dp)
                                    .testTag("floating_call_speaker_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.VolumeUp,
                                    contentDescription = "Speaker",
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            // Expand In-Call Keypad & Controls Sheet button
                            FilledTonalButton(
                                onClick = { isKeypadSheetExpanded = !isKeypadSheetExpanded },
                                shape = RoundedCornerShape(999.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("floating_call_expand_keypad_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Dialpad,
                                    contentDescription = "In-Call Keypad & Controls",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(
                                    imageVector = if (isKeypadSheetExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }

                        // Decline / Hang Up button
                        Button(
                            onClick = onRejectOrHangup,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFDC2626),
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            modifier = Modifier.testTag("floating_call_hangup_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.CallEnd,
                                contentDescription = if (activeCall.state == CallSyncState.RINGING) "Decline Call" else "End Call",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (activeCall.state == CallSyncState.RINGING) "Decline" else "End",
                                maxLines = 1,
                                softWrap = false,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                // Expandable Full In-Call Keypad, Hold/Swap/Conference & Audio Route Controls Sheet
                AnimatedVisibility(
                    visible = isKeypadSheetExpanded,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                            .testTag("floating_in_call_keypad_sheet"),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        HorizontalDivider()

                        // Call Hold, Swap (Switch), Conference (Merge) & Audio Route Quick Row
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterChip(
                                selected = callState.isOnHold || activeCall.isOnHold,
                                onClick = onToggleHold,
                                label = {
                                    Text(
                                        text = if (callState.isOnHold || activeCall.isOnHold) "Resume" else "Hold",
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (callState.isOnHold || activeCall.isOnHold) Icons.Default.PlayArrow else Icons.Default.Pause,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                modifier = Modifier.testTag("in_call_hold_chip")
                            )

                            FilterChip(
                                selected = false,
                                onClick = onSwapCalls,
                                label = { Text("Swap Call", maxLines = 1, softWrap = false) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.SwapCalls,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                modifier = Modifier.testTag("in_call_swap_chip")
                            )

                            if (onAddCall != null) {
                                FilterChip(
                                    selected = showAddCallInput,
                                    onClick = { showAddCallInput = !showAddCallInput },
                                    label = { Text("+ Add Call", maxLines = 1, softWrap = false) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Call,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    },
                                    modifier = Modifier.testTag("in_call_add_call_chip")
                                )
                            }

                            FilterChip(
                                selected = callState.isConference || activeCall.isConference,
                                onClick = onMergeConference,
                                label = {
                                    Text(
                                        text = if (callState.isConference || activeCall.isConference) "In Conference" else "Conference Merge",
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.CallMerge,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                modifier = Modifier.testTag("in_call_merge_chip")
                            )

                            FilterChip(
                                selected = callState.activeAudioRoute == AudioRouteTarget.EARPIECE && !callState.isSpeakerphoneOn && !callState.isBluetoothScoOn,
                                onClick = { onSelectAudioRoute(AudioRouteTarget.EARPIECE) },
                                label = { Text("Earpiece", maxLines = 1, softWrap = false) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Hearing,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            )

                            FilterChip(
                                selected = callState.isSpeakerphoneOn || callState.activeAudioRoute == AudioRouteTarget.SPEAKER,
                                onClick = { onSelectAudioRoute(AudioRouteTarget.SPEAKER) },
                                label = { Text("Speaker", maxLines = 1, softWrap = false) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.VolumeUp,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            )

                            FilterChip(
                                selected = callState.isBluetoothScoOn || callState.activeAudioRoute == AudioRouteTarget.BLUETOOTH_HEADSET,
                                onClick = { onSelectAudioRoute(AudioRouteTarget.BLUETOOTH_HEADSET) },
                                label = { Text("Bluetooth", maxLines = 1, softWrap = false) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.BluetoothAudio,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            )
                        }

                        if (showAddCallInput && onAddCall != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = addCallNumberInput,
                                    onValueChange = { addCallNumberInput = it },
                                    placeholder = { Text("2nd participant number", maxLines = 1) },
                                    singleLine = true,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("in_call_add_call_input")
                                )
                                Button(
                                    onClick = {
                                        val target = addCallNumberInput.trim()
                                        if (target.isNotEmpty()) {
                                            onAddCall(target)
                                            addCallNumberInput = ""
                                            showAddCallInput = false
                                        }
                                    },
                                    enabled = addCallNumberInput.isNotBlank(),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.testTag("in_call_add_call_dial_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Call,
                                        contentDescription = "Dial 2nd Call",
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Dial 2nd", maxLines = 1, softWrap = false)
                                }
                            }
                        }

                        if (dtmfSequence.isNotEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "DTMF: $dtmfSequence",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    FilledTonalButton(
                                        onClick = { dtmfSequence = "" },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text("Clear", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                                    }
                                }
                            }
                        }

                        // 4x3 DTMF Keypad Grid
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            DtmfGridRows.forEach { rowKeys ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    rowKeys.forEach { (digit, letters) ->
                                        FilledTonalButton(
                                            onClick = {
                                                dtmfSequence += digit
                                                onSendDtmf(digit)
                                            },
                                            shape = RoundedCornerShape(14.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(48.dp)
                                                .testTag("in_call_dtmf_key_$digit")
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    text = digit.toString(),
                                                    style = MaterialTheme.typography.titleMedium,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                                if (letters.isNotEmpty()) {
                                                    Text(
                                                        text = letters,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.7f),
                                                        maxLines = 1,
                                                        softWrap = false
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Compact floating top popup banner for incoming mirrored SMS messages on secondary devices.
 * Never opens full-screen; provides instant inline Quick Reply and Dismiss controls.
 */
@Composable
fun FloatingIncomingSmsPopupBanner(
    thread: SmsThreadSummary,
    onQuickReply: (recipientAddress: String, messageBody: String, threadId: Long) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    var replyDraft by rememberSaveable(thread.threadId, thread.lastTimestampMs) { mutableStateOf("") }
    var showReplyField by rememberSaveable(thread.threadId, thread.lastTimestampMs) { mutableStateOf(false) }

    val senderTitle = thread.contactName?.takeIf { it.isNotBlank() } ?: thread.address.ifBlank { "New SMS" }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        contentAlignment = Alignment.TopCenter
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 760.dp)
                .testTag("floating_incoming_sms_popup_banner"),
            shape = RoundedCornerShape(22.dp),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            color = MaterialTheme.colorScheme.secondaryContainer
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Sms,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "SMS · $senderTitle",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = thread.snippet,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { showReplyField = !showReplyField },
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("floating_sms_popup_reply_toggle")
                        ) {
                            Text("Reply", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .size(32.dp)
                                .testTag("floating_sms_popup_dismiss_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Dismiss SMS Popup",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = showReplyField) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = replyDraft,
                            onValueChange = { replyDraft = it },
                            placeholder = { Text("Reply to $senderTitle...") },
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("floating_sms_popup_reply_input")
                        )
                        FilledIconButton(
                            onClick = {
                                val clean = replyDraft.trim()
                                if (clean.isNotEmpty()) {
                                    onQuickReply(thread.address, clean, thread.threadId)
                                    replyDraft = ""
                                    showReplyField = false
                                    onDismiss()
                                }
                            },
                            enabled = replyDraft.isNotBlank(),
                            modifier = Modifier.testTag("floating_sms_popup_send_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Send SMS Reply"
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatCallTimer(totalSeconds: Long): String {
    val hrs = totalSeconds / 3600L
    val mins = (totalSeconds % 3600L) / 60L
    val secs = totalSeconds % 60L
    return if (hrs > 0L) {
        String.format(Locale.US, "%02d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}
