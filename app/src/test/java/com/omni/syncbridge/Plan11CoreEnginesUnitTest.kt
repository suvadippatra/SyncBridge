package com.omni.syncbridge

import com.omni.syncbridge.audioaccessory.AdapterIds
import com.omni.syncbridge.audioaccessory.AudioAccessoryAdapterFactory
import com.omni.syncbridge.audioaccessory.AudioAccessoryAdapterRegistry
import com.omni.syncbridge.audioaccessory.AudioAccessoryBrand
import com.omni.syncbridge.audioaccessory.AudioAccessoryLiveState
import com.omni.syncbridge.audioaccessory.AudioAccessoryProtocolAdapter
import com.omni.syncbridge.audioaccessory.BatteryTelemetry
import com.omni.syncbridge.audioaccessory.BluetoothAudioCandidate
import com.omni.syncbridge.audioaccessory.MultipointHostStatus
import com.omni.syncbridge.audioaccessory.RealmeProtocolFraming
import com.omni.syncbridge.audioaccessory.SavedAudioAccessory
import com.omni.syncbridge.desktop.ArGlassesImuTracker
import com.omni.syncbridge.desktop.DesktopWorkspaceState
import com.omni.syncbridge.desktop.ImuQuaternionFilter
import com.omni.syncbridge.desktop.PxsDesktopWindowManager
import com.omni.syncbridge.desktop.PxsPoint
import com.omni.syncbridge.desktop.PxsRect
import com.omni.syncbridge.desktop.ResizeZone
import com.omni.syncbridge.desktop.SmartWebcamFaceBox
import com.omni.syncbridge.desktop.SmartWebcamTracker
import com.omni.syncbridge.desktop.TouchpadAction
import com.omni.syncbridge.desktop.TouchpadGestureRecognizer
import com.omni.syncbridge.desktop.WindowSnapZone
import com.omni.syncbridge.audio.ImaAdpcmCodec
import com.omni.syncbridge.mesh.MeshStoredEnvelope
import com.omni.syncbridge.mesh.OfflineMeshCoordinator
import com.omni.syncbridge.mesh.OfflineMeshRouter
import com.omni.syncbridge.mesh.WifiAwareNanTransport
import com.omni.syncbridge.remote.RemoteScreenWebSocketServer
import com.omni.syncbridge.security.Asn1DerCertBuilder
import com.omni.syncbridge.security.BlindTagGenerator
import com.omni.syncbridge.security.Ed25519IdentitySigner
import com.omni.syncbridge.security.BankingAppPauseGuard
import com.omni.syncbridge.security.LinkRole
import com.omni.syncbridge.security.LinkSeal
import com.omni.syncbridge.security.PairingChallengeAuth
import com.omni.syncbridge.security.ReplayWindow
import com.omni.syncbridge.security.SafetyNumberEngine
import com.omni.syncbridge.security.SymmetricChainRatchet
import com.omni.syncbridge.security.X3dhProtocol
import com.omni.syncbridge.transport.BleRoleBeaconAndHandoverManager
import com.omni.syncbridge.transport.RfcommFrameMux
import com.omni.syncbridge.transport.RfcommSessionChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import kotlin.math.abs

class Plan11CoreEnginesUnitTest {

    // -------------------------------------------------------------------------
    // Milestone 1: Realme RFCOMM Framing & Pluggable Audio Adapter Registry
    // -------------------------------------------------------------------------

    @Test
    fun realmeFrameBuildAndParseRoundTripPreservesCmdSeqAndPayload() {
        val payload = byteArrayOf(0x01, 0x02, 0x7F, 0xFE.toByte(), 0x55)
        val original = RealmeProtocolFraming.RealmeFrame(
            cmd = RealmeProtocolFraming.CMD_ANC_SET,
            seq = 42,
            payload = payload
        )
        val wire = original.toBytes()
        assertEquals(RealmeProtocolFraming.FRAME_HEADER_BYTE, wire[0])

        val parsed = RealmeProtocolFraming.parseFrame(wire)
        assertNotNull(parsed)
        assertEquals(original, parsed!!.frame)
        assertEquals(wire.size, parsed.bytesConsumed)
    }

    @Test
    fun realmeModelBatteryAndDualDeviceParsersDecodeExpectedStructures() {
        val wireless5Payload = byteArrayOf(0x00, 0x12, 0x14, 0x05)
        val t200Payload = byteArrayOf(0x00, 0x52, 0x50, 0x06)
        assertEquals(RealmeProtocolFraming.MODEL_BUDS_WIRELESS_5_ANC, RealmeProtocolFraming.parseProductModelId(wireless5Payload))
        assertEquals(RealmeProtocolFraming.MODEL_BUDS_T200_LITE, RealmeProtocolFraming.parseProductModelId(t200Payload))

        val singlePayload = byteArrayOf(0x00, 0x01, 0x01, (0x80 or 85).toByte())
        val singleBat = RealmeProtocolFraming.parseBatteryPayload(singlePayload, isTws = false)
        assertTrue(singleBat is BatteryTelemetry.SingleUnit)
        assertEquals(85, (singleBat as BatteryTelemetry.SingleUnit).levelPercent)
        assertTrue(singleBat.isCharging)

        val triPayload = byteArrayOf(
            0x00, 0x03,
            0x01, 90.toByte(),
            0x02, (0x80 or 88).toByte(),
            0x03, 60.toByte()
        )
        val triBat = RealmeProtocolFraming.parseBatteryPayload(triPayload, isTws = true)
        assertTrue(triBat is BatteryTelemetry.TriUnit)
        triBat as BatteryTelemetry.TriUnit
        assertEquals(90, triBat.leftPercent)
        assertEquals(88, triBat.rightPercent)
        assertTrue(triBat.rightCharging)
        assertEquals(60, triBat.casePercent)

        val hostName = "Pixel 9".toByteArray(Charsets.UTF_8)
        val dualPayload = byteArrayOf(
            0x00, 0x01,
            0x66, 0x55, 0x44, 0x33, 0x22, 0x11, // reversed MAC -> 11:22:33:44:55:66
            0x00, 0x02, 0x03, hostName.size.toByte()
        ) + hostName
        val hosts = RealmeProtocolFraming.parseDualDevicesPayload(dualPayload)
        assertEquals(1, hosts.size)
        assertEquals("11:22:33:44:55:66", hosts[0].macFormatted)
        assertEquals("Pixel 9", hosts[0].name)
        assertEquals(MultipointHostStatus.THIS_DEVICE, hosts[0].status)
        assertTrue(hosts[0].isPrimaryAudio)
    }

