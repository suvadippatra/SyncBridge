package com.omni.syncbridge.security

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/**
 * NectarLink-inspired Banking & UPI Protection guard.
 *
 * Detects when a sensitive banking, payment, or UPI app enters the foreground window and
 * immediately pauses Accessibility window content inspection plus MediaProjection audio capture
 * until the user exits the banking app.
 */
object BankingAppPauseGuard {

    const val STATUS_PILL_TEXT = "SyncBridge capture paused while Banking/UPI app is open"

    private val KNOWN_BANKING_UPI_PACKAGES: Set<String> = setOf(
        "com.google.android.apps.nbu.paisa.user", // Google Pay (India/Global)
        "com.phonepe.app",                        // PhonePe
        "net.one97.paytm",                        // Paytm
        "in.org.npci.upiapp",                     // BHIM UPI
        "com.sbi.lotusintouch",                   // YONO SBI
        "com.sbi.SBIFreedomPlus",                 // YONO Lite SBI
        "com.snapwork.hdfc",                      // HDFC Bank MobileBanking
        "com.hdfc.payzapp",                       // PayZapp
        "com.csam.icici.bank.imobile",            // ICICI iMobile Pay
        "com.axis.mobile",                        // Axis Mobile
        "com.upi.axispay",                        // Axis Pay
        "com.msf.kbank.mobile",                   // Kotak Mobile Banking
        "com.dreamplug.androidapp",               // CRED
        "com.freecharge.android",                 // Freecharge
        "com.mobikwik_new",                       // MobiKwik
        "com.bajajfinserv.app",                   // Bajaj Finserv UPI
        "com.bankofbaroda.mconnect",              // bob World
        "com.pnb.one",                            // PNB ONE
        "com.canarabank.mobility",                // Canara ai1
        "com.unionbank.ecommerce.mobile.android", // Vyom Union Bank
        "com.idfcfirstbank.optimus",              // IDFC FIRST Bank
        "com.indusind.indusmobile",               // IndusMobile
        "com.rblbank.mobank",                     // RBL MoBank
        "com.yesbank",                            // YES Mobile
        "com.federalbank.fedmobile",              // FedMobile
        "com.dbs.in.digibank",                    // digibank by DBS
        "com.scb.retail.in",                      // SC Mobile India
        "com.hsbc.hsbcindia",                     // HSBC India
        "com.airtel.money",                       // Airtel Payments Bank
        "com.jio.paymentsbank",                   // Jio Payments Bank
        "com.paypal.android.p2pmobile",           // PayPal
        "com.venmo",                              // Venmo
        "com.squareup.cash",                      // Cash App
        "com.revolut.revolut"                     // Revolut
    )

    private val FINANCIAL_PACKAGE_TOKENS = listOf(
        "netbanking", "mobilebank", "mobank", "upiapp", "paytm", "phonepe",
        "paisa", "yono", "imobile", "bhim", "lotusintouch", "digibank",
        "paymentsbank", "banking"
    )

    private val NON_BANKING_BROWSER_OR_MESSAGING = setOf(
        "com.android.chrome",
        "org.mozilla.firefox",
        "com.microsoft.emmx",
        "com.opera.browser",
        "com.whatsapp",
        "org.telegram.messenger",
        "com.omni.syncbridge"
    )

    private val TRANSIENT_IME_TOKENS = listOf(
        "inputmethod", "keyboard", "gboard", "swiftkey", "ime"
    )

    private val dynamicPaymentPackages = CopyOnWriteArraySet<String>()
    private val nonBankingCache = CopyOnWriteArraySet<String>()

    private val _isEnabled = MutableStateFlow(true)
    val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _activeBankingPackage = MutableStateFlow<String?>(null)
    val activeBankingPackage: StateFlow<String?> = _activeBankingPackage.asStateFlow()

    private val _activeBankingAppLabel = MutableStateFlow<String?>(null)
    val activeBankingAppLabel: StateFlow<String?> = _activeBankingAppLabel.asStateFlow()

    private const val DEFAULT_LISTENER_ID = "default_projection_handler"
    private val projectionPauseListeners = ConcurrentHashMap<String, (Boolean) -> Unit>()

    fun setEnabled(enabled: Boolean) {
        _isEnabled.value = enabled
        if (!enabled && _isPaused.value) {
            setPausedInternal(paused = false, pkg = null, label = null)
        }
    }

    fun registerProjectionPauseHandler(handler: ((Boolean) -> Unit)?) {
        if (handler == null) {
            projectionPauseListeners.remove(DEFAULT_LISTENER_ID)
        } else {
            addProjectionPauseListener(DEFAULT_LISTENER_ID, handler)
        }
    }

    fun addProjectionPauseListener(listenerId: String, handler: (Boolean) -> Unit) {
        projectionPauseListeners[listenerId] = handler
        if (_isPaused.value) {
            runCatching { handler(true) }
        }
    }

    fun removeProjectionPauseListener(listenerId: String) {
        projectionPauseListeners.remove(listenerId)
    }

