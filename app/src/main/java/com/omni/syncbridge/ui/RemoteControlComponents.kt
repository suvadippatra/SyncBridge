package com.omni.syncbridge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.ViewCarousel
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.ActiveEncryptionSuite
import com.omni.syncbridge.ContactMutationOp
import com.omni.syncbridge.ControlPacket
import com.omni.syncbridge.PeerCapabilityMatrix
import com.omni.syncbridge.RemoteEngineMode
import com.omni.syncbridge.SyncedContactEntry
import com.omni.syncbridge.files.MediaBucketFilter

/**
 * Compact single-line badge displaying the negotiated Android 9+ Omni engine vs Android 8 Oreo engine
 * and active dual-layer XChaCha20-Poly1305 + mTLS encryption suite.
 * Strictly enforces maxLines = 1 and softWrap = false so text never wraps vertically.
 */
@Composable
fun EncryptedEngineBadge(
    capabilities: PeerCapabilityMatrix,
    modifier: Modifier = Modifier
) {
    val engineLabel = capabilities.resolvedEngineMode.shortBadge
    val cipherLabel = capabilities.encryptionSuite.shortBadge
    Surface(
        modifier = modifier.testTag("encrypted_engine_badge"),
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = "Encrypted link",
                modifier = Modifier.size(13.dp),
                tint = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Text(
                text = "$engineLabel • $cipherLabel",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Horizontal scrollable MediaStore bucket filter row for categorized file discovery.
 * Strictly single-line non-wrapping pills.
 */
@Composable
fun MediaBucketFilterRow(
    selectedFilter: MediaBucketFilter,
    onSelectFilter: (MediaBucketFilter) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .testTag("media_bucket_filter_row"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MediaBucketFilter.entries.forEach { bucket ->
            val selected = bucket == selectedFilter
            val icon = when (bucket) {
                MediaBucketFilter.ALL -> Icons.Default.Folder
                MediaBucketFilter.IMAGES -> Icons.Default.Image
                MediaBucketFilter.VIDEOS -> Icons.Default.VideoFile
                MediaBucketFilter.AUDIO -> Icons.Default.AudioFile
                MediaBucketFilter.DOCUMENTS -> Icons.Default.Description
            }
            FilterChip(
                selected = selected,
                onClick = { onSelectFilter(bucket) },
                modifier = Modifier.testTag("bucket_chip_${bucket.name.lowercase()}"),
                leadingIcon = {
                    Icon(
                        imageVector = icon,
                        contentDescription = bucket.label,
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = {
                    Text(
                        text = bucket.label,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )
        }
    }
}

/**
 * Minimalist Contact Create / Edit / Delete dialog supporting multi-field ContactsContract sync.
 * Zero redundant sub-headings; clean single-line action buttons.
 */
@Composable
fun MinimalContactEditorDialog(
    initialContact: SyncedContactEntry? = null,
    onDismiss: () -> Unit,
    onSubmitMutation: (ControlPacket.RemoteContactMutationCommand) -> Unit
) {
    val isEditing = initialContact != null
    var displayName by remember(initialContact) { mutableStateOf(initialContact?.displayName.orEmpty()) }
    var phoneNumber by remember(initialContact) { mutableStateOf(initialContact?.phoneNumber.orEmpty()) }
    var secondPhone by remember(initialContact) {
        mutableStateOf(initialContact?.additionalPhones?.firstOrNull().orEmpty())
    }
    var email by remember(initialContact) {
        mutableStateOf(initialContact?.emails?.firstOrNull().orEmpty())
    }
    var organization by remember(initialContact) {
        mutableStateOf(initialContact?.organization.orEmpty())
    }
    var notes by remember(initialContact) {
        mutableStateOf(initialContact?.notes.orEmpty())
    }
    var isStarred by remember(initialContact) {
        mutableStateOf(initialContact?.isStarred ?: false)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (isEditing) "Edit Contact" else "New Contact",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                IconButton(
                    onClick = { isStarred = !isStarred },
                    modifier = Modifier.testTag("contact_star_toggle")
                ) {
                    Icon(
                        imageVector = if (isStarred) Icons.Default.Star else Icons.Default.StarBorder,
                        contentDescription = "Favorite",
                        tint = if (isStarred) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("Name", maxLines = 1, softWrap = false) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("contact_name_input")
                )
                OutlinedTextField(
                    value = phoneNumber,
                    onValueChange = { phoneNumber = it },
                    label = { Text("Mobile Phone", maxLines = 1, softWrap = false) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("contact_phone_input")
                )
                OutlinedTextField(
                    value = secondPhone,
                    onValueChange = { secondPhone = it },
                    label = { Text("Secondary Phone", maxLines = 1, softWrap = false) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Email", maxLines = 1, softWrap = false) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("contact_email_input")
                )
                OutlinedTextField(
                    value = organization,
                    onValueChange = { organization = it },
                    label = { Text("Company / Role", maxLines = 1, softWrap = false) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Notes", maxLines = 1, softWrap = false) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isEditing && initialContact != null) {
                    IconButton(
                        onClick = {
                            onSubmitMutation(
                                ControlPacket.RemoteContactMutationCommand(
                                    operation = ContactMutationOp.DELETE,
                                    contactId = initialContact.contactId,
                                    displayName = initialContact.displayName,
                                    phoneNumber = initialContact.phoneNumber
                                )
                            )
                            onDismiss()
                        },
                        modifier = Modifier.testTag("contact_delete_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Delete Contact",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("contact_cancel_button")
                ) {
                    Text("Cancel", maxLines = 1, softWrap = false)
                }
                TextButton(
                    onClick = {
                        if (displayName.isNotBlank() || phoneNumber.isNotBlank()) {
                            onSubmitMutation(
                                ControlPacket.RemoteContactMutationCommand(
                                    operation = if (isEditing) ContactMutationOp.UPDATE else ContactMutationOp.CREATE,
                                    contactId = initialContact?.contactId.orEmpty(),
                                    displayName = displayName.trim().ifBlank { phoneNumber.trim() },
                                    phoneNumber = phoneNumber.trim(),
                                    additionalPhones = if (secondPhone.isNotBlank()) listOf(secondPhone.trim()) else emptyList(),
                                    email = email.trim(),
                                    organization = organization.trim(),
                                    notes = notes.trim(),
                                    isStarred = isStarred
                                )
                            )
                            onDismiss()
                        }
                    },
                    modifier = Modifier.testTag("contact_save_button")
                ) {
                    Text("Save", fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                }
            }
        }
    )
}

/**
 * Minimalist Continuous Gesture Stream Touchpad for remote device control.
 * Dispatches continuous normalized pointer stream events ("down", "move", "up", "cancel")
 * to StreamTouchInjector on the peer device, and supports inward bezel edge swipes.
 */
@Composable
fun ContinuousRemoteTouchPad(
    engineMode: RemoteEngineMode,
    onSendRemoteInputJson: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var padSize by remember { mutableStateOf(IntSize(1, 1)) }
    var lastNormPoint by remember { mutableStateOf<Offset?>(null) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.TouchApp,
                    contentDescription = "Gesture Stream",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Gesture Pad",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
            ) {
                Text(
                    text = "${engineMode.shortBadge} Stream",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f))
                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                .onSizeChanged { padSize = it }
                .testTag("continuous_remote_touch_pad")
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val w = padSize.width.coerceAtLeast(1).toFloat()
                        val h = padSize.height.coerceAtLeast(1).toFloat()
                        val startX = (down.position.x / w).coerceIn(0f, 1f)
                        val startY = (down.position.y / h).coerceIn(0f, 1f)
                        lastNormPoint = Offset(startX, startY)
                        onSendRemoteInputJson("""{"type":"touch","action":"down","x":$startX,"y":$startY}""")

                        var lastX = startX
                        var lastY = startY
                        var isPressed = true
                        while (isPressed) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull() ?: break
                            val curX = (change.position.x / w).coerceIn(0f, 1f)
                            val curY = (change.position.y / h).coerceIn(0f, 1f)
                            if (change.pressed) {
                                if (kotlin.math.abs(curX - lastX) > 0.008f || kotlin.math.abs(curY - lastY) > 0.008f) {
                                    lastX = curX
                                    lastY = curY
                                    lastNormPoint = Offset(curX, curY)
                                    onSendRemoteInputJson("""{"type":"touch","action":"move","x":$curX,"y":$curY}""")
                                }
                                change.consume()
                            } else {
                                isPressed = false
                                lastNormPoint = null
                                onSendRemoteInputJson("""{"type":"touch","action":"up","x":$curX,"y":$curY}""")
                                change.consume()
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val activePt = lastNormPoint
            Text(
                text = if (activePt != null) {
                    String.format(java.util.Locale.US, "%.0f%% × %.0f%%", activePt.x * 100f, activePt.y * 100f)
                } else {
                    "Touch, Hold, Drag or Swipe Edges"
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Single-line horizontal navigation bar for global keys
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val navActions = listOf(
                Triple("Back", "back", Icons.AutoMirrored.Filled.ArrowBack),
                Triple("Home", "home", Icons.Default.Home),
                Triple("Recents", "recents", Icons.Default.ViewCarousel),
                Triple("Alerts", "notifications", Icons.Default.Notifications)
            )
            navActions.forEach { (label, keyCmd, icon) ->
                OutlinedButton(
                    onClick = { onSendRemoteInputJson("""{"type":"key","key":"$keyCmd"}""") },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("remote_key_$keyCmd")
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
