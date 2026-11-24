package com.omni.syncbridge.desktop

import kotlin.math.hypot
import kotlin.math.pow

data class PxsPoint(val x: Float, val y: Float)

data class PxsRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float
) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height

    fun contains(px: Float, py: Float): Boolean =
        px in left..right && py in top..bottom
}

enum class ResizeZone {
    NONE,
    LEFT,
    RIGHT,
    TOP,
    BOTTOM,
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT
}

enum class WindowSnapZone {
    NONE,
    LEFT_HALF,
    RIGHT_HALF,
    TOP_HALF,
    BOTTOM_HALF,
    MAXIMIZE
}

enum class PointerShape {
    ARROW,
    HORIZONTAL_RESIZE,
    VERTICAL_RESIZE,
    DIAGONAL_NW_SE,
    DIAGONAL_NE_SW
}

data class DesktopWindowState(
    val id: String,
    val title: String,
    val appTag: String,
    val bounds: PxsRect,
    val zIndex: Int,
    val isMinimized: Boolean = false,
    val isMaximized: Boolean = false,
    val preMaximizeBounds: PxsRect? = null
)

data class DesktopWorkspaceState(
    val canvasWidth: Float = 1280f,
    val canvasHeight: Float = 720f,
    val dockHeight: Float = 56f,
    val windows: List<DesktopWindowState> = defaultStarterWindows(),
    val activeWindowId: String? = "win_files",
    val activeSnapPreview: WindowSnapZone = WindowSnapZone.NONE,
    val cursorPosition: PxsPoint = PxsPoint(640f, 360f),
    val pointerShape: PointerShape = PointerShape.ARROW
) {
    companion object {
        fun defaultStarterWindows(): List<DesktopWindowState> = listOf(
            DesktopWindowState(
                id = "win_files",
                title = "Files",
                appTag = "files",
                bounds = PxsRect(48f, 44f, 440f, 320f),
                zIndex = 2
            ),
            DesktopWindowState(
                id = "win_comms",
                title = "Comms & Clipboard",
                appTag = "comms",
                bounds = PxsRect(520f, 76f, 420f, 300f),
                zIndex = 1
            ),
            DesktopWindowState(
                id = "win_audio",
                title = "Bluetooth Audio",
                appTag = "audio",
                bounds = PxsRect(260f, 210f, 390f, 260f),
                zIndex = 0
            )
        )
    }
}

/**
 * Pure-Kotlin PXS Desktop Floating Window Manager:
 * handles hit-testing, edge snapping, minimum bounds clamping, Z-ordering, minimize/maximize, and resize zones.
 */
object PxsDesktopWindowManager {
    private const val MIN_WIDTH = 240f
    private const val MIN_HEIGHT = 180f
    private const val EDGE_HIT_SLOP = 16f
    private const val SNAP_THRESHOLD = 28f

    fun hitTestResizeZone(bounds: PxsRect, point: PxsPoint): ResizeZone {
        val nearLeft = point.x in (bounds.left - EDGE_HIT_SLOP)..(bounds.left + EDGE_HIT_SLOP)
        val nearRight = point.x in (bounds.right - EDGE_HIT_SLOP)..(bounds.right + EDGE_HIT_SLOP)
        val nearTop = point.y in (bounds.top - EDGE_HIT_SLOP)..(bounds.top + EDGE_HIT_SLOP)
        val nearBottom = point.y in (bounds.bottom - EDGE_HIT_SLOP)..(bounds.bottom + EDGE_HIT_SLOP)
        return when {
            nearTop && nearLeft -> ResizeZone.TOP_LEFT
            nearTop && nearRight -> ResizeZone.TOP_RIGHT
            nearBottom && nearLeft -> ResizeZone.BOTTOM_LEFT
            nearBottom && nearRight -> ResizeZone.BOTTOM_RIGHT
            nearLeft && point.y in bounds.top..bounds.bottom -> ResizeZone.LEFT
            nearRight && point.y in bounds.top..bounds.bottom -> ResizeZone.RIGHT
            nearTop && point.x in bounds.left..bounds.right -> ResizeZone.TOP
            nearBottom && point.x in bounds.left..bounds.right -> ResizeZone.BOTTOM
            else -> ResizeZone.NONE
        }
    }

    fun pointerShapeFor(zone: ResizeZone): PointerShape = when (zone) {
        ResizeZone.LEFT, ResizeZone.RIGHT -> PointerShape.HORIZONTAL_RESIZE
        ResizeZone.TOP, ResizeZone.BOTTOM -> PointerShape.VERTICAL_RESIZE
        ResizeZone.TOP_LEFT, ResizeZone.BOTTOM_RIGHT -> PointerShape.DIAGONAL_NW_SE
        ResizeZone.TOP_RIGHT, ResizeZone.BOTTOM_LEFT -> PointerShape.DIAGONAL_NE_SW
        ResizeZone.NONE -> PointerShape.ARROW
    }

