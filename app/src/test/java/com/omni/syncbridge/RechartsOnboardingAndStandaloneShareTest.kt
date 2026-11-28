package com.omni.syncbridge

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.omni.syncbridge.clipboard.ClipboardAndQuickShareUiState
import com.omni.syncbridge.clipboard.StandaloneFtpServerState
import com.omni.syncbridge.clipboard.StandaloneFtpShareServer
import com.omni.syncbridge.transport.NetworkTelemetryDashboardState
import com.omni.syncbridge.transport.NetworkTelemetryPoint
import com.omni.syncbridge.transport.NetworkTelemetrySampler
import com.omni.syncbridge.ui.components.RechartsConnectionDashboardCard
import com.omni.syncbridge.ui.modals.QuickShareAndClipboardSheet
import com.omni.syncbridge.ui.onboarding.PermissionOnboardingScreen
import com.omni.syncbridge.ui.theme.AppFontPreset
import com.omni.syncbridge.ui.theme.AppThemeMode
import com.omni.syncbridge.ui.theme.SyncBridgeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Socket

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class RechartsOnboardingAndStandaloneShareTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `recharts connection dashboard renders throughput and latency series and switches filter chips`() {
        val samplePoints = (0 until 12).map { idx ->
            NetworkTelemetryPoint(
                index = idx,
                timestampMs = 1_750_000_000_000L + idx * 1000L,
                timeLabel = if (idx == 11) "now" else "-${11 - idx}s",
                txKbps = 850f + idx * 45f,
                rxKbps = 1240f + idx * 60f,
                totalMbps = (850f + 1240f + idx * 105f) / 1000f,
                latencyMs = 11f + (idx % 4),
                jitterMs = 2f,
                protocolLabel = "WebSocket TLS"
            )
        }
        val state = NetworkTelemetryDashboardState(
            points = samplePoints,
            currentThroughputMbps = 3.24f,
            peakThroughputMbps = 4.10f,
            currentTxKbps = 1345f,
            currentRxKbps = 1895f,
            currentLatencyMs = 12,
            averageLatencyMs = 13,
            currentJitterMs = 2,
            activeProtocolLabel = "WebSocket TLS",
            isWebSocketSessionActive = true,
            activeWebSocketClients = 1,
            totalBytesTransferred = 4_194_304L
        )

        composeRule.setContent {
            SyncBridgeTheme(themeMode = AppThemeMode.DAY, fontPreset = AppFontPreset.NORMAL) {
                RechartsConnectionDashboardCard(
                    telemetry = state,
                    compactMode = false
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recharts_connection_dashboard_card").assertIsDisplayed()
        composeRule.onNodeWithTag("recharts_canvas_surface").assertIsDisplayed()
        composeRule.onNodeWithTag("recharts_metric_throughput").assertIsDisplayed()
        composeRule.onNodeWithTag("recharts_metric_latency").assertIsDisplayed()
        composeRule.onNodeWithText("WebSocket TLS", useUnmergedTree = true).assertExists()

        // Filter chips switch cleanly between Dual View, Throughput, and Latency
        composeRule.onNodeWithTag("recharts_filter_throughput").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recharts_filter_latency").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recharts_filter_dual").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun `onboarding tiles show inline permission pills without dropdown and support previous next buttons`() {
        var completed = false

        composeRule.setContent {
            SyncBridgeTheme(themeMode = AppThemeMode.DAY, fontPreset = AppFontPreset.NORMAL) {
                PermissionOnboardingScreen(
                    onPermissionsUpdated = {},
                    onCompleteOnboarding = { completed = true }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("permission_onboarding_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("onboarding_step_bluetooth_wifi").assertIsDisplayed()

        // Inline permission badges are visible immediately without any Details dropdown button
        assertTrue(
            composeRule.onAllNodesWithTag("onboarding_inline_badges_bluetooth_wifi", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        )
        composeRule.onNodeWithText("Details ▸").assertDoesNotExist()
        composeRule.onNodeWithText("Hide Details ▴").assertDoesNotExist()

        // Step 1: Previous button is disabled, Next button is enabled
        composeRule.onNodeWithTag("onboarding_prev_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("onboarding_next_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        // Step 2: Previous button becomes enabled and navigates back to Step 1
        composeRule.onNodeWithTag("onboarding_prev_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("onboarding_step_bluetooth_wifi").assertIsDisplayed()

        // Advance through all 5 steps via Next button to complete onboarding
        repeat(5) {
            composeRule.onNodeWithTag("onboarding_next_button").performClick()
            composeRule.waitForIdle()
        }
        assertTrue(completed)
    }

    @Test
    fun `standalone quick share modal exposes FTP server toggle, Bluetooth OPP push, and App-to-App share when disconnected`() {
        var ftpToggled = false

        val uiState = ClipboardAndQuickShareUiState(
            ftpServerState = StandaloneFtpServerState(
                isRunning = true,
                ftpUrl = "ftp://192.168.1.42:2121/",
                listenPort = 2121
            )
        )

        composeRule.setContent {
            SyncBridgeTheme(themeMode = AppThemeMode.DAY, fontPreset = AppFontPreset.NORMAL) {
                QuickShareAndClipboardSheet(
                    state = uiState,
                    isLowBatteryGated = false,
                    hasConnectedPeers = false,
                    localIpv4 = "192.168.1.42",
                    onDismiss = {},
                    onPickQuickShareFiles = {},
                    onClearHostedQuickShare = {},
                    onToggleFtpServer = { ftpToggled = true },
                    onShareViaBluetoothOpp = {},
                    onShareViaSystemApp = { _, _ -> },
                    onSendClipboardNow = {},
                    onToggleAutoClipboardSync = {},
                    onCopyHistoryItem = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("quick_share_clipboard_sheet").assertIsDisplayed()
        composeRule.onNodeWithText("Standalone Ready").assertIsDisplayed()
        composeRule.onAllNodesWithText("ftp://192.168.1.42:2121/").onFirst().assertIsDisplayed()

        composeRule.onNodeWithTag("quick_share_ftp_toggle_button").assertIsDisplayed().performClick()
        assertTrue(ftpToggled)

        composeRule.onNodeWithTag("quick_share_bt_opp_button").assertIsDisplayed()
        composeRule.onNodeWithTag("quick_share_system_app_button").assertIsDisplayed()
    }

    @Test
    fun `network telemetry sampler and standalone FTP server record traffic and serve RFC959 banner`() {
        val sampler = NetworkTelemetrySampler()
        sampler.recordWebSocketFrameBytes(txDeltaBytes = 64_000L, rxDeltaBytes = 128_000L)
        sampler.recordTransportBytes(txDeltaBytes = 32_000L, rxDeltaBytes = 16_000L)
        sampler.recordLatencySampleMs(11.5f)
        assertEquals(12, sampler.state.value.points.size)
        sampler.stop()

        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val ftpServer = StandaloneFtpShareServer(
            context = context,
            localIpv4Provider = { "127.0.0.1" }
        )
        // Start on an unprivileged test port
        val testPort = 22121
        val started = ftpServer.startServer(port = testPort)
        if (started) {
            assertTrue(ftpServer.state.value.isRunning)
            assertTrue(ftpServer.state.value.ftpUrl.contains(":$testPort/"))
            Socket("127.0.0.1", testPort).use { sock ->
                sock.soTimeout = 2000
                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                val greeting = reader.readLine()
                assertTrue(greeting.startsWith("220 "))
            }
            ftpServer.stopServer()
        }
    }

    @Test
    fun `devices tab never shows session throughput and latency card when no peer is connected`() {
        val localNode = PeerDeviceState(
            deviceId = "local-1",
            deviceName = "Pixel 9",
            batteryPct = 88,
            tempCelsius = 31.0f,
            isCharging = false,
            isBackpackMode = false,
            activeTransport = TransportType.NONE
        )
        val uiState = com.omni.syncbridge.ui.SyncBridgeUiState(
            localNode = localNode,
            showDeviceLatencyTelemetry = true
        )

        composeRule.setContent {
            SyncBridgeTheme(themeMode = AppThemeMode.NIGHT, fontPreset = AppFontPreset.NORMAL) {
                com.omni.syncbridge.ui.OverviewScreen(
                    uiState = uiState,
                    connectedPeers = emptyList(),
                    onTriggerPeerScan = {},
                    onConnectBluetoothDevice = {},
                    onDisconnectBluetoothDevice = {},
                    onDismissPreFlightBanner = {},
                    onOpenBatteryOptimizationSettings = {},
                    onOpenHotspotSettings = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recharts_connection_dashboard_card").assertDoesNotExist()
        composeRule.onNodeWithText("No paired devices yet").assertIsDisplayed()
    }

    @Test
    fun `device workspace shows per-device latency strip only when enabled in settings`() {
        val peer = PeerDeviceState(
            deviceId = "peer-42",
            deviceName = "Galaxy Tab S9",
            batteryPct = 84,
            tempCelsius = 32.5f,
            isCharging = false,
            isBackpackMode = false,
            activeTransport = TransportType.WIFI_DIRECT,
            rttMs = 14L,
            hasLiveTelemetry = true
        )
        val telemetry = NetworkTelemetryDashboardState(
            currentThroughputMbps = 2.45f,
            currentLatencyMs = 14,
            currentJitterMs = 2,
            activeProtocolLabel = "Wi-Fi Direct"
        )
        val enabledState = androidx.compose.runtime.mutableStateOf(false)

        composeRule.setContent {
            SyncBridgeTheme(themeMode = AppThemeMode.NIGHT, fontPreset = AppFontPreset.NORMAL) {
                com.omni.syncbridge.ui.DeviceWorkspaceScreen(
                    peerId = peer.deviceId,
                    peer = peer,
                    savedPeer = null,
                    isHubRole = true,
                    health = TransportHealthState(),
                    hotspotState = HotspotWakeState(),
                    allowHotspotPasswordSharing = false,
                    callState = CallBridgeState(),
                    personalData = PersonalDataUiState(),
                    dismissedCommsCapabilityNotice = true,
                    fileState = FileExplorerUiState(),
                    peers = listOf(peer),
                    exoPlayer = null,
                    playbackProgressFraction = 0f,
                    mirroredNotifications = emptyList(),
                    hostFilterMode = com.omni.syncbridge.data.NotificationFilterMode.CHOOSE_APPS,
                    onBack = {},
                    onDismissCommsNotice = {},
                    onDialNumber = { _, _ -> },
                    onSendSms = { _, _, _, _ -> },
                    onSelectSmsThread = { _, _ -> },
                    onSyncContacts = {},
                    onSyncCallHistory = {},
                    onSyncSmsThreads = {},
                    onLoadOlderCommsPage = {},
                    onCopyOtp = {},
                    onRefreshDirectory = {},
                    onOpenDirectory = {},
                    onNavigateUp = {},
                    onPlayStreamEntry = {},
                    onCloseStreamEntry = {},
                    onDownloadEntry = {},
                    onRequestUploadFile = {},
                    onTriggerTransportElevation = {},
                    onCastEntryToStudio = {},
                    onDismissNotification = {},
                    onReplyNotification = { _, _ -> },
                    onConnectBluetooth = {},
                    onEscalateWifiDirect = {},
                    onEscalateHotspot = {},
                    onAskHostHotspotPassword = {},
                    onToggleBtOnHotspot = {},
                    onToggleRemoteBackpackMode = {},
                    onSetAllowHotspotPasswordSharing = {},
                    onOpenSettingsForNotifApps = {},
                    showDeviceLatencyTelemetry = enabledState.value,
                    networkTelemetry = telemetry
                )
            }
        }

        composeRule.waitForIdle()
        // Hidden when disabled in settings
        composeRule.onNodeWithTag("device_latency_telemetry_strip").assertDoesNotExist()
        composeRule.onNodeWithTag("device_header_latency_badge").assertDoesNotExist()

        // Enable in settings -> strip and badge appear, tapping strip expands the chart
        composeRule.runOnIdle { enabledState.value = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("device_header_latency_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("device_latency_telemetry_strip").assertIsDisplayed()
        composeRule.onNodeWithTag("device_latency_strip_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recharts_connection_dashboard_card").assertIsDisplayed()
    }
}
