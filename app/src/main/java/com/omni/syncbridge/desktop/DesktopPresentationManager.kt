package com.omni.syncbridge.desktop

import android.app.Presentation
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Display
import android.view.View
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class ExternalDisplayInfo(
    val displayId: Int,
    val name: String,
    val width: Int,
    val height: Int,
    val refreshRateHz: Float
)

data class AospDesktopBypassAdvice(
    val manufacturer: String,
    val romProfile: String,
    val summary: String,
    val adbCommands: List<String>,
    val supportsDeveloperOptionsShortcut: Boolean = true
)

data class DesktopPresentationUiState(
    val externalDisplays: List<ExternalDisplayInfo> = emptyList(),
    val isPresentationActive: Boolean = false,
    val activeDisplayName: String = "",
    val bypassAdvice: AospDesktopBypassAdvice = AospDesktopBypassAdvisor.detectForCurrentDevice(),
    val statusMessage: String = "No external DP Alt / HDMI display detected"
)

/**
 * Monitors wired DP Alt / HDMI external displays via [DisplayManager.DisplayListener],
 * maintains the shared [DesktopWorkspaceState] (floating windows, snap preview, dock, virtual cursor),
 * and renders a live interactive [android.app.Presentation] surface synchronized with the phone trackpad
 * and DirectScreen workspace.
 */