    @Test
    fun audioAdapterRegistryResolvesRealmeFutureBrandSlotsAndGenericFallback() {
        val registry = AudioAccessoryAdapterRegistry(
            factories = listOf(
                StubFactory(AdapterIds.REALME_RFCOMM, AudioAccessoryBrand.REALME, "realme RFCOMM", 100) { name, _, _ ->
                    name.lowercase().contains("realme")
                },
                StubFactory(AdapterIds.GENERIC_BT, AudioAccessoryBrand.GENERIC, "Generic BT", 1) { _, _, _ -> true }
            )
        )

        val realme = registry.resolveMatch("realme Buds Wireless 5 ANC", "AA:BB:CC:DD:EE:01", emptySet())
        assertEquals(AdapterIds.REALME_RFCOMM, realme.adapterId)
        assertEquals(AudioAccessoryBrand.REALME, realme.brand)

        val sony = registry.resolveMatch("WH-1000XM5", "AA:BB:CC:DD:EE:02", emptySet())
        assertEquals(AdapterIds.GENERIC_BT, sony.adapterId)
        assertEquals(AudioAccessoryBrand.SONY, sony.brand)
        assertEquals(AdapterIds.SONY_MDR, sony.reservedSlot?.adapterId)

        val samsung = registry.resolveMatch("Galaxy Buds3 Pro", "AA:BB:CC:DD:EE:03", emptySet())
        assertEquals(AudioAccessoryBrand.SAMSUNG, samsung.brand)
        assertEquals(AdapterIds.SAMSUNG_BUDS, samsung.reservedSlot?.adapterId)

        val nothing = registry.resolveMatch("CMF Buds Pro 2", "AA:BB:CC:DD:EE:04", emptySet())
        assertEquals(AudioAccessoryBrand.NOTHING, nothing.brand)
        assertEquals(AdapterIds.NOTHING_CMF, nothing.reservedSlot?.adapterId)

        val generic = registry.resolveMatch("Studio Neckband X", "AA:BB:CC:DD:EE:05", emptySet())
        assertEquals(AdapterIds.GENERIC_BT, generic.adapterId)
        assertEquals(AudioAccessoryBrand.GENERIC, generic.brand)
        assertNull(generic.reservedSlot)
    }

    // -------------------------------------------------------------------------
    // Milestone 2: PXS Desktop WM, Virtual Trackpad, AR IMU, Smart Webcam
    // -------------------------------------------------------------------------

    @Test
    fun pxsWindowManagerHandlesHitTestingSnapBoundsAndMaximizeToggle() {
        val state = DesktopWorkspaceState(canvasWidth = 1280f, canvasHeight = 720f, dockHeight = 56f)
        val rect = PxsRect(100f, 100f, 400f, 300f)
        assertEquals(ResizeZone.BOTTOM_RIGHT, PxsDesktopWindowManager.hitTestResizeZone(rect, PxsPoint(500f, 400f)))
        assertEquals(ResizeZone.LEFT, PxsDesktopWindowManager.hitTestResizeZone(rect, PxsPoint(100f, 220f)))
        assertEquals(WindowSnapZone.LEFT_HALF, PxsDesktopWindowManager.detectSnapZone(PxsPoint(10f, 300f), 1280f, 720f))
        assertEquals(WindowSnapZone.MAXIMIZE, PxsDesktopWindowManager.detectSnapZone(PxsPoint(640f, 8f), 1280f, 720f))

        val maximized = PxsDesktopWindowManager.toggleMaximize(state, "win_files")
        val winMax = maximized.windows.first { it.id == "win_files" }
        assertTrue(winMax.isMaximized)
        assertEquals(1280f, winMax.bounds.width, 0.1f)
        assertEquals(664f, winMax.bounds.height, 0.1f)

        val restored = PxsDesktopWindowManager.toggleMaximize(maximized, "win_files")
        assertFalse(restored.windows.first { it.id == "win_files" }.isMaximized)
    }

    @Test
    fun trackpadImuAndSmartWebcamMathMaintainBoundsAndStability() {
        val trackpad = TouchpadGestureRecognizer()
        val deltaFast = trackpad.computeAcceleratedDelta(12f, -6f, dtMs = 1f) // clamped to 4ms
        assertTrue(deltaFast.x > 12f)
        assertTrue(deltaFast.y < -6f)
        assertEquals(TouchpadAction.ThreeFingerRecents, trackpad.classifyThreeFingerSwipe(0f, -90f))
        assertEquals(TouchpadAction.ThreeFingerHome, trackpad.classifyThreeFingerSwipe(0f, 95f))

        val imu = ImuQuaternionFilter()
        // Near-zero gyro should never produce NaN
        val stable = imu.update(0f, 0f, 0f, 0f, 0f, 1f, 0.004f)
        assertFalse(stable.w.isNaN())
        // Rotate yaw then recenter -> yaw near 0
        repeat(100) { imu.update(0f, 0f, 0.8f, 0f, 0f, 1f, 0.004f) }
        imu.recenter()
        val (yawAfterRecenter, _, _) = imu.getTaredOrientation().toEulerDegrees()
        assertTrue(abs(yawAfterRecenter) < 1.0f)

        val webcam = SmartWebcamTracker()
        var transform = webcam.reset()
        repeat(60) {
            transform = webcam.update(SmartWebcamFaceBox(centerX = 0.72f, centerY = 0.45f, widthNorm = 0.05f, heightNorm = 0.05f))
        }
        assertTrue(transform.faceDetected)
        assertTrue(transform.zoom in 1.0f..3.0f)
        assertTrue(transform.panX in 0f..1f)
    }

    // -------------------------------------------------------------------------
    // Milestone 3: Zero-Trust Crypto, Pure-DER X.509, Safety Numbers, LinkSeal, X3DH & Ratchet
    // -------------------------------------------------------------------------

