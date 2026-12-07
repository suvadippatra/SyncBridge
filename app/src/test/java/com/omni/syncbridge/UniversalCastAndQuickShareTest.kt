package com.omni.syncbridge

import com.omni.syncbridge.cast.CastTransportCrypto
import com.omni.syncbridge.cast.MpegTsRtpPacketizer
import com.omni.syncbridge.clipboard.ClipboardAndQuickShareManager
import com.omni.syncbridge.power.AndroidVersionCapabilityGate
import com.omni.syncbridge.power.PowerTaskGateMonitor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class UniversalCastAndQuickShareTest {

    @Test
    fun cleanNotificationFormatter_producesConsumerFriendlyTextWithoutDeveloperJargon() {
        val (readyTitle, readyBody) = HybridTransportService.formatCleanNotificationStatus(
            peerNames = emptyList(),
            hasWifiLink = false,
            hasBluetoothLink = false,
            isBackpackMode = false
        )
        assertEquals("SyncBridge · Ready", readyTitle)
        assertEquals("Waiting for nearby devices", readyBody)
        assertFalse(readyBody.contains("TCP:"))
        assertFalse(readyBody.contains("BT:"))

        val (singleTitle, singleBody) = HybridTransportService.formatCleanNotificationStatus(
            peerNames = listOf("Galaxy Tab S9"),
            hasWifiLink = false,
            hasBluetoothLink = true,
            isBackpackMode = false
        )
        assertEquals("Connected to Galaxy Tab S9", singleTitle)
        assertEquals("Bluetooth · Active", singleBody)

        val (wifiElevatedTitle, wifiElevatedBody) = HybridTransportService.formatCleanNotificationStatus(
            peerNames = listOf("Galaxy Tab S9"),
            hasWifiLink = true,
            hasBluetoothLink = true,
            isBackpackMode = false
        )
        assertEquals("Connected to Galaxy Tab S9", wifiElevatedTitle)
        assertEquals("Wi-Fi · Active", wifiElevatedBody)

        val (transferTitle, transferBody) = HybridTransportService.formatCleanNotificationStatus(
            peerNames = listOf("Pixel 9 Pro"),
            hasWifiLink = true,
            hasBluetoothLink = false,
            isBackpackMode = false,
            activeTransferFileName = "vacation.mp4",
            activeTransferPercent = 64
        )
        assertEquals("Connected to Pixel 9 Pro", transferTitle)
        assertEquals("Sharing vacation.mp4 (64%)", transferBody)
    }

    @Test
    fun clipboardAndQuickSharePackets_roundTripThroughPacketCodecAndVerifySha256() {
        val sampleText = "SyncBridge two-way clipboard test payload"
        val hash = ClipboardAndQuickShareManager.sha256Hex(sampleText.toByteArray())
        val streamHash = ClipboardAndQuickShareManager.computeStreamSha256(
            ByteArrayInputStream(sampleText.toByteArray())
        )
        assertEquals(hash, streamHash)

        val clipPacket: ControlPacket = ControlPacket.ClipboardSyncPacket(
            text = sampleText,
            sha256Hash = hash,
            sourceDeviceId = "node-host",
            sourceDeviceName = "Pixel 9"
        )
        val encodedClip = PacketCodec.encodePacket(clipPacket)
        val decodedClip = PacketCodec.decodePacket(encodedClip) as ControlPacket.ClipboardSyncPacket
        assertEquals(sampleText, decodedClip.text)
        assertEquals(hash, decodedClip.sha256Hash)

        val quickOffer: ControlPacket = ControlPacket.QuickShareOfferPacket(
            shareToken = "qs1234567890",
            fileName = "report.pdf",
            mimeType = "application/pdf",
            sizeBytes = 1048576L,
            sha256Hex = hash,
            downloadUrl = "http://192.168.43.1:45457/quick/qs1234567890",
            sourceDeviceId = "node-host",
            sourceDeviceName = "Pixel 9"
        )
        val encodedOffer = PacketCodec.encodePacket(quickOffer)
        val decodedOffer = PacketCodec.decodePacket(encodedOffer) as ControlPacket.QuickShareOfferPacket
        assertEquals("qs1234567890", decodedOffer.shareToken)
        assertEquals("report.pdf", decodedOffer.fileName)
        assertEquals(hash, decodedOffer.sha256Hex)
    }

    @Test
    fun castTransportCrypto_aes128CtrRoundTripsPayloadWithFrameIdIvDerivation() {
        val key = CastTransportCrypto.generateKeyMaterial()
        val ivMask = CastTransportCrypto.generateKeyMaterial()
        val originalNal = ByteArray(2048) { idx -> (idx * 31 + 7).toByte() }

        val encrypted = CastTransportCrypto.transformAes128Ctr(
            payload = originalNal,
            aesKey = key,
            baseIvMask = ivMask,
            frameId = 42L
        )
        assertFalse(originalNal.contentEquals(encrypted))

        val decrypted = CastTransportCrypto.transformAes128Ctr(
            payload = encrypted,
            aesKey = key,
            baseIvMask = ivMask,
            frameId = 42L
        )
        assertArrayEquals(originalNal, decrypted)
    }

    @Test
    fun miracastMpegTsRtpPacketizer_emitsExact1328ByteDatagramsAndExtractsPayload() {
        val fakeAnnexBNal = ByteArray(900) { idx -> (idx and 0x7F).toByte() }
        val (rtpPackets, nextSeq) = MpegTsRtpPacketizer.packetizeAnnexBToMiracastRtp(
            annexBFrame = fakeAnnexBNal,
            ptsUs = 33_333L,
            rtpSequenceStart = 100,
            continuityCounterStart = 0
        )
        assertTrue(rtpPackets.isNotEmpty())
        assertEquals(100 + rtpPackets.size, nextSeq)
        rtpPackets.forEach { pkt ->
            assertEquals(MpegTsRtpPacketizer.MIRACAST_RTP_PACKET_SIZE, pkt.size)
        }

        val depacketized = MpegTsRtpPacketizer.depacketizeMiracastRtpToPayload(rtpPackets.first())
        assertTrue(depacketized.isNotEmpty())
        assertArrayEquals(fakeAnnexBNal, depacketized.copyOfRange(0, fakeAnnexBNal.size))

        val rtspResp = MpegTsRtpPacketizer.buildRtspResponse(
            cseq = 3,
            extraHeaders = mapOf("Session" to "SYNCBRIDGEWFD01")
        )
        assertTrue(rtspResp.startsWith("RTSP/1.0 200 OK\r\nCSeq: 3\r\n"))
        assertTrue(rtspResp.contains("Session: SYNCBRIDGEWFD01"))
    }

    @Test
    fun powerTaskGateAndAndroid8To16CapabilityGate_evaluateCorrectly() {
        val normalState = PowerTaskGateMonitor.computeGateState(
            batteryPct = 78,
            isCharging = false,
            isSystemPowerSaveMode = false,
            autoGateEnabled = true
        )
        assertFalse(normalState.isLowBatteryGated)
        assertTrue(normalState.pausedBackgroundTasks.isEmpty())

        val lowBatteryState = PowerTaskGateMonitor.computeGateState(
            batteryPct = 15,
            isCharging = false,
            isSystemPowerSaveMode = false,
            autoGateEnabled = true
        )
        assertTrue(lowBatteryState.isLowBatteryGated)
        assertTrue(lowBatteryState.pausedBackgroundTasks.isNotEmpty())

        val chargingLowBatteryState = PowerTaskGateMonitor.computeGateState(
            batteryPct = 12,
            isCharging = true,
            isSystemPowerSaveMode = false,
            autoGateEnabled = true
        )
        assertFalse(chargingLowBatteryState.isLowBatteryGated)

        val sdk26Report = AndroidVersionCapabilityGate.evaluateForSdk(26)
        assertFalse(sdk26Report.supportsSystemAudioPlaybackCapture)
        assertTrue(sdk26Report.restrictedFeatureNotes.isNotEmpty())

        val sdk35Report = AndroidVersionCapabilityGate.evaluateForSdk(35)
        assertTrue(sdk35Report.supportsSystemAudioPlaybackCapture)
        assertTrue(sdk35Report.supportsVirtualDesktopPresentation)
        assertTrue(sdk35Report.requiresExplicitForegroundServiceTypes)
        assertTrue(sdk35Report.restrictedFeatureNotes.isEmpty())

        val sdk36Report = AndroidVersionCapabilityGate.evaluateForSdk(36)
        assertEquals("Android 16", sdk36Report.androidReleaseLabel)
        assertTrue(sdk36Report.restrictedFeatureNotes.isEmpty())
    }
}
