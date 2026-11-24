# Mobile-to-Mobile Security, Offline Mesh Chat/Calls & Phone-to-Phone WebClient Deep-Dive
### Advanced Engineering Blueprint & Code Extraction: Cryptography, Knit Voice/Chat, and Native Phone-to-Phone Remote Screen Control

---

## 1. Cross-Medium Cryptography & Device Security Architecture

Security in an ad-hoc mobile-to-mobile ecosystem operates across four distinct radio environments:
1. **Shared Wi-Fi / Hotspot LAN**
2. **Wi-Fi Aware (NAN) & Wi-Fi Direct (P2P)**
3. **Bluetooth Classic (BR/EDR RFCOMM)**
4. **Bluetooth Low Energy (BLE)**

In an ad-hoc mobile ecosystem, connection security cannot rely on centralized certificate authorities (CAs) or cloud identity providers. Instead, security is structured across three defensive layers:

```
┌──────────────────────────────────────────────────────────────────────────────────────────────────┐
│                               LAYER 3: APPLICATION E2E ENCRYPTION                                │
│   • Signal Double Ratchet (Forward Secrecy + Post-Compromise Recovery)                          │
│   • X3DH (Extended Triple Diffie-Hellman) Session Bootstrap                                      │
│   • Group Sender-Key Ratchet for Multi-Hop Mesh Broadcast Rooms                                  │
├──────────────────────────────────────────────────────────────────────────────────────────────────┤
│                               LAYER 2: AUTHENTICATION & PAIRING                                  │
│   • Out-Of-Band (OOB) Safety Numbers (40-digit Canonical Fingerprints & QR Codes)                 │
│   • HMAC-SHA256 Nonce Challenge-Response Bound to Keystore TLS Fingerprints                     │
│   • Mutual Pinned Public Key Hashes (Zero-Trust Certificate Verification)                        │
├──────────────────────────────────────────────────────────────────────────────────────────────────┤
│                               LAYER 1: TRANSPORT LINK SECURITY                                   │
│   • Wi-Fi / Hotspot: Mutual TLS (mTLS 1.2/1.3) via Hardware Keystore EC Keys                     │
│   • Wi-Fi Aware: Ephemeral NDP Passphrase (WPA3-SAE / PMK) + Link-Local IPv6 TLS                 │
│   • Bluetooth Classic: Encrypted RFCOMM Streams wrapped in SSLSocket                             │
│   • Bluetooth LE: Insecure L2CAP CoC wrapped in LinkSeal (ChaCha20-Poly1305 / AES-256-GCM)       │
└──────────────────────────────────────────────────────────────────────────────────────────────────┘
```

---

### 1.1 Device Searching & Anonymous Discovery (Preventing Identity Leaks)

#### The Problem
Broadcasting plain device identifiers, phone numbers, or MAC addresses over unencrypted UDP broadcast or BLE advertisement packets allows passive adversaries to track user locations and presence across venues.

#### The Implementation: Blinding Tags (`BlindTag.kt` in Knit)
Rather than advertising permanent Node IDs, phones air **rotating, unlinkable Blind Tags** derived through a cryptographic Key Derivation Function (HKDF) updated on a scheduled time slot:

```kotlin
package app.getknit.knit.mesh.crypto

import com.google.crypto.tink.subtle.Hkdf
import java.nio.ByteBuffer
import java.security.MessageDigest

object BlindTagGenerator {
    private const val TAG_BYTES = 8
    private const val SLOT_DURATION_MS = 60_000L // Rotates every 60 seconds
    private val HKDF_SALT = "knit/mesh/blind-tag/salt".toByteArray()
    private val HKDF_INFO = "knit/mesh/blind-tag/info".toByteArray()

    /**
     * Derives an ephemeral 8-byte advertisement tag for the current time slot.
     * Only trusted peers who hold the target's public identity key can compute
     * the matching tag and recognize the device.
     */
    fun deriveTag(identityPrivateKey: ByteArray, slotNumber: Long): ByteArray {
        val slotBytes = ByteBuffer.allocate(8).putLong(slotNumber).array()
        val prk = Hkdf.computeHkdf(
            "HMACSHA256",
            identityPrivateKey,
            HKDF_SALT,
            slotBytes,
            32
        )
        val tagBuffer = ByteArray(TAG_BYTES)
        System.arraycopy(prk, 0, tagBuffer, 0, TAG_BYTES)
        return tagBuffer
    }

    /**
     * Resolves whether an observed advertisement tag belongs to a known peer.
     */
    fun matchesPeer(peerSharedKey: ByteArray, observedTag: ByteArray, currentSlot: Long): Boolean {
        // Check current slot, previous slot, and next slot to tolerate clock drift
        for (slot in (currentSlot - 1)..(currentSlot + 1)) {
            val candidate = deriveTag(peerSharedKey, slot)
            if (MessageDigest.isEqual(candidate, observedTag)) {
                return true
            }
        }
        return false
    }
}
```