class DesktopPresentationManager(
    private val context: Context
) {
    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager

    private val _state = MutableStateFlow(DesktopPresentationUiState())
    val state: StateFlow<DesktopPresentationUiState> = _state.asStateFlow()

    private val _workspaceState = MutableStateFlow(DesktopWorkspaceState())
    val workspaceState: StateFlow<DesktopWorkspaceState> = _workspaceState.asStateFlow()

    private var activePresentation: SyncBridgeExternalPresentation? = null
    private var registered = false

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = refreshExternalDisplays()
        override fun onDisplayRemoved(displayId: Int) {
            if (activePresentation?.display?.displayId == displayId) {
                stopExternalPresentation()
            }
            refreshExternalDisplays()
        }
        override fun onDisplayChanged(displayId: Int) = refreshExternalDisplays()
    }

    fun startMonitoring() {
        if (!registered) {
            runCatching {
                displayManager?.registerDisplayListener(displayListener, null)
                registered = true
            }
        }
        refreshExternalDisplays()
    }

    fun stopMonitoring() {
        stopExternalPresentation()
        if (registered) {
            runCatching { displayManager?.unregisterDisplayListener(displayListener) }
            registered = false
        }
    }

    fun updateWorkspace(next: DesktopWorkspaceState) {
        _workspaceState.value = next
        activePresentation?.renderWorkspace(next)
    }

    fun moveCursor(dx: Float, dy: Float): PxsPoint {
        val current = _workspaceState.value
        val nextX = (current.cursorPosition.x + dx).coerceIn(0f, current.canvasWidth)
        val nextY = (current.cursorPosition.y + dy).coerceIn(0f, current.canvasHeight)
        val nextCursor = PxsPoint(nextX, nextY)
        updateWorkspace(current.copy(cursorPosition = nextCursor))
        return nextCursor
    }

    fun normalizedCursorPosition(): Pair<Float, Float> {
        val ws = _workspaceState.value
        val nx = (ws.cursorPosition.x / ws.canvasWidth.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val ny = (ws.cursorPosition.y / ws.canvasHeight.coerceAtLeast(1f)).coerceIn(0f, 1f)
        return nx to ny
    }

    fun refreshExternalDisplays() {
        val presentationDisplays = runCatching {
            displayManager?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)?.toList().orEmpty()
        }.getOrDefault(emptyList())

        val infos = presentationDisplays.map { d ->
            val mode = d.mode
            ExternalDisplayInfo(
                displayId = d.displayId,
                name = d.name.orEmpty().ifBlank { "External Display #${d.displayId}" },
                width = mode.physicalWidth,
                height = mode.physicalHeight,
                refreshRateHz = mode.refreshRate
            )
        }
        _state.update {
            it.copy(
                externalDisplays = infos,
                statusMessage = if (infos.isEmpty()) {
                    "Connect USB-C DP Alt / HDMI monitor or use AnyScreen / DirectScreen"
                } else {
                    "${infos.size} external display(s) ready: ${infos.first().name}"
                }
            )
        }
    }

    fun startExternalPresentation(activityContext: Context, displayId: Int? = null): Boolean {
        val displays = runCatching {
            displayManager?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)?.toList().orEmpty()
        }.getOrDefault(emptyList())

        val target = if (displayId != null) {
            displays.firstOrNull { it.displayId == displayId }
        } else {
            displays.firstOrNull()
        } ?: return false

        stopExternalPresentation()
        return runCatching {
            val pres = SyncBridgeExternalPresentation(activityContext, target, _workspaceState.value)
            pres.show()
            activePresentation = pres
            _state.update {
                it.copy(
                    isPresentationActive = true,
                    activeDisplayName = target.name.orEmpty().ifBlank { "Display #${target.displayId}" },
                    statusMessage = "Projecting PXS Desktop on ${target.name}"
                )
            }
            true
        }.getOrElse { err ->
            _state.update { it.copy(statusMessage = "Presentation error: ${err.message}") }
            false
        }
    }

    fun stopExternalPresentation() {
        runCatching { activePresentation?.dismiss() }
        activePresentation = null
        _state.update {
            it.copy(
                isPresentationActive = false,
                activeDisplayName = ""
            )
        }
    }

    fun openDeveloperOptions(ctx: Context): Boolean {
        return runCatching {
            val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun launchAppOnExternalDisplay(packageName: String): Boolean {
        return runCatching {
            val targetDisplayId = _state.value.externalDisplays.firstOrNull()?.displayId ?: return false
            val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            } ?: return false
            val options = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(targetDisplayId)
            context.startActivity(launchIntent, options.toBundle())
            true
        }.getOrDefault(false)
    }

    private class SyncBridgeExternalPresentation(
        outerContext: Context,
        display: Display,
        initialWorkspace: DesktopWorkspaceState
    ) : Presentation(outerContext, display) {

        private var desktopView: PxsExternalDesktopCanvasView? = null
        private var currentWorkspace: DesktopWorkspaceState = initialWorkspace

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val mode = display.mode
            val subtitle = "${display.name} · ${mode.physicalWidth}x${mode.physicalHeight} @ ${mode.refreshRate.toInt()}Hz"
            val view = PxsExternalDesktopCanvasView(context, subtitle, currentWorkspace)
            desktopView = view
            setContentView(view)
        }

        fun renderWorkspace(next: DesktopWorkspaceState) {
            currentWorkspace = next
            desktopView?.updateState(next)
        }
    }

    private class PxsExternalDesktopCanvasView(
        context: Context,
        private val displaySubtitle: String,
        initialWorkspace: DesktopWorkspaceState
    ) : View(context) {

        @Volatile
        private var workspace: DesktopWorkspaceState = initialWorkspace

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0D1117.toInt() }
        private val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF161B22.toInt() }
        private val windowBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1C232D.toInt() }
        private val titleBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF243040.toInt() }
        private val focusedBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF58A6FF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        private val unfocusedBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF30363D.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        private val snapPreviewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x4458A6FF.toInt()
            style = Paint.Style.FILL
        }
        private val dockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xEE161B22.toInt() }
        private val dockPillActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2F81F7.toInt() }
        private val dockPillIdlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF21262D.toInt() }
        private val cursorFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF58A6FF.toInt() }
        private val cursorStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        private val textPrimaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF0F6FC.toInt()
            textSize = 26f
        }
        private val textSecondaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF8B949E.toInt()
            textSize = 20f
        }
        private val tempRect = RectF()

        fun updateState(next: DesktopWorkspaceState) {
            workspace = next
            postInvalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            val ws = workspace

            canvas.drawRect(0f, 0f, w, h, bgPaint)

            val topBarH = 52f
            canvas.drawRect(0f, 0f, w, topBarH, headerPaint)
            canvas.drawText("SyncBridge PXS Desktop", 24f, 34f, textPrimaryPaint)
            val subWidth = textSecondaryPaint.measureText(displaySubtitle)
            canvas.drawText(displaySubtitle, (w - subWidth - 24f).coerceAtLeast(320f), 34f, textSecondaryPaint)

            val contentTop = topBarH + 8f
            val contentH = (h - contentTop).coerceAtLeast(1f)
            val scaleX = w / ws.canvasWidth.coerceAtLeast(1f)
            val scaleY = contentH / ws.canvasHeight.coerceAtLeast(1f)

            // Snap preview overlay if dragging toward screen edge
            if (ws.activeSnapPreview != WindowSnapZone.NONE) {
                PxsDesktopWindowManager.snapBounds(
                    ws.activeSnapPreview,
                    ws.canvasWidth,
                    ws.canvasHeight,
                    ws.dockHeight
                )?.let { snap ->
                    tempRect.set(
                        snap.left * scaleX + 8f,
                        contentTop + snap.top * scaleY + 8f,
                        snap.right * scaleX - 8f,
                        contentTop + snap.bottom * scaleY - 8f
                    )
                    canvas.drawRoundRect(tempRect, 18f, 18f, snapPreviewPaint)
                    canvas.drawRoundRect(tempRect, 18f, 18f, focusedBorderPaint)
                }
            }

            // Floating windows in Z-order
            ws.windows.filterNot { it.isMinimized }.sortedBy { it.zIndex }.forEach { win ->
                val isFocused = win.id == ws.activeWindowId
                val left = win.bounds.left * scaleX
                val top = contentTop + win.bounds.top * scaleY
                val right = win.bounds.right * scaleX
                val bottom = contentTop + win.bounds.bottom * scaleY
                val titleH = (38f).coerceAtMost((bottom - top) * 0.35f)

                tempRect.set(left, top, right, bottom)
                canvas.drawRoundRect(tempRect, 16f, 16f, windowBodyPaint)

                tempRect.set(left, top, right, top + titleH)
                canvas.drawRoundRect(tempRect, 16f, 16f, titleBarPaint)

                tempRect.set(left, top, right, bottom)
                canvas.drawRoundRect(tempRect, 16f, 16f, if (isFocused) focusedBorderPaint else unfocusedBorderPaint)

                canvas.drawText(win.title, left + 16f, top + titleH * 0.68f, textPrimaryPaint)
                canvas.drawText(
                    win.appTag.uppercase(),
                    left + 16f,
                    top + titleH + 34f,
                    textSecondaryPaint
                )
            }

            // Floating Dock Bar
            val dockW = (ws.windows.size * 180f + 48f).coerceAtMost(w * 0.85f)
            val dockH = 56f
            val dockLeft = (w - dockW) / 2f
            val dockTop = h - dockH - 16f
            tempRect.set(dockLeft, dockTop, dockLeft + dockW, dockTop + dockH)
            canvas.drawRoundRect(tempRect, 28f, 28f, dockPaint)
            canvas.drawRoundRect(tempRect, 28f, 28f, unfocusedBorderPaint)

            val pillStep = (dockW - 32f) / ws.windows.size.coerceAtLeast(1)
            ws.windows.forEachIndexed { idx, win ->
                val isFocused = !win.isMinimized && win.id == ws.activeWindowId
                val px = dockLeft + 16f + idx * pillStep
                tempRect.set(px + 6f, dockTop + 10f, px + pillStep - 6f, dockTop + dockH - 10f)
                canvas.drawRoundRect(tempRect, 18f, 18f, if (isFocused) dockPillActivePaint else dockPillIdlePaint)
                canvas.drawText(win.title.take(12), px + 18f, dockTop + 35f, textSecondaryPaint)
            }

            // Virtual trackpad cursor
            val cx = (ws.cursorPosition.x * scaleX).coerceIn(8f, w - 8f)
            val cy = (contentTop + ws.cursorPosition.y * scaleY).coerceIn(contentTop, h - 8f)
            canvas.drawCircle(cx, cy, 11f, cursorFillPaint)
            canvas.drawCircle(cx, cy, 11f, cursorStrokePaint)
        }
    }
}

