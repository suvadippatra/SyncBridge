# Mobile-to-Mobile Remote Connection, Screen Casting, Notification/Call Sync & Mesh Ecosystem
### Comprehensive Engineering Blueprint & Code Extraction from KDE Connect, Remote-Phone, and Knit

---

## 1. Executive Summary & Architecture Overview

This blueprint extracts and synthesizes the exact working logic, network protocols, Android system APIs, and code implementations from four production codebases:
1. **`kdeconnect-android` & `kdeconnect-kde`**: Multi-device communication daemon, secure device discovery (LAN UDP / Bluetooth RFCOMM), mutual TLS certificate exchange, phone state / telephony broadcast interception, remote notification synchronization with action forwarding (inline reply & dismiss), fast clipboard/text/URL syncing, and TCP socket payload file transfer.
2. **`remote-phone`**: Native resolution screen and internal audio mirroring over WiFi without ADB or root, low-latency H.264 hardware encoding via `MediaCodec`, full bidirectional screen control via Android's `AccessibilityService` (`dispatchGesture`), and browser-native WebCodecs/Web Audio client interface.
3. **`knit`**: Infrastructure-free, zero-internet, zero-server mesh communication running simultaneously over **Wi-Fi Aware (NAN)** and **Bluetooth LE (BLE)**, featuring pairwise store-and-forward delay-tolerant synchronization, Ed25519/X25519 end-to-end encryption, and Android Telecom (`CallsManager`) integration for audio calls.

```
┌──────────────────────────────────────────────────────────────────────────────────────────────────┐
│                                   SHARED CONNECTIVITY MEDIUMS                                    │
│   • Same Wi-Fi / Hotspot LAN (UDP Broadcast + TLS TCP)                                          │
│   • Wi-Fi Aware / NAN (Discovery Session Cues + Ephemeral NDP Sockets)                           │
│   • Bluetooth Classic (RFCOMM UUID + Channel Multiplexer)                                        │
│   • Bluetooth Low Energy (24-byte Coded/Extended Adverts + Insecure L2CAP CoC Sockets)           │
└────────────────────────────────────────────────┬─────────────────────────────────────────────────┘
                                                 │
                        ┌────────────────────────┴────────────────────────┐
                        ▼                                                 ▼
┌───────────────────────────────────────────────┐ ┌────────────────────────────────────────────────┐
│             HOST PHONE (PHONE A)              │ │            REMOTE PHONE / CLIENT (PHONE B)     │
│                                               │ │                                                │
│  [TelephonyManager BroadcastReceiver]         │ │  [ReceiveNotificationsPlugin]                  │
│    └─ Intercepts Ringing/Offhook/Caller Info  │ │    └─ Posts native notifications locally       │
│  [NotificationListenerService]                │ │  [Remote Notification Action Runner]           │
│    └─ Extracts "Answer" & "Decline" Actions   │ │    └─ Clicks "Answer" / "Reject" remotely      │
│  [MediaProjection + MediaCodec H.264]         │ │  [WebCodecs / SurfaceView Video Decoder]       │
│    └─ Hardware video stream (60 FPS, CBR)     │ │    └─ Renders live phone display               │
│  [RemoteAccessibilityService]                 │ │  [Touch & Gesture Dispatcher]                  │
│    └─ Injects Taps, Swipes, Keys, IME text    │ │    └─ Captures pointer events -> JSON commands │
│  [ClipboardListener & SharePlugin]            │ │  [ClipboardObserver & Download Engine]         │
│    └─ Instant clipboard, URL, file streams    │ │    └─ Auto-applies clipboard, saves files      │
│  [Knit Mesh Engine (NAN + BLE)]               │ │  [Knit Mesh Engine (NAN + BLE)]                │
│    └─ Store-and-Forward E2E Mesh Routing      │ │    └─ Store-and-Forward E2E Mesh Routing       │
└───────────────────────────────────────────────┘ └────────────────────────────────────────────────┘
```

---

## 2. Device Discovery & Link Establishment Across Mediums

### 2.1 LAN / Hotspot Discovery via UDP Broadcast (KDE Connect)
On a shared Wi-Fi network or mobile hotspot, devices broadcast their identity using UDP Datagram packets on ports `1714` to `1764` (defaulting to `1716`).

#### Discovery Packet Wire Format (JSON)
```json
{
  "id": 1700000000000,
  "type": "kdeconnect.identity",
  "body": {
    "deviceId": "b47c8d9e-1234-5678-9abc-def012345678",
    "deviceName": "Pixel 8 Pro",
    "deviceType": "phone",
    "protocolVersion": 8,
    "tcpPort": 1716,
    "incomingCapabilities": [
      "kdeconnect.telephony",
      "kdeconnect.notification",
      "kdeconnect.notification.action",
      "kdeconnect.share.request",
      "kdeconnect.clipboard"
    ],
    "outgoingCapabilities": [
      "kdeconnect.telephony",
      "kdeconnect.notification",
      "kdeconnect.share.request",
      "kdeconnect.clipboard"
    ]
  }
}
```

