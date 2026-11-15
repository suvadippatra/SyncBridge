package com.omni.syncbridge

import android.Manifest
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.omni.syncbridge.security.BankingAppPauseGuard
import com.omni.syncbridge.ui.onboarding.PermissionRequirementChecker
import com.omni.syncbridge.ui.onboarding.PreConnectScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BankingAppPauseGuardTest {

    @Before
    fun setUp() {
        BankingAppPauseGuard.reset()
    }

    @Test
    fun `detects curated banking and UPI apps, pauses projection, and keeps paused during IME input`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val projectionPauseEvents = mutableListOf<Boolean>()
        BankingAppPauseGuard.registerProjectionPauseHandler { paused ->
            projectionPauseEvents.add(paused)
        }

        val bankingPackages = listOf(
            "com.google.android.apps.nbu.paisa.user",
            "com.phonepe.app",
            "net.one97.paytm",
            "in.org.npci.upiapp",
            "com.sbi.lotusintouch",
            "com.snapwork.hdfc"
        )
        bankingPackages.forEach { pkg ->
            assertTrue("Expected $pkg to be detected", BankingAppPauseGuard.isSensitiveBankingPackage(pkg, ctx))
        }
        assertFalse(BankingAppPauseGuard.isSensitiveBankingPackage("com.android.chrome", ctx))

        // Enter PhonePe -> paused & projection handler receives true
        assertTrue(BankingAppPauseGuard.onForegroundWindowChanged("com.phonepe.app", ctx))
        assertTrue(BankingAppPauseGuard.isPaused.value)
        assertEquals("com.phonepe.app", BankingAppPauseGuard.activeBankingPackage.value)
        assertEquals(listOf(true), projectionPauseEvents)

        // Opening Gboard IME while typing UPI PIN keeps guard paused
        assertTrue(BankingAppPauseGuard.onForegroundWindowChanged("com.google.android.inputmethod.latin", ctx))
        assertTrue(BankingAppPauseGuard.isPaused.value)

        // Switching to a regular app resumes capture
        assertFalse(BankingAppPauseGuard.onForegroundWindowChanged("com.android.chrome", ctx))
        assertFalse(BankingAppPauseGuard.isPaused.value)
        assertEquals(listOf(true, false), projectionPauseEvents)

        // Disabling guard while banking app is open immediately unpauses
        assertTrue(BankingAppPauseGuard.onForegroundWindowChanged("net.one97.paytm", ctx))
        assertTrue(BankingAppPauseGuard.isPaused.value)
        BankingAppPauseGuard.setEnabled(false)
        assertFalse(BankingAppPauseGuard.isPaused.value)
        assertFalse(BankingAppPauseGuard.onForegroundWindowChanged("com.snapwork.hdfc", ctx))

        BankingAppPauseGuard.registerProjectionPauseHandler(null)
    }

    @Test
    fun `PermissionRequirementChecker returns only missing items per scope and clears when granted`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = Shadows.shadowOf(app)

        // Initially SMS permissions are missing
        val initialSmsMissing = PermissionRequirementChecker.evaluateMissingRequirements(app, PreConnectScope.SMS)
        assertEquals(1, initialSmsMissing.size)
        assertEquals("sms_perm", initialSmsMissing.first().id)

        // Grant SMS permissions -> diff list becomes empty
        shadowApp.grantPermissions(
            Manifest.permission.SEND_SMS,
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS
        )
        val afterGrantSmsMissing = PermissionRequirementChecker.evaluateMissingRequirements(app, PreConnectScope.SMS)
        assertTrue(afterGrantSmsMissing.isEmpty())

        // Calls diff only reports calls_perm and bt_perm if missing
        val callsMissing = PermissionRequirementChecker.evaluateMissingRequirements(app, PreConnectScope.CALLS)
        assertTrue(callsMissing.any { it.id == "calls_perm" })
    }
}
