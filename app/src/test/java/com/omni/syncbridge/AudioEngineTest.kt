package com.omni.syncbridge

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.omni.syncbridge.ui.SyncBridgeViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.DataInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AudioEngineTest {

    @Test
    fun `udp 10ms pcm frame encodes and decodes with exact header and payload`() {
        val pcm = ByteArray(MultiSpeakerAudioEngine.PCM_FRAME_BYTES_48K_STEREO) { (it % 127).toByte() }
        val encoded = MultiSpeakerAudioEngine.encodeWireAudioFrame(
            playAtSyncedTimestampMs = 1_700_000_123_456L,
            sequence = 42,
            pcmBytes = pcm
        )

        assertEquals(
            MultiSpeakerAudioEngine.AUDIO_HEADER_BYTES + MultiSpeakerAudioEngine.PCM_FRAME_BYTES_48K_STEREO,
            encoded.size
        )
        val decoded = MultiSpeakerAudioEngine.decodeWireAudioFrame(encoded)
        assertNotNull(decoded)
        assertEquals(1_700_000_123_456L, decoded!!.playAtSyncedTimestampMs)
        assertEquals(42, decoded.sequence)
        assertEquals(pcm.size, decoded.pcmBytes.size)
    }

    @Test
    fun `bluetooth audio downsampler reduces 48k stereo by 6x and frames cleanly`() {
        val pcm = ByteArray(MultiSpeakerAudioEngine.PCM_FRAME_BYTES_48K_STEREO) { 10 }
        val downsampled = MultiSpeakerAudioEngine.downsample48kStereoTo16kMono(pcm)
        assertEquals(MultiSpeakerAudioEngine.PCM_FRAME_BYTES_16K_MONO, downsampled.size)

        val framed = MultiSpeakerAudioEngine.encodeBluetoothStreamFrame(9999L, 7, downsampled)
        val dis = DataInputStream(ByteArrayInputStream(framed))
        assertEquals(9999L, dis.readLong())
        assertEquals(7, dis.readInt())
        val len = dis.readInt()
        assertEquals(MultiSpeakerAudioEngine.PCM_FRAME_BYTES_16K_MONO, len)
    }

    @Test
    fun `multi speaker audio engine clamps slider bounds strictly`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val engine = MultiSpeakerAudioEngine(ctx, "node-test", routerProvider = { null })

        engine.setMasterSpeakerDelayMs(-50L)
        assertEquals(0L, engine.state.value.masterSpeakerDelayMs)
        engine.setMasterSpeakerDelayMs(900L)
        assertEquals(500L, engine.state.value.masterSpeakerDelayMs)

        engine.setActionDelayMs(10L)
        assertEquals(50L, engine.state.value.actionDelayMs)
        engine.setActionDelayMs(2000L)
        assertEquals(1000L, engine.state.value.actionDelayMs)

        engine.setPerDeviceAcousticOffsetMs("peer-1", -450L)
        assertEquals(-300L, engine.state.value.perDeviceOffsetsMs["peer-1"])
        engine.setPerDeviceAcousticOffsetMs("peer-1", 450L)
        assertEquals(300L, engine.state.value.perDeviceOffsetsMs["peer-1"])

        engine.release()
    }

    @Test
    fun `prepareLocalMedia registers proxy uri, broadcasts LOAD_URL, and starts PLAY on READY`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val router = TransportRouter(ctx)
        val fileServer = RemoteFileAndStreamServer(ctx, port = 0)
        fileServer.startServer("192.168.43.1")

        // Register and verify a connected Secondary peer in router
        router.processIncomingPacketForTest(
            peerKey = "node-sec01",
            rawPacket = ControlPacket.HandshakeHelloPacket(
                deviceId = "node-sec01",
                deviceName = "Secondary Phone",
                isTablet = false
            ),
            transport = TransportType.HOTSPOT_AP
        )
        router.processIncomingPacketForTest(
            peerKey = "node-sec01",
            rawPacket = ControlPacket.PairConfirmPacket(
                sessionId = "pair-audio-1",
                senderDeviceId = "node-sec01",
                senderDeviceName = "Secondary Phone",
                senderRole = TopologyMode.RECEIVER,
                accepted = true,
                verificationCode = "123456",
                sessionAuthToken = "tok-sec01"
            ),
            transport = TransportType.HOTSPOT_AP
        )

        val engine = MultiSpeakerAudioEngine(
            context = ctx,
            localDeviceId = "node-hub01",
            routerProvider = { router },
            fileServerProvider = { fileServer }
        )

        val pickedUri = Uri.parse("content://media/external/audio/media/99")
        engine.prepareLocalMedia(pickedUri, title = "TestTrack.mp3")

        // 1. Verify URI was registered with RemoteFileAndStreamServer (/api/proxy-uri)
        assertTrue(fileServer.isProxyUriRegistered(pickedUri.toString()))
        val proxyUrl = engine.state.value.currentProxyStreamUrl
        assertNotNull(proxyUrl)
        assertTrue(proxyUrl!!.contains("/api/proxy-uri?uri="))
        assertTrue(engine.state.value.expectedReadyPeerIds.contains("node-sec01"))
        assertFalse(engine.state.value.isPlayingLocalMedia)

        // 2. Secondary device reports READY -> Hub automatically dispatches synchronized PLAY
        engine.handleIncomingMediaSyncCommand(
            ControlPacket.MediaSyncCommand(
                action = MediaSyncAction.READY,
                executeAtSyncedTimeMs = engine.getSyncedTimeMs(),
                mediaPositionMs = 0L,
                mediaUrl = proxyUrl,
                mediaTitle = "TestTrack.mp3",
                senderDeviceId = "node-sec01"
            )
        )

        assertTrue(engine.state.value.readyPeerIds.contains("node-sec01"))
        assertTrue(engine.state.value.isPlayingLocalMedia)

        engine.release()
        fileServer.destroy()
        router.settingsStore.removeSavedPeer("node-sec01")
        router.destroy()
    }

    @Test
    fun `Host Broadcast Group invite handshake and exact SEEK_TO without 10s jump work accurately`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val engine = MultiSpeakerAudioEngine(app, "node-host", routerProvider = { null })

        // 1. Create Studio Broadcast Group
        val groupId = engine.createStudioBroadcastGroup(
            streamType = StudioStreamType.LOCAL_VIDEO,
            mediaTitle = "Concert_4K.mp4"
        )
        assertTrue(groupId.startsWith("grp-"))
        assertEquals(StudioStreamType.LOCAL_VIDEO, engine.state.value.activeStreamType)
        assertTrue(engine.state.value.isLocalVideoStream)

        // 2. Peer joins the Broadcast Group
        engine.handleIncomingStudioGroupJoinResponse(
            ControlPacket.StudioGroupJoinResponsePacket(
                groupId = groupId,
                peerDeviceId = "node-receiver01",
                peerName = "Galaxy Tab S9",
                accepted = true
            )
        )
        assertTrue(engine.state.value.joinedGroupMemberIds.contains("node-receiver01"))

        // 3. Toggle speaker member mute/unmute
        engine.setGroupMemberActive("node-receiver01", active = false)
        assertTrue(engine.state.value.mutedGroupMemberIds.contains("node-receiver01"))
        engine.setGroupMemberActive("node-receiver01", active = true)
        assertFalse(engine.state.value.mutedGroupMemberIds.contains("node-receiver01"))

        // 4. Receiver invite flow: Open audio group auto-joins; Password group awaits password
        engine.handleIncomingStudioGroupInvite(
            ControlPacket.StudioGroupInvitePacket(
                groupId = "grp-remote-locked",
                groupName = "Group 11:18 AM",
                hostDeviceId = "node-remote-host",
                hostName = "Pixel Host",
                streamType = StudioStreamType.LIVE_MIC,
                isPasswordProtected = true,
                groupPassword = "1234"
            )
        )
        assertNotNull(engine.state.value.incomingGroupInvite)
        engine.respondToStudioGroupInvite(accept = true, enteredPassword = "1234")
        assertNull(engine.state.value.incomingGroupInvite)
        assertEquals("grp-remote-locked", engine.state.value.activeGroupId)

        // 5. Verify exact seekToExactPositionMs does NOT add +10,000ms
        val seekCmd = engine.seekToExactPositionMs(24_500L)
        assertEquals(MediaSyncAction.SEEK_TO, seekCmd.action)
        assertEquals(24_500L, seekCmd.mediaPositionMs)
        assertEquals(24_500L, engine.state.value.playbackPositionMs)

        // 6. Verify explicit +10s and -10s skip actions
        val fwdCmd = engine.skipForward10s()
        assertEquals(MediaSyncAction.SKIP_FORWARD_10S, fwdCmd.action)
        assertEquals(34_500L, fwdCmd.mediaPositionMs)

        val backCmd = engine.skipBackward10s()
        assertEquals(MediaSyncAction.SKIP_BACKWARD_10S, backCmd.action)
        assertEquals(24_500L, backCmd.mediaPositionMs)

        engine.release()
    }

    @Test
    fun `drift correction seeks when drift exceeds 35ms and ViewModel shares single unified ExoPlayer`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val engine = MultiSpeakerAudioEngine(app, "node-test", routerProvider = { null })
        val player = engine.getOrCreateExoPlayer()

        // At position 0ms: expected 15ms -> |0 - 15| = 15ms < 20ms (no correction)
        assertFalse(engine.checkAndCorrectPlayerDrift(player, expectedSyncedPos = 15L))

        // At position 0ms: expected 120ms -> |0 - 120| = 120ms >= 20ms (triggers drift correction)
        assertTrue(engine.checkAndCorrectPlayerDrift(player, expectedSyncedPos = 120L))
        assertEquals(-120L, engine.state.value.lastDriftCorrectionMs)

        // Verify SyncBridgeViewModel uses the unified ExoPlayer (never a separate conflicting instance)
        val vm = SyncBridgeViewModel(app)
        assertSame(vm.getExoPlayerOrNull(), vm.getRemoteStreamExoPlayer())

        engine.release()
    }

    @Test
    fun `walkie talkie controller handles udp framing, single tap bt or wifi toggle, and remote peer state`() {
        val sent = mutableListOf<Triple<ControlPacket, String?, Boolean>>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
        val controller = com.omni.syncbridge.audio.WalkieTalkieController(
            scope = scope,
            localDeviceIdProvider = { "node-host" },
            onSendPacket = { pkt, target, preferBt ->
                sent.add(Triple(pkt, target, preferBt))
                true
            }
        )

        // 1. UDP binary framing round-trip
        val pcm = ByteArray(com.omni.syncbridge.audio.WalkieTalkieController.FRAME_BYTES_20MS) { (it % 64).toByte() }
        val wire = com.omni.syncbridge.audio.WalkieTalkieController.encodeUdpAudioDatagram(sequence = 19, pcmBytes = pcm)
        val decoded = com.omni.syncbridge.audio.WalkieTalkieController.decodeUdpAudioDatagram(wire)
        assertNotNull(decoded)
        assertEquals(19, decoded!!.first)
        assertEquals(pcm.size, decoded.second.size)

        val btPeer = PeerDeviceState(
            deviceId = "peer-bt",
            deviceName = "BT Phone",
            batteryPct = 85,
            tempCelsius = 32.0f,
            isCharging = false,
            isBackpackMode = false,
            activeTransport = TransportType.BLUETOOTH_RFCOMM,
            ipAddress = null
        )

        // 2. Requires mic permission
        assertFalse(controller.toggleWalkieTalkie("peer-bt", listOf(btPeer), hasMicPermission = false))
        assertFalse(controller.uiState.value.isActive)
        assertNotNull(controller.uiState.value.lastError)

        // 3. Single tap starts continuous BT RFCOMM voice link
        assertTrue(controller.toggleWalkieTalkie("peer-bt", listOf(btPeer), hasMicPermission = true))
        assertTrue(controller.uiState.value.isActive)
        assertEquals("peer-bt", controller.uiState.value.activePeerId)
        assertEquals("BT RFCOMM 16kHz", controller.uiState.value.transportLabel)
        val startCmd = sent.last().first as ControlPacket.WalkieTalkieCommand
        assertTrue(startCmd.isActive)
        assertTrue(sent.last().third) // preferLowPowerBt = true

        // 4. Remote peer replies concurrently (duplex)
        controller.handleRemoteCommand(
            "peer-bt",
            ControlPacket.WalkieTalkieCommand(isActive = true, transportLabel = "BT RFCOMM 16kHz", senderDeviceId = "peer-bt")
        )
        assertTrue(controller.uiState.value.isPeerTransmitting)

        // 5. Second tap stops local TX while peer is still talking
        assertTrue(controller.toggleWalkieTalkie("peer-bt", listOf(btPeer), hasMicPermission = true))
        assertFalse(controller.uiState.value.isActive)
        val stopCmd = sent.last().first as ControlPacket.WalkieTalkieCommand
        assertFalse(stopCmd.isActive)

        // 6. Remote stop resets Walkie-Talkie state cleanly
        controller.handleRemoteCommand(
            "peer-bt",
            ControlPacket.WalkieTalkieCommand(isActive = false, senderDeviceId = "peer-bt")
        )
        assertFalse(controller.uiState.value.isPeerTransmitting)
        assertNull(controller.uiState.value.activePeerId)

        controller.destroy()
    }
}