#### UDP Broadcast Listener & Emitter (`LanLinkProvider.kt`)
```kotlin
package org.kde.kdeconnect.backends.lan

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import org.kde.kdeconnect.NetworkPacket
import java.net.*

class UdpDiscoveryManager(private val context: Context, private val port: Int = 1716) {
    private var udpSocket: DatagramSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var running = false

    fun start() {
        running = true
        // Acquire Wi-Fi Multicast Lock required on Android to receive UDP broadcast packets
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        multicastLock = wifi.createMulticastLock("AppUdpDiscoveryLock").apply {
            setReferenceCounted(true)
            acquire()
        }

        udpSocket = DatagramSocket(null).apply {
            reuseAddress = true
            bind(InetSocketAddress(port))
            broadcast = true
        }

        // Start listening thread
        Thread({ listenForBroadcasts() }, "UDP-Broadcast-Listener").start()
    }

    private fun listenForBroadcasts() {
        val buffer = ByteArray(4096)
        while (running) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                udpSocket?.receive(packet)
                val rawMessage = String(packet.data, 0, packet.length, Charsets.UTF_8)
                val senderIp = packet.address
                handleIncomingIdentity(rawMessage, senderIp)
            } catch (e: Exception) {
                if (running) Log.e("UDPDiscovery", "Receive error", e)
            }
        }
    }

    fun broadcastIdentity(myIdentityPacket: NetworkPacket) {
        Thread {
            try {
                val data = myIdentityPacket.serialize().toByteArray(Charsets.UTF_8)
                val broadcastAddress = InetAddress.getByName("255.255.255.255")
                val datagram = DatagramPacket(data, data.size, broadcastAddress, port)
                udpSocket?.send(datagram)
            } catch (e: Exception) {
                Log.e("UDPDiscovery", "Broadcast error", e)
            }
        }.start()
    }

    private fun handleIncomingIdentity(jsonString: String, address: InetAddress) {
        val np = NetworkPacket.unserialize(jsonString)
        if (np.type == "kdeconnect.identity") {
            val remoteTcpPort = np.getInt("tcpPort", port)
            val remoteDeviceId = np.getString("deviceId")
            // Next step: initiate TCP socket connection to address:remoteTcpPort
        }
    }

    fun stop() {
        running = false
        udpSocket?.close()
        multicastLock?.release()
    }
}
```

---

### 2.2 Bluetooth Classic RFCOMM & Channel Multiplexing (KDE Connect)
When devices do not share a Wi-Fi network, Bluetooth Classic RFCOMM sockets provide direct point-to-point data transmission without an access point.

#### Service UUID & RFCOMM Server (`BluetoothLinkProvider.kt`)
```kotlin
package org.kde.kdeconnect.backends.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.util.UUID

object BluetoothConfig {
    val SERVICE_UUID: UUID = UUID.fromString("185f3df4-3268-4e3f-9fca-d4d5059915bd")
    const val SERVICE_NAME = "KDE Connect Mobile Link"
}

class BluetoothServerThread(
    private val adapter: BluetoothAdapter,
    private val onClientConnected: (BluetoothSocket) -> Unit
) : Thread("BT-RFCOMM-Server") {

    private var serverSocket: BluetoothServerSocket? = null
    @Volatile private var isRunning = true

    @SuppressLint("MissingPermission")
    override fun run() {
        try {
            serverSocket = adapter.listenUsingRfcommWithServiceRecord(
                BluetoothConfig.SERVICE_NAME,
                BluetoothConfig.SERVICE_UUID
            )
            while (isRunning) {
                val socket: BluetoothSocket = serverSocket?.accept() ?: break
                onClientConnected(socket)
            }
        } catch (e: IOException) {
            // Socket closed or interrupted
        }
    }

    fun cancel() {
        isRunning = false
        serverSocket?.close()
    }
}
```

#### RFCOMM Multiplexing (`ConnectionMultiplexer.kt`)
Because an RFCOMM link is a single stream, KDE Connect creates virtual logical channels over it using UUID headers:
```
[Channel UUID (16 bytes)][Packet Length (4 bytes BE)][Payload Bytes (N bytes)]
```

---

### 2.3 Bluetooth Low Energy (BLE) & Wi-Fi Aware / NAN Mesh (Knit Architecture)
Knit runs **two radios simultaneously** (Wi-Fi Aware + BLE) without requiring Google Play Services or Nearby API.

#### BLE Coordination Advert & Insecure L2CAP CoC (`BluetoothMeshTransport.kt`)
- **Advertising**: Transmits a 24-byte payload inside BLE Extended Advertising packets (`AdvertisingSetParameters.PHY_LE_1M` or `PHY_LE_CODED`).
- **Data Path**: Uses standard pairless/insecure L2CAP Connection-Oriented Channels (`BluetoothAdapter.listenUsingInsecureL2capChannel()`), which eliminates Android OS system pairing popups. Authentication is handled cryptographically at the protocol level via Ed25519 signatures.

```kotlin
// Knit BLE L2CAP Server Setup
val l2capServer: BluetoothServerSocket = bluetoothAdapter.listenUsingInsecureL2capChannel()
val assignedPsm: Int = l2capServer.psm // Advertise this PSM in the 24-byte BLE payload!

// Client connecting using discovered PSM:
val l2capSocket: BluetoothSocket = device.createInsecureL2capChannel(assignedPsm)
l2capSocket.connect()
```