    fun detectSnapZone(cursor: PxsPoint, canvasWidth: Float, canvasHeight: Float): WindowSnapZone {
        val quarterW = canvasWidth * 0.25f
        val threeQuarterW = canvasWidth * 0.75f
        return when {
            cursor.y <= SNAP_THRESHOLD && cursor.x in quarterW..threeQuarterW -> WindowSnapZone.MAXIMIZE
            cursor.y <= SNAP_THRESHOLD -> WindowSnapZone.TOP_HALF
            cursor.y >= (canvasHeight - SNAP_THRESHOLD) -> WindowSnapZone.BOTTOM_HALF
            cursor.x <= SNAP_THRESHOLD -> WindowSnapZone.LEFT_HALF
            cursor.x >= (canvasWidth - SNAP_THRESHOLD) -> WindowSnapZone.RIGHT_HALF
            else -> WindowSnapZone.NONE
        }
    }

    fun snapBounds(zone: WindowSnapZone, canvasWidth: Float, canvasHeight: Float, dockHeight: Float): PxsRect? {
        val usableH = (canvasHeight - dockHeight).coerceAtLeast(MIN_HEIGHT)
        val halfH = (usableH / 2f).coerceAtLeast(MIN_HEIGHT)
        return when (zone) {
            WindowSnapZone.LEFT_HALF -> PxsRect(0f, 0f, canvasWidth / 2f, usableH)
            WindowSnapZone.RIGHT_HALF -> PxsRect(canvasWidth / 2f, 0f, canvasWidth / 2f, usableH)
            WindowSnapZone.TOP_HALF -> PxsRect(0f, 0f, canvasWidth, halfH)
            WindowSnapZone.BOTTOM_HALF -> PxsRect(0f, usableH - halfH, canvasWidth, halfH)
            WindowSnapZone.MAXIMIZE -> PxsRect(0f, 0f, canvasWidth, usableH)
            WindowSnapZone.NONE -> null
        }
    }

    fun focusWindow(state: DesktopWorkspaceState, windowId: String): DesktopWorkspaceState {
        val topZ = (state.windows.maxOfOrNull { it.zIndex } ?: 0) + 1
        return state.copy(
            activeWindowId = windowId,
            windows = state.windows.map { win ->
                if (win.id == windowId) win.copy(zIndex = topZ, isMinimized = false) else win
            }
        )
    }

    fun moveWindow(state: DesktopWorkspaceState, windowId: String, dx: Float, dy: Float): DesktopWorkspaceState {
        val usableH = (state.canvasHeight - state.dockHeight).coerceAtLeast(MIN_HEIGHT)
        return state.copy(
            windows = state.windows.map { win ->
                if (win.id != windowId) win else {
                    val newLeft = (win.bounds.left + dx).coerceIn(-win.bounds.width * 0.5f, state.canvasWidth - 64f)
                    val newTop = (win.bounds.top + dy).coerceIn(0f, usableH - 48f)
                    win.copy(
                        bounds = win.bounds.copy(left = newLeft, top = newTop),
                        isMaximized = false
                    )
                }
            }
        )
    }

    fun resizeWindow(
        state: DesktopWorkspaceState,
        windowId: String,
        zone: ResizeZone,
        dx: Float,
        dy: Float
    ): DesktopWorkspaceState {
        return state.copy(
            windows = state.windows.map { win ->
                if (win.id != windowId) win else {
                    var l = win.bounds.left
                    var t = win.bounds.top
                    var w = win.bounds.width
                    var h = win.bounds.height
                    when (zone) {
                        ResizeZone.RIGHT -> w = (w + dx).coerceAtLeast(MIN_WIDTH)
                        ResizeZone.BOTTOM -> h = (h + dy).coerceAtLeast(MIN_HEIGHT)
                        ResizeZone.LEFT -> {
                            val nextW = (w - dx).coerceAtLeast(MIN_WIDTH)
                            l += (w - nextW)
                            w = nextW
                        }
                        ResizeZone.TOP -> {
                            val nextH = (h - dy).coerceAtLeast(MIN_HEIGHT)
                            t += (h - nextH)
                            h = nextH
                        }
                        ResizeZone.BOTTOM_RIGHT -> {
                            w = (w + dx).coerceAtLeast(MIN_WIDTH)
                            h = (h + dy).coerceAtLeast(MIN_HEIGHT)
                        }
                        ResizeZone.BOTTOM_LEFT -> {
                            val nextW = (w - dx).coerceAtLeast(MIN_WIDTH)
                            l += (w - nextW)
                            w = nextW
                            h = (h + dy).coerceAtLeast(MIN_HEIGHT)
                        }
                        ResizeZone.TOP_RIGHT -> {
                            w = (w + dx).coerceAtLeast(MIN_WIDTH)
                            val nextH = (h - dy).coerceAtLeast(MIN_HEIGHT)
                            t += (h - nextH)
                            h = nextH
                        }
                        ResizeZone.TOP_LEFT -> {
                            val nextW = (w - dx).coerceAtLeast(MIN_WIDTH)
                            l += (w - nextW)
                            w = nextW
                            val nextH = (h - dy).coerceAtLeast(MIN_HEIGHT)
                            t += (h - nextH)
                            h = nextH
                        }
                        ResizeZone.NONE -> Unit
                    }
                    win.copy(bounds = PxsRect(l, t.coerceAtLeast(0f), w, h), isMaximized = false)
                }
            }
        )
    }

