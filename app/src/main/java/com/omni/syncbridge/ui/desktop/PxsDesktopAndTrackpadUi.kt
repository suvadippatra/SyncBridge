package com.omni.syncbridge.ui.desktop

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.DeveloperMode
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.omni.syncbridge.cast.PxsProjectionModality
import com.omni.syncbridge.cast.RemoteScreenHostUiState
import com.omni.syncbridge.desktop.ArGlassesUiState
import com.omni.syncbridge.desktop.DesktopPresentationUiState
import com.omni.syncbridge.desktop.DesktopWorkspaceState
import com.omni.syncbridge.desktop.PxsDesktopWindowManager
import com.omni.syncbridge.desktop.PxsPoint
import com.omni.syncbridge.desktop.ResizeZone
import com.omni.syncbridge.desktop.TouchpadAction
import com.omni.syncbridge.desktop.TouchpadGestureRecognizer
import com.omni.syncbridge.desktop.WindowSnapZone
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Adaptive PXS Desktop Studio hosting all 4 projection modalities:
 * 1. Cable DP Alt / HDMI (`android.app.Presentation`)
 * 2. AnyScreen Browser WebClient
 * 3. DirectScreen Floating Window Manager + Dock
 * 4. AR Smart Glasses 3DoF USB HID IMU + Smart Webcam Auto-Zoom + Virtual Trackpad + AOSP Bypass
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PxsDesktopStudioScreen(
    selectedModality: PxsProjectionModality,
    presentationState: DesktopPresentationUiState,
    workspace: DesktopWorkspaceState = DesktopWorkspaceState(),
    arGlassesState: ArGlassesUiState,
    remoteHostState: RemoteScreenHostUiState,
    onSelectModality: (PxsProjectionModality) -> Unit,
    onWorkspaceChange: (DesktopWorkspaceState) -> Unit = {},
    onStartCablePresentation: () -> Unit,
    onStopCablePresentation: () -> Unit,
    onRefreshDisplays: () -> Unit,
    onOpenAnyScreenDialog: () -> Unit,
    onScanArGlasses: () -> Unit,
    onStartArTracking: () -> Unit,
    onStopArTracking: () -> Unit,
    onRecenterAr: () -> Unit,
    onOpenDeveloperOptions: () -> Unit,
    onRemoteTrackpadDelta: (Float, Float) -> Unit,
    onRemoteTrackpadTap: () -> Unit,
    onRemoteTrackpadSecondaryTap: () -> Unit = {},
    onRemoteTrackpadScroll: (Float, Float) -> Unit = { _, _ -> },
    onRemoteTrackpadPinchZoom: (Float) -> Unit = {},
    onRemoteTrackpadThreeFingerAction: (TouchpadAction) -> Unit = {},
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val trackpadRecognizer = remember { TouchpadGestureRecognizer() }
    var sensitivity by remember { mutableFloatStateOf(1.35f) }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("PXS Desktop") },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("pxs_desktop_back")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
        ) {
            val isWide = maxWidth >= 800.dp
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .widthIn(max = 1120.dp)
                    .align(Alignment.TopCenter)
            ) {
                // 4 Projection Modality Chips
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PxsProjectionModality.entries.forEach { modality ->
                        FilterChip(
                            selected = selectedModality == modality,
                            onClick = { onSelectModality(modality) },
                            label = { Text(modality.label) },
                            leadingIcon = {
                                val icon = when (modality) {
                                    PxsProjectionModality.CABLE_DP_ALT -> Icons.Default.DesktopWindows
                                    PxsProjectionModality.ANYSCREEN_WEB -> Icons.Default.Language
                                    PxsProjectionModality.DIRECT_SCREEN -> Icons.Default.OpenInFull
                                    PxsProjectionModality.AR_GLASSES_3DOF -> Icons.Default.Visibility
                                }
                                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            modifier = Modifier.testTag("pxs_modality_${modality.name.lowercase()}")
                        )
                    }
                }

                when (selectedModality) {
                    PxsProjectionModality.CABLE_DP_ALT -> {
                        CableDpAltCard(
                            state = presentationState,
                            onRefresh = onRefreshDisplays,
                            onStart = onStartCablePresentation,
                            onStop = onStopCablePresentation
                        )
                    }
                    PxsProjectionModality.ANYSCREEN_WEB -> {
                        AnyScreenModalityCard(
                            hostState = remoteHostState,
                            onOpenDialog = onOpenAnyScreenDialog
                        )
                    }
                    PxsProjectionModality.DIRECT_SCREEN -> {
                        DirectScreenCanvas(
                            workspace = workspace,
                            onWorkspaceChange = onWorkspaceChange
                        )
                    }
                    PxsProjectionModality.AR_GLASSES_3DOF -> {
                        ArGlassesHudCard(
                            state = arGlassesState,
                            onScan = onScanArGlasses,
                            onStart = onStartArTracking,
                            onStop = onStopArTracking,
                            onRecenter = onRecenterAr
                        )
                    }
                }

                if (isWide) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        VirtualTrackpadCard(
                            recognizer = trackpadRecognizer,
                            sensitivity = sensitivity,
                            onSensitivityChange = {
                                sensitivity = it
                                trackpadRecognizer.sensitivity = it
                            },
                            onDelta = onRemoteTrackpadDelta,
                            onTap = onRemoteTrackpadTap,
                            onSecondaryTap = onRemoteTrackpadSecondaryTap,
                            onScroll = onRemoteTrackpadScroll,
                            onPinchZoom = onRemoteTrackpadPinchZoom,
                            onThreeFingerAction = onRemoteTrackpadThreeFingerAction,
                            modifier = Modifier.weight(1f)
                        )
                        SmartWebcamPreviewCard(
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    VirtualTrackpadCard(
                        recognizer = trackpadRecognizer,
                        sensitivity = sensitivity,
                        onSensitivityChange = {
                            sensitivity = it
                            trackpadRecognizer.sensitivity = it
                        },
                        onDelta = onRemoteTrackpadDelta,
                        onTap = onRemoteTrackpadTap,
                        onSecondaryTap = onRemoteTrackpadSecondaryTap,
                        onScroll = onRemoteTrackpadScroll,
                        onPinchZoom = onRemoteTrackpadPinchZoom,
                        onThreeFingerAction = onRemoteTrackpadThreeFingerAction,
                        modifier = Modifier.fillMaxWidth()
                    )
                    SmartWebcamPreviewCard(
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                AospBypassCard(
                    state = presentationState,
                    onOpenDeveloperOptions = onOpenDeveloperOptions
                )
            }
        }
    }
}