#### Wi-Fi Aware (NAN) Coordination & Ephemeral Data Path (`WifiAwareTransport.kt`)
Android phones are limited to **one active NAN Data Interface (NDI)** (`maxNdiInterfaces == 1`). Knit solves this architectural bottleneck through two planes:
1. **Coordination Plane**: Zero-data-path discovery messages (`DiscoverySession.sendMessage()`, ~255 bytes) exchanging store digests / vector clocks.
2. **Data Plane**: An on-demand ephemeral NDP TCP socket over link-local IPv6, active only while syncing, and immediately torn down once quiescent.

```kotlin
// Establishing an Ephemeral Wi-Fi Aware NDP Data Path
val networkSpecifier = WifiAwareNetworkSpecifier.Builder(discoverySession, peerHandle)
    .setPskPassphrase("MeshTransientKey")
    .setPort(8888)
    .build()

val networkRequest = NetworkRequest.Builder()
    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI_AWARE)
    .setNetworkSpecifier(networkSpecifier)
    .build()

connectivityManager.requestNetwork(networkRequest, object : ConnectivityManager.NetworkCallback() {
    override fun onAvailable(network: Network) {
        // NDP established! Network provides link-local IPv6 routing to the peer
        val socket = network.socketFactory.createSocket()
        socket.connect(InetSocketAddress(peerIpv6, 8888), 5000)
        // Perform synchronization, then release network
    }
})
```

---

### 2.4 Cryptographic Pairing & Mutual TLS (mTLS) Security

#### In-App Key & Certificate Generation (`Tls.kt` & `SslHelper.kt`)
Keys are generated locally inside the hardware-backed `AndroidKeyStore`:

```kotlin
package com.remotephone

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Date
import javax.net.ssl.*
import javax.security.auth.x500.X500Principal

object DeviceTls {
    private const val KEY_ALIAS = "device-p2p-tls"

    fun getOrCreateKeyStore(): KeyStore {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(KEY_ALIAS)) {
            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            kpg.initialize(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
                )
                    .setDigests(
                        KeyProperties.DIGEST_NONE,
                        KeyProperties.DIGEST_SHA256,
                        KeyProperties.DIGEST_SHA512
                    )
                    .setCertificateSubject(X500Principal("CN=RemoteAndroidDevice"))
                    .setCertificateNotAfter(Date(System.currentTimeMillis() + 30L * 365 * 24 * 3600 * 1000))
                    .build()
            )
            kpg.generateKeyPair()
        }
        return ks
    }

    fun createServerSslContext(): SSLContext {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(getOrCreateKeyStore(), null)
        }
        return SSLContext.getInstance("TLSv1.2").apply {
            init(kmf.keyManagers, null, null)
        }
    }

    fun getSha256Fingerprint(): String {
        val cert = getOrCreateKeyStore().getCertificate(KEY_ALIAS)
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        return digest.joinToString("") { "%02X".format(it) }
    }
}
```

#### Mutual Pinned Trust Manager (`SslHelper.kt`)
During pairing, devices exchange and pin each other's certificates. The custom `X509TrustManager` verifies that the connecting peer presents the exact certificate stored in the paired database:

```kotlin
class PinnedDeviceTrustManager(private val trustedCertBytes: ByteArray) : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        checkServerTrusted(chain, authType)
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        if (chain.isNullOrEmpty()) throw CertificateException("Empty peer certificate chain")
        val peerCert = chain[0]
        val peerEncoded = peerCert.encoded
        if (!peerEncoded.contentEquals(trustedCertBytes)) {
            throw CertificateException("Untrusted certificate! Pinned certificate mismatch.")
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
```

---

## 3. Remote Call Interception, Remotely Answering & Rejecting Calls

### 3.1 Detecting Call State & Caller Identity (`TelephonyPlugin.kt`)
Phone A registers a `BroadcastReceiver` for `TelephonyManager.ACTION_PHONE_STATE_CHANGED`:

```kotlin
package org.kde.kdeconnect.plugins.telephony

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.telephony.TelephonyManager
import android.util.Base64
import androidx.core.content.ContextCompat
import org.kde.kdeconnect.NetworkPacket

class CallDetectionReceiver(private val onCallStateChanged: (NetworkPacket) -> Unit) : BroadcastReceiver() {
    private var lastState = TelephonyManager.CALL_STATE_IDLE

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return

        val stateStr = intent.getStringExtra(TelephonyManager.EXTRA_STATE)
        val callState = when (stateStr) {
            TelephonyManager.EXTRA_STATE_RINGING -> TelephonyManager.CALL_STATE_RINGING
            TelephonyManager.EXTRA_STATE_OFFHOOK -> TelephonyManager.CALL_STATE_OFFHOOK
            else -> TelephonyManager.CALL_STATE_IDLE
        }

        // Second broadcast contains the phone number
        if (!intent.hasExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)) return
        val incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)

        if (callState != lastState) {
            lastState = callState
            val packet = NetworkPacket("kdeconnect.telephony").apply {
                set("phoneNumber", incomingNumber ?: "Unknown")
            }

            // Resolve contact name and photo if READ_CONTACTS is granted
            if (incomingNumber != null && ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                val (name, photoBytes) = lookupContact(context, incomingNumber)
                if (name != null) packet.set("contactName", name)
                if (photoBytes != null) packet.set("phoneThumbnail", Base64.encodeToString(photoBytes, Base64.NO_WRAP))
            }

            when (callState) {
                TelephonyManager.CALL_STATE_RINGING -> packet.set("event", "ringing")
                TelephonyManager.CALL_STATE_OFFHOOK -> packet.set("event", "talking")
                TelephonyManager.CALL_STATE_IDLE -> packet.set("event", "missedCall")
            }

            onCallStateChanged(packet)
        }
    }

    private fun lookupContact(context: Context, phoneNumber: String): Pair<String?, ByteArray?> {
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(phoneNumber))
        val projection = arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME, ContactsContract.PhoneLookup.PHOTO_URI)
        context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val name = cursor.getString(0)
                val photoUriStr = cursor.getString(1)
                val photoBytes = photoUriStr?.let { context.contentResolver.openInputStream(Uri.parse(it))?.readBytes() }
                return Pair(name, photoBytes)
            }
        }
        return Pair(null, null)
    }
}
```

