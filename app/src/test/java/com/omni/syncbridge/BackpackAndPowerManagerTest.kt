package com.omni.syncbridge

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.Looper
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackpackAndPowerManagerTest {

    @Test
    fun `symmetric backpack mode and remote ModeToggleCommand sync state and modules`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val sentPackets = mutableListOf<ControlPacket>()
        val manager = BackpackAndPowerManager(
            context = ctx,
            localDeviceId = "node-host",
            onSendPacket = { sentPackets.add(it) }
        )

        manager.setBackpackMode(enabled = true, broadcastToPeers = true)
        assertTrue(manager.state.value.isBackpackMode)
        assertTrue(manager.state.value.isSpeakerMuted)
        assertEquals(1, sentPackets.size)

        manager.applyRemoteModeCommand(
            ControlPacket.ModeToggleCommand(
                targetDeviceId = "node-host",
                enableBackpackMode = false,
                moduleToggles = mapOf(
                    BridgeModuleKeys.TRUECALLER_SCRAPER to true,
                    BridgeModuleKeys.SINGLE_HEADPHONE_BYPASS to true
                )
            )
        )
        assertFalse(manager.state.value.isBackpackMode)
        assertFalse(manager.state.value.isSpeakerMuted)
        assertTrue(manager.state.value.modules.isTruecallerScraperEnabled)
        assertTrue(manager.state.value.modules.isSingleHeadphoneBypassEnabled)
        assertTrue(AutoBypassAccessibilityService.isTruecallerScraperEnabled.value)
    }

    @Test
    fun `thermal watchdog sends overheat alert above 43C`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val sentPackets = mutableListOf<ControlPacket>()
        val manager = BackpackAndPowerManager(
            context = ctx,
            localDeviceId = "node-host",
            onSendPacket = { sentPackets.add(it) }
        )
        manager.startWatchdogs()

        ctx.sendBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED).apply {
                putExtra(BatteryManager.EXTRA_LEVEL, 72)
                putExtra(BatteryManager.EXTRA_SCALE, 100)
                putExtra(BatteryManager.EXTRA_TEMPERATURE, 442) // 44.2°C > 43.0°C
            }
        )
        shadowOf(Looper.getMainLooper()).idle()

        val alert = sentPackets.filterIsInstance<ControlPacket.SystemAlertPacket>().firstOrNull()
        assertEquals(AlertCategory.THERMAL_OVERHEAT, alert?.category)
        assertEquals(44.2f, alert?.tempCelsius ?: 0f, 0.05f)
        manager.stopWatchdogs()
    }

    @Test
    fun `readiness intents target battery optimization and hotspot settings`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val manager = BackpackAndPowerManager(
            context = ctx,
            localDeviceId = "node-host",
            onSendPacket = {}
        )

        assertEquals(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            manager.buildIgnoreBatteryOptimizationsIntent().action
        )
        assertEquals(
            Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS,
            manager.buildNotificationPolicySettingsIntent().action
        )
        assertTrue(manager.getHotspotAutoOffWarningText().contains("Turn off hotspot automatically"))
    }

    @Test
    fun `speaker firewall toggle disables and re-arms speaker mute inside backpack mode`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val manager = BackpackAndPowerManager(
            context = ctx,
            localDeviceId = "node-host",
            onSendPacket = {}
        )

        manager.setBackpackMode(enabled = true, broadcastToPeers = false)
        assertTrue(manager.state.value.isSpeakerMuted)

        manager.setSpeakerFirewallEnabled(false)
        assertFalse(manager.state.value.isSpeakerFirewallEnabled)
        assertFalse(manager.state.value.isSpeakerMuted)

        manager.setSpeakerFirewallEnabled(true)
        assertTrue(manager.state.value.isSpeakerFirewallEnabled)
        assertTrue(manager.state.value.isSpeakerMuted)
    }

    @Test
    fun `idle power controller scales heartbeat to 15s standby and 45s eco sleep in 6hr backpack mode`() {
        val controller = com.omni.syncbridge.transport.IdlePowerStateController()
        val t0 = System.currentTimeMillis()

        val active = controller.evaluatePowerState(
            batteryPct = 85,
            tempCelsius = 31.0f,
            isBackpackMode = true,
            hasActiveTransfersOrStreams = true,
            nowEpochMs = t0
        )
        assertEquals(com.omni.syncbridge.transport.PowerTierState.ACTIVE, active.tier)
        assertEquals(5_000L, active.heartbeatIntervalMs)
        assertFalse(active.isIdleEcoMode)

        val standby = controller.evaluatePowerState(
            batteryPct = 82,
            tempCelsius = 31.0f,
            isBackpackMode = true,
            hasActiveTransfersOrStreams = false,
            nowEpochMs = t0 + 5 * 60 * 1000L
        )
        assertEquals(com.omni.syncbridge.transport.PowerTierState.STANDBY, standby.tier)
        assertEquals(15_000L, standby.heartbeatIntervalMs)
        assertTrue(standby.isIdleEcoMode)
        assertFalse(standby.isWifiRadioThrottled)

        val dormant = controller.evaluatePowerState(
            batteryPct = 78,
            tempCelsius = 31.0f,
            isBackpackMode = true,
            hasActiveTransfersOrStreams = false,
            nowEpochMs = t0 + 15 * 60 * 1000L
        )
        assertEquals(com.omni.syncbridge.transport.PowerTierState.DEEP_DORMANT, dormant.tier)
        assertEquals(45_000L, dormant.heartbeatIntervalMs)
        assertTrue(dormant.isIdleEcoMode)
        assertTrue(dormant.statusNote.contains("6hr+ Battery Saver"))

        val overheat = controller.evaluatePowerState(
            batteryPct = 75,
            tempCelsius = 42.5f,
            isBackpackMode = true,
            hasActiveTransfersOrStreams = false,
            nowEpochMs = t0 + 16 * 60 * 1000L
        )
        assertTrue(overheat.isThermalThrottled)
        assertTrue(overheat.isWifiRadioThrottled)
    }

    @Test
    fun `permission requirement checker lists all settings capabilities and per-capability runtime permissions`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val caps = com.omni.syncbridge.ui.onboarding.PermissionRequirementChecker.buildCapabilityStatusList(ctx)
        val capIds = caps.map { it.id }.toSet()

        assertTrue(capIds.contains("battery_opt"))
        assertTrue(capIds.contains("bt_wifi_runtime"))
        assertTrue(capIds.contains("calls_sms_runtime"))
        assertTrue(capIds.contains("all_files"))
        assertTrue(capIds.contains("mic_camera_runtime"))
        assertTrue(capIds.contains("notif_listener"))
        assertTrue(capIds.contains("dnd_policy"))
        assertTrue(capIds.contains("accessibility"))
        assertTrue(capIds.contains("default_dialer"))

        val micCamPerms = com.omni.syncbridge.ui.onboarding.PermissionRequirementChecker
            .getMissingRuntimePermissionsForCapability(ctx, "mic_camera_runtime")
        assertTrue(micCamPerms.contains(android.Manifest.permission.RECORD_AUDIO))
        assertTrue(micCamPerms.contains(android.Manifest.permission.CAMERA))

        val callsSmsPerms = com.omni.syncbridge.ui.onboarding.PermissionRequirementChecker
            .getMissingRuntimePermissionsForCapability(ctx, "calls_sms_runtime")
        assertTrue(callsSmsPerms.contains(android.Manifest.permission.CALL_PHONE))
        assertTrue(callsSmsPerms.contains(android.Manifest.permission.READ_SMS))
    }
}