    /**
     * Queries Android's PackageManager for all installed apps capable of handling `upi://pay`
     * intents so any newly installed UPI/payment app is automatically protected.
     */
    fun refreshInstalledPaymentPackages(context: Context) {
        val pm = context.packageManager ?: return
        runCatching {
            val upiIntent = Intent(Intent.ACTION_VIEW, Uri.parse("upi://pay"))
            val handlers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(upiIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(upiIntent, 0)
            }
            handlers.forEach { info ->
                val pkg = info.activityInfo?.packageName?.trim().orEmpty()
                if (pkg.isNotEmpty() && pkg !in NON_BANKING_BROWSER_OR_MESSAGING) {
                    dynamicPaymentPackages.add(pkg)
                }
            }
        }
    }

    fun registerDynamicPaymentPackage(packageName: String) {
        val clean = packageName.trim()
        if (clean.isNotEmpty() && clean !in NON_BANKING_BROWSER_OR_MESSAGING) {
            dynamicPaymentPackages.add(clean)
            nonBankingCache.remove(clean)
        }
    }

    fun isSensitiveBankingPackage(packageName: String, context: Context? = null): Boolean {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || pkg in NON_BANKING_BROWSER_OR_MESSAGING) return false
        if (pkg in KNOWN_BANKING_UPI_PACKAGES || pkg in dynamicPaymentPackages) return true
        if (pkg in nonBankingCache) return false

        val lower = pkg.lowercase()
        if (FINANCIAL_PACKAGE_TOKENS.any { lower.contains(it) }) {
            dynamicPaymentPackages.add(pkg)
            return true
        }

        if (context != null) {
            val matchedByManifest = runCatching {
                val pm = context.packageManager
                val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getApplicationInfo(pkg, 0)
                }
                val label = pm.getApplicationLabel(appInfo)?.toString()?.lowercase().orEmpty()
                val labelMatchesFinance = label.contains("upi") ||
                    label.contains("netbanking") ||
                    label.contains("mobile banking") ||
                    label.contains("paytm") ||
                    label.contains("phonepe") ||
                    label.contains("google pay") ||
                    label.contains("bhim")

                val handlesUpiIntent = runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("upi://pay")).setPackage(pkg)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L)).isNotEmpty()
                    } else {
                        @Suppress("DEPRECATION")
                        pm.queryIntentActivities(intent, 0).isNotEmpty()
                    }
                }.getOrDefault(false)

                labelMatchesFinance || handlesUpiIntent
            }.getOrDefault(false)

            if (matchedByManifest) {
                dynamicPaymentPackages.add(pkg)
                return true
            }
        }

        nonBankingCache.add(pkg)
        return false
    }

    /**
     * Called by [com.omni.syncbridge.AutoBypassAccessibilityService] on every foreground window
     * event. Returns `true` when window inspection & MediaProjection capture must be paused.
     */
    fun onForegroundWindowChanged(packageName: String, context: Context? = null): Boolean {
        if (!_isEnabled.value) {
            if (_isPaused.value) {
                setPausedInternal(paused = false, pkg = null, label = null)
            }
            return false
        }

        val pkg = packageName.trim()
        if (pkg.isEmpty()) return _isPaused.value

        // Keep guard paused while user types a PIN on an on-screen keyboard inside a banking app.
        if (_isPaused.value && isTransientKeyboardOrSystemOverlay(pkg)) {
            return true
        }

        if (isSensitiveBankingPackage(pkg, context)) {
            val label = resolveAppLabel(context, pkg)
            if (!_isPaused.value || _activeBankingPackage.value != pkg) {
                setPausedInternal(paused = true, pkg = pkg, label = label)
            }
            return true
        }

        if (_isPaused.value) {
            setPausedInternal(paused = false, pkg = null, label = null)
        }
        return false
    }

    fun reset() {
        _isEnabled.value = true
        dynamicPaymentPackages.clear()
        nonBankingCache.clear()
        setPausedInternal(paused = false, pkg = null, label = null)
    }

    private fun setPausedInternal(paused: Boolean, pkg: String?, label: String?) {
        val changed = _isPaused.value != paused
        _isPaused.value = paused
        _activeBankingPackage.value = pkg
        _activeBankingAppLabel.value = label
        if (changed) {
            projectionPauseListeners.values.forEach { listener ->
                runCatching { listener.invoke(paused) }
            }
        }
    }

    private fun isTransientKeyboardOrSystemOverlay(pkg: String): Boolean {
        val lower = pkg.lowercase()
        return lower == "android" || TRANSIENT_IME_TOKENS.any { lower.contains(it) }
    }

    private fun resolveAppLabel(context: Context?, pkg: String): String {
        if (context == null) return pkg.substringAfterLast('.')
        return runCatching {
            val pm = context.packageManager
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(pkg, 0)
            }
            pm.getApplicationLabel(appInfo)?.toString()?.takeIf { it.isNotBlank() }
        }.getOrNull() ?: pkg.substringAfterLast('.')
    }
}