---

### 3.2 Remotely Answering or Rejecting Calls

There are **three distinct engineering approaches** extracted from the codebase to answer or reject calls remotely:

#### Approach A: Notification Action Injection (KDE Connect `NotificationsPlugin.kt`)
When an incoming call rings, Android's Default Phone/Dialer app posts a high-priority heads-up notification containing two action buttons: **"Answer"** and **"Decline"** (or **"Reject"**). 

The `NotificationListenerService` captures the `Notification.Action` objects and stores their `PendingIntent`s in a memory map keyed by the notification ID. When the remote device clicks "Answer" or "Reject", it transmits a `kdeconnect.notification.action` packet. Phone A executes `intent.send()`, answering or hanging up the call.

```kotlin
// Inside NotificationsPlugin.kt on Phone A:
private val pendingActions = HashMap<String, MutableList<Notification.Action>>()

fun onNotificationPosted(sbn: StatusBarNotification) {
    val notification = sbn.notification
    val notiKey = sbn.key
    val actions = notification.actions ?: return

    val actionTitles = mutableListOf<String>()
    for (action in actions) {
        val title = action.title?.toString() ?: continue
        // Save the action to our pendingActions table
        pendingActions.getOrPut(notiKey) { mutableListOf() }.add(action)
        actionTitles.add(title)
    }

    // Send packet to remote device
    val np = NetworkPacket("kdeconnect.notification").apply {
        set("id", notiKey)
        set("appName", "Phone")
        set("title", notification.extras.getString(Notification.EXTRA_TITLE, "Incoming Call"))
        set("actions", actionTitles) // ["Answer", "Decline"]
    }
    device.sendPacket(np)
}

// When remote device sends back the user's action:
fun onPacketReceived(np: NetworkPacket) {
    if (np.type == "kdeconnect.notification.action") {
        val notiKey = np.getString("key")
        val requestedAction = np.getString("action") // e.g., "Answer" or "Decline"
        val matchedAction = pendingActions[notiKey]?.firstOrNull { it.title.contentEquals(requestedAction) }

        matchedAction?.actionIntent?.let { pendingIntent ->
            try {
                // Sends the action intent directly to Android's telecom dialer system!
                pendingIntent.send()
                Log.i("TelephonyAction", "Successfully triggered call action: $requestedAction")
            } catch (e: PendingIntent.CanceledException) {
                Log.e("TelephonyAction", "Action canceled", e)
            }
        }
    }
}
```

#### Approach B: Direct Telecom Control (Knit `TelecomCalls.kt` & `CallActionReceiver.kt`)
For peer-to-peer VoIP or self-managed audio calls, Knit integrates directly with Android's Jetpack Core Telecom (`CallsManager` & `CallControlScope`):

```kotlin
package app.getknit.knit.ui.call

import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallControlScope
import androidx.core.telecom.CallsManager
import android.telecom.DisconnectCause

class ManagedCallSession(private val control: CallControlScope) {
    // Remotely Answer
    suspend fun answerCall(): Boolean {
        return control.answer(CallAttributesCompat.CALL_TYPE_AUDIO_CALL)
    }

    // Remotely Reject / Hang up
    suspend fun rejectCall(remoteInitiated: Boolean = true): Boolean {
        val cause = if (remoteInitiated) DisconnectCause.REMOTE else DisconnectCause.LOCAL
        return control.disconnect(DisconnectCause(cause))
    }
}
```

#### Approach C: Remote Accessibility Gesture / Button Click (`RemoteAccessibilityService.kt`)
If notification permissions are unavailable, RemotePhone uses `AccessibilityService`:
1. **Click by Text Label**: Searches for the button `"Answer"`, `"Accept"`, `"Decline"`, or `"Reject"` in the active window hierarchy and executes `performAction(AccessibilityNodeInfo.ACTION_CLICK)`.
2. **Coordinate Tap**: Dispatches a touch event (`dispatchGesture`) directly onto the Answer/Reject button's screen coordinates.

```kotlin
// Click button by label via Accessibility Service
fun clickButtonByLabel(label: String): Boolean {
    val root = rootInActiveWindow ?: return false
    val nodes = root.findAccessibilityNodeInfosByText(label)
    for (node in nodes) {
        if (node.text?.toString()?.equals(label, ignoreCase = true) == true) {
            if (node.isClickable) return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            node.parent?.let { if (it.isClickable) return it.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
        }
    }
    return false
}
```

---

