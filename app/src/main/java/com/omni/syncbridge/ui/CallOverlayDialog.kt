package com.omni.syncbridge.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.AudioRouteTarget
import com.omni.syncbridge.CallBridgeState
import com.omni.syncbridge.CallSyncState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun FullScreenCallOverlay(
    callState: CallBridgeState,
    onAnswer: () -> Unit,
    onRejectOrHangup: () -> Unit,
    onSelectAudioRoute: (AudioRouteTarget) -> Unit,
    onToggleMute: () -> Unit,
    onMinimize: () -> Unit,
    onToggleHold: () -> Unit = {},
    onSendDtmf: (Char) -> Unit = {}
) {
    val activeCall = callState.activeCall ?: return
    var elapsedSec by remember(activeCall.callId, activeCall.state, callState.callDurationSec, activeCall.callDurationSec) {
        mutableIntStateOf(maxOf(callState.callDurationSec, activeCall.callDurationSec))
    }
    var showDtmfPad by remember { mutableStateOf(false) }
    var dtmfSequence by remember { mutableStateOf("") }
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val isHostDefaultDialer = callState.isHostDefaultDialer

    LaunchedEffect(activeCall.state) {
        if (activeCall.state == CallSyncState.ACTIVE) {
            while (true) {
                delay(1000L)
                elapsedSec++
            }
        }
    }

    val isSpeakerActive = callState.isSpeakerphoneOn ||
        activeCall.isSpeakerphoneOn ||
        callState.activeAudioRoute == AudioRouteTarget.SPEAKER
    val isBluetoothActive = callState.isBluetoothScoOn ||
        activeCall.isBluetoothScoOn ||
        callState.activeAudioRoute == AudioRouteTarget.BLUETOOTH_HEADSET
    val isMuted = callState.isMuted || activeCall.isMuted
    val isOnHold = callState.isOnHold || activeCall.isOnHold || activeCall.state == CallSyncState.HOLDING
    val isSpam = callState.isSpamWarning || activeCall.isSpam

    val primaryDisplayName = callState.contactSourceName?.takeIf { it.isNotBlank() }
        ?: activeCall.contactName?.takeIf { it.isNotBlank() }
        ?: callState.cnapSourceName?.takeIf { it.isNotBlank() }
        ?: activeCall.cnapName?.takeIf { it.isNotBlank() }
        ?: callState.truecallerSourceName?.takeIf { it.isNotBlank() }
        ?: activeCall.truecallerName?.takeIf { it.isNotBlank() }
        ?: activeCall.phoneNumber

    val cnapBadge = callState.cnapSourceName?.takeIf { it.isNotBlank() }
        ?: activeCall.cnapName?.takeIf { it.isNotBlank() }
    val truecallerBadge = callState.truecallerSourceName?.takeIf { it.isNotBlank() }
        ?: activeCall.truecallerName?.takeIf { it.isNotBlank() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x8A000000))
            .padding(horizontal = 16.dp, vertical = 16.dp)
            .testTag("full_screen_call_overlay"),
        contentAlignment = Alignment.TopCenter
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = Color(0xFF0F172A),
            tonalElevation = 12.dp,
            shadowElevation = 16.dp,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 440.dp)
                .padding(top = 12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Top Bar: DND Override Pill + Live Hardware State Pills + Minimize
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Surface(
                            color = Color(0xFF7C3AED),
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.testTag("call_overlay_dnd_bypass_badge")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.NotificationsActive,
                                    contentDescription = "DND Override Active",
                                    tint = Color.White,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = "DND Bypass",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                        if (isSpeakerActive) {
                            HardwareStatusPill(label = "Speaker", activeColor = Color(0xFF2563EB))
                        }
                        if (isBluetoothActive) {
                            HardwareStatusPill(label = "BT Audio", activeColor = Color(0xFF0284C7))
                        }
                        if (isMuted) {
                            HardwareStatusPill(label = "Mic Muted", activeColor = Color(0xFFD97706))
                        }
                    }

                    IconButton(
                        onClick = onMinimize,
                        modifier = Modifier.testTag("overlay_minimize_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "Minimize Call Popup",
                            tint = Color.White
                        )
                    }
                }

                // Caller Identity Section (Contact + Indian CNAP + Truecaller Lite + Spam Badge)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                if (isSpam) {
                    Surface(
                        color = Color(0xFFB91C1C),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.testTag("call_overlay_spam_badge")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = "Spam Warning",
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = callState.truecallerSpamLabel?.takeIf { it.isNotBlank() } ?: "SPAM WARNING",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .background(Color(0xFF1E293B), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Person,
                        contentDescription = "Caller Avatar",
                        tint = Color(0xFF38BDF8),
                        modifier = Modifier.size(40.dp)
                    )
                }

                Text(
                    text = primaryDisplayName,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Text(
                    text = activeCall.phoneNumber,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color(0xFF94A3B8)
                )

                // Source Metadata Chips (CNAP + Truecaller Lite)
                if (cnapBadge != null || truecallerBadge != null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (cnapBadge != null) {
                            Surface(
                                color = Color(0xFF1E293B),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    text = cnapBadge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF38BDF8),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                        if (truecallerBadge != null) {
                            Surface(
                                color = Color(0xFF1E293B),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    text = truecallerBadge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFA7F3D0),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }

                val mins = elapsedSec / 60
                val secs = elapsedSec % 60
                val statusAndTimerText = when {
                    isOnHold -> "On Hold · %02d:%02d".format(mins, secs)
                    activeCall.state == CallSyncState.RINGING -> "Incoming Call on SIM Host..."
                    activeCall.state == CallSyncState.DIALING -> "Dialing on SIM Host..."
                    activeCall.state == CallSyncState.ACTIVE -> "Active · %02d:%02d".format(mins, secs)
                    else -> activeCall.state.name
                }
                Text(
                    text = statusAndTimerText,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF38BDF8),
                    modifier = Modifier.testTag("overlay_call_timer_text")
                )
            }

            // 2x3 Responsive Call Control Grid (Fixes 360dp horizontal chip clipping)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("call_control_grid_2x3"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Row 1: [Speaker] [Bluetooth] [Mute]
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CallControlGridButton(
                        label = "Speaker",
                        icon = Icons.AutoMirrored.Filled.VolumeUp,
                        selected = isSpeakerActive,
                        onClick = {
                            val target = if (isSpeakerActive) {
                                AudioRouteTarget.EARPIECE
                            } else {
                                AudioRouteTarget.SPEAKER
                            }
                            onSelectAudioRoute(target)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("overlay_route_speaker")
                    )

                    CallControlGridButton(
                        label = "Bluetooth",
                        icon = Icons.Default.BluetoothAudio,
                        selected = isBluetoothActive,
                        onClick = {
                            onSelectAudioRoute(AudioRouteTarget.BLUETOOTH_HEADSET)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("overlay_route_bluetooth_headset")
                    )

                    CallControlGridButton(
                        label = if (isMuted) "Muted" else "Mute",
                        icon = if (isMuted) Icons.Default.MicOff else Icons.Default.Mic,
                        selected = isMuted,
                        onClick = onToggleMute,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("overlay_mute_button")
                    )
                }

                // Row 2: [Hold] [Keypad] [Ear / Host]
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val showLockedSnackbar: () -> Unit = {
                        coroutineScope.launch {
                            snackbarHostState.showSnackbar("Enable SyncBridge as Default Dialer on Host to use Hold & In-Call Keypad")
                        }
                    }

                    CallControlGridButton(
                        label = if (isOnHold) "Resume" else "Hold",
                        icon = Icons.Default.Pause,
                        selected = isOnHold,
                        onClick = if (isHostDefaultDialer) onToggleHold else { { showLockedSnackbar() } },
                        lockedBadge = !isHostDefaultDialer,
                        contentAlpha = if (isHostDefaultDialer) 1f else 0.4f,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("overlay_hold_button")
                    )

                    CallControlGridButton(
                        label = "Keypad",
                        icon = Icons.Default.Dialpad,
                        selected = showDtmfPad,
                        onClick = if (isHostDefaultDialer) { { showDtmfPad = !showDtmfPad } } else { { showLockedSnackbar() } },
                        lockedBadge = !isHostDefaultDialer,
                        contentAlpha = if (isHostDefaultDialer) 1f else 0.4f,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("overlay_keypad_button")
                    )

                    CallControlGridButton(
                        label = "Ear / Host",
                        icon = Icons.Default.PhoneInTalk,
                        selected = !isSpeakerActive && !isBluetoothActive &&
                            callState.activeAudioRoute == AudioRouteTarget.EARPIECE,
                        onClick = {
                            onSelectAudioRoute(AudioRouteTarget.EARPIECE)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("overlay_route_earpiece")
                    )
                }

                // Expandable Inline DTMF Keypad
                AnimatedVisibility(visible = showDtmfPad) {
                    Surface(
                        color = Color(0xFF1E293B),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("overlay_dtmf_grid")
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            if (dtmfSequence.isNotEmpty()) {
                                Text(
                                    text = dtmfSequence,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Color.White,
                                    modifier = Modifier.padding(bottom = 4.dp)
                                )
                            }
                            val dtmfRows = listOf(
                                listOf('1', '2', '3'),
                                listOf('4', '5', '6'),
                                listOf('7', '8', '9'),
                                listOf('*', '0', '#')
                            )
                            dtmfRows.forEach { row ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly
                                ) {
                                    row.forEach { digit ->
                                        TextButton(
                                            onClick = {
                                                dtmfSequence += digit
                                                onSendDtmf(digit)
                                            },
                                            modifier = Modifier
                                                .size(width = 72.dp, height = 42.dp)
                                                .testTag("dtmf_key_$digit")
                                        ) {
                                            Text(
                                                text = digit.toString(),
                                                style = MaterialTheme.typography.titleLarge,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Bottom Tactile Green Answer & Red Hang Up Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (activeCall.state == CallSyncState.RINGING) {
                    Button(
                        onClick = onAnswer,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
                        shape = RoundedCornerShape(28.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(58.dp)
                            .testTag("overlay_answer_button")
                    ) {
                        Icon(Icons.Default.Call, contentDescription = "Answer")
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Answer",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Button(
                    onClick = onRejectOrHangup,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                    shape = RoundedCornerShape(28.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(58.dp)
                        .testTag("overlay_reject_button")
                ) {
                    Icon(Icons.Default.CallEnd, contentDescription = "Hang Up")
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (activeCall.state == CallSyncState.RINGING) "Decline" else "Hang Up",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 74.dp)
        )
    }
}

@Composable
private fun HardwareStatusPill(
    label: String,
    activeColor: Color
) {
    Surface(
        color = activeColor,
        shape = RoundedCornerShape(999.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun CallControlGridButton(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    lockedBadge: Boolean = false,
    contentAlpha: Float = 1f
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (selected) Color(0xFF2563EB) else Color(0xFF1E293B),
        contentColor = Color.White.copy(alpha = contentAlpha),
        modifier = modifier.height(66.dp)
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (lockedBadge) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = "Locked",
                    tint = Color(0xFFCBD5E1).copy(alpha = 0.8f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 6.dp, end = 6.dp)
                        .size(13.dp)
                )
            }
        }
    }
}