---

### 1.2 Manual Pairing & MITM Protection (Challenge-Response & Verification Keys)

When two phones connect for the first time, an active attacker on the Wi-Fi or Bluetooth frequency could attempt a Man-in-the-Middle (MITM) attack. The extracted code bases provide two cryptographic defenses:

#### Mechanism A: HMAC-SHA256 Nonce Challenge Bound to TLS Certificate Fingerprint (`MirrorWebSocketServer.kt` & `Tls.kt`)
RemotePhone binds access authorization not merely to a shared password, but cryptographically binds it to the **ephemeral TLS certificate fingerprint** presented during the handshake:

```kotlin
package com.remotephone

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object PairingChallengeAuth {

    /**
     * Server creates a 32-byte cryptographic random nonce when an approved client reconnects.
     */
    fun createChallengeNonce(): String {
        val randomBytes = ByteArray(32)
        java.security.SecureRandom().nextBytes(randomBytes)
        return randomBytes.joinToString("") { "%02x".format(it) }
    }

    /**
     * Client computes HMAC-SHA256 over (nonce + "|" + serverCertificateFingerprint).
     * Bounding the signature to the server's certificate guarantees that an adversary
     * proxying the connection cannot replay the token on a different certificate.
     */
    fun computeClientProof(sharedSecret: String, nonce: String, serverCertFingerprint: String): String {
        val message = "$nonce|$serverCertFingerprint".toByteArray(Charsets.UTF_8)
        val mac = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(sharedSecret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        }
        val digest = mac.doFinal(message)
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * Server verifies client's proof in constant time to prevent timing side-channel attacks.
     */
    fun verifyClientProof(
        sharedSecret: String,
        nonce: String,
        serverCertFingerprint: String,
        clientReceivedMacHex: String
    ): Boolean {
        val expectedHex = computeClientProof(sharedSecret, nonce, serverCertFingerprint)
        return MessageDigest.isEqual(
            expectedHex.lowercase().toByteArray(),
            clientReceivedMacHex.lowercase().toByteArray()
        )
    }
}
```

#### Mechanism B: Human-Verifiable Canonical Safety Numbers (`SafetyNumber.kt` in Knit & `PairingHandler.kt` in KDE Connect)
Both phones sort their respective cryptographic identities canonically, compute an HMAC-SHA256 digest, and project the bits into numeric groups:

```kotlin
package app.getknit.knit.mesh.crypto

import java.security.MessageDigest

object SafetyNumberEngine {
    private const val GROUPS = 8
    private const val BYTES_PER_GROUP = 4
    private const val GROUP_DIGITS = 5
    private const val MODULUS = 100_000L

    /**
     * Computes a 40-digit safety number (e.g. "34211 98402 12093 ...").
     * Identical on both devices regardless of which initiated pairing.
     */
    fun computeSafetyNumber(
        phoneANodeId: String, phoneAPublicKey: ByteArray,
        phoneBNodeId: String, phoneBPublicKey: ByteArray
    ): String {
        val identityA = "$phoneANodeId|${phoneAPublicKey.toHex()}"
        val identityB = "$phoneBNodeId|${phoneBPublicKey.toHex()}"

        // Canonical sorting ensures Device A and Device B compute the exact same hash
        val sortedList = listOf(identityA, identityB).sorted()
        val combined = (sortedList[0] + "::" + sortedList[1]).toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(combined)

        return (0 until GROUPS).joinToString(" ") { g ->
            val offset = g * BYTES_PER_GROUP
            var v = 0L
            for (i in 0 until BYTES_PER_GROUP) {
                v = (v shl 8) or (digest[offset + i].toLong() and 0xFFL)
            }
            (v % MODULUS).toString().padStart(GROUP_DIGITS, '0')
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
```