### 3.3 Remotely Muting the Ringer (`TelephonyPlugin.kt`)
When a call is ringing and the user taps "Mute" on Phone B:

```kotlin
// Phone B sends:
val mutePacket = NetworkPacket("kdeconnect.telephony.request_mute")
device.sendPacket(mutePacket)

// Phone A receives and executes:
val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
if (!am.isStreamMute(AudioManager.STREAM_RING)) {
    am.setStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_MUTE, 0)
}
```

---

## 4. Remote Notification Synchronization & Interactive Actions

### 4.1 Capturing & Serializing Notifications (`NotificationReceiver.kt`)
Phone A extends Android's `NotificationListenerService`. When any notification arrives:

```kotlin
package org.kde.kdeconnect.plugins.notifications

import android.app.Notification
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import org.kde.kdeconnect.NetworkPacket
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class SystemNotificationListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val notification = sbn.notification
        val packageName = sbn.packageName

        val np = NetworkPacket("kdeconnect.notification").apply {
            set("id", sbn.key)
            set("appName", getAppLabel(packageName))
            set("time", sbn.postTime.toString())
            set("isClearable", sbn.isClearable)
            set("title", notification.extras.getString(Notification.EXTRA_TITLE, ""))
            set("text", notification.extras.getCharSequence(Notification.EXTRA_TEXT, "").toString())
            set("ticker", notification.tickerText?.toString() ?: "")
        }

        // Extract repliable RemoteInput if present (WhatsApp, Telegram, SMS, etc.)
        val repliableAction = notification.actions?.firstOrNull { it.remoteInputs?.isNotEmpty() == true }
        if (repliableAction != null) {
            val replyId = sbn.key
            np.set("requestReplyId", replyId)
            RepliableStore.save(replyId, repliableAction)
        }

        // Transmit notification packet
        LinkRouter.sendToPairedDevices(np)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        val cancelPacket = NetworkPacket("kdeconnect.notification").apply {
            set("cancel", sbn.key)
        }
        LinkRouter.sendToPairedDevices(cancelPacket)
    }
}
```

---

### 4.2 Displaying Notifications on Phone B (`ReceiveNotificationsPlugin.kt`)
When Phone B receives `kdeconnect.notification`:
1. It parses the packet properties.
2. It constructs a local notification using `NotificationCompat.Builder`.
3. **Critical**: It calls `.setLocalOnly(true)` to ensure Phone B does not re-broadcast the mirrored notification back into the network, preventing infinite loops.

```kotlin
package org.kde.kdeconnect.plugins.receivenotifications

import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import org.kde.kdeconnect.NetworkPacket

fun displayRemoteNotification(context: Context, np: NetworkPacket) {
    val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val notiId = np.getString("id")
    val appName = np.getString("appName")
    val title = np.getString("title")
    val text = np.getString("text")

    val localNoti = NotificationCompat.Builder(context, "REMOTE_MIRROR_CHANNEL")
        .setContentTitle("$appName: $title")
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setLocalOnly(true) // Crucial: Prevents bouncing back to other nodes!
        .setAutoCancel(true)
        .build()

    notificationManager.notify(notiId.hashCode(), localNoti)
}
```

---

### 4.3 Remotely Replying to Notifications (Inline Reply)
When the user types a reply on Phone B and hits send:

```kotlin
// Phone B sends:
val replyPacket = NetworkPacket("kdeconnect.notification.reply").apply {
    set("requestReplyId", notificationKey)
    set("message", "Sounds good! On my way.")
}
device.sendPacket(replyPacket)

// Phone A receives and injects into the original app's PendingIntent:
fun executeRemoteReply(context: Context, replyId: String, messageText: String) {
    val savedAction = RepliableStore.get(replyId) ?: return
    val intent = Intent()
    val bundle = Bundle()

    // Populate all RemoteInputs attached to the notification action
    savedAction.remoteInputs?.forEach { remoteInput ->
        bundle.putCharSequence(remoteInput.resultKey, messageText)
    }
    RemoteInput.addResultsToIntent(savedAction.remoteInputs, intent, bundle)

    // Trigger the PendingIntent
    savedAction.actionIntent.send(context, 0, intent)
}
```

---

## 5. Screen Casting & Remote Control (Remote-Phone Implementation)

### 5.1 Low-Latency Screen Capture & H.264 Encoding (`ScreenCaptureService.kt`)

#### Android Service Declaration (`AndroidManifest.xml`)
```xml
<service
    android:name="com.remotephone.ScreenCaptureService"
    android:enabled="true"
    android:exported="false"
    android:foregroundServiceType="mediaProjection" />
```

