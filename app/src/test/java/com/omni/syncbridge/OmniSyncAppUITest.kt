package com.omni.syncbridge

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.omni.syncbridge.security.BankingAppPauseGuard
import com.omni.syncbridge.ui.BackpackScopeMode
import com.omni.syncbridge.ui.SyncBridgeViewModel
import com.omni.syncbridge.ui.theme.AppFontPreset
import com.omni.syncbridge.ui.theme.AppThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class OmniSyncAppUITest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun resetGuard() {
        BankingAppPauseGuard.reset()
    }

    private fun walkThroughOnboardingWizard() {
        if (composeRule.onAllNodesWithTag("permission_onboarding_screen").fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithTag("onboarding_step_bluetooth_wifi").assertIsDisplayed()
            repeat(5) {
                composeRule.onNodeWithTag("onboarding_skip_button").performClick()
                composeRule.waitForIdle()
            }
        }
    }

    @Test
    fun `first launch onboarding, 3-to-5 tabs, preconnect diff sheet, banking pill, and phone workspace work`() {
        walkThroughOnboardingWizard()

        composeRule.onNodeWithTag("persistent_status_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("preflight_warning_banner").assertDoesNotExist()

        // Banking/UPI foreground guard shows subtle status pill and clears on exit
        assertTrue(BankingAppPauseGuard.onForegroundWindowChanged("com.phonepe.app"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("banking_pause_status_pill").assertIsDisplayed()
        composeRule.onNodeWithText(BankingAppPauseGuard.STATUS_PILL_TEXT).assertIsDisplayed()
        assertFalse(BankingAppPauseGuard.onForegroundWindowChanged("com.android.chrome"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("banking_pause_status_pill").assertDoesNotExist()

        // 0 peers & no default peer -> 3 outer tabs only
        composeRule.onNodeWithTag("nav_connect").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_studio").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_settings").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_comms").assertDoesNotExist()
        composeRule.onNodeWithTag("nav_files").assertDoesNotExist()

        // Pair a default peer via Activity's SyncBridgeViewModel -> Phone & Files tabs unlock automatically
        val vm = androidx.lifecycle.ViewModelProvider(composeRule.activity)[SyncBridgeViewModel::class.java]
        composeRule.runOnUiThread<Unit> {
            vm.connectFromQrPayload(
                ControlPacket.QrPairingPayload(
                    deviceId = "peer-pixel",
                    deviceName = "Pixel Host",
                    btMac = "AA:BB:CC:DD:EE:01",
                    hasSimCard = true,
                    topologyMode = TopologyMode.HOST
                )
            )
        }
        composeRule.waitForIdle()

        // Tapping Calls with ungranted runtime permissions triggers PreConnectPermissionSheet
        composeRule.onNodeWithTag("nav_comms").assertIsDisplayed().performClick()
        if (composeRule.onAllNodesWithTag("preconnect_permission_sheet").fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithTag("preconnect_continue_anyway_button").performClick()
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithTag("keypad_dialer_card").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_files").assertIsDisplayed().performClick()
        if (composeRule.onAllNodesWithTag("preconnect_permission_sheet").fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithTag("preconnect_continue_anyway_button").performClick()
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithTag("file_explorer_toolbar_card").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_studio").performClick()
        composeRule.onNodeWithTag("audio_sync_screen_list")
            .performScrollToNode(hasTestTag("ongoing_groups_list_section"))
        composeRule.onNodeWithTag("ongoing_groups_list_section").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_settings").performClick()
        composeRule.onNodeWithTag("settings_category_connection").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("host_notification_filter_card"))
        composeRule.onNodeWithTag("host_notification_filter_card").assertIsDisplayed()

        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("settings_popup_theme_mode"))
        composeRule.onNodeWithTag("settings_popup_theme_mode").performClick()
        composeRule.onNodeWithTag("theme_mode_day").performClick()

        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("settings_popup_font_preset"))
        composeRule.onNodeWithTag("settings_popup_font_preset").performClick()
        composeRule.onNodeWithTag("font_preset_bold").performClick()

        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("help_section_toggle"))
        composeRule.onNodeWithTag("help_section_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("visual_help_guide_modal").assertIsDisplayed()
        composeRule.onNodeWithTag("close_visual_help_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nav_connect").performClick()
        composeRule.onNodeWithTag("overview_screen_list")
            .performScrollToNode(hasTestTag("peer_card_peer-pixel"))
        composeRule.onNodeWithTag("peer_card_peer-pixel").performClick()

        // Dedicated Phone Device Workspace hides main NavigationBar and renders 4 bottom sub-tabs
        composeRule.onNodeWithTag("device_workspace_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("bottom_navigation_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("workspace_subtab_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("workspace_tab_notifs").assertIsDisplayed()
        composeRule.onNodeWithTag("workspace_tab_calls").assertIsDisplayed()
        composeRule.onNodeWithTag("workspace_tab_sms").assertIsDisplayed()
        composeRule.onNodeWithTag("workspace_tab_files").assertIsDisplayed()

        // Open Per-Device Settings via top-right gear icon, then return via back button
        composeRule.onNodeWithTag("workspace_device_settings_button").performClick()
        composeRule.onNodeWithTag("per_device_settings_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("workspace_back_button").performClick()

        composeRule.onNodeWithTag("workspace_back_button").performClick()
        composeRule.onNodeWithTag("bottom_navigation_bar").assertIsDisplayed()

        // Clean up simulated peer state so subsequent tests start with fresh prefs
        composeRule.runOnUiThread<Unit> {
            vm.removeSavedPeer("peer-pixel")
        }
    }

    @Test
    fun `viewmodel switches symmetric backpack scope, theme mode, and font preset cleanly`() {
        val vm = SyncBridgeViewModel(composeRule.activity.application)

        vm.setBackpackScopeMode(BackpackScopeMode.LOCAL)
        assertEquals(BackpackScopeMode.LOCAL, vm.uiState.value.backpackScopeMode)
        assertTrue(vm.uiState.value.localNode.isBackpackMode)

        vm.setBackpackScopeMode(BackpackScopeMode.REMOTE)
        assertEquals(BackpackScopeMode.REMOTE, vm.uiState.value.backpackScopeMode)

        vm.setBackpackScopeMode(BackpackScopeMode.OFF)
        assertEquals(BackpackScopeMode.OFF, vm.uiState.value.backpackScopeMode)

        vm.setThemeMode(AppThemeMode.DAY)
        assertEquals(AppThemeMode.DAY, vm.uiState.value.themeMode)

        vm.setFontPreset(AppFontPreset.NORMAL)
        assertEquals(AppFontPreset.NORMAL, vm.uiState.value.fontPreset)

        vm.setHotspotAutoWakeEnabled(false)
        assertFalse(vm.uiState.value.hotspotAutoWakeEnabled)

        vm.setBackpackSpeakerFirewallEnabled(false)
        assertFalse(vm.uiState.value.backpackSpeakerFirewallEnabled)

        vm.setPauseForBankingAppsEnabled(false)
        assertFalse(vm.uiState.value.pauseForBankingAppsEnabled)
    }

    @Test
    fun `settings inline readiness, conditional headphone picker, and collapsed diagnostics expand cleanly`() {
        walkThroughOnboardingWizard()

        composeRule.onNodeWithTag("preflight_warning_banner").assertDoesNotExist()

        composeRule.onNodeWithTag("nav_settings").performClick()

        // Headphone picker hidden by default in Multipoint mode; visible when Single-Point selected via popup menu
        composeRule.onNodeWithTag("target_headphone_picker").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("settings_popup_headphone_mode"))
        composeRule.onNodeWithTag("settings_popup_headphone_mode").performClick()
        composeRule.onNodeWithTag("headphone_mode_single_point_bypass").performClick()
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("target_headphone_picker"))
        composeRule.onNodeWithTag("target_headphone_picker").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_popup_headphone_mode").performClick()
        composeRule.onNodeWithTag("headphone_mode_multipoint").performClick()

        // Expand System Readiness Checklist inline & verify full runtime + system capability list
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("readiness_section_toggle"))
        composeRule.onNodeWithTag("readiness_section_toggle").performClick()
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("grant_runtime_permissions_button"))
        composeRule.onNodeWithTag("grant_runtime_permissions_button").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("capability_card_battery_opt"))
        composeRule.onNodeWithTag("capability_card_battery_opt").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("capability_card_bt_wifi_runtime"))
        composeRule.onNodeWithTag("capability_card_bt_wifi_runtime").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("capability_card_calls_sms_runtime"))
        composeRule.onNodeWithTag("capability_card_calls_sms_runtime").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("capability_card_mic_camera_runtime"))
        composeRule.onNodeWithTag("capability_card_mic_camera_runtime").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("hotspot_auto_off_warning_card"))
        composeRule.onNodeWithTag("hotspot_auto_off_warning_card").assertIsDisplayed()

        // Developer Diagnostics & Packet Inspector is collapsed by default; expands inline when tapped
        composeRule.onNodeWithTag("live_packet_traffic_card").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("developer_diagnostics_row"))
        composeRule.onNodeWithTag("developer_diagnostics_row").performClick()
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("raw_tx_rx_counters_card"))
        composeRule.onNodeWithTag("raw_tx_rx_counters_card").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("live_packet_traffic_card"))
        composeRule.onNodeWithTag("live_packet_traffic_card").assertIsDisplayed()

        // Reset persisted flags for test isolation
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("developer_diagnostics_row"))
        composeRule.onNodeWithTag("developer_diagnostics_row").performClick()
        composeRule.onNodeWithTag("show_preflight_banner_switch").assertDoesNotExist()
    }
}