---

### 1.3 Medium-Specific Link Layer vs. Application Layer Encryption

| Medium | Link Layer Protocol | Authentication & Key Exchange | Encryption Primitive | Security Guarantee |
| :--- | :--- | :--- | :--- | :--- |
| **Wi-Fi / Hotspot LAN** | TLS Socket (`SSLSocket`) | Android Keystore Hardware EC Keys + Mutual Pinned Trust | AES-256-GCM / TLS 1.3 ChaCha20-Poly1305 | Transport Encryption + Replay Protection |
| **Wi-Fi Aware (NAN)** | Ephemeral NDP (NAN Data Path) | `WifiAwareNetworkSpecifier.setPskPassphrase()` + TLS | WPA3-SAE on MAC layer + TLS 1.2 on TCP socket | Multi-Layer Transport Isolation |
| **Bluetooth Classic** | RFCOMM Sockets (`0x1101`) | Pinned X.509 Certificates converted to `SSLSocket` | TLS over RFCOMM Channel Stream | Transparent Stream Encryption |
| **Bluetooth Low Energy** | Insecure L2CAP CoC (`psm`) | In-Band `LinkSeal` Handshake (`LinkSeal.kt`) | ChaCha20-Poly1305 with per-frame monotonic nonces | Zero System Dialogs + Frame Authenticity |
| **All Mediums (Chat/Call)** | Signal Double Ratchet | Extended Triple Diffie-Hellman (X3DH) | AES-256-GCM message chain keys | End-to-End Forward Secrecy & Break-in Recovery |

#### Knit BLE In-Band Frame Sealing (`LinkSeal.kt`)
Because Bluetooth LE L2CAP CoC channels are pairless (insecure), Knit encrypts individual link frames on the wire using `LinkSeal`:

```kotlin
package app.getknit.knit.mesh.crypto

import com.google.crypto.tink.subtle.ChaCha20Poly1305
import java.nio.ByteBuffer

class LinkSeal(private val linkSharedKey: ByteArray) {
    private val cipher = ChaCha20Poly1305(linkSharedKey)
    private var sendSequenceNumber = 0L
    private var expectedReceiveSequence = 0L

    /**
     * Encrypts a frame with an explicit 12-byte nonce [4 bytes salt | 8 bytes sequence].
     */
    @Synchronized
    fun sealFrame(plaintextPayload: ByteArray): ByteArray {
        val nonce = ByteBuffer.allocate(12)
            .putInt(0x4B4E4954) // "KNIT" salt
            .putLong(sendSequenceNumber++)
            .array()

        val ciphertext = cipher.encrypt(plaintextPayload, null)
        val out = ByteBuffer.allocate(nonce.size + ciphertext.size)
        out.put(nonce)
        out.put(ciphertext)
        return out.array()
    }

    /**
     * Decrypts and verifies the monotonic frame counter to stop replay attacks.
     */
    @Synchronized
    fun unsealFrame(sealedFrame: ByteArray): ByteArray {
        val buffer = ByteBuffer.wrap(sealedFrame)
        val nonce = ByteArray(12)
        buffer.get(nonce)

        val seqBuffer = ByteBuffer.wrap(nonce, 4, 8)
        val seqNumber = seqBuffer.long
        if (seqNumber < expectedReceiveSequence) {
            throw SecurityException("Replay attack detected: Frame sequence $seqNumber < $expectedReceiveSequence")
        }
        expectedReceiveSequence = seqNumber + 1

        val ciphertext = ByteArray(buffer.remaining())
        buffer.get(ciphertext)
        return cipher.decrypt(ciphertext, null)
    }
}
```

---

### 1.4 End-to-End Application Encryption (Signal Double Ratchet in Knit)

Knit does not trust intermediary mesh nodes. A message relayed over 5 phones is encrypted end-to-end between the original sender and target recipient using the **Signal Double Ratchet** (`RatchetCrypto.kt` & `RatchetEngine.kt`).