#### MediaCodec & VirtualDisplay Setup
```kotlin
package com.remotephone

import android.app.Service
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Build
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer

class ScreenCaptureService : Service() {
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var videoEncoder: MediaCodec? = null
    private var encoderSurface: Surface? = null
    @Volatile private var isStreaming = false

    companion object {
        const val FRAME_RATE = 60
        const val FRAME_VIDEO_CONFIG: Byte = 0x00
        const val FRAME_VIDEO_KEY: Byte = 0x01
        const val FRAME_VIDEO_DELTA: Byte = 0x02
    }

    private fun startScreenEncoding(width: Int, height: Int, dpi: Int) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 6_000_000) // 6 Mbps
            setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2) // Keyframe every 2 seconds

            // Low-latency encoder tuning:
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, FRAME_RATE.toFloat())
            }
            // Repeat previous frame every 100ms if screen is static so viewer never freezes
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000) // 100ms in microseconds
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileMain)
        }

        videoEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoderSurface = createInputSurface()
            start()
        }

        // Bind the VirtualDisplay directly to MediaCodec's input surface
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "ScreenMirror",
            width, height, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            encoderSurface, null, null,
        )

        isStreaming = true
        Thread({ drainEncoderLoop() }, "MediaCodec-Drain-Thread").start()
    }

    private fun drainEncoderLoop() {
        val bufferInfo = MediaCodec.BufferInfo()
        var configFrame: ByteArray? = null

        while (isStreaming) {
            val encoder = videoEncoder ?: break
            val outIndex = encoder.dequeueOutputBuffer(bufferInfo, 10_000)

            when {
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    // Extract SPS and PPS NAL units for H.264 configuration
                    val sps = encoder.outputFormat.getByteBuffer("csd-0")
                    val pps = encoder.outputFormat.getByteBuffer("csd-1")
                    if (sps != null && pps != null) {
                        configFrame = ByteArray(sps.remaining() + pps.remaining())
                        sps.get(configFrame, 0, sps.remaining())
                        pps.get(configFrame, sps.capacity(), pps.remaining())
                        broadcastFrame(FRAME_VIDEO_CONFIG, bufferInfo.presentationTimeUs, configFrame)
                    }
                }
                outIndex >= 0 -> {
                    val encodedData = encoder.getOutputBuffer(outIndex)
                    if (encodedData != null && bufferInfo.size > 0) {
                        encodedData.position(bufferInfo.offset)
                        encodedData.limit(bufferInfo.offset + bufferInfo.size)

                        val frameBytes = ByteArray(bufferInfo.size)
                        encodedData.get(frameBytes)

                        val isKeyframe = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                        val frameType = if (isKeyframe) FRAME_VIDEO_KEY else FRAME_VIDEO_DELTA

                        broadcastFrame(frameType, bufferInfo.presentationTimeUs, frameBytes)
                    }
                    encoder.releaseOutputBuffer(outIndex, false)
                }
            }
        }
    }

    private fun broadcastFrame(type: Byte, timestampUs: Long, payload: ByteArray) {
        // Frame format: [Type: 1B][Timestamp: 4B BE][Length: 4B BE][Data: N bytes]
        val header = ByteBuffer.allocate(9).apply {
            put(type)
            putInt((timestampUs / 1000).toInt())
            putInt(payload.size)
        }.array()

        val fullFrame = ByteArray(header.size + payload.size)
        System.arraycopy(header, 0, fullFrame, 0, header.size)
        System.arraycopy(payload, 0, fullFrame, header.size, payload.size)

        WebSocketServerSingleton.broadcastBinary(fullFrame)
    }
}
```

---

### 5.2 Screen Control Without Root or ADB (`RemoteAccessibilityService.kt`)

#### Accessibility Service Declaration (`accessibility_service_config.xml`)
```xml
<accessibility-service xmlns:android="http://schemas.android.com/apk/res/android"
    android:accessibilityEventTypes="typeAllMask"
    android:accessibilityFeedbackType="feedbackGeneric"
    android:accessibilityFlags="flagDefault|flagRetrieveInteractiveWindows|flagInputMethodEditor"
    android:canPerformGestures="true"
    android:canRetrieveWindowContent="true"
    android:description="@string/accessibility_service_desc"
    android:notificationTimeout="100" />
```

#### Gesture Dispatching & System Key Injection
```kotlin
package com.remotephone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject

class RemoteAccessibilityService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun executeRemoteCommand(jsonString: String) {
        val json = JSONObject(jsonString)
        when (json.getString("type")) {
            "tap" -> {
                val x = json.getDouble("x").toFloat()
                val y = json.getDouble("y").toFloat()
                dispatchTap(x, y)
            }
            "swipe" -> {
                val x1 = json.getDouble("x1").toFloat()
                val y1 = json.getDouble("y1").toFloat()
                val x2 = json.getDouble("x2").toFloat()
                val y2 = json.getDouble("y2").toFloat()
                val duration = json.optLong("duration", 300)
                dispatchSwipe(x1, y1, x2, y2, duration)
            }
            "scroll" -> {
                val x = json.getDouble("x").toFloat()
                val y = json.getDouble("y").toFloat()
                val dy = json.getDouble("dy").toFloat()
                // Convert scroll delta to vertical swipe
                dispatchSwipe(x, y, x, (y - dy * 3f).coerceIn(0f, 10000f), 200)
            }
            "key" -> {
                when (json.getString("action")) {
                    "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
                    "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
                    "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                    "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                    "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
                    "power" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
                }
            }
            "text" -> {
                val content = json.getString("content")
                // On Android 13+ (API 33), accessibility service can hold an InputConnection
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    inputMethod?.currentInputConnection?.commitText(content, 1)
                } else {
                    // Fallback to accessibility node text insertion
                    val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, content) }
                    focused?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                }
            }
        }
    }

    private fun dispatchTap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 10)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    private fun dispatchSwipe(x1: Float, y1: Float, x2: Float, y2: Float, duration: Long) {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, duration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }
}
```

