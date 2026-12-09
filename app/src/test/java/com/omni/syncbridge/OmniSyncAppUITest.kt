package com.omni.syncbridge

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.omni.syncbridge.cast.CastContentMode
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
    fun `first launch onboarding, progressive add device sheet, minimalist studio, and pixel settings work`() {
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

        // 0 connected peers -> strictly 2 outer tabs only (Devices & Settings)
        composeRule.onNodeWithTag("nav_connect").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_settings").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_studio").assertDoesNotExist()
        composeRule.onNodeWithTag("nav_comms").assertDoesNotExist()
        composeRule.onNodeWithTag("nav_files").assertDoesNotExist()

        // Centered Peer Quick Dialog omits own-device battery/temp fallback when offline
        composeRule.onNodeWithTag("standby_peer_chip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("peer_and_backpack_quick_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("quick_sheet_live_telemetry").assertDoesNotExist()
        composeRule.onNodeWithTag("quick_sheet_close_button").performClick()
        composeRule.waitForIdle()

        // Progressive Add a Device card renders inline (not popup), without numbered labels, showing accurate count
        composeRule.onNodeWithTag("add_a_device_cta_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("guided_role_host").assertIsDisplayed()
        composeRule.onNodeWithText("1. Select Role").assertDoesNotExist()
        composeRule.onNodeWithTag("guided_tab_bluetooth").assertDoesNotExist()

        composeRule.onNodeWithTag("guided_role_host").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("guided_tab_bluetooth").assertIsDisplayed()
        composeRule.onNodeWithText("2. Select Connection").assertDoesNotExist()
        composeRule.onNodeWithTag("guided_bt_qr_button").assertDoesNotExist()

        composeRule.onNodeWithTag("guided_tab_bluetooth").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Available Receivers (0 live)").assertIsDisplayed()
        composeRule.onNodeWithTag("guided_bt_qr_button").assertIsDisplayed()
        composeRule.onNodeWithText("Show Host QR").assertIsDisplayed()
        composeRule.onNodeWithTag("guided_sheet_close_button").performClick()
        composeRule.waitForIdle()

        // Activity Log button stays hidden before any device has connected in this session
        composeRule.onNodeWithTag("open_activity_log_button").assertDoesNotExist()

        val vm = androidx.lifecycle.ViewModelProvider(composeRule.activity)[SyncBridgeViewModel::class.java]

        // Full-screen Cast Receiver overlay launches and closes cleanly
        composeRule.runOnUiThread<Unit> {
            vm.openCastReceiverFullScreen(true)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cast_receiver_full_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("persistent_status_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("cast_receiver_close_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cast_receiver_full_screen").assertDoesNotExist()
        composeRule.onNodeWithTag("persistent_status_bar").assertIsDisplayed()

        // Unverified QR scan stays pending until live handshake completes (no one-sided saved peer card)
        composeRule.runOnUiThread<Unit> {
            vm.connectFromQrPayload(
                ControlPacket.QrPairingPayload(
                    deviceId = "peer-unverified",
                    deviceName = "Unverified Host",
                    btMac = "AA:BB:CC:DD:EE:99",
                    hasSimCard = true,
                    topologyMode = TopologyMode.HOST
                )
            )
            // Seed a previously verified saved peer to test offline workspace inspection
            vm.upsertSavedPeer(
                SavedPeerRecord(
                    deviceId = "peer-pixel",
                    customName = "Pixel Host",
                    btMac = "AA:BB:CC:DD:EE:01",
                    hasSimCard = true,
                    topologyMode = TopologyMode.HOST
                )
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("peer_card_peer-unverified").assertDoesNotExist()
        composeRule.onNodeWithTag("nav_studio").assertDoesNotExist()
        composeRule.onNodeWithTag("nav_comms").assertDoesNotExist()
        composeRule.onNodeWithTag("nav_files").assertDoesNotExist()

        // Pixel-style Settings Tab runs full-screen (top bar hidden)
        composeRule.onNodeWithTag("nav_settings").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("persistent_status_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_category_appearance").assertIsDisplayed()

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
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("persistent_status_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("overview_screen_list")
            .performScrollToNode(hasTestTag("peer_card_peer-pixel"))
        composeRule.onNodeWithTag("peer_card_peer-pixel").performClick()

        // Dedicated Phone Device Workspace hides main NavigationBar, shows Saved Offline without fake telemetry, and renders 4 bottom sub-tabs
        composeRule.onNodeWithTag("device_workspace_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("bottom_navigation_bar").assertDoesNotExist()
        composeRule.onNodeWithText("Saved Offline").assertIsDisplayed()
        composeRule.onNodeWithText("Android 8").assertDoesNotExist()
        composeRule.onNodeWithTag("walkie_talkie_toggle_button").assertIsDisplayed()
        composeRule.runOnUiThread<Unit> {
            vm.toggleWalkieTalkieForPeer("peer-pixel", hasMicPermission = true)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("walkie_talkie_status_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("walkie_talkie_banner_action_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("walkie_talkie_status_banner").assertDoesNotExist()

        composeRule.onNodeWithTag("device_page_chat_media_special_card").assertIsDisplayed()
        composeRule.onNodeWithTag("workspace_subtab_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("workspace_tab_notifs").assertIsDisplayed()
        composeRule.onNodeWithTag("workspace_tab_chat_hub").assertIsDisplayed()
        composeRule.onNodeWithTag("workspace_tab_calls").assertIsDisplayed()
        composeRule.onNodeWithTag("workspace_tab_sms").assertIsDisplayed()
        composeRule.onNodeWithTag("workspace_tab_files").assertIsDisplayed()

        // Open Per-Device Settings via top-right gear icon, verify clean offline status & no numbered labels
        composeRule.onNodeWithTag("workspace_device_settings_button").performClick()
        composeRule.onNodeWithTag("per_device_settings_screen").assertIsDisplayed()
        composeRule.onNodeWithText("1. Connection Speed").assertDoesNotExist()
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

        assertFalse(vm.uiState.value.hasConnectedInSession)
        assertFalse(vm.uiState.value.isCastReceiverFullScreenOpen)

        vm.openCastReceiverFullScreen(true)
        assertTrue(vm.uiState.value.isCastReceiverFullScreenOpen)
        vm.openCastReceiverFullScreen(false)
        assertFalse(vm.uiState.value.isCastReceiverFullScreenOpen)

        assertEquals(CastContentMode.SCREEN_CAST, vm.uiState.value.universalCast.selectedContentMode)
        vm.setCastContentMode(CastContentMode.AUDIO_CAST)
        assertEquals(CastContentMode.AUDIO_CAST, vm.uiState.value.universalCast.selectedContentMode)
        vm.setCastContentMode(CastContentMode.CAMERA_MIC_CAST)
        assertEquals(CastContentMode.CAMERA_MIC_CAST, vm.uiState.value.universalCast.selectedContentMode)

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

        vm.setBackgroundAutoReconnectDefault(false)
        assertFalse(vm.uiState.value.backgroundAutoReconnectDefault)
        vm.setBackgroundAutoReconnectDefault(true)
        assertTrue(vm.uiState.value.backgroundAutoReconnectDefault)

        vm.setWakeOnDemandCommandsEnabled(false)
        assertFalse(vm.uiState.value.wakeOnDemandCommandsEnabled)
        vm.setWakeOnDemandCommandsEnabled(true)
        assertTrue(vm.uiState.value.wakeOnDemandCommandsEnabled)
    }

    @Test
    fun `pixel settings subpages for network, audio, permissions readiness, and pro diagnostics work cleanly`() {
        walkThroughOnboardingWizard()

        composeRule.onNodeWithTag("preflight_warning_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("top_bar_quick_share_button").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_settings").performClick()

        // 0. Open Network & Hotspot sub-page and verify Sleep Auto-Reconnect & Wake Queue switches
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("pixel_row_network"))
        composeRule.onNodeWithTag("pixel_row_network").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("background_auto_reconnect_default_switch").assertIsDisplayed()
        composeRule.onNodeWithTag("wake_on_demand_commands_switch").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_subpage_back_button").performClick()
        composeRule.waitForIdle()

        // 1. Open Audio & Headphones sub-page
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("pixel_row_audio"))
        composeRule.onNodeWithTag("pixel_row_audio").performClick()
        composeRule.waitForIdle()

        // Headphone picker hidden by default in Multipoint mode; visible when Single-Point selected via popup menu
        composeRule.onNodeWithTag("target_headphone_picker").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_popup_headphone_mode").performClick()
        composeRule.onNodeWithTag("headphone_mode_single_point_bypass").performClick()
        composeRule.onNodeWithTag("target_headphone_picker").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_popup_headphone_mode").performClick()
        composeRule.onNodeWithTag("headphone_mode_multipoint").performClick()
        composeRule.onNodeWithTag("settings_subpage_back_button").performClick()
        composeRule.waitForIdle()

        // 2. Open Permissions & System Check sub-page
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("readiness_section_toggle"))
        composeRule.onNodeWithTag("readiness_section_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("grant_runtime_permissions_button").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_subpage_lazy_column")
            .performScrollToNode(hasTestTag("capability_card_battery_opt"))
        composeRule.onNodeWithTag("capability_card_battery_opt").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_subpage_back_button").performClick()
        composeRule.waitForIdle()

        // 3. Open Pro & Advanced Settings sub-page
        composeRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("pixel_row_pro_advanced"))
        composeRule.onNodeWithTag("pixel_row_pro_advanced").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("live_packet_traffic_card").assertDoesNotExist()
        composeRule.onNodeWithTag("module_switch_audio_engine").assertDoesNotExist()
        composeRule.onNodeWithTag("module_switch_file_server").assertDoesNotExist()
        composeRule.onNodeWithTag("module_switch_sms_sync").assertDoesNotExist()
        composeRule.onNodeWithTag("module_switch_heartbeat_auto_heal").assertDoesNotExist()
        composeRule.onNodeWithTag("keep_alive_heartbeat_switch").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_subpage_lazy_column")
            .performScrollToNode(hasTestTag("developer_diagnostics_row"))
        composeRule.onNodeWithTag("developer_diagnostics_row").performClick()
        composeRule.onNodeWithTag("settings_subpage_lazy_column")
            .performScrollToNode(hasTestTag("raw_tx_rx_counters_card"))
        composeRule.onNodeWithTag("raw_tx_rx_counters_card").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_subpage_lazy_column")
            .performScrollToNode(hasTestTag("live_packet_traffic_card"))
        composeRule.onNodeWithTag("live_packet_traffic_card").assertIsDisplayed()

        // Reset persisted flags for test isolation
        composeRule.onNodeWithTag("settings_subpage_lazy_column")
            .performScrollToNode(hasTestTag("developer_diagnostics_row"))
        composeRule.onNodeWithTag("developer_diagnostics_row").performClick()
        composeRule.onNodeWithTag("settings_subpage_back_button").performClick()
    }
}