object AospDesktopBypassAdvisor {
    fun detectForCurrentDevice(): AospDesktopBypassAdvice {
        val mfg = Build.MANUFACTURER.orEmpty()
        val lower = mfg.lowercase()
        val baseAdb = listOf(
            "adb shell settings put global force_desktop_mode_on_external_displays 1",
            "adb shell settings put global enable_freeform_support 1",
            "adb shell settings put global force_resizable_activities 1"
        )
        return when {
            lower.contains("lenovo") || lower.contains("motorola") -> AospDesktopBypassAdvice(
                manufacturer = mfg,
                romProfile = "Lenovo ZUI / Motorola Ready For",
                summary = "Enable Force Desktop Mode & Freeform Windows via Developer Options or Shizuku/ADB to prevent OEM launcher hijacking.",
                adbCommands = baseAdb + "adb shell pm disable-user --user 0 com.zui.desktop"
            )
            lower.contains("samsung") -> AospDesktopBypassAdvice(
                manufacturer = mfg,
                romProfile = "Samsung One UI / DeX",
                summary = "Toggle off Auto-Start DeX on HDMI in Settings > Connected Devices, then enable AOSP Freeform & Desktop Mode.",
                adbCommands = baseAdb
            )
            else -> AospDesktopBypassAdvice(
                manufacturer = mfg.ifBlank { "Android" },
                romProfile = "Standard AOSP Desktop",
                summary = "Enable 'Force desktop mode' and 'Enable freeform windows' in Developer Options or run the ADB/Shizuku commands below.",
                adbCommands = baseAdb
            )
        }
    }
}