---

### 5.3 Web Client & Browser Access (`remotephone.js`)
Any web browser on Phone B or a PC can access and control Phone A without installing client software:

```javascript
// WebCodecs H.264 Hardware Video Pipeline
class BrowserVideoPipeline {
  constructor(canvas) {
    this.canvas = canvas;
    this.ctx = canvas.getContext('2d', { alpha: false, desynchronized: true });
    this.decoder = new VideoDecoder({
      output: (frame) => {
        if (this.canvas.width !== frame.displayWidth || this.canvas.height !== frame.displayHeight) {
          this.canvas.width = frame.displayWidth;
          this.canvas.height = frame.displayHeight;
        }
        this.ctx.drawImage(frame, 0, 0);
        frame.close();
      },
      error: (e) => console.error('VideoDecoder error', e)
    });
  }

  feedBinaryChunk(type, payload, timestampUs) {
    if (type === 0x00) { // FRAME_VIDEO_CONFIG
      this.decoder.configure({
        codec: 'avc1.42E01F', // AVC Baseline / Main profile
        description: payload
      });
    } else {
      const isKey = (type === 0x01);
      this.decoder.decode(new EncodedVideoChunk({
        type: isKey ? 'key' : 'delta',
        timestamp: timestampUs,
        data: payload
      }));
    }
  }
}

// Touch Event Forwarding from Browser to Phone
canvas.addEventListener('pointerdown', (e) => {
  const rect = canvas.getBoundingClientRect();
  const phoneX = ((e.clientX - rect.left) / rect.width) * canvas.width;
  const phoneY = ((e.clientY - rect.top) / rect.height) * canvas.height;
  
  webSocket.send(JSON.stringify({
    type: 'tap',
    x: Math.round(phoneX),
    y: Math.round(phoneY)
  }));
});
```

---

## 6. Offline Mesh Chatting & Multi-Hop Routing (Knit Architecture)

### 6.1 Store-and-Forward Vector Digest Synchronization
Knit nodes do not require continuous network connectivity. When nodes encounter each other via BLE or Wi-Fi Aware, they exchange **Store Digests** (vector clocks) to determine which messages need to be synchronized:

```kotlin
package app.getknit.knit.mesh

data class StoreDigest(
    val nodeId: String,
    val clockVersion: Long,
    val carriedMessageIds: Set<String>
) {
    fun calculateMissingFrom(neighborDigest: StoreDigest): Set<String> {
        // Epidemic routing: send all message IDs the neighbor does not yet carry
        return carriedMessageIds - neighborDigest.carriedMessageIds
    }
}
```

### 6.2 Duplicate Suppression & Hop Limits
Every mesh packet carries a `hopCount` (bounded by `MAX_HOPS = 7`) and a cryptographic hash. Nodes maintain a local `SeenSet` (in-memory LRU + Bloom filter) to discard duplicates instantly and stop broadcast storms:

```kotlin
class MeshRouter(private val seenSet: SeenSet) {
    fun routeIncomingFrame(frame: InboundFrame) {
        val frameHash = frame.calculateSha256()
        if (seenSet.contains(frameHash)) {
            // Already received and processed; drop packet
            return
        }
        seenSet.add(frameHash)

        if (frame.recipientNodeId == myNodeId) {
            // Deliver to local chat conversation
            decryptAndDeliver(frame)
        } else if (frame.hopCount < MAX_HOPS) {
            // Re-flood to other nearby peers over active BLE / NAN links
            val forwardedFrame = frame.copy(hopCount = frame.hopCount + 1)
            fanoutToNearbyPeers(forwardedFrame)
        }
    }
}
```

---

## 7. Fast Text, Links, and High-Speed File Transfers

### 7.1 Instant Clipboard & URL Sharing (KDE Connect)

#### Clipboard Listener (`ClipboardListener.kt`)
```kotlin
package org.kde.kdeconnect.plugins.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import org.kde.kdeconnect.NetworkPacket

class ClipboardSync(private val context: Context, private val onSendPacket: (NetworkPacket) -> Unit) {
    private val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private var lastClipboardText = ""

    fun startListening() {
        cm.addPrimaryClipChangedListener {
            val clip = cm.primaryClip
            if (clip != null && clip.itemCount > 0) {
                val text = clip.getItemAt(0).text?.toString() ?: ""
                if (text.isNotEmpty() && text != lastClipboardText) {
                    lastClipboardText = text
                    val np = NetworkPacket("kdeconnect.clipboard").apply {
                        set("content", text)
                    }
                    onSendPacket(np)
                }
            }
        }
    }

    fun applyRemoteClipboard(content: String) {
        lastClipboardText = content
        cm.setPrimaryClip(ClipData.newPlainText("RemoteClipboard", content))
    }
}
```

#### Opening URLs Remotely (`SharePlugin.kt`)
```kotlin
fun receiveRemoteUrl(context: Context, np: NetworkPacket) {
    val url = np.getString("url")
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}
```

---

### 7.2 High-Speed Socket Payload File Transfers (`LanLink.kt`)
KDE Connect transfers large files out-of-band using dedicated TCP sockets:
1. Sender transmits a control packet with `hasPayload = true` and `payloadSize`.
2. Sender opens a temporary `ServerSocket` on an ephemeral port.
3. Receiver receives packet, connects to `payloadTransferInfo.port`, and streams data directly to disk:

```kotlin
// Sending File Payload (Sender Side)
fun sendFilePayload(fileStream: InputStream, fileSize: Long, server: ServerSocket) {
    server.soTimeout = 10_000 // 10 second timeout for receiver to connect
    val payloadSocket = server.accept()
    val output = payloadSocket.getOutputStream()
    val buffer = ByteArray(64 * 1024) // 64KB buffer
    var bytesRead: Int
    var totalSent = 0L

    fileStream.use { input ->
        while (input.read(buffer).also { bytesRead = it } != -1) {
            output.write(buffer, 0, bytesRead)
            totalSent += bytesRead
        }
    }
    output.flush()
    payloadSocket.close()
}

// Receiving File Payload (Receiver Side)
fun receiveFilePayload(senderIp: InetAddress, port: Int, targetFileStream: OutputStream) {
    val socket = Socket(senderIp, port)
    val input = socket.getInputStream()
    val buffer = ByteArray(64 * 1024)
    var bytesRead: Int

    targetFileStream.use { output ->
        while (input.read(buffer).also { bytesRead = it } != -1) {
            output.write(buffer, 0, bytesRead)
        }
    }
    socket.close()
}
```

---

## 8. Android Permissions & System Manifest Configuration

Consolidated permissions required across all modules:

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.mobile.remote.ecosystem">

    <!-- Network & Local Connectivity -->
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    <uses-permission android:name="android.permission.CHANGE_NETWORK_STATE" />
    <uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
    <uses-permission android:name="android.permission.CHANGE_WIFI_STATE" />
    <uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE" />
    <uses-permission android:name="android.permission.NEARBY_WIFI_DEVICES" android:usesPermissionFlags="neverForLocation" />

    <!-- Bluetooth Classic & BLE -->
    <uses-permission android:name="android.permission.BLUETOOTH" android:maxSdkVersion="30" />
    <uses-permission android:name="android.permission.BLUETOOTH_ADMIN" android:maxSdkVersion="30" />
    <uses-permission android:name="android.permission.BLUETOOTH_SCAN" android:usesPermissionFlags="neverForLocation" />
    <uses-permission android:name="android.permission.BLUETOOTH_ADVERTISE" />
    <uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />

    <!-- Telephony & Contacts -->
    <uses-permission android:name="android.permission.READ_PHONE_STATE" />
    <uses-permission android:name="android.permission.READ_CALL_LOG" />
    <uses-permission android:name="android.permission.READ_CONTACTS" />
    <uses-permission android:name="android.permission.MANAGE_OWN_CALLS" />

    <!-- Audio & Media Capture -->
    <uses-permission android:name="android.permission.RECORD_AUDIO" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE" />

    <!-- Notifications & Background -->
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <uses-permission android:name="android.permission.WAKE_LOCK" />
    <uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />

    <application
        android:allowBackup="true"
        android:label="RemoteEcosystem"
        android:supportsRtl="true">

        <!-- Notification Listener Service -->
        <service
            android:name="org.kde.kdeconnect.plugins.notifications.NotificationReceiver"
            android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"
            android:exported="true">
            <intent-filter>
                <action android:name="android.service.notification.NotificationListenerService" />
            </intent-filter>
        </service>

        <!-- Remote Accessibility Service for Screen Control -->
        <service
            android:name="com.remotephone.RemoteAccessibilityService"
            android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"
            android:exported="true">
            <intent-filter>
                <action android:name="android.accessibilityservice.AccessibilityService" />
            </intent-filter>
            <meta-data
                android:name="android.accessibilityservice"
                android:resource="@xml/accessibility_service_config" />
        </service>

        <!-- Screen & Audio Capture Foreground Service -->
        <service
            android:name="com.remotephone.ScreenCaptureService"
            android:foregroundServiceType="mediaProjection"
            android:exported="false" />

    </application>
</manifest>
```

---

## 9. Verification & Prototype Implementation Guide

To build a standalone working prototype app with these features:
1. **Core Service & Discovery**:
   - Initialize `UdpDiscoveryManager` with Wi-Fi Multicast Lock on port `1716`.
   - On peer detection, trigger mutual TLS socket handshake using `DeviceTls`.
2. **Telephony & Notifications**:
   - Register `CallDetectionReceiver` for incoming call broadcasts.
   - Bind `NotificationReceiver` via user prompt to `android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS`.
   - Forward notification action buttons ("Answer" / "Decline") across the TLS socket. Trigger `PendingIntent.send()` upon remote receipt.
3. **Screen Casting & Control**:
   - Prompt user with `MediaProjectionManager.createScreenCaptureIntent()`.
   - Pipe MediaProjection to `MediaCodec` H.264 encoder in `ScreenCaptureService`.
   - Prompt user to enable `RemoteAccessibilityService` in System Settings.
   - Stream H.264 Annex-B frames via WebSocket to Phone B or browser canvas, routing pointer touch events back to `dispatchGesture()`.
4. **Mesh Chat & File Sharing**:
   - Run `BluetoothMeshTransport` L2CAP CoC alongside Wi-Fi Aware discovery sessions for zero-network environments.
   - Transfer clipboard text instantly and execute high-speed binary file transfers via dedicated TCP sockets.
