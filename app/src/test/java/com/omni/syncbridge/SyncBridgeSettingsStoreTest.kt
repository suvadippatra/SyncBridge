package com.omni.syncbridge

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.omni.syncbridge.SavedPeerRecord
import com.omni.syncbridge.TopologyMode
import com.omni.syncbridge.data.AudioCalibrationSettings
import com.omni.syncbridge.data.ConnectionPriority
import com.omni.syncbridge.data.DeviceFormFactor
import com.omni.syncbridge.data.SyncBridgeSettingsStore
import com.omni.syncbridge.ui.theme.AppFontPreset
import com.omni.syncbridge.ui.theme.AppThemeMode
import com.omni.syncbridge.ui.theme.MaterialThemePalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class SyncBridgeSettingsStoreTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(SyncBridgeSettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun `form factor detects phone vs tablet and topology mode defaults to simultaneous`() {
        assertEquals(DeviceFormFactor.PHONE, SyncBridgeSettingsStore.detectFormFactor(411))
        assertEquals(DeviceFormFactor.TABLET, SyncBridgeSettingsStore.detectFormFactor(600))
        assertEquals(DeviceFormFactor.TABLET, SyncBridgeSettingsStore.detectFormFactor(840))

        val store = SyncBridgeSettingsStore(context)
        assertEquals(DeviceFormFactor.PHONE, store.deviceFormFactor.value)
        assertEquals(TopologyMode.SIMULTANEOUS, store.topologyMode.value)
        assertTrue(store.resolveIsHubRole())

        // Manual switch to Receiver
        store.setTopologyMode(TopologyMode.RECEIVER)
        assertEquals(TopologyMode.RECEIVER, store.topologyMode.value)
        assertFalse(store.resolveIsHubRole())

        // Manual switch to Host
        store.setTopologyMode(TopologyMode.HOST)
        assertEquals(TopologyMode.HOST, store.topologyMode.value)
        assertTrue(store.resolveIsHubRole())
    }

    @Test
    fun `saved peers management and default peer persistence`() {
        val store = SyncBridgeSettingsStore(context)
        assertTrue(store.savedPeers.value.isEmpty())
        assertNull(store.defaultPeerId.value)

        val peer1 = SavedPeerRecord(
            deviceId = "node-alpha",
            customName = "Tablet Hub",
            btMac = "00:11:22:33:44:55",
            isDefault = true,
            savedHotspotSsid = "SyncBridgeAP",
            savedHotspotPassword = "SecretPassword123"
        )
        store.saveOrUpdatePeer(peer1)

        assertEquals(1, store.savedPeers.value.size)
        // In Simultaneous mode, default peer resolves to null
        assertNull(store.defaultPeerId.value)

        store.renamePeer("node-alpha", "Living Room Display")
        assertEquals("Living Room Display", store.savedPeers.value.first().customName)

        val peer2 = SavedPeerRecord(
            deviceId = "node-beta",
            customName = "Companion Phone"
        )
        store.saveOrUpdatePeer(peer2)
        assertEquals(2, store.savedPeers.value.size)

        store.removeSavedPeer("node-alpha")
        assertEquals(1, store.savedPeers.value.size)
        assertEquals("node-beta", store.savedPeers.value.first().deviceId)

        // Reload from SharedPreferences
        val reloaded = SyncBridgeSettingsStore(context)
        assertEquals(1, reloaded.savedPeers.value.size)
    }

    @Test
    fun `host privacy and notification mirroring configs persist`() {
        val store = SyncBridgeSettingsStore(context)
        val listenerStore = SyncBridgeSettingsStore(context)
        // Hotspot password sharing and two-way notification mirroring (exclude-apps default) work out of the box
        assertTrue(store.allowHotspotPasswordSharing.value)
        assertFalse(store.mirrorAllNotifications.value)
        assertFalse(store.dismissedCommsCapabilityNotice.value)
        assertEquals(
            com.omni.syncbridge.data.NotificationFilterMode.EXCLUDE_FROM_CHOSEN,
            store.notificationFilterMode.value
        )
        assertTrue(store.isNotificationAllowed("com.whatsapp"))

        store.setAllowHotspotPasswordSharing(false)
        assertFalse(store.allowHotspotPasswordSharing.value)
        store.setAllowHotspotPasswordSharing(true)
        assertTrue(store.allowHotspotPasswordSharing.value)
        store.setDismissedCommsCapabilityNotice(true)
        assertTrue(store.dismissedCommsCapabilityNotice.value)

        // CHOOSE_APPS mode: only explicitly allowed apps pass (and second store instance updates live!)
        store.setNotificationFilterMode(com.omni.syncbridge.data.NotificationFilterMode.CHOOSE_APPS)
        assertEquals(
            com.omni.syncbridge.data.NotificationFilterMode.CHOOSE_APPS,
            listenerStore.notificationFilterMode.value
        )
        assertFalse(store.isNotificationAllowed("com.whatsapp"))
        store.setAppAllowedForMirroring("com.whatsapp", true)
        assertTrue(store.isNotificationAllowed("com.whatsapp"))
        assertTrue(listenerStore.isNotificationAllowed("com.whatsapp"))
        assertFalse(store.isNotificationAllowed("com.random.app"))

        // EXCLUDE_FROM_CHOSEN mode: excluded apps are blocked
        store.setNotificationFilterMode(com.omni.syncbridge.data.NotificationFilterMode.EXCLUDE_FROM_CHOSEN)
        store.setAppExcludedFromMirroring("com.bank.app", true)
        assertTrue(store.isNotificationAllowed("com.whatsapp"))
        assertFalse(store.isNotificationAllowed("com.bank.app"))
        assertFalse(listenerStore.isNotificationAllowed("com.bank.app"))

        // DISABLED mode: blocks all apps
        store.setNotificationFilterMode(com.omni.syncbridge.data.NotificationFilterMode.DISABLED)
        assertFalse(store.isNotificationAllowed("com.whatsapp"))

        // Reload
        val reloaded = SyncBridgeSettingsStore(context)
        assertTrue(reloaded.allowHotspotPasswordSharing.value)
        assertFalse(reloaded.mirrorAllNotifications.value)
        assertTrue(reloaded.dismissedCommsCapabilityNotice.value)
        assertEquals(
            com.omni.syncbridge.data.NotificationFilterMode.DISABLED,
            reloaded.notificationFilterMode.value
        )
        assertTrue(reloaded.allowedNotificationPackages.value.contains("com.whatsapp"))
        assertTrue(reloaded.hiddenNotificationPackages.value.contains("com.bank.app"))
    }

    @Test
    fun `all hardware module routing calibration and diagnostic settings persist across instances`() {
        val store = SyncBridgeSettingsStore(context)
        assertEquals(AudioCalibrationSettings.DEFAULT_ACTION_DELAY_MS, store.audioCalibration.value.actionDelayMs)
        assertEquals(AudioCalibrationSettings.DEFAULT_MASTER_SPEAKER_DELAY_MS, store.audioCalibration.value.masterSpeakerDelayMs)
        assertFalse(store.dismissedPreFlightBanner.value)
        assertFalse(store.developerDiagnosticsEnabled.value)

        assertTrue(store.hotspotAutoWakeEnabled.value)
        assertTrue(store.backpackSpeakerFirewallEnabled.value)

        store.setTopologyMode(TopologyMode.HOST)
        store.setConnectionPriority(ConnectionPriority.WIFI_DIRECT_FIRST)
        store.setHeadphoneRoutingMode(HeadphoneRoutingMode.SINGLE_POINT_BYPASS)
        store.setSavedHeadphoneMac("AA:BB:CC:11:22:33")
        store.setHotspotAutoWakeEnabled(false)
        store.setBackpackSpeakerFirewallEnabled(false)
        store.setPowerModules(
            PowerSavingModules(
                isTruecallerScraperEnabled = true,
                isSingleHeadphoneBypassEnabled = true
            )
        )
        store.setActionDelayMs(340L)
        store.setMasterSpeakerDelayMs(240L)
        store.setPerDeviceOffsetMs("peer-tablet", -25L)
        store.setDismissedPreFlightBanner(true)
        store.setDeveloperDiagnosticsEnabled(true)
        assertEquals(MaterialThemePalette.COBALT_BRIDGE, store.materialPalette.value)
        store.setThemeMode(AppThemeMode.DAY)
        store.setFontPreset(AppFontPreset.BOLD)
        store.setDynamicColor(false)
        store.setMaterialPalette(MaterialThemePalette.EMERALD)
        assertTrue(store.announceCallerIdOnReceiver.value)
        assertTrue(store.announceCallerIdOnHostAccessories.value)
        assertFalse(store.autoReadIncomingSmsAloud.value)
        store.setAnnounceCallerIdOnReceiver(false)
        assertFalse(store.announceCallerIdOnReceiver.value)
        store.setAnnounceCallerIdOnReceiver(true)
        store.setAnnounceCallerIdOnHostAccessories(true)
        store.setAutoReadIncomingSmsAloud(true)

        val reloaded = SyncBridgeSettingsStore(context)
        assertEquals(TopologyMode.HOST, reloaded.topologyMode.value)
        assertEquals(ConnectionPriority.WIFI_DIRECT_FIRST, reloaded.connectionPriority.value)
        assertEquals(HeadphoneRoutingMode.SINGLE_POINT_BYPASS, reloaded.headphoneRoutingMode.value)
        assertEquals("AA:BB:CC:11:22:33", reloaded.savedHeadphoneMac.value)
        assertFalse(reloaded.hotspotAutoWakeEnabled.value)
        assertFalse(reloaded.backpackSpeakerFirewallEnabled.value)
        assertTrue(reloaded.powerModules.value.isTruecallerScraperEnabled)
        assertTrue(reloaded.powerModules.value.isSingleHeadphoneBypassEnabled)
        assertEquals(340L, reloaded.audioCalibration.value.actionDelayMs)
        assertEquals(240L, reloaded.audioCalibration.value.masterSpeakerDelayMs)
        assertEquals(-25L, reloaded.audioCalibration.value.perDeviceOffsetMap["peer-tablet"])
        assertTrue(reloaded.dismissedPreFlightBanner.value)
        assertTrue(reloaded.developerDiagnosticsEnabled.value)
        assertEquals(AppThemeMode.DAY, reloaded.themeMode.value)
        assertEquals(AppFontPreset.BOLD, reloaded.fontPreset.value)
        assertFalse(reloaded.dynamicColor.value)
        assertEquals(MaterialThemePalette.EMERALD, reloaded.materialPalette.value)
        assertTrue(reloaded.announceCallerIdOnReceiver.value)
        assertTrue(reloaded.announceCallerIdOnHostAccessories.value)
        assertTrue(reloaded.autoReadIncomingSmsAloud.value)
    }

    @Test
    fun `voice announcement engine announces caller id on receiver and host accessory and converts sms to voice`() {
        val spokenLog = mutableListOf<Pair<String, String>>()
        val engine = com.omni.syncbridge.audio.VoiceAnnouncementEngine(context).apply {
            testSpeakInterceptor = { text, utteranceId ->
                spokenLog.add(utteranceId to text)
            }
        }

        // 1. Disabled by default -> does not speak
        val disabledResult = engine.announceIncomingCallIfEligible(
            callId = "call-1",
            callerDisplayName = "Alice Vance",
            phoneNumber = "+15550199",
            isSpam = false,
            isReceiverDevice = true,
            enabledOnReceiver = false,
            enabledOnHostAccessories = false,
            isHostAccessoryConnected = false
        )
        assertFalse(disabledResult)
        assertTrue(spokenLog.isEmpty())

        // 2. Receiver enabled -> announces caller ID
        val receiverResult = engine.announceIncomingCallIfEligible(
            callId = "call-1",
            callerDisplayName = "Alice Vance",
            phoneNumber = "+15550199",
            isSpam = false,
            isReceiverDevice = true,
            enabledOnReceiver = true,
            enabledOnHostAccessories = false,
            isHostAccessoryConnected = false
        )
        assertTrue(receiverResult)
        assertEquals(1, spokenLog.size)
        assertTrue(spokenLog.last().second.contains("Incoming call from Alice Vance"))

        // 3. Host enabled WITHOUT connected audio accessory -> stays silent (never blurts in backpack)
        val hostNoAccessoryResult = engine.announceIncomingCallIfEligible(
            callId = "call-2",
            callerDisplayName = "Bob Builder",
            phoneNumber = "+15550122",
            isSpam = false,
            isReceiverDevice = false,
            enabledOnReceiver = false,
            enabledOnHostAccessories = true,
            isHostAccessoryConnected = false
        )
        assertFalse(hostNoAccessoryResult)
        assertEquals(1, spokenLog.size)

        // 4. Host enabled WITH connected audio accessory -> announces caller ID + spam warning
        val hostWithAccessoryResult = engine.announceIncomingCallIfEligible(
            callId = "call-3",
            callerDisplayName = "Telemarketer",
            phoneNumber = "+15550133",
            isSpam = true,
            isReceiverDevice = false,
            enabledOnReceiver = false,
            enabledOnHostAccessories = true,
            isHostAccessoryConnected = true
        )
        assertTrue(hostWithAccessoryResult)
        assertEquals(2, spokenLog.size)
        assertTrue(spokenLog.last().second.contains("Spam warning. Incoming call from Telemarketer"))

        // 5. Auto SMS-to-voice announcement
        val smsAutoResult = engine.announceIncomingSmsIfEligible(
            senderDisplayName = "Carol",
            body = "Meeting starts in 5 minutes",
            timestampMs = 1700000101L,
            autoReadEnabled = true
        )
        assertTrue(smsAutoResult)
        assertEquals(3, spokenLog.size)
        assertTrue(spokenLog.last().second.contains("Message from Carol: Meeting starts in 5 minutes"))

        // 6. On-demand toggleSpeakSmsMessage starts & stops speaking
        val started = engine.toggleSpeakSmsMessage(
            messageId = 202L,
            senderDisplayName = "Dave",
            body = "Can you call me back?"
        )
        assertTrue(started)
        assertTrue(engine.isSpeaking.value)
        assertEquals(202L, engine.activeSpeakingMessageId.value)

        val toggledOff = engine.toggleSpeakSmsMessage(
            messageId = 202L,
            senderDisplayName = "Dave",
            body = "Can you call me back?"
        )
        assertFalse(toggledOff)
        assertFalse(engine.isSpeaking.value)
        assertNull(engine.activeSpeakingMessageId.value)

        engine.destroy()
    }

    @Test
    fun `activity log store persists entries across instances and clears cleanly`() {
        val logStore = com.omni.syncbridge.data.ActivityLogStore(context)
        logStore.clearAll()
        logStore.log(
            category = com.omni.syncbridge.data.ActivityLogCategory.HEALS,
            title = "Auto-Heal triggered",
            detail = "Pixel 9 woke via Bluetooth RFCOMM",
            peerName = "Pixel 9"
        )
        logStore.log(
            category = com.omni.syncbridge.data.ActivityLogCategory.CALLS,
            title = "Missed call",
            detail = "+1 555-0100",
            isError = true
        )

        val reloaded = com.omni.syncbridge.data.ActivityLogStore(context)
        assertEquals(2, reloaded.entries.value.size)
        assertEquals(com.omni.syncbridge.data.ActivityLogCategory.CALLS, reloaded.entries.value.first().category)
        assertTrue(reloaded.entries.value.first().isError)

        reloaded.clearAll()
        assertTrue(reloaded.entries.value.isEmpty())
    }
}
