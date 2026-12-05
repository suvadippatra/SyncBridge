package com.omni.syncbridge.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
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
import kotlinx.coroutines.delay
import java.util.Locale

private val DtmfGridRows = listOf(
    listOf('1' to "", '2' to "ABC", '3' to "DEF"),
    listOf('4' to "GHI", '5' to "JKL", '6' to "MNO"),
    listOf('7' to "PQRS", '8' to "TUV", '9' to "WXYZ"),
    listOf('*' to "", '0' to "+", '#' to "")
)

/**
 * Floating Top Call Banner with Answer, Decline/Hangup, Mute, Speaker, live MM:SS duration timer,
 * and an expandable Full In-Call Keypad & Controls Sheet (live DTMF 0-9, *, #, Hold, Audio Route).
 */
@Composable
fun FloatingCallBannerAndSheet(
    callState: CallBridgeState,
    onAnswer: () -> Unit,
    onRejectOrHangup: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleHold: () -> Unit,
    onSelectAudioRoute: (AudioRouteTarget) -> Unit,
    onSendDtmf: (Char) -> Unit,
    onOpenFullOverlay: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val activeCall = callState.activeCall ?: return
    if (activeCall.state == CallSyncState.IDLE || activeCall.state == CallSyncState.DISCONNECTED) return

    var isKeypadSheetExpanded by rememberSaveable { mutableStateOf(false) }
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

    val durationText = remember(elapsedSeconds, activeCall.state, callState.isOnHold) {
        when {
            callState.isOnHold -> "On Hold · ${formatCallTimer(elapsedSeconds)}"
            activeCall.state == CallSyncState.RINGING -> "Incoming Call"
            activeCall.state == CallSyncState.DIALING -> "Dialing..."
            activeCall.state == CallSyncState.ACTIVE -> formatCallTimer(elapsedSeconds)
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

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.TopCenter
    ) {
        ElevatedCard(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 760.dp)
                .testTag("floating_top_call_banner"),
            shape = RoundedCornerShape(22.dp),
            elevation = CardDefaults.elevatedCardElevation(defaultElevation = 8.dp),
            colors = CardDefaults.elevatedCardColors(
                containerColor = if (activeCall.state == CallSyncState.RINGING) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                }
            )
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
                                if (callState.selectedSimSlotIndex >= 0) {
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
                                                text = "SIM ${callState.selectedSimSlotIndex + 1}",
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
                        }
                    }

                    // Action Buttons: Answer (when ringing), Mute, Speaker, Keypad toggle, Decline/End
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
                                    contentDescription = "In-Call Keypad",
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

                // Expandable Full In-Call Keypad & Audio Route Controls Sheet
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

                        // Audio Route & Hold Quick Row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterChip(
                                selected = callState.isOnHold,
                                onClick = onToggleHold,
                                label = {
                                    Text(
                                        text = if (callState.isOnHold) "Resume" else "Hold",
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (callState.isOnHold) Icons.Default.PlayArrow else Icons.Default.Pause,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                modifier = Modifier.testTag("in_call_hold_chip")
                            )

                            FilterChip(
                                selected = callState.activeAudioRoute == AudioRouteTarget.EARPIECE,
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
                                selected = callState.activeAudioRoute == AudioRouteTarget.BLUETOOTH_HEADSET,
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
