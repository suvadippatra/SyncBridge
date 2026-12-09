package com.omni.syncbridge

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RemoteFileAndStreamServerTest {

    private lateinit var context: Context
    private lateinit var tempRoot: File
    private lateinit var server: RemoteFileAndStreamServer
    private var elevationTriggeredCount = 0

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempRoot = File(context.cacheDir, "syncbridge_http_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        elevationTriggeredCount = 0
        server = RemoteFileAndStreamServer(
            context = context,
            port = 0, // ephemeral free port for parallel-safe testing
            storageRootProvider = { tempRoot },
            onRequestHighBandwidthElevation = { elevationTriggeredCount++ }
        )
        assertTrue(server.startServer("127.0.0.1"))
    }

    @After
    fun tearDown() {
        server.destroy()
        tempRoot.deleteRecursively()
    }

    @Test
    fun `list endpoint returns files folders and storage metrics`() = runBlocking {
        File(tempRoot, "Movies").mkdirs()
        val movieFile = File(tempRoot, "sample_movie.mp4").apply {
            writeBytes(ByteArray(2048) { (it % 251).toByte() })
        }

        val port = server.getListeningPort()
        val result = server.fetchRemoteDirectory("127.0.0.1", port, "")
        assertTrue(result.isSuccess)

        val listing = result.getOrThrow()
        assertEquals("", listing.currentPath)
        assertNull(listing.parentPath)
        assertTrue(listing.freeSpaceBytes > 0L)
        assertEquals(2, listing.entries.size)

        val folderEntry = listing.entries.first { it.isDirectory }
        assertEquals("Movies", folderEntry.name)

        val fileEntry = listing.entries.first { !it.isDirectory }
        assertEquals(movieFile.name, fileEntry.name)
        assertEquals(2048L, fileEntry.sizeBytes)
        assertEquals("video/mp4", fileEntry.mimeType)
    }

    @Test
    fun `upload and download round-trip preserves exact binary payload`() = runBlocking {
        val port = server.getListeningPort()
        val sourcePayload = ByteArray(12_345) { ((it * 31 + 7) and 0xFF).toByte() }
        val localSource = File(context.cacheDir, "upload_source.bin").apply {
            writeBytes(sourcePayload)
        }
        val downloadDest = File(context.cacheDir, "downloaded_copy.bin")

        try {
            val uploadRes = server.uploadFile(
                peerHost = "127.0.0.1",
                peerPort = port,
                remoteTargetDir = "Uploads",
                localFile = localSource
            )
            assertTrue(uploadRes.isSuccess)
            assertEquals(12_345L, uploadRes.getOrThrow().bytesWritten)

            val uploadedOnServer = File(tempRoot, "Uploads/upload_source.bin")
            assertTrue(uploadedOnServer.exists())
            assertArrayEquals(sourcePayload, uploadedOnServer.readBytes())

            val downloadRes = server.downloadFile(
                peerHost = "127.0.0.1",
                peerPort = port,
                remotePath = "Uploads/upload_source.bin",
                destinationFile = downloadDest
            )
            assertTrue(downloadRes.isSuccess)
            assertArrayEquals(sourcePayload, downloadDest.readBytes())
        } finally {
            localSource.delete()
            downloadDest.delete()
        }
    }

    @Test
    fun `stream endpoint serves HTTP 206 Partial Content for Range bytes requests`() {
        val totalSize = 10_000
        val expectedBytes = ByteArray(totalSize) { (it % 199).toByte() }
        File(tempRoot, "cinema.mp4").writeBytes(expectedBytes)

        val port = server.getListeningPort()
        val streamUrl = server.buildStreamUrl("127.0.0.1", port, "cinema.mp4")

        val startOffset = 2500
        val endOffset = 4999
        val expectedSliceLen = endOffset - startOffset + 1

        val conn = (URL(streamUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Range", "bytes=$startOffset-$endOffset")
        }

        try {
            assertEquals(HttpURLConnection.HTTP_PARTIAL, conn.responseCode)
            assertEquals("bytes", conn.getHeaderField("Accept-Ranges"))
            assertEquals(
                "bytes $startOffset-$endOffset/$totalSize",
                conn.getHeaderField("Content-Range")
            )
            val slice = conn.inputStream.use { it.readBytes() }
            assertEquals(expectedSliceLen, slice.size)
            assertArrayEquals(
                expectedBytes.copyOfRange(startOffset, endOffset + 1),
                slice
            )
        } finally {
            conn.disconnect()
        }
    }

    @Test
    fun `proxy-uri endpoint serves HTTP 206 Partial Content via ContentResolver openAssetFileDescriptor`() {
        val totalSize = 8_192
        val expectedBytes = ByteArray(totalSize) { ((it * 13 + 3) and 0xFF).toByte() }
        val pickedFile = File(context.cacheDir, "picked_local_video_${System.nanoTime()}.mp4").apply {
            writeBytes(expectedBytes)
        }

        val port = server.getListeningPort()
        val pickedUri = Uri.fromFile(pickedFile)
        val proxyUrl = server.buildProxyUriStreamUrl("127.0.0.1", port, pickedUri)

        val startOffset = 1024
        val endOffset = 3071
        val expectedSliceLen = endOffset - startOffset + 1

        val conn = (URL(proxyUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Range", "bytes=$startOffset-$endOffset")
        }

        try {
            assertEquals(HttpURLConnection.HTTP_PARTIAL, conn.responseCode)
            assertEquals("bytes", conn.getHeaderField("Accept-Ranges"))
            assertEquals(
                "bytes $startOffset-$endOffset/$totalSize",
                conn.getHeaderField("Content-Range")
            )
            val slice = conn.inputStream.use { it.readBytes() }
            assertEquals(expectedSliceLen, slice.size)
            assertArrayEquals(
                expectedBytes.copyOfRange(startOffset, endOffset + 1),
                slice
            )
        } finally {
            conn.disconnect()
            pickedFile.delete()
        }
    }

    @Test
    fun `opening FileExplorer when only Bluetooth is connected stays on Bluetooth until heavy transfer elevates`() {
        val btOnlyPeer = PeerDeviceState(
            deviceId = "node-tablet",
            deviceName = "Bagged Tablet",
            batteryPct = 88,
            tempCelsius = 31.0f,
            isCharging = false,
            isBackpackMode = true,
            activeTransport = TransportType.BLUETOOTH_RFCOMM,
            ipAddress = null
        )
        val health = TransportHealthState(
            isStarted = true,
            bluetoothConnectedCount = 1,
            tcpConnectedCount = 0
        )

        server.onFileExplorerOpened(listOf(btOnlyPeer), health)

        // Lightweight directory browsing over Bluetooth must NOT force Wi-Fi elevation
        assertEquals(0, elevationTriggeredCount)
        assertFalse(server.state.value.isTransportElevating)
        assertTrue(server.state.value.isBluetoothFallbackActive)
        assertNull(server.state.value.selectedPeerHost)

        // Heavy file transfer / streaming explicitly triggers Wi-Fi elevation
        server.switchSlowBtTransferToWifi()
        assertEquals(1, elevationTriggeredCount)
        assertTrue(server.state.value.isTransportElevating)
    }

    @Test
    fun `offline FileExplorer never falls back to 127_0_0_1 and returns PeerOfflineException`() = runBlocking {
        server.onFileExplorerOpened(emptyList(), TransportHealthState())

        assertNull(server.state.value.selectedPeerHost)
        assertFalse(server.state.value.isTransportElevating)
        assertTrue(server.state.value.entries.isEmpty())
        assertEquals(
            PeerOfflineException.DEFAULT_MESSAGE,
            server.state.value.statusNote
        )

        val endpointResult = server.requireConnectedPeerEndpoint(emptyList())
        assertTrue(endpointResult.isFailure)
        assertTrue(endpointResult.exceptionOrNull() is PeerOfflineException)

        val browseResult = server.fetchRemoteDirectory(peerHost = null, peerPort = server.getListeningPort())
        assertTrue(browseResult.isFailure)
        assertTrue(browseResult.exceptionOrNull() is PeerOfflineException)
        assertEquals(
            PeerOfflineException.DEFAULT_MESSAGE,
            server.state.value.statusNote
        )
    }

    @Test
    fun `bluetooth directory listing and small file transfer handle 5MB limit accurately`() {
        val smallFile = File(tempRoot, "small_doc.txt").apply {
            writeBytes(ByteArray(1024) { 0x41 })
        }
        val oversizedFile = File(tempRoot, "large_movie.bin").apply {
            writeBytes(ByteArray((RemoteFileAndStreamServer.MAX_BT_SMALL_FILE_BYTES + 128L).toInt()))
        }

        val listing = server.buildLocalDirectoryListing("")
        assertEquals(2, listing.entries.size)
        server.onBtDirectoryListingReceived(listing)
        assertTrue(server.state.value.isBluetoothFallbackActive)
        assertEquals(2, server.state.value.entries.size)

        val sentPackets = mutableListOf<ControlPacket.BtSmallFileTransferPacket>()
        val smallRes = server.sendSmallFileOverBluetooth(smallFile, "Uploads") { pkt ->
            if (pkt is ControlPacket.BtSmallFileTransferPacket) sentPackets.add(pkt)
            true
        }
        assertTrue(smallRes.isSuccess)
        assertEquals(1, sentPackets.size)
        assertEquals("small_doc.txt", sentPackets.first().fileName)

        val bigRes = server.sendSmallFileOverBluetooth(oversizedFile, "Uploads") { true }
        assertTrue(bigRes.isFailure)
    }

    @Test
    fun `bluetooth file transfer across two devices with distinct session tokens preserves exact bytes`(): Unit = runBlocking {
        val originalBytes = ByteArray(72_500) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
        val sourceFile = File(tempRoot, "cross_device_photo.jpg").apply {
            writeBytes(originalBytes)
        }
        val senderServer = RemoteFileAndStreamServer(
            context = context,
            storageRootProvider = { tempRoot },
            sessionTokenProvider = { "device-A-local-token" }
        )
        val receiverServer = RemoteFileAndStreamServer(
            context = context,
            storageRootProvider = { tempRoot },
            sessionTokenProvider = { "device-B-completely-different-token" }
        )
        try {
            val captured = mutableListOf<ControlPacket.BtSmallFileTransferPacket>()
            val sendRes = senderServer.sendSmallFileOverBluetooth(sourceFile, "") { pkt ->
                if (pkt is ControlPacket.BtSmallFileTransferPacket) captured.add(pkt)
                true
            }
            assertTrue(sendRes.isSuccess)
            assertTrue(captured.size >= 3)

            captured.forEach { chunk ->
                receiverServer.handleIncomingBtSmallFilePacket(chunk) { true }
            }
            // Wait briefly for receiver's IO coroutine to flush the file
            var savedPath: String? = null
            repeat(30) {
                savedPath = receiverServer.state.value.lastDownloadedFilePath
                if (savedPath != null) return@repeat
                kotlinx.coroutines.delay(50L)
            }
            assertTrue("Expected receiver to save file", !savedPath.isNullOrBlank())
            val savedFile = File(savedPath!!)
            assertTrue(savedFile.exists())
            assertArrayEquals(originalBytes, savedFile.readBytes())
            savedFile.delete()
        } finally {
            senderServer.destroy()
            receiverServer.destroy()
        }
    }

    @Test
    fun `thumbnail endpoint builds cached webp preview for images and rejects text files`() {
        val sampleImg = File(tempRoot, "preview.png")
        val bmp = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
        sampleImg.outputStream().use { out ->
            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        }
        bmp.recycle()
        File(tempRoot, "notes.txt").writeText("hello")

        val port = server.getListeningPort()
        val thumbUrl = server.buildThumbnailUrl("127.0.0.1", port, "preview.png")
        val imgConn = (URL(thumbUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
        }
        try {
            assertEquals(HttpURLConnection.HTTP_OK, imgConn.responseCode)
            assertEquals("image/webp", imgConn.contentType?.substringBefore(';'))
            val bytes = imgConn.inputStream.use { it.readBytes() }
            assertTrue(bytes.isNotEmpty())
        } finally {
            imgConn.disconnect()
        }

        val txtThumbUrl = server.buildThumbnailUrl("127.0.0.1", port, "notes.txt")
        val txtConn = (URL(txtThumbUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
        }
        try {
            assertEquals(HttpURLConnection.HTTP_BAD_REQUEST, txtConn.responseCode)
        } finally {
            txtConn.disconnect()
        }
    }
}