    @Test
    fun pureDerX509BuilderCreatesValidSelfSignedCertificate() {
        val kpg = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
        }
        val kp = kpg.generateKeyPair()
        val cert = Asn1DerCertBuilder.buildSelfSignedEcCert("SyncBridge-TestNode", kp)
        cert.checkValidity()
        cert.verify(kp.public)
        assertEquals(3, cert.version)
        assertTrue(cert.subjectX500Principal.name.contains("SyncBridge-TestNode"))
        assertEquals(-1, cert.basicConstraints) // CA:FALSE
        assertTrue(cert.criticalExtensionOIDs.contains("2.5.29.19"))
        assertTrue(cert.criticalExtensionOIDs.contains("2.5.29.15"))
        assertTrue(cert.extendedKeyUsage.contains("1.3.6.1.5.5.7.3.1"))
        assertTrue(cert.extendedKeyUsage.contains("1.3.6.1.5.5.7.3.2"))
    }

    @Test
    fun pairingChallengeSafetyNumberAndBlindTagOperateDeterministically() {
        val nonce = PairingChallengeAuth.generateChallengeNonceHex()
        val fpA = "a1b2c3d4e5f60718293a4b5c6d7e8f90"
        val fpB = "908f7e6d5c4b3a291807f6e5d4c3b2a1"
        val proof = PairingChallengeAuth.computeProofHex(nonce, fpA, fpB, "AB12CD")
        assertTrue(PairingChallengeAuth.verifyProof(nonce, fpA, fpB, "AB12CD", proof))
        assertFalse(PairingChallengeAuth.verifyProof(nonce, fpA, fpB, "WRONG1", proof))

        val snAB = SafetyNumberEngine.computeRaw40Digits(fpA, fpB)
        val snBA = SafetyNumberEngine.computeRaw40Digits(fpB, fpA)
        assertEquals(40, snAB.length)
        assertEquals(snAB, snBA)
        assertEquals(8, SafetyNumberEngine.computeFormatted40Digits(fpA, fpB).split(Regex("\\s+")).size)

        val secret = "mesh-shared-secret-32-bytes-demo".toByteArray(Charsets.UTF_8)
        val t0 = 1_700_000_000L
        val tag = BlindTagGenerator.computeBlindTag(secret, t0)
        assertEquals(BlindTagGenerator.TAG_BYTE_LENGTH, tag.size)
        assertTrue(BlindTagGenerator.verifyBlindTag(secret, tag, t0 + 55L, skewSlots = 1L))
        assertFalse(BlindTagGenerator.verifyBlindTag(secret, tag, t0 + 300L, skewSlots = 1L))
    }

    @Test
    fun linkSealReplayWindowX3dhRatchetAndEd25519WorkEndToEnd() {
        val rw = ReplayWindow()
        assertTrue(rw.checkAndMark(0))
        assertFalse(rw.checkAndMark(0))
        assertTrue(rw.checkAndMark(5))
        assertTrue(rw.checkAndMark(3))
        assertFalse(rw.checkAndMark(3))
        assertTrue(rw.checkAndMark(100))
        assertFalse(rw.checkAndMark(10)) // outside 64-packet window

        val key = ByteArray(32) { (it * 7).toByte() }
        val sessionSalt = ByteArray(32) { (it + 11).toByte() }
        val initiatorSeal = LinkSeal(key, LinkRole.INITIATOR, sessionSalt)
        val responderSeal = LinkSeal(key, LinkRole.RESPONDER, sessionSalt)
        val plain = "SyncBridge Authenticated Frame".toByteArray(Charsets.UTF_8)
        val sealed = initiatorSeal.seal(plain)
        assertArrayEquals(plain, responderSeal.open(sealed))
        // Reflection back to sender MUST be rejected
        assertNull(initiatorSeal.open(sealed))
        // Replay rejected
        assertNull(responderSeal.open(sealed))
        // Bidirectional traffic succeeds under distinct directional subkeys/nonces
        val replyPlain = "Responder Ack".toByteArray(Charsets.UTF_8)
        val replySealed = responderSeal.seal(replyPlain)
        assertArrayEquals(replyPlain, initiatorSeal.open(replySealed))
        assertNull(responderSeal.open(replySealed))
        // Tampered ciphertext rejected
        val sealed2 = initiatorSeal.seal(plain)
        sealed2[sealed2.lastIndex] = (sealed2[sealed2.lastIndex].toInt() xor 0xFF).toByte()
        assertNull(responderSeal.open(sealed2))

        // Verify BankingAppPauseGuard notifies multiple listeners without overwriting
        BankingAppPauseGuard.reset()
        var listener1Paused = false
        var listener2Paused = false
        BankingAppPauseGuard.registerProjectionPauseHandler { listener1Paused = it }
        BankingAppPauseGuard.addProjectionPauseListener("remote_ws_test") { listener2Paused = it }
        assertTrue(BankingAppPauseGuard.onForegroundWindowChanged("com.phonepe.app"))
        assertTrue(listener1Paused)
        assertTrue(listener2Paused)
        assertFalse(BankingAppPauseGuard.onForegroundWindowChanged("com.omni.syncbridge"))
        assertFalse(listener1Paused)
        assertFalse(listener2Paused)
        BankingAppPauseGuard.removeProjectionPauseListener("remote_ws_test")
        BankingAppPauseGuard.registerProjectionPauseHandler(null)

        val aliceId = X3dhProtocol.generateKeyPair()
        val aliceEph = X3dhProtocol.generateKeyPair()
        val bobId = X3dhProtocol.generateKeyPair()
        val bobSpk = X3dhProtocol.generateKeyPair()

        val aliceSecrets = X3dhProtocol.initiatorDeriveSession(
            localIdentityPriv = aliceId.privateKey,
            localEphemeralPriv = aliceEph.privateKey,
            remoteIdentityPub = bobId.publicKey,
            remoteSignedPreKeyPub = bobSpk.publicKey
        )
        val bobSecrets = X3dhProtocol.responderDeriveSession(
            localIdentityPriv = bobId.privateKey,
            localSignedPreKeyPriv = bobSpk.privateKey,
            remoteIdentityPub = aliceId.publicKey,
            remoteEphemeralPub = aliceEph.publicKey
        )
        assertArrayEquals(aliceSecrets.rootKey, bobSecrets.rootKey)
        assertArrayEquals(aliceSecrets.sendChainKey, bobSecrets.recvChainKey)

        val txRatchet = SymmetricChainRatchet(aliceSecrets.sendChainKey)
        val rxRatchet = SymmetricChainRatchet(bobSecrets.recvChainKey)
        val (idx0, ct0) = txRatchet.encryptMessage("msg-0".toByteArray())
        val (idx1, ct1) = txRatchet.encryptMessage("msg-1".toByteArray())
        // Decrypt out-of-order: idx1 first, then idx0
        assertEquals("msg-1", rxRatchet.decryptMessage(idx1, ct1)?.toString(Charsets.UTF_8))
        assertEquals("msg-0", rxRatchet.decryptMessage(idx0, ct0)?.toString(Charsets.UTF_8))

        val (edPriv, edPub) = Ed25519IdentitySigner.generateKeyPair()
        val sig = Ed25519IdentitySigner.sign(edPriv, plain)
        assertTrue(Ed25519IdentitySigner.verify(edPub, sig, plain))
        assertFalse(Ed25519IdentitySigner.verify(edPub, sig, "tampered".toByteArray()))
    }

    // -------------------------------------------------------------------------
    // Milestone 4: Offline Mesh Store-and-Forward Router
    // -------------------------------------------------------------------------

    @Test
    fun offlineMeshRouterDeduplicatesEnforcesMaxHopsComputesDigestAndExpiresTyping() {
        val router = OfflineMeshRouter()
        val env = MeshStoredEnvelope(
            envelopeId = "env-1",
            originDeviceId = "node-a",
            originDeviceName = "Phone A",
            targetDeviceId = "*",
            hopsRemaining = OfflineMeshRouter.MAX_HOPS,
            createdAtMs = 1_000L,
            ratchetMessageIndex = 0,
            payloadCiphertextBase64 = "Y2lwaGVy"
        )
        val relay = router.ingestEnvelope(env)
        assertNotNull(relay)
        assertEquals(OfflineMeshRouter.MAX_HOPS - 1, relay!!.hopsRemaining)
        // Duplicate rejected
        assertNull(router.ingestEnvelope(env))

        val expired = env.copy(envelopeId = "env-zero", hopsRemaining = 0)
        assertNull(router.ingestEnvelope(expired))

        val missing = router.computeEnvelopesMissingFromPeer(emptySet())
        assertEquals(1, missing.size)
        assertEquals("env-1", missing.first().envelopeId)
        assertTrue(router.computeEnvelopesMissingFromPeer(setOf("env-1")).isEmpty())

        val active = router.updateTyping("node-b", "Tablet B", isTyping = true, nowMs = 5_000L)
        assertEquals(1, active.size)
        assertTrue(router.activeTypingPeers(nowMs = 8_500L).isEmpty())

        // Final-hop envelope (hopsRemaining == 1) must be accepted for local delivery, not dropped, with null relayCopy
        val finalHop = env.copy(envelopeId = "env-final-hop", hopsRemaining = 1)
        val detailed = router.ingestEnvelopeDetailed(finalHop)
        assertTrue(detailed.accepted)
        assertNotNull(detailed.stored)
        assertNull(detailed.relayCopy)
        // Duplicate of final-hop must be rejected
        assertFalse(router.ingestEnvelopeDetailed(finalHop).accepted)
    }

    @Test
    fun wifiAwareNanChunkerHandlesLargePayloadsAndOutOfOrderReassembly() {
        val largeJson = ("{\"type\":\"mesh_envelope\",\"payload\":\"" + "A".repeat(2100) + "\"}").toByteArray(Charsets.UTF_8)
        val chunks = WifiAwareNanTransport.chunkPayload(largeJson, msgId = 42)
        assertTrue(chunks.size >= 9)
        chunks.forEach { frame ->
            assertTrue("NAN chunk must fit <= 255B", frame.size <= WifiAwareNanTransport.MAX_NAN_MESSAGE_BYTES)
        }

        // Deliver out of order
        val reassembler = WifiAwareNanTransport.NanChunkReassembler()
        val shuffled = chunks.reversed()
        var assembled: ByteArray? = null
        shuffled.forEachIndexed { idx, frame ->
            val result = reassembler.ingest("nan-peer-1", frame, nowMs = 10_000L)
            if (idx < shuffled.lastIndex) {
                assertNull(result)
            } else {
                assembled = result
            }
        }
        assertArrayEquals(largeJson, assembled)
    }

    @Test
    fun rfcommFrameMuxNegotiatesLinkSealAndMultiplexesChannelUuids() {
        val linkKey = ByteArray(32) { (it * 7 + 3).toByte() }
        java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            var responderChannel: RfcommSessionChannel? = null
            var responderSocket: java.net.Socket? = null
            val respThread = Thread {
                val accepted = server.accept()
                responderSocket = accepted
                responderChannel = RfcommFrameMux.negotiate(
                    rawInput = accepted.getInputStream(),
                    rawOutput = accepted.getOutputStream(),
                    linkKey = linkKey,
                    isInitiator = false
                )
            }
            respThread.start()
            java.net.Socket(java.net.InetAddress.getLoopbackAddress(), server.localPort).use { client ->
                val initiatorChannel = RfcommFrameMux.negotiate(
                    rawInput = client.getInputStream(),
                    rawOutput = client.getOutputStream(),
                    linkKey = linkKey,
                    isInitiator = true
                )
                respThread.join(3_000L)

                val initMux = initiatorChannel as RfcommSessionChannel.MultiplexedEncrypted
                val respMux = responderChannel as RfcommSessionChannel.MultiplexedEncrypted

                val meshPayload = "{\"type\":\"mesh_store_digest\"}".toByteArray(Charsets.UTF_8)
                RfcommFrameMux.writeFrame(initMux.output, RfcommFrameMux.MESH_CHANNEL_UUID, meshPayload, initMux.seal)
                val recvOnResp = RfcommFrameMux.readFrame(respMux.input, respMux.seal)
                assertNotNull(recvOnResp)
                assertEquals(RfcommFrameMux.MESH_CHANNEL_UUID, recvOnResp!!.channelUuid)
                assertArrayEquals(meshPayload, recvOnResp.payload)

                val ctrlPayload = "{\"type\":\"heartbeat\"}".toByteArray(Charsets.UTF_8)
                val ctrlUuid = UUID.fromString("8c6e4b20-7f1a-4b1e-9d2a-010203040501")
                RfcommFrameMux.writeFrame(respMux.output, ctrlUuid, ctrlPayload, respMux.seal)
                val recvOnInit = RfcommFrameMux.readFrame(initMux.input, initMux.seal)
                assertNotNull(recvOnInit)
                assertEquals(ctrlUuid, recvOnInit!!.channelUuid)
                assertArrayEquals(ctrlPayload, recvOnInit.payload)
            }
            responderSocket?.close()
        }
    }

    @Test
    fun bleRoleBeaconV2EmbedsDynamicL2capPsmAndRotatingBlindTag() {
        val secret = "mesh-shared-secret-key-2026".toByteArray(Charsets.UTF_8)
        val blindTag = BlindTagGenerator.computeBlindTag(secret, epochSeconds = 1_750_000_000L)
        val encoded = BleRoleBeaconAndHandoverManager.encodeServiceDataV2(
            deviceId = "node-abc123",
            deviceName = "Pixel 9 Pro",
            role = TopologyMode.HOST,
            isTablet = false,
            l2capPsm = 133,
            blindTag = blindTag
        )
        assertTrue(encoded.size <= BleRoleBeaconAndHandoverManager.MAX_SERVICE_DATA_V2_BYTES)

        val decoded = BleRoleBeaconAndHandoverManager.decodeServiceData(
            raw = encoded,
            macAddress = "AA:BB:CC:DD:EE:FF",
            fallbackName = "Pixel 9 Pro",
            rssi = -52
        )
        assertNotNull(decoded)
        assertEquals(133, decoded!!.l2capPsm)
        assertEquals(blindTag.joinToString("") { "%02x".format(it) }, decoded.blindTagHex)
        assertEquals("Pixel 9 Pro", decoded.deviceName)
        assertEquals(TopologyMode.HOST, decoded.role)
    }

    @Test
    fun imaAdpcmVoiceCodecCompresses4to1AndCanonicalMeshEnvelopeSignatureVerifies() {
        // Generate 1 second of 8 kHz 16-bit sine PCM (16,000 bytes)
        val sampleCount = 8_000
        val pcm = ByteArray(sampleCount * 2)
        for (i in 0 until sampleCount) {
            val sample = (kotlin.math.sin(2.0 * Math.PI * 440.0 * i / 8_000.0) * 12_000.0).toInt().toShort()
            pcm[i * 2] = (sample.toInt() and 0xFF).toByte()
            pcm[i * 2 + 1] = ((sample.toInt() ushr 8) and 0xFF).toByte()
        }
        val adpcm = ImaAdpcmCodec.encodePcm16Le(pcm)
        assertTrue("Expected ~4:1 compression", adpcm.size in 3_900..4_100)
        val decodedPcm = ImaAdpcmCodec.decodeToPcm16Le(adpcm)
        assertTrue(decodedPcm.size >= pcm.size - 4)
        assertTrue(ImaAdpcmCodec.estimateDurationMs(adpcm.size) in 950..1050)

        // Verify canonical Ed25519 envelope signature + tamper rejection
        val (edPriv, edPub) = Ed25519IdentitySigner.generateKeyPair()
        val signBytes = OfflineMeshCoordinator.canonicalEnvelopeSignBytes(
            envelopeId = "env-99",
            originDeviceId = "node-alpha",
            targetDeviceId = "*",
            createdAtMs = 1_750_000_000_000L,
            ratchetEpoch = 2,
            ratchetMessageIndex = 5,
            isVoicePtt = true,
            isX3dhDirect = false,
            ephemeralX25519PubBase64 = "",
            payloadCiphertextBase64 = "Y2lwaGVy"
        )
        val sig = Ed25519IdentitySigner.sign(edPriv, signBytes)
        assertTrue(Ed25519IdentitySigner.verify(edPub, sig, signBytes))
        val tampered = OfflineMeshCoordinator.canonicalEnvelopeSignBytes(
            envelopeId = "env-99",
            originDeviceId = "node-attacker",
            targetDeviceId = "*",
            createdAtMs = 1_750_000_000_000L,
            ratchetEpoch = 2,
            ratchetMessageIndex = 5,
            isVoicePtt = true,
            isX3dhDirect = false,
            ephemeralX25519PubBase64 = "",
            payloadCiphertextBase64 = "Y2lwaGVy"
        )
        assertFalse(Ed25519IdentitySigner.verify(edPub, sig, tampered))
    }

    // -------------------------------------------------------------------------
    // Phase 3 Audit Remediations: 9B Binary Framing, Realme Payloads, WM Resize, AR HID
    // -------------------------------------------------------------------------

    @Test
    fun remoteScreenBinaryFramePackAndUnpackRoundTripAndRejectsTruncated() {
        val payload = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x67, 0x42, 0xC0.toByte(), 0x1E)
        val ts = 0x12345678L
        val packed = RemoteScreenWebSocketServer.packBinaryFrame(
            frameType = RemoteScreenWebSocketServer.FRAME_TYPE_SPS_PPS,
            payload = payload,
            timestampMs = ts
        )
        assertEquals(RemoteScreenWebSocketServer.BINARY_HEADER_SIZE + payload.size, packed.size)
        val unpacked = RemoteScreenWebSocketServer.unpackBinaryFrame(ByteBuffer.wrap(packed))
        assertNotNull(unpacked)
        assertEquals(RemoteScreenWebSocketServer.FRAME_TYPE_SPS_PPS, unpacked!!.frameType)
        assertEquals(ts, unpacked.timestampMs)
        assertArrayEquals(payload, unpacked.payload)

        // Short header rejected
        assertNull(RemoteScreenWebSocketServer.unpackBinaryFrame(ByteBuffer.wrap(ByteArray(5))))
        // Truncated payload rejected
        assertNull(RemoteScreenWebSocketServer.unpackBinaryFrame(ByteBuffer.wrap(packed.copyOf(packed.size - 2))))
    }

    @Test
    fun realmePhase3ProtocolPayloadsAndWatchdogRepliesMatchSpec() {
        assertArrayEquals(
            byteArrayOf(0xFB.toByte(), 0x05, 0x03),
            RealmeProtocolFraming.buildDynamicBassPayload(3)
        )
        assertArrayEquals(
            byteArrayOf(0x00, 0x01, 0x00),
            RealmeProtocolFraming.buildWatchdogReplyPayload(RealmeProtocolFraming.CMD_REQ_APP_CHECK)
        )
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x00),
            RealmeProtocolFraming.buildWatchdogReplyPayload(RealmeProtocolFraming.CMD_REQ_CAPABILITY)
        )
        assertArrayEquals(
            byteArrayOf(0x00),
            RealmeProtocolFraming.buildWatchdogReplyPayload(RealmeProtocolFraming.CMD_REQ_SPATIAL)
        )
        assertTrue(RealmeProtocolFraming.isFindPhoneTriggerRinging(byteArrayOf(0x05)))
        assertTrue(RealmeProtocolFraming.isFindPhoneTriggerRinging(byteArrayOf(0x01)))
        assertFalse(RealmeProtocolFraming.isFindPhoneTriggerRinging(byteArrayOf(0x00)))
    }

    @Test
    fun pxsWindowManagerResizeClampsMinimumBoundsAndSnapZonesComputeExpectedRects() {
        val state = DesktopWorkspaceState(canvasWidth = 1280f, canvasHeight = 720f, dockHeight = 56f)
        val enlarged = PxsDesktopWindowManager.resizeWindow(state, "win_files", ResizeZone.BOTTOM_RIGHT, 120f, 80f)
        val winEnlarged = enlarged.windows.first { it.id == "win_files" }
        assertEquals(560f, winEnlarged.bounds.width, 0.1f)
        assertEquals(400f, winEnlarged.bounds.height, 0.1f)

        val clamped = PxsDesktopWindowManager.resizeWindow(state, "win_files", ResizeZone.BOTTOM_RIGHT, -900f, -900f)
        val winClamped = clamped.windows.first { it.id == "win_files" }
        assertEquals(240f, winClamped.bounds.width, 0.1f)
        assertEquals(180f, winClamped.bounds.height, 0.1f)

        val leftSnap = PxsDesktopWindowManager.snapBounds(WindowSnapZone.LEFT_HALF, 1280f, 720f, 56f)
        val rightSnap = PxsDesktopWindowManager.snapBounds(WindowSnapZone.RIGHT_HALF, 1280f, 720f, 56f)
        assertNotNull(leftSnap)
        assertNotNull(rightSnap)
        assertEquals(0f, leftSnap!!.left, 0.1f)
        assertEquals(640f, leftSnap.width, 0.1f)
        assertEquals(640f, rightSnap!!.left, 0.1f)
        assertEquals(664f, rightSnap.height, 0.1f)
        assertNull(PxsDesktopWindowManager.snapBounds(WindowSnapZone.NONE, 1280f, 720f, 56f))
    }

    @Test
    fun arGlassesHidImuDecoderParsesVitureXrealAndRejectsNanOrShortPackets() {
        val viturePkt = ByteArray(28)
        ByteBuffer.wrap(viturePkt, 4, 24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(0.1f); putFloat(-0.2f); putFloat(0.3f)
            putFloat(0.0f); putFloat(0.0f); putFloat(1.0f)
        }
        val vSample = ArGlassesImuTracker.decodeHidImuSample(ArGlassesImuTracker.VENDOR_VITURE, viturePkt, viturePkt.size)
        assertNotNull(vSample)
        assertEquals(0.3f, vSample!!.gzRadPerSec, 1e-4f)
        assertEquals(1.0f, vSample.azG, 1e-4f)

        val xrealPkt = ByteArray(32)
        xrealPkt[0] = 0x01
        ByteBuffer.wrap(xrealPkt, 8, 24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(0.5f); putFloat(0.25f); putFloat(-0.5f)
            putFloat(0.02f); putFloat(-0.01f); putFloat(0.99f)
        }
        val xSample = ArGlassesImuTracker.decodeHidImuSample(ArGlassesImuTracker.VENDOR_XREAL, xrealPkt, xrealPkt.size)
        assertNotNull(xSample)
        assertEquals(0.5f, xSample!!.gxRadPerSec, 1e-4f)

        // NaN reading must be rejected
        val nanPkt = viturePkt.copyOf()
        ByteBuffer.wrap(nanPkt, 4, 4).order(ByteOrder.LITTLE_ENDIAN).putFloat(Float.NaN)
        assertNull(ArGlassesImuTracker.decodeHidImuSample(ArGlassesImuTracker.VENDOR_VITURE, nanPkt, nanPkt.size))
        assertNull(ArGlassesImuTracker.decodeHidImuSample(ArGlassesImuTracker.VENDOR_VITURE, ByteArray(16), 16))

        // Verify 4x4 column-major view matrix identity on fresh filter
        val filter = ImuQuaternionFilter()
        val matrix = filter.getTaredOrientation().toColumnMajorViewMatrix()
        assertEquals(16, matrix.size)
        assertEquals(1f, matrix[0], 1e-4f)
        assertEquals(1f, matrix[5], 1e-4f)
        assertEquals(1f, matrix[10], 1e-4f)
        assertEquals(1f, matrix[15], 1e-4f)
    }

    @Test
    fun offlineMeshRouterExportRestorePersistsQueueAndSuppressesDuplicates() {
        val routerA = OfflineMeshRouter()
        val env1 = MeshStoredEnvelope(
            envelopeId = "persist-1",
            originDeviceId = "node-a",
            originDeviceName = "Phone A",
            targetDeviceId = "node-b",
            hopsRemaining = 5,
            createdAtMs = 10_000L,
            ratchetMessageIndex = 0,
            payloadCiphertextBase64 = "Y2lwaGVyMQ=="
        )
        val env2 = env1.copy(
            envelopeId = "persist-2",
            targetDeviceId = "*",
            hopsRemaining = 3,
            createdAtMs = 11_000L,
            ratchetMessageIndex = 1,
            payloadCiphertextBase64 = "Y2lwaGVyMg=="
        )
        assertTrue(routerA.ingestEnvelopeDetailed(env1).accepted)
        assertTrue(routerA.ingestEnvelopeDetailed(env2).accepted)

        val snapshot = routerA.exportStoredEnvelopes(limit = 64)
        assertEquals(2, snapshot.size)

        // Restore into a cold-restarted router instance
        val routerB = OfflineMeshRouter()
        val restoredCount = routerB.restoreStoredEnvelopes(snapshot)
        assertEquals(2, restoredCount)
        assertEquals(setOf("persist-1", "persist-2"), routerB.currentStoreDigestIds())

        // Re-ingesting already-restored envelope must be suppressed as duplicate
        assertFalse(routerB.ingestEnvelopeDetailed(env1).accepted)

        // Expired envelopes (hops <= 0) must be skipped on restore
        val expiredRestored = routerB.restoreStoredEnvelopes(listOf(env1.copy(envelopeId = "expired-3", hopsRemaining = 0)))
        assertEquals(0, expiredRestored)
        assertEquals(2, routerB.storedCount())
    }

    @Test
    fun touchpadGestureRecognizerClassifiesTwoFingerPinchZoomAndRejectsNoise() {
        val recognizer = TouchpadGestureRecognizer()

        // Small jitter (< 6px span delta) rejected
        assertNull(recognizer.classifyPinchZoom(previousSpanPx = 120f, currentSpanPx = 124f))
        // Degenerate/too-close fingers rejected
        assertNull(recognizer.classifyPinchZoom(previousSpanPx = 12f, currentSpanPx = 60f))

        // Pinch out -> zoom in (> 1.0f)
        val zoomIn = recognizer.classifyPinchZoom(previousSpanPx = 100f, currentSpanPx = 120f)
        assertNotNull(zoomIn)
        assertEquals(1.2f, zoomIn!!.scaleFactor, 1e-3f)

        // Pinch in -> zoom out (< 1.0f), clamped to [0.75f, 1.35f]
        val zoomOut = recognizer.classifyPinchZoom(previousSpanPx = 200f, currentSpanPx = 100f)
        assertNotNull(zoomOut)
        assertEquals(0.75f, zoomOut!!.scaleFactor, 1e-3f)
    }

    @Test
    fun offlineMeshCanonicalSigningCoversX3dhDirectAndTargetDevice() {
        val (edPriv, edPub) = Ed25519IdentitySigner.generateKeyPair()
        val signBytesDirect = com.omni.syncbridge.mesh.OfflineMeshCoordinator.canonicalEnvelopeSignBytes(
            envelopeId = "env-x3dh-1",
            originDeviceId = "node-alpha",
            targetDeviceId = "node-beta",
            createdAtMs = 99_000L,
            ratchetEpoch = 2,
            ratchetMessageIndex = 0,
            isVoicePtt = false,
            isX3dhDirect = true,
            ephemeralX25519PubBase64 = "ZXBoZW1lcmFs",
            payloadCiphertextBase64 = "Y2lwaGVy"
        )
        val sig = Ed25519IdentitySigner.sign(edPriv, signBytesDirect)
        assertTrue(Ed25519IdentitySigner.verify(edPub, sig, signBytesDirect))

        // Retargeting envelope to "*" must invalidate signature
        val tamperedTarget = com.omni.syncbridge.mesh.OfflineMeshCoordinator.canonicalEnvelopeSignBytes(
            envelopeId = "env-x3dh-1",
            originDeviceId = "node-alpha",
            targetDeviceId = "*",
            createdAtMs = 99_000L,
            ratchetEpoch = 2,
            ratchetMessageIndex = 0,
            isVoicePtt = false,
            isX3dhDirect = true,
            ephemeralX25519PubBase64 = "ZXBoZW1lcmFs",
            payloadCiphertextBase64 = "Y2lwaGVy"
        )
        assertFalse(Ed25519IdentitySigner.verify(edPub, sig, tamperedTarget))
    }

    @Test
    fun rfcommFrameMuxNegotiatesPfsAcrossDevicesWithDistinctLocalTokens() {
        val phoneAToken = ByteArray(32) { (it + 1).toByte() }
        val tabletBToken = ByteArray(32) { (0xFF - it).toByte() }
        java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            var responderChannel: RfcommSessionChannel? = null
            var responderSocket: java.net.Socket? = null
            val respThread = Thread {
                val accepted = server.accept()
                responderSocket = accepted
                responderChannel = RfcommFrameMux.negotiate(
                    rawInput = accepted.getInputStream(),
                    rawOutput = accepted.getOutputStream(),
                    linkKey = tabletBToken,
                    isInitiator = false
                )
            }
            respThread.start()
            java.net.Socket(java.net.InetAddress.getLoopbackAddress(), server.localPort).use { client ->
                val initiatorChannel = RfcommFrameMux.negotiate(
                    rawInput = client.getInputStream(),
                    rawOutput = client.getOutputStream(),
                    linkKey = phoneAToken,
                    isInitiator = true
                )
                respThread.join(3_000L)

                val initMux = initiatorChannel as RfcommSessionChannel.MultiplexedEncrypted
                val respMux = responderChannel as RfcommSessionChannel.MultiplexedEncrypted

                val outbound = "cross-device-pfs-frame".toByteArray(Charsets.UTF_8)
                RfcommFrameMux.writeFrame(initMux.output, RfcommFrameMux.MESH_CHANNEL_UUID, outbound, initMux.seal)
                val received = RfcommFrameMux.readFrame(respMux.input, respMux.seal)
                assertNotNull(received)
                assertArrayEquals(outbound, received!!.payload)

                val reply = "cross-device-pfs-ack".toByteArray(Charsets.UTF_8)
                RfcommFrameMux.writeFrame(respMux.output, RfcommFrameMux.MESH_CHANNEL_UUID, reply, respMux.seal)
                val receivedReply = RfcommFrameMux.readFrame(initMux.input, initMux.seal)
                assertNotNull(receivedReply)
                assertArrayEquals(reply, receivedReply!!.payload)
            }
            responderSocket?.close()
        }
    }

    @Test
    fun arGlassesViewMatrixUsesInverseRotationTranslationAndAcceptsMetersPerSecSquared() {
        val yaw90 = com.omni.syncbridge.desktop.ImuQuaternion(
            w = kotlin.math.cos(Math.PI / 4.0).toFloat(),
            x = 0f,
            y = 0f,
            z = kotlin.math.sin(Math.PI / 4.0).toFloat()
        )
        val view = yaw90.toColumnMajorViewMatrix(distanceMeters = 1.5f)
        // Column-major view matrix uses q.conjugate() (R^-1) and Z translation -1.5m at index 14
        assertEquals(0f, view[0], 1e-4f)
        assertEquals(-1f, view[1], 1e-4f)
        assertEquals(1f, view[4], 1e-4f)
        assertEquals(0f, view[5], 1e-4f)
        assertEquals(-1.5f, view[14], 1e-4f)
        assertEquals(1f, view[15], 1e-4f)

        // ImuQuaternionFilter must accept standard m/s^2 gravity readings (~9.81) without NaN/instability
        val filter = ImuQuaternionFilter()
        var q = filter.update(0.01f, -0.01f, 0.02f, 0.0f, 0.0f, 9.81f, 0.004f)
        repeat(40) {
            q = filter.update(0f, 0f, 0f, 0.0f, 0.2f, 9.80f, 0.004f)
        }
        assertFalse(q.w.isNaN() || q.x.isNaN() || q.y.isNaN() || q.z.isNaN())
        val norm = kotlin.math.sqrt(q.w * q.w + q.x * q.x + q.y * q.y + q.z * q.z)
        assertEquals(1f, norm, 1e-3f)
    }

    @Test
    fun realmeFindMyPhoneFeatureSwitchFramingRoundTrip() {
        val enableFrame = RealmeProtocolFraming.RealmeFrame(
            cmd = RealmeProtocolFraming.CMD_FEATURE_SWITCH_SET,
            seq = 7,
            payload = byteArrayOf(RealmeProtocolFraming.FEATURE_FIND_PHONE, 0x01)
        )
        val parsedEnable = RealmeProtocolFraming.parseFrame(enableFrame.toBytes())
        assertNotNull(parsedEnable)
        assertEquals(RealmeProtocolFraming.CMD_FEATURE_SWITCH_SET, parsedEnable!!.frame.cmd)
        assertArrayEquals(byteArrayOf(0x26, 0x01), parsedEnable.frame.payload)

        val disableFrame = RealmeProtocolFraming.RealmeFrame(
            cmd = RealmeProtocolFraming.CMD_FEATURE_SWITCH_SET,
            seq = 8,
            payload = byteArrayOf(RealmeProtocolFraming.FEATURE_FIND_PHONE, 0x00)
        )
        val parsedDisable = RealmeProtocolFraming.parseFrame(disableFrame.toBytes())
        assertNotNull(parsedDisable)
        assertArrayEquals(byteArrayOf(0x26, 0x00), parsedDisable!!.frame.payload)
    }

    @Test
    fun thirtyYearX509CertificateUsesRfc5280GeneralizedTimeForPost2050Validity() {
        val kpg = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
        }
        val kp = kpg.generateKeyPair()
        val cert = Asn1DerCertBuilder.buildSelfSignedEcCert("SyncBridge-30YearNode", kp, validityDays = 10950L)
        cert.checkValidity()
        cert.verify(kp.public)
        val durationDays = (cert.notAfter.time - cert.notBefore.time) / 86_400_000L
        assertTrue("Expected ~30-year validity (>= 10950 days), got $durationDays", durationDays >= 10950L)
    }

    @Test
    fun pxsTopBottomSnapZonesPlan11TrackpadCurveAndWebcam35PercentTarget() {
        assertEquals(WindowSnapZone.TOP_HALF, PxsDesktopWindowManager.detectSnapZone(PxsPoint(120f, 10f), 1280f, 720f))
        assertEquals(WindowSnapZone.BOTTOM_HALF, PxsDesktopWindowManager.detectSnapZone(PxsPoint(640f, 708f), 1280f, 720f))
        val topSnap = PxsDesktopWindowManager.snapBounds(WindowSnapZone.TOP_HALF, 1280f, 720f, 56f)
        val bottomSnap = PxsDesktopWindowManager.snapBounds(WindowSnapZone.BOTTOM_HALF, 1280f, 720f, 56f)
        assertNotNull(topSnap)
        assertNotNull(bottomSnap)
        assertEquals(332f, topSnap!!.height, 0.1f)
        assertEquals(332f, bottomSnap!!.top, 0.1f)
        assertEquals(332f, bottomSnap.height, 0.1f)

        // Trackpad curve: 1.0 + min(v / 0.8, 2.5) with sensitivity = 1.0f
        val recognizer = TouchpadGestureRecognizer(sensitivity = 1.0f)
        // rawDx = 8f, rawDy = 0f, dtMs = 10f -> v = 0.8 px/ms -> accelGain = 1.0 + (0.8 / 0.8) = 2.0
        val moved = recognizer.computeAcceleratedDelta(8f, 0f, dtMs = 10f)
        assertEquals(16.0f, moved.x, 1e-3f)

        // SmartWebcamTracker default targetFaceFraction = 0.35f -> for face width 0.175f, converges to zoom = 2.0f
        val webcam = SmartWebcamTracker()
        var transform = webcam.reset()
        repeat(80) {
            transform = webcam.update(SmartWebcamFaceBox(centerX = 0.5f, centerY = 0.5f, widthNorm = 0.175f, heightNorm = 0.175f))
        }
        assertEquals(2.0f, transform.zoom, 0.02f)

        // Realme FEATURE_IN_EAR_DETECTION (0x04) framing round-trip
        val inEarFrame = RealmeProtocolFraming.RealmeFrame(
            cmd = RealmeProtocolFraming.CMD_FEATURE_SWITCH_SET,
            seq = 19,
            payload = byteArrayOf(RealmeProtocolFraming.FEATURE_IN_EAR_DETECTION, 0x01)
        )
        val parsedInEar = RealmeProtocolFraming.parseFrame(inEarFrame.toBytes())
        assertNotNull(parsedInEar)
        assertArrayEquals(byteArrayOf(0x04, 0x01), parsedInEar!!.frame.payload)
    }

    private class StubFactory(
        override val adapterId: String,
        override val brand: AudioAccessoryBrand,
        override val displayLabel: String,
        override val priority: Int,
        private val matcher: (String, String, Set<String>) -> Boolean
    ) : AudioAccessoryAdapterFactory {
        override fun matchesCandidate(name: String, macAddress: String, advertisedUuids: Set<String>): Boolean =
            matcher(name, macAddress, advertisedUuids)

        override fun createInstance(macAddress: String, displayName: String): AudioAccessoryProtocolAdapter {
            return object : AudioAccessoryProtocolAdapter {
                override val adapterId: String = this@StubFactory.adapterId
                override val brand: AudioAccessoryBrand = this@StubFactory.brand
                override val displayLabel: String = this@StubFactory.displayLabel
                override val priority: Int = this@StubFactory.priority
                override val state: StateFlow<AudioAccessoryLiveState> = MutableStateFlow(
                    AudioAccessoryLiveState(macAddress = macAddress, displayName = displayName)
                )
                override fun supports(candidate: BluetoothAudioCandidate): Boolean = true
                override suspend fun connect(device: android.bluetooth.BluetoothDevice, saved: SavedAudioAccessory) = Result.success(Unit)
                override suspend fun disconnect() = Unit
            }
        }
    }
}