@Composable
private fun CableDpAltCard(
    state: DesktopPresentationUiState,
    onRefresh: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.DesktopWindows, contentDescription = null)
                Text("DP Alt / HDMI Display", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            Text(state.statusMessage, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onRefresh, modifier = Modifier.testTag("pxs_refresh_displays")) {
                    Text("Scan")
                }
                if (state.isPresentationActive) {
                    OutlinedButton(onClick = onStop, modifier = Modifier.testTag("pxs_stop_presentation")) {
                        Text("Stop")
                    }
                } else {
                    Button(
                        onClick = onStart,
                        enabled = state.externalDisplays.isNotEmpty(),
                        modifier = Modifier.testTag("pxs_start_presentation")
                    ) {
                        Text("Project")
                    }
                }
            }
        }
    }
}

@Composable
private fun AnyScreenModalityCard(
    hostState: RemoteScreenHostUiState,
    onOpenDialog: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Language, contentDescription = null)
                Text("AnyScreen WebClient", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            Text(
                text = if (hostState.isHosting) "${hostState.webClientUrl} · Code ${hostState.pairingCode}" else hostState.statusMessage,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = if (hostState.isHosting) FontFamily.Monospace else FontFamily.Default
            )
            Button(onClick = onOpenDialog, modifier = Modifier.testTag("pxs_open_anyscreen")) {
                Text(if (hostState.isHosting) "Manage Session" else "Launch AnyScreen")
            }
        }
    }
}