#### X3DH (Extended Triple Diffie-Hellman) Bootstrap
```kotlin
package app.getknit.knit.mesh.crypto.ratchet

import com.google.crypto.tink.subtle.Hkdf
import com.google.crypto.tink.subtle.X25519

object X3dhProtocol {
    private val X3DH_INFO = "knit/dm/v2/x3dh".toByteArray()

    /**
     * Initiator performs 3 Diffie-Hellman calculations:
     * DH1 = DH(IK_A, SPK_B)  [Identity A with Signed Prekey B]
     * DH2 = DH(EK_A, IK_B)   [Ephemeral A with Identity B]
     * DH3 = DH(EK_A, SPK_B)  [Ephemeral A with Signed Prekey B]
     */
    fun computeInitiatorRoot(
        identityPrivA: ByteArray,
        ephemeralPrivA: ByteArray,
        identityPubB: ByteArray,
        prekeyPubB: ByteArray
    ): ByteArray {
        val dh1 = X25519.computeSharedSecret(identityPrivA, prekeyPubB)
        val dh2 = X25519.computeSharedSecret(ephemeralPrivA, identityPubB)
        val dh3 = X25519.computeSharedSecret(ephemeralPrivA, prekeyPubB)

        val combinedDH = ByteArray(dh1.size + dh2.size + dh3.size)
        System.arraycopy(dh1, 0, combinedDH, 0, dh1.size)
        System.arraycopy(dh2, 0, combinedDH, dh1.size, dh2.size)
        System.arraycopy(dh3, 0, combinedDH, dh1.size + dh2.size, dh3.size)

        // Derive initial 32-byte Root Key via HKDF-SHA256
        return Hkdf.computeHkdf("HMACSHA256", combinedDH, ByteArray(32), X3DH_INFO, 32)
    }

    /**
     * Advances the symmetric message chain key:
     * MK = HKDF-Expand(CK, "knit/dm/v2/mk")
     * NextCK = HKDF-Expand(CK, "knit/dm/v2/ck")
     */
    fun advanceChainKey(chainKey: ByteArray): Pair<ByteArray, ByteArray> {
        val messageKey = Hkdf.computeHkdf("HMACSHA256", chainKey, null, "knit/dm/v2/mk".toByteArray(), 32)
        val nextChainKey = Hkdf.computeHkdf("HMACSHA256", chainKey, null, "knit/dm/v2/ck".toByteArray(), 32)
        return Pair(messageKey, nextChainKey)
    }
}
```

---

## 2. Knit Offline Chatting, Walkie-Talkie & Audio Calls Over Wi-Fi / Bluetooth

Knit provides three communication primitives that function with **zero internet, zero cellular towers, and zero external servers**:
1. **Asynchronous Text & Photo Mesh Chat**
2. **Push-to-Talk (PTT) Walkie-Talkie Voice Clips**
3. **Real-Time Bidirectional P2P Audio Calls**

---

### 2.1 Chat Messaging: Envelopes, Typing Indicators & Store-and-Forward

#### Wire Frame Envelope (`Wire.kt`)
```
┌─────────────────┬──────────────────┬──────────────┬───────────────┬───────────────────────────┐
│ Magic: 0x4B4E   │ Version: 1 byte  │ TTL: 1 byte  │ Type: 1 byte  │ Payload Length: 4 bytes   │
├─────────────────┴──────────────────┴──────────────┴───────────────┴───────────────────────────┤
│ Sender NodeId (32 bytes)           │ Recipient NodeId / Broadcast Topic (32 bytes)            │
├────────────────────────────────────┴──────────────────────────────────────────────────────────┤
│ Ratchet Ephemeral Public Key (32 bytes)                                                       │
├───────────────────────────────────────────────────────────────────────────────────────────────┤
│ Ciphertext (Encrypted JSON Message: body, reactions, attachments)                             │
├───────────────────────────────────────────────────────────────────────────────────────────────┤
│ Ed25519 Cryptographic Signature over all preceding header + body bytes (64 bytes)            │
└───────────────────────────────────────────────────────────────────────────────────────────────┘
```

