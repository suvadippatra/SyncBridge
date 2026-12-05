package com.omni.syncbridge.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Reusable side-by-side split pane with a user-draggable vertical divider handle.
 * Used across all tablet/desktop layouts:
 * - Left Device Panel vs Right Workspace in [com.omni.syncbridge.ui.LinkToWindowsTabletShell]
 * - SMS Conversations list vs Active Chat Conversation in CommsHub
 * - Call History / Contacts list vs Dialpad in CommsHub
 * - File Explorer Folders/Buckets pane vs File Grid in FileExplorerScreen
 */
@Composable
fun ResizableSplitPane(
    initialSplitFraction: Float = 0.36f,
    minSplitFraction: Float = 0.22f,
    maxSplitFraction: Float = 0.65f,
    splitKey: String = "default_split_pane",
    modifier: Modifier = Modifier,
    leftPane: @Composable () -> Unit,
    rightPane: @Composable () -> Unit
) {
    var splitFraction by rememberSaveable(splitKey) {
        mutableFloatStateOf(initialSplitFraction.coerceIn(minSplitFraction, maxSplitFraction))
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val totalWidthPx = with(density) { maxWidth.toPx().coerceAtLeast(1f) }
        val handleWidth = 14.dp
        val leftWidth = ((maxWidth - handleWidth) * splitFraction).coerceAtLeast(120.dp)
        val rightWidth = ((maxWidth - handleWidth) * (1f - splitFraction)).coerceAtLeast(160.dp)

        Row(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .width(leftWidth)
                    .fillMaxHeight()
            ) {
                leftPane()
            }

            // Draggable vertical divider with pill indicator (double-tap resets to default fraction)
            Box(
                modifier = Modifier
                    .width(handleWidth)
                    .fillMaxHeight()
                    .testTag("resizable_split_handle_$splitKey")
                    .pointerInput(splitKey, minSplitFraction, maxSplitFraction, initialSplitFraction) {
                        detectTapGestures(
                            onDoubleTap = {
                                splitFraction = initialSplitFraction.coerceIn(minSplitFraction, maxSplitFraction)
                            }
                        )
                    }
                    .pointerInput(splitKey, totalWidthPx, minSplitFraction, maxSplitFraction) {
                        detectHorizontalDragGestures { change, dragAmount ->
                            change.consume()
                            val delta = dragAmount / totalWidthPx
                            splitFraction = (splitFraction + delta).coerceIn(minSplitFraction, maxSplitFraction)
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                // Subtle vertical track line
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .padding(vertical = 12.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                )
                // Grabber pill handle
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .height(44.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.65f))
                )
            }

            Box(
                modifier = Modifier
                    .width(rightWidth)
                    .fillMaxHeight()
            ) {
                rightPane()
            }
        }
    }
}

/**
 * Single-line non-breaking Material 3 label that never wraps mid-word.
 */
@Composable
fun NoBreakText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign? = null
) {
    Text(
        text = text,
        modifier = modifier,
        style = style,
        color = color,
        fontWeight = fontWeight,
        textAlign = textAlign,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis
    )
}
