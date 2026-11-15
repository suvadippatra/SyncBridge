package com.omni.syncbridge

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.omni.syncbridge.security.BankingAppPauseGuard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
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