@Composable
private fun DirectScreenCanvas(
    workspace: DesktopWorkspaceState,
    onWorkspaceChange: (DesktopWorkspaceState) -> Unit
) {
    val density = LocalDensity.current
    val latestWorkspace by rememberUpdatedState(workspace)
    val latestOnChange by rememberUpdatedState(onWorkspaceChange)

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        modifier = Modifier
            .fillMaxWidth()
            .height(340.dp)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
            .testTag("pxs_directscreen_canvas")
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val canvasPxW = with(density) { maxWidth.toPx() }.coerceAtLeast(320f)
            val canvasPxH = with(density) { maxHeight.toPx() }.coerceAtLeast(240f)
            val scaleX = canvasPxW / workspace.canvasWidth
            val scaleY = canvasPxH / workspace.canvasHeight

            // Snap-zone ghost preview during edge drag
            if (workspace.activeSnapPreview != WindowSnapZone.NONE) {
                PxsDesktopWindowManager.snapBounds(
                    workspace.activeSnapPreview,
                    workspace.canvasWidth,
                    workspace.canvasHeight,
                    workspace.dockHeight
                )?.let { snap ->
                    Box(
                        modifier = Modifier
                            .offset {
                                IntOffset(
                                    (snap.left * scaleX).roundToInt(),
                                    (snap.top * scaleY).roundToInt()
                                )
                            }
                            .width(with(density) { (snap.width * scaleX).toDp() })
                            .height(with(density) { (snap.height * scaleY).toDp() })
                            .padding(4.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f))
                            .border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp))
                    )
                }
            }

            workspace.windows
                .filterNot { it.isMinimized }
                .sortedBy { it.zIndex }
                .forEach { win ->
                    val isFocused = workspace.activeWindowId == win.id
                    val leftPx = (win.bounds.left * scaleX).roundToInt()
                    val topPx = (win.bounds.top * scaleY).roundToInt()
                    val widthDp = with(density) { (win.bounds.width * scaleX).toDp() }.coerceAtLeast(130.dp)
                    val heightDp = with(density) { (win.bounds.height * scaleY).toDp() }.coerceAtLeast(96.dp)

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        tonalElevation = if (isFocused) 6.dp else 2.dp,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .offset { IntOffset(leftPx, topPx) }
                            .width(widthDp)
                            .height(heightDp)
                            .border(
                                width = if (isFocused) 1.5.dp else 1.dp,
                                color = if (isFocused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                shape = RoundedCornerShape(12.dp)
                            )
                            .clickable { latestOnChange(PxsDesktopWindowManager.focusWindow(latestWorkspace, win.id)) }
                    ) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.secondaryContainer)
                                    .pointerInput(win.id, scaleX, scaleY) {
                                        detectDragGestures(
                                            onDragEnd = {
                                                val ws = latestWorkspace
                                                val snapZone = ws.activeSnapPreview
                                                val snapRect = PxsDesktopWindowManager.snapBounds(
                                                    snapZone,
                                                    ws.canvasWidth,
                                                    ws.canvasHeight,
                                                    ws.dockHeight
                                                )
                                                if (snapRect != null) {
                                                    latestOnChange(
                                                        ws.copy(
                                                            activeSnapPreview = WindowSnapZone.NONE,
                                                            windows = ws.windows.map { item ->
                                                                if (item.id == win.id) {
                                                                    item.copy(
                                                                        preMaximizeBounds = item.preMaximizeBounds ?: item.bounds,
                                                                        bounds = snapRect,
                                                                        isMaximized = snapZone == WindowSnapZone.MAXIMIZE
                                                                    )
                                                                } else item
                                                            }
                                                        )
                                                    )
                                                } else if (snapZone != WindowSnapZone.NONE) {
                                                    latestOnChange(ws.copy(activeSnapPreview = WindowSnapZone.NONE))
                                                }
                                            },
                                            onDragCancel = {
                                                val ws = latestWorkspace
                                                if (ws.activeSnapPreview != WindowSnapZone.NONE) {
                                                    latestOnChange(ws.copy(activeSnapPreview = WindowSnapZone.NONE))
                                                }
                                            },
                                            onDrag = { change, dragAmount ->
                                                change.consume()
                                                val moved = PxsDesktopWindowManager.moveWindow(
                                                    PxsDesktopWindowManager.focusWindow(latestWorkspace, win.id),
                                                    win.id,
                                                    dragAmount.x / scaleX,
                                                    dragAmount.y / scaleY
                                                )
                                                val targetWin = moved.windows.firstOrNull { it.id == win.id }
                                                val probeX = ((targetWin?.bounds?.left ?: 0f) + change.position.x / scaleX)
                                                    .coerceIn(0f, moved.canvasWidth)
                                                val probeY = ((targetWin?.bounds?.top ?: 0f) + change.position.y / scaleY)
                                                    .coerceIn(0f, moved.canvasHeight)
                                                val zone = PxsDesktopWindowManager.detectSnapZone(
                                                    PxsPoint(probeX, probeY),
                                                    moved.canvasWidth,
                                                    moved.canvasHeight
                                                )
                                                latestOnChange(moved.copy(activeSnapPreview = zone))
                                            }
                                        )
                                    }
                                    .padding(start = 8.dp, end = 2.dp)
                            ) {
                                Text(
                                    text = win.title,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f)
                                )
                                Row {
                                    IconButton(
                                        onClick = { latestOnChange(PxsDesktopWindowManager.toggleMinimize(latestWorkspace, win.id)) },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(Icons.Default.Remove, contentDescription = "Minimize", modifier = Modifier.size(16.dp))
                                    }
                                    IconButton(
                                        onClick = { latestOnChange(PxsDesktopWindowManager.toggleMaximize(latestWorkspace, win.id)) },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(
                                            if (win.isMaximized) Icons.Default.CloseFullscreen else Icons.Default.OpenInFull,
                                            contentDescription = "Maximize",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                            Box(
                                modifier = Modifier.fillMaxSize().padding(8.dp)
                            ) {
                                Text(
                                    text = win.appTag.uppercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.align(Alignment.Center)
                                )
                                Box(
                                    contentAlignment = Alignment.BottomEnd,
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .minimumInteractiveComponentSize()
                                        .pointerInput(win.id, scaleX, scaleY) {
                                            detectDragGestures { change, dragAmount ->
                                                change.consume()
                                                latestOnChange(
                                                    PxsDesktopWindowManager.resizeWindow(
                                                        PxsDesktopWindowManager.focusWindow(latestWorkspace, win.id),
                                                        win.id,
                                                        ResizeZone.BOTTOM_RIGHT,
                                                        dragAmount.x / scaleX,
                                                        dragAmount.y / scaleY
                                                    )
                                                )
                                            }
                                        }
                                        .testTag("pxs_window_resize_${win.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DragHandle,
                                        contentDescription = "Resize ${win.title}",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }

            // Virtual cursor indicator
            val cursorColor = MaterialTheme.colorScheme.primary
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = workspace.cursorPosition.x * scaleX
                val cy = workspace.cursorPosition.y * scaleY
                drawCircle(color = cursorColor, radius = 6f, center = Offset(cx, cy))
            }

            // Bottom floating Dock
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.94f),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 8.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    workspace.windows.forEach { win ->
                        FilterChip(
                            selected = !win.isMinimized && workspace.activeWindowId == win.id,
                            onClick = { onWorkspaceChange(PxsDesktopWindowManager.focusWindow(workspace, win.id)) },
                            label = { Text(win.title, maxLines = 1) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VirtualTrackpadCard(
    recognizer: TouchpadGestureRecognizer,
    sensitivity: Float,
    onSensitivityChange: (Float) -> Unit,
    onDelta: (Float, Float) -> Unit,
    onTap: () -> Unit,
    onSecondaryTap: () -> Unit,
    onScroll: (Float, Float) -> Unit,
    onPinchZoom: (Float) -> Unit,
    onThreeFingerAction: (TouchpadAction) -> Unit,
    modifier: Modifier = Modifier
) {
    var lastEventMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val latestOnDelta by rememberUpdatedState(onDelta)
    val latestOnTap by rememberUpdatedState(onTap)
    val latestOnSecondaryTap by rememberUpdatedState(onSecondaryTap)
    val latestOnScroll by rememberUpdatedState(onScroll)
    val latestOnPinchZoom by rememberUpdatedState(onPinchZoom)
    val latestOnThreeFinger by rememberUpdatedState(onThreeFingerAction)

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = modifier
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.TouchApp, contentDescription = null)
                Text("Virtual Trackpad", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(148.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                    .pointerInput(recognizer) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var maxPointers = 1
                            var totalDx = 0f
                            var totalDy = 0f
                            var totalTravel = 0f
                            var prevTwoFingerSpan = 0f
                            var pinchTriggered = false
                            lastEventMs = System.currentTimeMillis()

                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.size > maxPointers) {
                                    maxPointers = pressed.size
                                }
                                if (pressed.isEmpty()) break

                                var sumDx = 0f
                                var sumDy = 0f
                                pressed.forEach { ch ->
                                    val delta = ch.positionChange()
                                    sumDx += delta.x
                                    sumDy += delta.y
                                    if (delta != Offset.Zero) ch.consume()
                                }
                                val avgDx = sumDx / pressed.size
                                val avgDy = sumDy / pressed.size
                                val stepDist = hypot(avgDx.toDouble(), avgDy.toDouble()).toFloat()
                                totalDx += avgDx
                                totalDy += avgDy
                                totalTravel += stepDist

                                if (pressed.size == 2) {
                                    val p0 = pressed[0].position
                                    val p1 = pressed[1].position
                                    val currentSpan = hypot((p1.x - p0.x).toDouble(), (p1.y - p0.y).toDouble()).toFloat()
                                    val zoomAction = if (prevTwoFingerSpan > 0f) {
                                        recognizer.classifyPinchZoom(prevTwoFingerSpan, currentSpan)
                                    } else {
                                        null
                                    }
                                    if (zoomAction != null) {
                                        pinchTriggered = true
                                        prevTwoFingerSpan = currentSpan
                                        latestOnPinchZoom(zoomAction.scaleFactor)
                                    } else {
                                        if (prevTwoFingerSpan <= 0f) prevTwoFingerSpan = currentSpan
                                        if (stepDist > 0.01f && !pinchTriggered) {
                                            latestOnScroll(avgDx, avgDy)
                                        }
                                    }
                                } else {
                                    prevTwoFingerSpan = 0f
                                    if (stepDist > 0.01f && pressed.size == 1 && maxPointers == 1) {
                                        val now = System.currentTimeMillis()
                                        val dt = (now - lastEventMs).coerceAtLeast(4L).toFloat()
                                        lastEventMs = now
                                        val accel = recognizer.computeAcceleratedDelta(avgDx, avgDy, dt)
                                        latestOnDelta(accel.x, accel.y)
                                    }
                                }
                            }

                            when {
                                maxPointers == 1 && totalTravel < 14f -> latestOnTap()
                                maxPointers == 2 && !pinchTriggered && totalTravel < 20f -> latestOnSecondaryTap()
                                maxPointers >= 3 -> recognizer.classifyThreeFingerSwipe(totalDx, totalDy)
                                    ?.let(latestOnThreeFinger)
                            }
                        }
                    }
                    .testTag("pxs_virtual_trackpad_surface")
            ) {
                Text(
                    text = "1F Move/Tap · 2F Scroll/Pinch/Click · 3F Swipe",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Speed", style = MaterialTheme.typography.labelMedium)
                Slider(
                    value = sensitivity,
                    onValueChange = onSensitivityChange,
                    valueRange = 0.6f..2.6f,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun ArGlassesHudCard(
    state: ArGlassesUiState,
    onScan: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRecenter: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Visibility, contentDescription = null)
                Text("AR Glasses 3DoF", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            Text(state.vendorName, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = state.statusMessage,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Yaw ${state.yawDeg.roundToInt()}°", fontFamily = FontFamily.Monospace)
                Text("Pitch ${state.pitchDeg.roundToInt()}°", fontFamily = FontFamily.Monospace)
                Text("Roll ${state.rollDeg.roundToInt()}°", fontFamily = FontFamily.Monospace)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onScan, modifier = Modifier.testTag("pxs_ar_scan")) {
                    Text("Scan USB")
                }
                if (state.isTracking) {
                    OutlinedButton(onClick = onStop, modifier = Modifier.testTag("pxs_ar_stop")) {
                        Text("Stop")
                    }
                } else {
                    Button(
                        onClick = onStart,
                        enabled = state.isHardwareDetected,
                        modifier = Modifier.testTag("pxs_ar_start")
                    ) {
                        Text(if (state.hasUsbPermission) "Track" else "Grant USB")
                    }
                }
                FilledTonalButton(onClick = onRecenter, modifier = Modifier.testTag("pxs_ar_recenter")) {
                    Icon(Icons.Default.CenterFocusStrong, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(4.dp))
                    Text("Recenter")
                }
            }
        }
    }
}

@Composable
private fun AospBypassCard(
    state: DesktopPresentationUiState,
    onOpenDeveloperOptions: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val advice = state.bypassAdvice
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Build, contentDescription = null)
                Text("Desktop Bypass · ${advice.romProfile}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = advice.adbCommands.joinToString("\n"),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(10.dp)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = { clipboard.setText(AnnotatedString(advice.adbCommands.joinToString("\n"))) },
                    modifier = Modifier.testTag("pxs_copy_adb_commands")
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Copy ADB")
                }
                OutlinedButton(
                    onClick = onOpenDeveloperOptions,
                    modifier = Modifier.testTag("pxs_open_dev_options")
                ) {
                    Icon(Icons.Default.DeveloperMode, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Dev Options")
                }
            }
        }
    }
}