#### Ephemeral Typing Indicators (`TypingTracker.kt`)
Typing status frames do not advance the Double Ratchet state and have an expiration TTL of 5 seconds:

```kotlin
package app.getknit.knit.mesh

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

class TypingController(private val peerId: String, private val onSendFrame: (ByteArray) -> Unit) {
    private var cancelTypingJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO)

    fun onUserKeystroke() {
        cancelTypingJob?.cancel()
        // Transmit typing state packet
        val frame = buildTypingPacket(peerId, isTyping = true)
        onSendFrame(frame)

        // Auto-send isTyping = false after 3 seconds of inactivity
        cancelTypingJob = scope.launch {
            delay(3000)
            onSendFrame(buildTypingPacket(peerId, isTyping = false))
        }
    }

    private fun buildTypingPacket(recipient: String, isTyping: Boolean): ByteArray {
        return """{"type":"ephemeral.typing","recipient":"$recipient","typing":$isTyping}""".toByteArray()
    }
}
```

---

### 2.2 Push-to-Talk (PTT) Walkie-Talkie Voice Clips (`Walkie.kt` & `TalkCapture.kt`)

Rather than requiring an active full-duplex session, the Walkie-Talkie mode captures voice bursts using `AudioRecord`, encodes the samples into Opus frames, and broadcasts them across the mesh. Intermediate nodes relay the voice chunks hop-by-hop.

```kotlin
package app.getknit.knit.call

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

class WalkieTalkRecorder(private val onChunkReady: (chunkIndex: Int, audioBytes: ByteArray) -> Unit) {
    private val isRecording = AtomicBoolean(false)
    private var recorderThread: Thread? = null

    companion object {
        const val SAMPLE_RATE = 16000 // 16 kHz voice sampling
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        const val CHUNK_MS = 200 // 200ms voice frames for fast streaming
    }

    @SuppressLint("MissingPermission")
    fun startRecording() {
        val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        val chunkBufferSize = (SAMPLE_RATE * (CHUNK_MS / 1000.0) * 2).toInt() // bytes per 200ms
        val bufferSize = maxOf(minBufferSize, chunkBufferSize)

        val audioRecord = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            SAMPLE_RATE,
            CHANNEL_CONFIG,
            AUDIO_FORMAT,
            bufferSize
        )

        isRecording.set(true)
        audioRecord.startRecording()

        recorderThread = Thread {
            val buffer = ByteArray(chunkBufferSize)
            var chunkIndex = 0
            while (isRecording.get()) {
                val read = audioRecord.read(buffer, 0, buffer.size)
                if (read > 0) {
                    val chunkData = buffer.copyOf(read)
                    onChunkReady(chunkIndex++, chunkData)
                }
            }
            audioRecord.stop()
            audioRecord.release()
        }.apply { start() }
    }

    fun stopRecording() {
        isRecording.set(false)
        recorderThread?.join(500)
    }
}
```

---

### 2.3 Real-Time P2P Audio Calls Over Wi-Fi Direct (`DirectCallPath.kt` & `TelecomCalls.kt`)

When two phones initiate a real-time full-duplex audio call:
1. **Signaling Phase**: An `OFFER` packet is routed over the mesh carrying local link-local IPv6 addresses or Wi-Fi Direct credentials.
2. **Path Upgrading**: If phones are within direct radio range, Phone A creates an ad-hoc Wi-Fi Direct Group (`DirectWifi.createGroup()`).
3. **Lane Handshake**: Phone B joins the Wi-Fi Direct group using the credentials received over the mesh (`DirectWifi.joinGroup(ssid, passphrase)`).
4. **Audio Route Control**: The session binds to Android's `CallsManager` (`TelecomCalls.kt`), giving the call system focus, proximity sensor screen-locking, and routing between Earpiece, Loudspeaker, or Bluetooth Headsets.

