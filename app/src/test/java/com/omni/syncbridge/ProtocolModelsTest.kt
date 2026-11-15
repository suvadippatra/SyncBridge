package com.omni.syncbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolModelsTest {

    @Test
    fun `clock ping pong calculates ntp offset and rtt accurately`() {
        val ping = ControlPacket.ClockPingPong(t1 = 1000L, t2 = 1050L, t3 = 1060L, t4 = 1020L)
        // offset = ((1050 - 1000) + (1060 - 1020)) / 2 = (50 + 40) / 2 = 45
        assertEquals(45L, ping.clockOffsetMs)
        // rtt = (1020 - 1000) - (1060 - 1050) = 20 - 10 = 10
        assertEquals(10L, ping.roundTripDelayMs)
    }

    @Test
    fun `max connected peers constant and bt signal percent calculation`() {
        assertEquals(2, MAX_CONNECTED_PEERS)
        // RSSI = -30 dBm (strong): (-30 + 95) * 100 / 65 = 6500 / 65 = 100%
        assertEquals(100, computeBtSignalPercent(-30))
        // RSSI = -95 dBm (edge): (-95 + 95) * 100 / 65 = 0%
        assertEquals(0, computeBtSignalPercent(-95))
        // RSSI = -65 dBm (mid): (-65 + 95) * 100 / 65 = 3000 / 65 = 46%
        assertTrue(computeBtSignalPercent(-65) in 45..47)
    }

    @Test
    fun `all control packets round trip through PacketCodec`() {
        val sampleState = PeerDeviceState(
            deviceId = "node-alpha",
            deviceName = "Pixel 9 Pro",
            batteryPct = 86,
            tempCelsius = 31.4f,
            isCharging = false,
            isBackpackMode = true,
            activeTransport = TransportType.WIFI_DIRECT,
            connectedHeadsetName = "WH-1000XM5",
            isMultipointEnabled = true,
            isTablet = true,
            isAudioPlaying = true,
            hasSimCard = true,
            cellularSignalBars = 4,
            wifiSignalPercent = 88,
            btSignalPercent = 92,
            isDefaultPeer = true,
            isSavedPeer = true,
            customAliasName = "Main Phone"
        )

        val packets = listOf(
            ControlPacket.ClockPingPong(100L, 110L, 112L, 120L),
            ControlPacket.ModeToggleCommand(
                targetDeviceId = "node-alpha",
                enableBackpackMode = true,
                moduleToggles = mapOf(BridgeModuleKeys.AUDIO_RELAY to true)
            ),
            ControlPacket.MediaSyncCommand(
                action = MediaSyncAction.PLAY,
                executeAtSyncedTimeMs = 99999L,
                mediaPositionMs = 1500L,
                masterDelayMs = 80L,
                perDeviceOffsetMs = mapOf("node-alpha" to -5L)
            ),
            ControlPacket.CallEventPacket(
                state = CallSyncState.RINGING,
                phoneNumber = "+15551234",
                contactName = "Alex",
                cnapName = "ALEX",
                truecallerName = "Alex Verified",
                isSpam = false
            ),
            ControlPacket.CallActionCommand(
                cmd = CallActionType.ANSWER,
                dialNumber = null,
                audioRoute = AudioRouteTarget.BRIDGE_AUDIO_RELAY
            ),
            ControlPacket.SmsSyncPacket(
                threads = listOf(
                    SmsThreadSummary(
                        threadId = 1L,
                        address = "12345",
                        contactName = "Bank",
                        snippet = "OTP 998877",
                        lastTimestampMs = 5000L,
                        unreadCount = 1
                    )
                ),
                incomingOtp = OtpMessagePayload("998877", "Bank", "Your OTP is 998877", 5000L)
            ),
            ControlPacket.HotspotWakeCommand(
                enableHotspot = true,
                preferredBand = HotspotBand.BAND_2_4GHZ,
                preferredSsid = "SyncBridgeAP",
                targetIp = "192.168.43.1"
            ),
            ControlPacket.BtFileListPacket(
                requestPath = "Movies",
                listing = RemoteDirectoryListing(
                    currentPath = "Movies",
                    parentPath = "",
                    freeSpaceBytes = 1024L * 1024L,
                    totalSpaceBytes = 4096L * 1024L,
                    entries = listOf(
                        RemoteFileEntry(
                            name = "note.txt",
                            path = "Movies/note.txt",
                            isDirectory = false,
                            sizeBytes = 512L,
                            lastModified = 123456L,
                            mimeType = "text/plain"
                        )
                    )
                )
            ),
            ControlPacket.BtSmallFileTransferPacket(
                transferId = "bt-1",
                fileName = "note.txt",
                remotePath = "Movies",
                mimeType = "text/plain",
                totalSizeBytes = 12L,
                chunkIndex = 0,
                totalChunks = 1,
                base64Chunk = "SGVsbG8=",
                isDownloadRequest = false
            ),
            ControlPacket.HeartbeatPacket(state = sampleState, sentAtEpochMs = 5500L),
            ControlPacket.QrPairingPayload(
                deviceId = "node-alpha",
                deviceName = "Pixel 9 Pro",
                topologyMode = TopologyMode.HOST,
                btMac = "00:11:22:33:44:55",
                ipAddress = "192.168.43.1",
                port = 45455,
                sessionPin = "7492",
                hasSimCard = true
            ),
            ControlPacket.HotspotPasswordRequestPacket(requesterDeviceId = "node-beta"),
            ControlPacket.HotspotPasswordResponsePacket(
                allowed = true,
                ssid = "SyncBridgeAP",
                passphrase = "SecretPassword123"
            ),
            ControlPacket.StudioGroupInvitePacket(
                groupId = "studio-1",
                hostDeviceId = "node-alpha",
                hostName = "Pixel 9 Pro",
                mediaType = StudioStreamType.SYSTEM_AUDIO,
                title = "Live Band Audio"
            ),
            ControlPacket.StudioGroupJoinResponsePacket(
                groupId = "studio-1",
                peerDeviceId = "node-beta",
                accepted = true
            ),
            ControlPacket.MirroredNotificationPacket(
                notifKey = "0|com.whatsapp|101|null|10042",
                packageName = "com.whatsapp",
                appName = "WhatsApp",
                title = "John",
                text = "Hey, are you free?",
                timestamp = 6000L,
                canReply = true,
                isRemoved = false
            ),
            ControlPacket.NotificationActionCommand(
                notifKey = "0|com.whatsapp|101|null|10042",
                dismiss = false,
                replyText = "Yes, calling now"
            ),
            ControlPacket.DeltaSyncRequestPacket(
                scope = DataSyncScope.SMS_THREADS,
                sinceTimestampMs = 4000L,
                pageOffset = 0,
                pageSize = 30
            )
        )

        packets.forEach { packet ->
            val encoded = PacketCodec.encodePacket(packet)
            val decoded = PacketCodec.decodePacket(encoded)
            assertEquals(packet, decoded)
        }

        val encodedState = PacketCodec.encodeDeviceState(sampleState)
        assertEquals(sampleState, PacketCodec.decodeDeviceState(encodedState))
    }
}