    fun toggleMaximize(state: DesktopWorkspaceState, windowId: String): DesktopWorkspaceState {
        val usableH = (state.canvasHeight - state.dockHeight).coerceAtLeast(MIN_HEIGHT)
        return state.copy(
            windows = state.windows.map { win ->
                if (win.id != windowId) win else if (win.isMaximized) {
                    win.copy(
                        bounds = win.preMaximizeBounds ?: PxsRect(64f, 64f, 440f, 320f),
                        isMaximized = false,
                        preMaximizeBounds = null
                    )
                } else {
                    win.copy(
                        preMaximizeBounds = win.bounds,
                        bounds = PxsRect(0f, 0f, state.canvasWidth, usableH),
                        isMaximized = true,
                        isMinimized = false
                    )
                }
            }
        )
    }

    fun toggleMinimize(state: DesktopWorkspaceState, windowId: String): DesktopWorkspaceState {
        return state.copy(
            windows = state.windows.map { win ->
                if (win.id == windowId) win.copy(isMinimized = !win.isMinimized) else win
            }
        )
    }
}

sealed interface TouchpadAction {
    data class MoveCursor(val dx: Float, val dy: Float) : TouchpadAction
    data object PrimaryClick : TouchpadAction
    data object SecondaryClick : TouchpadAction
    data class Scroll(val dx: Float, val dy: Float) : TouchpadAction
    data class PinchZoom(val scaleFactor: Float) : TouchpadAction
    data object ThreeFingerRecents : TouchpadAction
    data object ThreeFingerHome : TouchpadAction
}

/**
 * Rate-independent Virtual Trackpad gesture recognizer tuned for 60Hz/90Hz/120Hz/144Hz screens.
 * Clamps frame delta `dtMs` into `[4f, 50f]` and applies smooth velocity-based pointer acceleration.
 */
class TouchpadGestureRecognizer(
    var sensitivity: Float = 1.35f,
    var accelerationExponent: Float = 1.28f
) {
    fun computeAcceleratedDelta(rawDx: Float, rawDy: Float, dtMs: Float): PxsPoint {
        val clampedDt = dtMs.coerceIn(4f, 50f)
        val distance = hypot(rawDx.toDouble(), rawDy.toDouble()).toFloat()
        if (distance < 0.001f) return PxsPoint(0f, 0f)
        // Rate-independent velocity in px/ms with non-linear acceleration curve: 1.0 + min(v / 0.8, 2.5)
        val velocity = distance / clampedDt
        val accelGain = (1.0f + minOf(velocity / 0.8f, 2.5f)).coerceIn(1.0f, 3.5f)
        val scale = sensitivity * accelGain
        return PxsPoint(rawDx * scale, rawDy * scale)
    }

    fun classifyPinchZoom(previousSpanPx: Float, currentSpanPx: Float): TouchpadAction.PinchZoom? {
        if (previousSpanPx <= 24f || currentSpanPx <= 24f) return null
        val spanDelta = kotlin.math.abs(currentSpanPx - previousSpanPx)
        if (spanDelta < 6f) return null
        val ratio = (currentSpanPx / previousSpanPx).coerceIn(0.75f, 1.35f)
        return TouchpadAction.PinchZoom(ratio)
    }

    fun classifyThreeFingerSwipe(totalDx: Float, totalDy: Float): TouchpadAction? {
        return when {
            totalDy < -70f -> TouchpadAction.ThreeFingerRecents
            totalDy > 70f -> TouchpadAction.ThreeFingerHome
            else -> null
        }
    }
}