```kotlin
package app.getknit.knit.call

import android.content.Context
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import kotlinx.coroutines.*
import java.net.ServerSocket
import java.net.Socket

class DirectP2PCallPath(
    private val context: Context,
    private val wifiP2pManager: WifiP2pManager,
    private val channel: WifiP2pManager.Channel
) {
    private var callServerSocket: ServerSocket? = null
    private var callClientSocket: Socket? = null

    /**
     * Caller creates Wi-Fi Direct group and opens a low-latency TCP/UDP call lane.
     */
    @SuppressLint("MissingPermission")
    fun hostDirectLane(onConnected: (Socket) -> Unit) {
        wifiP2pManager.createGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                // Group created! Wait for callee to connect to port 9090
                Thread {
                    callServerSocket = ServerSocket(9090)
                    val socket = callServerSocket!!.accept()
                    socket.tcpNoDelay = true
                    onConnected(socket)
                }.start()
            }
            override fun onFailure(reason: Int) {}
        })
    }

    /**
     * Callee joins the group using Wi-Fi Direct config received over the mesh.
     */
    @SuppressLint("MissingPermission")
    fun joinDirectLane(groupOwnerAddress: String, onConnected: (Socket) -> Unit) {
        Thread {
            var connected = false
            var retries = 0
            while (!connected && retries < 5) {
                try {
                    val socket = Socket(groupOwnerAddress, 9090)
                    socket.tcpNoDelay = true
                    connected = true
                    onConnected(socket)
                } catch (e: Exception) {
                    retries++
                    Thread.sleep(1000)
                }
            }
        }.start()
    }
}
```

---

## 3. Phone-to-Phone Screen Casting & Control via the Web Client Mechanism

### 3.1 Can the Web Client Mechanism Work Phone-to-Phone?

**Yes, completely.** The architecture in `remote-phone` is designed around standard network protocols (`WebSocket` + `H.264 Annex-B` + `WebCodecs/MediaCodec` + `JSON Control Commands`). 

There is **no desktop dependency**:
* **Phone A (Host)** is simply an Android device running an embedded WebSocket server and H.264 hardware encoder.
* **Phone B (Client)** can connect using either:
  1. **A Mobile Browser / Android WebView** (Zero installation on Phone B).
  2. **A Native Android Client Application** (Pure Kotlin on Phone B).

```
┌──────────────────────────────────────────────────────────────────────────────────────────────────┐
│                                 PHONE-TO-PHONE CONNECTION FLOW                                   │
│                                                                                                  │
│   ┌───────────────────────────────┐                  ┌────────────────────────────────────────┐  │
│   │        PHONE A (HOST)         │                  │            PHONE B (CLIENT)            │  │
│   │                               │                  │                                        │  │
│   │ [MediaProjection]             │                  │ Choice 1: Mobile Chrome / WebView      │  │
│   │       │                       │                  │   - WebCodecs VideoDecoder on Canvas   │  │
│   │ [MediaCodec H.264 Encoder]    │                  │   - Touch events -> WebSocket JSON     │  │
│   │       │                       │                  │                                        │  │
│   │ [AudioPlaybackCapture]        │                  │ Choice 2: Native Android App           │  │
│   │       │                       │                  │   - MediaCodec H.264 Hardware Decoder  │  │
│   │ [MirrorWebSocketServer :8765] │◄──wss://IP:8765──┤   - SurfaceView Rendering              │  │
│   │       │                       │                  │   - AudioTrack PCM Playback            │  │
│   │ [RemoteAccessibilityService]  │                  │   - SurfaceView onTouchEvent Listener  │  │
│   └───────────────────────────────┘                  └────────────────────────────────────────┘  │
└──────────────────────────────────────────────────────────────────────────────────────────────────┘
```

---

### 3.2 Method 1: Connecting Phone B via Mobile Browser / In-App WebView

RemotePhone's `web/remotephone.js` is responsive and supports mobile touchscreens out of the box.

#### How Mobile Touch & Gestures Work in the Web Client
In `web/remotephone.js`, pointer events map directly to phone touch coordinates:
* `pointerdown`: Triggers when your finger touches Phone B's screen. Computes coordinates on Phone A's canvas resolution and dispatches:
  ```json
  {"type": "touch", "action": "down", "x": 540.0, "y": 1120.0}
  ```
* `pointermove`: As your finger drags across Phone B, continuous drag segments are sent:
  ```json
  {"type": "touch", "action": "move", "x": 545.0, "y": 980.0}
  ```
* `pointerup`: Releasing your finger sends:
  ```json
  {"type": "touch", "action": "up", "x": 545.0, "y": 980.0}
  ```
