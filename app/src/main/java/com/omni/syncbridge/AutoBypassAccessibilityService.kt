package com.omni.syncbridge

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.omni.syncbridge.security.BankingAppPauseGuard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * Dual-purpose AccessibilityService for sideloaded SyncBridge nodes:
 * 1. Source 3B of the 3-Source Caller Name Harvester:
 *    Watches `packageName == "com.truecaller"` (Truecaller / Truecaller Lite) floating Caller ID
 *    overlay windows (`TYPE_WINDOW_STATE_CHANGED` & `TYPE_WINDOW_CONTENT_CHANGED`), scrapes the
 *    Accessibility node tree for the caller name and spam warning while filtering out generic
 *    button labels (`"Answer"`, `"Reject"`, `"Mute"`, `"Speaker"`, `"Truecaller"`, `"Incoming call"`, etc.),
 *    and immediately emits a [TruecallerHarvestEvent] to [TelecomAndTruecallerBridge].
 * 2. Auto-Bypass Permission, Prompt & Quick Settings System Hotspot Helper:
 *    Optionally assists with known system confirmation dialogs and Quick Settings Hotspot tile
 *    activation when explicitly armed by the user for 3-Tier Connection Escalation.
 */
class AutoBypassAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInfo = serviceInfo?.apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            flags = flags or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    AccessibilityServiceInfo.FLAG_INPUT_METHOD_EDITOR
                } else {
                    0
                }
            notificationTimeout = 80L
        }
        BankingAppPauseGuard.refreshInstalledPaymentPackages(applicationContext)
        activeInstance = this
        _isConnected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()

        // 0. Banking & UPI Privacy Guard: immediately halt window content inspection
        if (BankingAppPauseGuard.onForegroundWindowChanged(pkg, applicationContext)) {
            return
        }

        // 1. Truecaller / Truecaller Lite floating overlay & notification node scraper
        if (_isTruecallerScraperEnabled.value && CallNotificationListener.isTruecallerPackage(pkg)) {
            val collectedTexts = mutableListOf<String>()
            event.text?.forEach { seq ->
                val str = seq?.toString()?.trim().orEmpty()
                if (str.isNotEmpty()) collectedTexts.add(str)
            }
            event.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
                collectedTexts.add(it)
            }

            val rootNode = event.source ?: runCatching { rootInActiveWindow }.getOrNull()
            if (rootNode != null) {
                collectNodeTexts(rootNode, collectedTexts, maxDepth = 10)
            }

            val harvested = parseTruecallerTexts(collectedTexts)
            if (harvested != null) {
                _lastScrapedCaller.value = harvested.callerName
                CallNotificationListener.emitHarvestEvent(harvested)
            }
            return
        }

        // 2. Quick Settings System Tethered Hotspot tile automation when requested by 3-Tier Escalation
        if (pendingQuickSettingsHotspotToggle && isSystemDialogPackage(pkg)) {
            val root = runCatching { rootInActiveWindow }.getOrNull()
            if (root != null && tryClickHotspotQuickSettingsTile(root)) {
                pendingQuickSettingsHotspotToggle = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching { performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE) }
                } else {
                    runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }
                }
                return
            }
        }

        // 3. Optional MediaProjection / Bluetooth pairing confirmation auto-accept when armed
        if ((autoAcceptSystemDialogs || singleHeadphoneBypassEnabled) && isSystemDialogPackage(pkg)) {
            val root = runCatching { rootInActiveWindow }.getOrNull() ?: return
            tryClickPositiveSystemDialogButton(root)
        }
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        _isConnected.value = false
        super.onDestroy()
    }

    private fun collectNodeTexts(
        node: AccessibilityNodeInfo?,
        out: MutableList<String>,
        depth: Int = 0,
        maxDepth: Int = 10
    ) {
        if (node == null || depth > maxDepth || out.size >= 40) return
        val className = node.className?.toString().orEmpty()
        val isButtonWidget = className.contains("Button", ignoreCase = true) ||
            className.contains("ImageButton", ignoreCase = true)

        if (!isButtonWidget) {
            node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
                out.add(it)
            }
            node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
                out.add(it)
            }
        }
        val childCount = node.childCount
        for (i in 0 until childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            collectNodeTexts(child, out, depth + 1, maxDepth)
        }
    }

    private fun isSystemDialogPackage(pkg: String): Boolean {
        return pkg.contains("systemui", ignoreCase = true) ||
            pkg.contains("permissioncontroller", ignoreCase = true) ||
            pkg.contains("settings", ignoreCase = true)
    }

    private fun tryClickPositiveSystemDialogButton(root: AccessibilityNodeInfo) {
        for (label in POSITIVE_BUTTON_LABELS) {
            val matches = runCatching { root.findAccessibilityNodeInfosByText(label) }.getOrNull() ?: continue
            for (node in matches) {
                if (node.isClickable && node.isEnabled) {
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    return
                }
            }
        }
    }

    private fun tryClickHotspotQuickSettingsTile(root: AccessibilityNodeInfo): Boolean {
        for (label in HOTSPOT_QS_TILE_LABELS) {
            val matches = runCatching { root.findAccessibilityNodeInfosByText(label) }.getOrNull() ?: continue
            for (node in matches) {
                val clickableTarget = findClickableSelfOrParent(node)
                if (clickableTarget != null && clickableTarget.isEnabled) {
                    val clicked = clickableTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    if (clicked) return true
                }
            }
        }
        return false
    }

    private fun findClickableSelfOrParent(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var current = node
        var depth = 0
        while (current != null && depth < 5) {
            if (current.isClickable) return current
            current = runCatching { current.parent }.getOrNull()
            depth++
        }
        return null
    }

    companion object {
        @Volatile
        private var activeInstance: AutoBypassAccessibilityService? = null

        @Volatile
        private var pendingQuickSettingsHotspotToggle: Boolean = false

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _lastScrapedCaller = MutableStateFlow<String?>(null)
        val lastScrapedCaller: StateFlow<String?> = _lastScrapedCaller.asStateFlow()

        @Volatile
        var autoAcceptSystemDialogs: Boolean = false

        private val _isTruecallerScraperEnabled = MutableStateFlow(true)
        val isTruecallerScraperEnabled: StateFlow<Boolean> = _isTruecallerScraperEnabled.asStateFlow()

        @Volatile
        private var singleHeadphoneBypassEnabled: Boolean = false

        fun setTruecallerScraperEnabled(enabled: Boolean) {
            _isTruecallerScraperEnabled.value = enabled
        }

        fun setSingleHeadphoneBypassEnabled(enabled: Boolean) {
            singleHeadphoneBypassEnabled = enabled
        }

        /**
         * Opens Quick Settings via Accessibility global action and clicks the System Wi-Fi Hotspot
         * tile so real SIM cellular internet is shared with connected companion devices.
         */
        fun requestQuickSettingsHotspotToggle(): Boolean {
            val service = activeInstance ?: return false
            pendingQuickSettingsHotspotToggle = true
            return runCatching {
                service.performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            }.getOrDefault(false)
        }

        private val gestureLock = Any()
        private var activeDragStroke: GestureDescription.StrokeDescription? = null
        private var lastDragX: Float = 0f
        private var lastDragY: Float = 0f
        private var lastDragTimestampMs: Long = 0L
        private const val STALE_DRAG_STROKE_MS = 5_000L

        private fun resolvePhysicalDisplaySize(service: AccessibilityService): Pair<Float, Float> {
            val wm = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (wm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val bounds = wm.currentWindowMetrics.bounds
                    if (bounds.width() > 0 && bounds.height() > 0) {
                        return bounds.width().toFloat() to bounds.height().toFloat()
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val dm = DisplayMetrics().also { wm.defaultDisplay?.getRealMetrics(it) }
                    if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                        return dm.widthPixels.toFloat() to dm.heightPixels.toFloat()
                    }
                }
            }
            val fallback = service.resources.displayMetrics
            return fallback.widthPixels.coerceAtLeast(1).toFloat() to fallback.heightPixels.coerceAtLeast(1).toFloat()
        }

        /**
         * Clicks a visible clickable accessibility node matching any label in [candidateLabels]
         * (used by remote notification / call action fallback).
         */
        fun clickButtonByLabel(candidateLabels: List<String>): Boolean {
            if (BankingAppPauseGuard.isPaused.value) return false
            val service = activeInstance ?: return false
            val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return false
            for (label in candidateLabels) {
                val matches = runCatching { root.findAccessibilityNodeInfosByText(label) }.getOrNull() ?: continue
                for (node in matches) {
                    val target = service.findClickableSelfOrParent(node)
                    if (target != null && target.isEnabled) {
                        if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                    }
                }
            }
            return false
        }

        /**
         * Executes a remote screen control JSON command (`tap`, `touch`, `swipe`, `scroll`, `key`, `text`).
         * Coordinates may be normalized `[0.0..1.0]` (preferred) or absolute pixels (`> 1.0`).
         * Strictly blocked whenever [BankingAppPauseGuard.isPaused] is active.
         */
        fun executeRemoteInputCommand(jsonString: String): Boolean {
            if (BankingAppPauseGuard.isPaused.value) return false
            val service = activeInstance ?: return false
            val json = runCatching { JSONObject(jsonString) }.getOrNull() ?: return false
            val type = json.optString("type").lowercase().trim()
            val (screenW, screenH) = resolvePhysicalDisplaySize(service)

            fun resolveX(raw: Double): Float {
                val f = raw.toFloat()
                return (if (f in 0f..1f) f * screenW else f).coerceIn(1f, screenW - 1f)
            }

            fun resolveY(raw: Double): Float {
                val f = raw.toFloat()
                return (if (f in 0f..1f) f * screenH else f).coerceIn(1f, screenH - 1f)
            }

            return when (type) {
                "tap" -> {
                    val x = resolveX(json.optDouble("x", 0.5))
                    val y = resolveY(json.optDouble("y", 0.5))
                    val durationMs = json.optLong("durationMs", 45L).coerceIn(20L, 1200L)
                    val path = Path().apply { moveTo(x, y) }
                    val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
                    service.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
                }

                "touch" -> synchronized(gestureLock) {
                    val action = json.optString("action", "up").lowercase()
                    val x = resolveX(json.optDouble("x", 0.5))
                    val y = resolveY(json.optDouble("y", 0.5))
                    val nowMs = System.currentTimeMillis()
                    if (activeDragStroke != null && (nowMs - lastDragTimestampMs) > STALE_DRAG_STROKE_MS) {
                        activeDragStroke = null
                    }
                    when (action) {
                        "down" -> {
                            val path = Path().apply { moveTo(x, y) }
                            lastDragX = x
                            lastDragY = y
                            lastDragTimestampMs = nowMs
                            val stroke = GestureDescription.StrokeDescription(path, 0L, 24L, true)
                            activeDragStroke = stroke
                            service.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
                        }
                        "move" -> {
                            val prev = activeDragStroke
                            val startX = if (prev != null) lastDragX else x
                            val startY = if (prev != null) lastDragY else y
                            val path = Path().apply {
                                moveTo(startX, startY)
                                lineTo(x, y)
                            }
                            lastDragX = x
                            lastDragY = y
                            lastDragTimestampMs = nowMs
                            val nextStroke = if (prev != null) {
                                runCatching { prev.continueStroke(path, 0L, 20L, true) }.getOrNull()
                            } else {
                                GestureDescription.StrokeDescription(path, 0L, 20L, true)
                            }
                            activeDragStroke = nextStroke
                            if (nextStroke != null) {
                                service.dispatchGesture(GestureDescription.Builder().addStroke(nextStroke).build(), null, null)
                            } else false
                        }
                        "up", "cancel" -> {
                            val prev = activeDragStroke
                            activeDragStroke = null
                            lastDragTimestampMs = 0L
                            val path = Path().apply {
                                moveTo(if (prev != null) lastDragX else x, if (prev != null) lastDragY else y)
                                lineTo(x, y)
                            }
                            val endStroke = if (prev != null) {
                                runCatching { prev.continueStroke(path, 0L, 16L, false) }.getOrNull()
                            } else {
                                GestureDescription.StrokeDescription(path, 0L, 20L, false)
                            }
                            if (endStroke != null) {
                                service.dispatchGesture(GestureDescription.Builder().addStroke(endStroke).build(), null, null)
                            } else false
                        }
                        else -> false
                    }
                }

                "swipe" -> {
                    val x1 = resolveX(json.optDouble("x1", 0.5))
                    val y1 = resolveY(json.optDouble("y1", 0.6))
                    val x2 = resolveX(json.optDouble("x2", 0.5))
                    val y2 = resolveY(json.optDouble("y2", 0.3))
                    val durationMs = json.optLong("durationMs", 240L).coerceIn(40L, 1500L)
                    val path = Path().apply {
                        moveTo(x1, y1)
                        lineTo(x2, y2)
                    }
                    val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
                    service.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
                }

                "scroll" -> {
                    val cx = resolveX(json.optDouble("x", 0.5))
                    val cy = resolveY(json.optDouble("y", 0.5))
                    val dx = json.optDouble("dx", 0.0).toFloat()
                    val dy = json.optDouble("dy", -120.0).toFloat()
                    val endX = (cx + dx.coerceIn(-screenW * 0.45f, screenW * 0.45f)).coerceIn(2f, screenW - 2f)
                    val endY = (cy + dy.coerceIn(-screenH * 0.45f, screenH * 0.45f)).coerceIn(2f, screenH - 2f)
                    val path = Path().apply {
                        moveTo(cx, cy)
                        lineTo(endX, endY)
                    }
                    val stroke = GestureDescription.StrokeDescription(path, 0L, 150L)
                    service.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
                }

                "key" -> {
                    when (json.optString("key").lowercase().trim()) {
                        "back" -> service.performGlobalAction(GLOBAL_ACTION_BACK)
                        "home" -> service.performGlobalAction(GLOBAL_ACTION_HOME)
                        "recents" -> service.performGlobalAction(GLOBAL_ACTION_RECENTS)
                        "notifications" -> service.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                        "quick_settings" -> service.performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
                        "power" -> service.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
                        "lock" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            service.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
                        } else false
                        "screenshot" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            service.performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
                        } else false
                        "volume_up" -> adjustRemoteVolume(service, AudioManager.ADJUST_RAISE)
                        "volume_down" -> adjustRemoteVolume(service, AudioManager.ADJUST_LOWER)
                        "backspace" -> injectDeleteText(service)
                        "enter" -> injectRemoteText(service, "\n")
                        else -> false
                    }
                }

                "text" -> {
                    val value = json.optString("value", "")
                    if (value.isEmpty()) false else injectRemoteText(service, value)
                }

                else -> false
            }
        }

        private fun adjustRemoteVolume(service: AccessibilityService, direction: Int): Boolean {
            return runCatching {
                val am = service.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
                am.adjustSuggestedStreamVolume(direction, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI)
                true
            }.getOrDefault(false)
        }

        private fun injectRemoteText(service: AccessibilityService, text: String): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val committed = runCatching {
                    val ic = service.inputMethod?.currentInputConnection
                    if (ic != null) {
                        ic.commitText(text, 1, null)
                        true
                    } else false
                }.getOrDefault(false)
                if (committed) return true
            }
            val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return false
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditableNode(root) ?: return false
            val existing = focused.text?.toString().orEmpty()
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, existing + text)
            }
            return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }

        private fun injectDeleteText(service: AccessibilityService): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val deleted = runCatching {
                    val ic = service.inputMethod?.currentInputConnection
                    if (ic != null) {
                        ic.deleteSurroundingText(1, 0)
                        true
                    } else false
                }.getOrDefault(false)
                if (deleted) return true
            }
            val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return false
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditableNode(root) ?: return false
            val existing = focused.text?.toString().orEmpty()
            if (existing.isEmpty()) return false
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, existing.dropLast(1))
            }
            return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }

        private fun findFirstEditableNode(node: AccessibilityNodeInfo?, depth: Int = 0): AccessibilityNodeInfo? {
            if (node == null || depth > 10) return null
            if (node.isEditable) return node
            for (i in 0 until node.childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                val found = findFirstEditableNode(child, depth + 1)
                if (found != null) return found
            }
            return null
        }

        private val PHONE_REGEX = Regex("""\+?[0-9][0-9\s\-()]{6,16}[0-9]""")

        private val SPAM_KEYWORDS = listOf(
            "spam",
            "scam",
            "fraud",
            "telemarketer",
            "robocall",
            "harassment",
            "likely spam",
            "high risk",
            "spammer"
        )

        private val POSITIVE_BUTTON_LABELS = listOf(
            "Start now",
            "Allow",
            "Pair",
            "Connect"
        )

        private val HOTSPOT_QS_TILE_LABELS = listOf(
            "Hotspot",
            "Wi-Fi hotspot",
            "Mobile Hotspot",
            "Personal Hotspot"
        )

        /**
         * Parses a list of text strings scraped from Truecaller's floating overlay window
         * into a [TruecallerHarvestEvent], filtering out generic Android/Truecaller button labels
         * (`"Answer"`, `"Reject"`, `"Mute"`, `"Speaker"`, `"Truecaller"`, `"Incoming call"`, etc.).
         */
        fun parseTruecallerTexts(rawTexts: List<String>): TruecallerHarvestEvent? {
            val cleaned = rawTexts
                .flatMap { it.lines() }
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()

            if (cleaned.isEmpty()) return null

            val joinedLower = cleaned.joinToString(" | ").lowercase()
            val isSpam = SPAM_KEYWORDS.any { joinedLower.contains(it) }

            val phone = cleaned.firstNotNullOfOrNull { line ->
                PHONE_REGEX.find(line)?.value?.filter { ch -> ch.isDigit() || ch == '+' }
            }

            val callerName = cleaned.firstNotNullOfOrNull { line ->
                val stripped = PHONE_REGEX.replace(line, "").trim(' ', '-', '•', '|', ':')
                val candidate = stripped.ifBlank { line.trim() }
                if (!CallNotificationListener.isGenericNoiseLabel(candidate) && candidate.length in 2..60) {
                    candidate
                } else {
                    null
                }
            } ?: return null

            return TruecallerHarvestEvent(
                phoneNumber = phone,
                callerName = callerName,
                isSpam = isSpam,
                source = "AutoBypassAccessibilityService"
            )
        }
    }
}
