package com.omni.syncbridge

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExampleRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `read string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("SyncBridge", appName)
    }

    @Test
    fun `main activity launches without crashing`() {
        val activity = composeRule.activity
        assertEquals("SyncBridge", activity.getString(R.string.app_name))
        if (composeRule.onAllNodesWithTag("permission_onboarding_screen").fetchSemanticsNodes().isNotEmpty()) {
            repeat(5) {
                composeRule.onNodeWithTag("onboarding_skip_button").performClick()
                composeRule.waitForIdle()
            }
        }
        composeRule.onNodeWithTag("persistent_status_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("overview_screen_list").assertIsDisplayed()
    }
}