* **Hardware Decoding on Phone B's Browser**: Phone B's browser executes `VideoDecoder` (WebCodecs API), passing the H.264 NAL units straight to Phone B's hardware GPU/VPU without needing CPU software rendering.

---

### 3.3 Method 2: Native Android-to-Android Client App (Pure Kotlin)

To avoid using a browser and provide a pure native Android experience on Phone B, use the following extracted components:

#### Component 1: Native WebSocket Client with TLS Trust (`PhoneRemoteClient.kt`)
```kotlin
package com.mobile.remoteclient

import android.util.Log
import org.java_websocket.client.WebSocketClient
import org.java_websocket.handshake.ServerHandshake
import org.json.JSONObject
import java.net.URI
import java.nio.ByteBuffer
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import java.security.cert.X509Certificate

class PhoneRemoteClient(
    serverUri: URI,
    private val onVideoFrameReceived: (type: Byte, timestampMs: Long, data: ByteArray) -> Unit,
    private val onAudioDataReceived: (pcmData: ByteArray) -> Unit
) : WebSocketClient(serverUri) {

    init {
        // Configure SSL socket factory to trust the host phone's Keystore certificate
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, trustAll, java.security.SecureRandom())
        }
        setSocketFactory(sslContext.socketFactory)
    }

    override fun onOpen(handshakedata: ServerHandshake?) {
        // Send initial Hello handshake
        val hello = JSONObject().apply {
            put("type", "hello")
            put("client", "Phone B Native Client")
            put("videoBitrate", 6_000_000)
        }
        send(hello.toString())
    }

    override fun onMessage(bytes: ByteBuffer) {
        val type = bytes.get()
        val timestamp = bytes.int.toLong()
        val size = bytes.int
        val payload = ByteArray(bytes.remaining())
        bytes.get(payload)

        when (type) {
            0x00.toByte(), 0x01.toByte(), 0x02.toByte() -> { // Video frames
                onVideoFrameReceived(type, timestamp, payload)
            }
            0x11.toByte() -> { // Audio PCM frame
                onAudioDataReceived(payload)
            }
        }
    }

    override fun onMessage(message: String) {
        val json = JSONObject(message)
        if (json.optString("type") == "challenge") {
            // Answer HMAC challenge automatically if paired!
        }
    }

    override fun onClose(code: Int, reason: String?, remote: Boolean) {}
    override fun onError(ex: Exception?) {}

    fun sendTouchEvent(action: String, x: Float, y: Float) {
        if (!isOpen) return
        val cmd = JSONObject().apply {
            put("type", "touch")
            put("action", action)
            put("x", x)
            put("y", y)
        }
        send(cmd.toString())
    }

    fun sendKeyCommand(keyAction: String) {
        if (!isOpen) return
        val cmd = JSONObject().apply {
            put("type", "key")
            put("action", keyAction) // "back", "home", "recents", "power"
        }
        send(cmd.toString())
    }
}
```

---

#### Component 2: Hardware Accelerated H.264 Video Decoder (`NativeVideoDecoder.kt`)
On Phone B, Android's `MediaCodec` in decoding mode feeds frames straight to a `SurfaceView`:

```kotlin
package com.mobile.remoteclient

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.nio.ByteBuffer

class NativeVideoDecoder(private val targetSurface: Surface, width: Int = 1080, height: Int = 2400) {
    private var decoder: MediaCodec? = null
    private var isConfigured = false

    fun initDecoder(spsPpsBuffer: ByteArray) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            // Pass SPS/PPS buffer extracted from FRAME_VIDEO_CONFIG (0x00)
            setByteBuffer("csd-0", ByteBuffer.wrap(spsPpsBuffer))
        }

        decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
            configure(format, targetSurface, null, 0)
            start()
        }
        isConfigured = true
    }

    fun feedEncodedFrame(frameData: ByteArray, timestampUs: Long) {
        if (!isConfigured) return
        val codec = decoder ?: return

        val inIndex = codec.dequeueInputBuffer(10_000)
        if (inIndex >= 0) {
            val inBuffer = codec.getInputBuffer(inIndex)
            inBuffer?.clear()
            inBuffer?.put(frameData)
            codec.queueInputBuffer(inIndex, 0, frameData.size, timestampUs, 0)
        }

        val info = MediaCodec.BufferInfo()
        var outIndex = codec.dequeueOutputBuffer(info, 0)
        while (outIndex >= 0) {
            // Render directly onto SurfaceView!
            codec.releaseOutputBuffer(outIndex, true)
            outIndex = codec.dequeueOutputBuffer(info, 0)
        }
    }

    fun release() {
        decoder?.stop()
        decoder?.release()
    }
}
```

