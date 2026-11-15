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
                    BridgeModuleKeys.FILE_SERVER to false
                )
            )
        )
        assertFalse(manager.state.value.isBackpackMode)
        assertFalse(manager.state.value.isSpeakerMuted)
        assertTrue(manager.state.value.modules.isTruecallerScraperEnabled)
        assertFalse(manager.state.value.modules.isFileServerEnabled)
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
}