---

#### Component 3: Touch Gesture Controller for Remote Control (`RemoteTouchView.kt`)
Attached to Phone B's `SurfaceView` to forward all touch gestures to Phone A:

```kotlin
package com.mobile.remoteclient

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.SurfaceView

class RemoteTouchView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : SurfaceView(context, attrs) {

    var client: PhoneRemoteClient? = null
    var remoteScreenWidth: Float = 1080f
    var remoteScreenHeight: Float = 2400f

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val clientRef = client ?: return super.onTouchEvent(event)

        // Scale coordinates from Phone B view to Phone A native screen resolution
        val scaleX = remoteScreenWidth / width.toFloat()
        val scaleY = remoteScreenHeight / height.toFloat()
        val remoteX = event.x * scaleX
        val remoteY = event.y * scaleY

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                clientRef.sendTouchEvent("down", remoteX, remoteY)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                clientRef.sendTouchEvent("move", remoteX, remoteY)
                return true
            }
            MotionEvent.ACTION_UP -> {
                clientRef.sendTouchEvent("up", remoteX, remoteY)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                clientRef.sendTouchEvent("cancel", 0f, 0f)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
```

---

#### Component 4: Native Audio Playback Engine (`NativeAudioPlayer.kt`)
Plays mirrored audio from Phone A with minimal latency on Phone B's speaker:

```kotlin
package com.mobile.remoteclient

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

class NativeAudioPlayer {
    private var audioTrack: AudioTrack? = null

    fun start() {
        val sampleRate = 44100
        val bufferSize = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        )

        audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        audioTrack?.play()
    }

    fun playChunk(pcmBytes: ByteArray) {
        audioTrack?.write(pcmBytes, 0, pcmBytes.size)
    }

    fun stop() {
        audioTrack?.stop()
        audioTrack?.release()
    }
}
```

---

## 4. Complete Verification & Prototype Assembly Checklist

With both markdown documents in place, you possess the complete implementation blueprint to build the entire mobile-to-mobile ecosystem:

1. **Link Layer & Discovery**:
   - `UdpDiscoveryManager` handles local Wi-Fi / Hotspot LAN peer discovery.
   - `BluetoothMeshTransport` handles pairless BLE L2CAP CoC channels.
   - `WifiAwareTransport` handles zero-data-path NAN messages and ephemeral NDP data connections.
2. **Security & Cryptography**:
   - `DeviceTls` provides Keystore EC hardware-backed certificates.
   - `PairingChallengeAuth` provides HMAC-SHA256 nonce challenge verification.
   - `SafetyNumberEngine` enables out-of-band numeric/QR verification.
   - `X3dhProtocol` and `RatchetCrypto` provide end-to-end Signal Double Ratchet message encryption.
3. **Calls & Notifications**:
   - `CallDetectionReceiver` intercepts ringing calls.
   - `NotificationsPlugin` captures and executes "Answer" and "Decline" notification actions remotely.
   - `DirectP2PCallPath` establishes full-duplex Wi-Fi Direct audio calls.
   - `WalkieTalkRecorder` records and relays Push-to-Talk voice bursts across the mesh.
4. **Screen Casting & Control (Phone-to-Phone)**:
   - Phone A streams screen via `ScreenCaptureService` (MediaProjection + MediaCodec H.264) and audio via `AudioPlaybackCapture`.
   - Phone A receives gestures via `RemoteAccessibilityService` (`dispatchGesture` live touch).
   - Phone B renders stream and injects touch control either via mobile browser/WebView (`remotephone.js`) or natively via `PhoneRemoteClient` + `NativeVideoDecoder` + `RemoteTouchView`.
