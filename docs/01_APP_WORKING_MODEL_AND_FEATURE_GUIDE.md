# SyncBridge Report 1: App Working Model & Plain-Language Feature Guide

**Package Namespace:** `com.omni.syncbridge`  
**Target / Minimum SDK:** `targetSdk 36` (Android 16) / `minSdk 26` (Android 8.0)  
**Source Footprint:** 143 Kotlin source files (`84,652` lines of code)  
**Audit Scope:** Read-only architectural and functional analysis (zero source files modified)

---

## 1. Plain-Language Description: What SyncBridge Can Do

SyncBridge is a private, local peer-to-peer bridge for Android phones, tablets, foldables, and desktop/DeX environments. It connects devices directly over **Bluetooth**, **Wi-Fi Direct**, **Local Hotspot**, **Home/Office LAN**, and **Offline Mesh**—with **zero cloud servers**, **zero external accounts**, and **zero internet dependency**.

### Everyday Capabilities at a Glance

1. **Keep Your Primary Phone in Your Bag (`PRIMARY_IN_BAG` <-> `SECONDARY_IN_HAND`)**
   - Leave your main cellular phone inside a backpack or on a charger while using a secondary phone, Wi-Fi tablet, or desktop display in your hand.
   - **Make & Receive Cellular Calls Remotely:** See incoming caller ID (with contact lookup and spam/caller metadata), hear spoken Caller ID announcements, answer or reject calls, dial numbers from a T9 keypad, and route outgoing calls through the remote phone's default SIM or chosen dual-SIM slot.
   - **Two-Way SMS & Instant OTP Extraction:** Read and reply to SMS conversations in a modern messenger-style chat view with tailed bubbles. When a bank or service sends a 4–8 digit verification code (OTP), SyncBridge automatically detects it and provides a one-tap **Copy OTP** action and optional voice readout.
   - **Selective App Notification Mirroring:** Forward notifications from chosen apps on your primary phone to your secondary device, complete with inline quick-reply (`RemoteInput`), notification action buttons, and two-way dismissal sync.

2. **Watch Movies & Listen Together in Microsecond Sync (Cinema Watch Party & Audio Studio)**
   - **Cinema Watch Party:** Stream a video stored on one device to multiple companion phones or tablets simultaneously. A continuous NTP-style clock synchronization loop and 2-tier pitch-preserving playback controller keep every screen and speaker locked within milliseconds.
   - **Multi-Speaker Audio Studio & Spatial Mixer:** Turn multiple phones into a synchronized multi-speaker sound system, stream live system audio (`AudioPlaybackCapture` on Android 10+) or live microphone audio, pan channels in a virtual 2D room (`SpatialAudioMixerEngine`), or use push-to-talk **Walkie-Talkie** mode across rooms.

3. **Control Bluetooth Headphones & Audio Accessories**
   - Monitor live Bluetooth headset connection status (`A2DP` / `HFP`) and real-time battery percentage.
   - Coordinate multipoint audio handoff between paired phones and send vendor RFCOMM commands (such as Active Noise Cancellation, Transparency, and Normal mode switching on supported RFCOMM headsets while honestly indicating when generic A2DP headphones do not expose a vendor control socket).

4. **Share Files, Stream 4K Media & Sync Clipboard Instantly**
   - Browse the remote device's filesystem from your phone, tablet, or any web browser on the local link.
   - Stream large video files directly over `HTTP 206 Partial Content` byte-range requests without waiting for a full file download, accompanied by cached WebP image/video thumbnails.
   - Drag-and-drop files through a built-in `/drop` web portal, transfer via a standalone FTP server (`:2121`), or automatically synchronize copied clipboard text and shared files across paired devices.

5. **View & Control Remote Screens, Cast Displays & Extend to Desktop / AR**
   - **Remote Screen & Touch Injection:** Stream a live device screen over WebSocket (`:45457`) to another SyncBridge device or browser and control it remotely using touch, swipe, and keystroke injection.
   - **Universal Cast & External Desktop Presentation:** Cast hardware-encoded video streams, project a multi-window desktop workspace over USB-C/HDMI (`DisplayManager` presentation), or track head orientation via IMU sensors for AR glasses.

6. **Communicate Off-Grid & Share Companion Internet**
   - **Offline Mesh Relay:** Discover and message nearby nodes without cell towers or routers using Wi-Fi Aware (NAN) and BLE L2CAP multi-hop mesh frames.
   - **Companion Internet Sharing:** Share a primary phone's mobile data connection with a companion device over the P2P link using an embedded HTTP/SOCKS proxy (`:45458`) and local `VpnService` tunnel.

---

## 2. Deep Architectural Working Model

SyncBridge is engineered around a **service-first, reactive multi-transport architecture**. All radios, sockets, content observers, and embedded servers live inside `HybridTransportService` so peer connections persist across UI navigation, screen-off states, and background multitasking.

```
┌──────────────────────────────────────────────────────────────────────────────────┐
│                         SYNCBRIDGE RUNTIME ARCHITECTURE                          │
├──────────────────────────────────────────────────────────────────────────────────┤
│  UI & State Layer (Jetpack Compose Material 3 + WindowSizeClass)                 │
│  ┌────────────────────┐  ┌─────────────────────────┐  ┌───────────────────────┐  │
│  │ MainActivity.kt    │─►│ OmniSyncViewModel.kt    │─►│ Adaptive UI Shells    │  │
│  │ (Role & Perms)     │  │ (Merged StateFlow Hub)  │  │ Phone / Tablet / DeX  │  │
│  └─────────┬──────────┘  └────────────┬────────────┘  └───────────────────────┘  │
└────────────┼──────────────────────────┼──────────────────────────────────────────┘
             │ Binds / Starts           │ Observes Reactive Flows & Invokes Actions
             ▼                          ▼
┌──────────────────────────────────────────────────────────────────────────────────┐
│  Core Foreground Engine: HybridTransportService (connectedDevice|mediaPlayback)  │
├──────────────────────────┬───────────────────────────┬───────────────────────────┤
│  TransportRouter         │  Comms & Personal Sync    │  Media, Files & Servers   │
│  • BluetoothRfcomm       │  • TelecomAndTruecaller   │  • MultiSpeakerAudioEngine│
│    + RfcommFrameMux      │    Bridge                 │  • MicrosecondClockSync   │
│  • BleRoleBeaconEngine   │  • PersonalDataSyncManager│  • Media3WatchPartyPlayer │
│  • WifiDirectTransport   │  • RealTimeSmsAndCallLog  │  • RemoteFileAndStream    │
│  • HotspotWakeController │    Observer               │    Server (NanoHTTPD)     │
│  • LanDiscoveryAndTcp    │  • VoiceAnnouncement      │  • RemoteScreenWebSocket  │
│  • WifiDirectQrPairing   │    Engine (TTS)           │  • InternetShareProxy     │
│  • OfflineMeshCoordinator│  • SimCapabilityDetector  │  • StandaloneFtpShare     │
└────────────┬─────────────┴─────────────┬─────────────┴─────────────┬─────────────┘
             │                           │                           │
             ▼                           ▼                           ▼
┌──────────────────────────────────────────────────────────────────────────────────┐
│  OS Privileged Services & Security Guards                                        │
│  • BridgeInCallService (Telecom InCallService UI & Call Control)                 │
│  • CallNotificationListener (Notification Mirroring, OTP & PendingIntent Cache)  │
│  • AutoBypassAccessibilityService (Gesture Injection, Dialog/Hotspot Automation) │
│  • AudioCaptureForegroundService (MediaProjection & Live Mic Capture)            │
│  • CompanionInternetVpnService (Local Proxy VPN Tunnel)                          │
│  • BankingAppPauseGuard (Auto-Pauses Screen/Mic Capture on 35+ Financial Apps)   │
└──────────────────────────────────────────────────────────────────────────────────┘
```

---

### 2.1 Process Bootstrap, Foreground Service Separation & State Aggregation

1. **`SyncBridgeApplication` & `MainActivity`**:
   - Initializes application-wide state, registers activity result launchers for runtime permissions and `MediaProjection` tokens, and binds to `HybridTransportService`.
   - Computes Material 3 `WindowSizeClass`:
     - **Compact (`< 600.dp`)**: Renders phone layout with bottom navigation bar, messenger-style chat/SMS threads, and a collapsible floating in-call overlay pill.
     - **Medium / Expanded (`>= 600.dp`)**: Renders a `NavigationRail` and dual-pane workspace shell (`LinkToWindowsTabletShell.kt` / `DeviceWorkspaceScreen.kt`).
2. **Two-Stage Foreground Service Model (Android 14–16 Compliance)**:
   - **`HybridTransportService`** starts immediately with `foregroundServiceType="connectedDevice|mediaPlayback"`. This avoids Android 14+ startup crashes that occur if `microphone` or `mediaProjection` service types are started before the user grants runtime permission or projection consent.
   - **`AudioCaptureForegroundService`** (`foregroundServiceType="mediaProjection|microphone"`) starts on demand only after `MediaProjectionManager.createScreenCaptureIntent()` or `RECORD_AUDIO` consent is actively granted.
3. **`OmniSyncViewModel` State Pipeline**:
   - Aggregates reactive `StateFlow` streams from `TransportRouter`, `PersonalDataSyncManager`, `TelecomAndTruecallerBridge`, `RemoteFileAndStreamServer`, `MultiSpeakerAudioEngine`, `HeadphoneMultipointController`, `BackpackAndPowerManager`, and `SyncBridgePreferencesStore`.

---

### 2.2 Multi-Transport P2P Discovery, Pairing & Auto-Escalation Engine

`TransportRouter` (`transport/TransportRouter.kt`) manages six transport layers and enforces a **control-plane vs. data-plane split**:

```
   [Host Device]                                               [Receiver Device]
         │                                                             │
         │ 1. Display Offline ZXing QR (DeviceID, MAC, IP, Token)      │
         │◄ ─ ─ ─ ─ ─ ─ ─ ─ ─ Camera2 QR Scan ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─│
         │                                                             │
         │ 2. Establish Control Link (BT RFCOMM SBMX or LAN TCP)       │
         │◄────────────────── PAIRING_HANDSHAKE (JSON) ────────────────│
         │─────────────────── PAIRING_ACK (Mutual Save) ──────────────►│
         │                                                             │
         │ 3. Low-Power 24/7 Control Traffic (Calls, SMS, Heartbeats)  │
         │◄══════════════════ Bluetooth RFCOMM (SBMX) ════════════════►│
         │                                                             │
         │ 4. User Starts 4K Video Watch Party / Remote Screen / File  │
         │─────────────────── WIFI_ESCALATION_REQUEST ────────────────►│
         │◄────────────────── WIFI_CREDENTIALS_SHARE ──────────────────│
         │                                                             │
         │ 5. Form Wi-Fi Direct Group / Local Hotspot / LAN Socket     │
         │◄══════════════ High-Speed HTTP (:45456) / WS (:45457) ═════►│
         │                                                             │
         │ 6. Transfer Complete / 5m Idle -> Release Wi-Fi & Unbind    │
         │    bindProcessToNetwork(null) -> Return to BT RFCOMM        │
```

- **Strict Transport Honouring**:
  - When the user selects **Bluetooth** as the connection mode, `TransportRouter` stays strictly on Bluetooth RFCOMM (`BluetoothRfcommTransport`) and does not trigger background Wi-Fi scans unless an explicit high-bandwidth escalation action occurs.
  - When **Wi-Fi / LAN** is selected, `WifiDirectTransport` and `LanDiscoveryAndTcpTransport` run active NSD/mDNS discovery (`_syncbridge._tcp.`) and Wi-Fi P2P peer discovery, including automatic soft-reset recovery if Android's `WifiP2pManager` returns `BUSY`.
- **Mutual QR Pairing (`WifiDirectQrPairingManager.kt`)**:
  - Uses `android.hardware.camera2` and ZXing `MultiFormatReader` for offline QR scanning.
  - Executes a two-way confirmation handshake so both the scanning device and the QR-displaying device register each other as trusted peers and transition to the connected workspace simultaneously.
- **`SBMX` RFCOMM Multiplexer (`transport/RfcommFrameMux.kt`)**:
  - Multiplexes control JSON packets, small binary thumbnails, and audio signaling over a single RFCOMM stream using magic header `"SBMX"`, stream channel IDs, sequence counters, and `XChaCha20-Poly1305` frame sealing (with a legacy plaintext fallback if a peer sends unframed JSON).
- **Safe Network Teardown (`bindProcessToNetwork(null)`)**:
  - Whenever a Wi-Fi Direct group or companion hotspot disconnects, `WifiDirectTransport` explicitly clears `ConnectivityManager.bindProcessToNetwork(null)` so the Android OS immediately restores normal cellular or home Wi-Fi internet routing.

---

### 2.3 3-Tier Battery, Thermal & "Backpack Mode" State Machine

`BackpackAndPowerManager.kt` and `power/OsPowerGateMonitor.kt` continuously evaluate idle time, battery level, charging state, and `PowerManager.OnThermalStatusChangedListener`:

```
┌──────────────────────┐    5 min idle (no bulk I/O)    ┌──────────────────────┐
│    TIER 1: ACTIVE    │───────────────────────────────►│   TIER 2: STANDBY    │
│ • BT + Wi-Fi Active  │                                │ • Drops Wi-Fi P2P    │
│ • 5s Heartbeat       │◄───────────────────────────────│ • Keeps BT RFCOMM    │
│ • Full Servers Ready │   File / Video / Cast Action   │ • 15s Heartbeat      │
└──────────┬───────────┘                                └──────────┬───────────┘
           │                                                       │
           │ Battery < 20% OR Thermal Throttle                     │ 30 min idle
           └──────────────────────────┐ ┌──────────────────────────┘
                                      ▼ ▼
                          ┌──────────────────────────┐
                          │ TIER 3: CONNECTED ECO    │
                          │ • Blocking BT Read Only  │
                          │ • 45s Keepalive          │
                          │ • <400ms Call/SMS Wakeup │
                          └──────────────────────────┘
```

---

### 2.4 Telecom, Dual-Persona Dialer, SMS/OTP & Voice Announcements

Coordinated across `TelecomAndTruecallerBridge.kt`, `service/BridgeInCallService.kt`, `CallNotificationListener.kt`, `PersonalDataSyncManager.kt`, `telephony/RealTimeSmsAndCallLogObserver.kt`, `telephony/SimCapabilityDetector.kt`, and `audio/VoiceAnnouncementEngine.kt`:

1. **Per-Peer Isolation (`peerId` Partitioning)**:
   - Every mirrored notification, synced SMS thread, call log entry, and contact record in `PersonalDataSyncManager` is tagged with the originating `peerId`. Switching active peers in the UI filters all views to that specific device's data.
2. **SIM-less Tablet Detection & Default Remote SIM Routing**:
   - `SimCapabilityDetector` checks hardware telephony features and active SIM state (`TelephonyManager.SIM_STATE_READY`).
   - When placing a call or sending an SMS from a secondary device (or SIM-less tablet), the command is dispatched to the remote primary phone, which automatically uses its default voice/SMS SIM (or a user-selected dual-SIM slot when specified).
3. **4-Layer Call Control Fallback Chain**:
   - **Layer 1 (`BridgeInCallService`)**: Direct `Call.answer()` / `Call.disconnect()` / audio route switching when SyncBridge holds the Default Dialer role.
   - **Layer 2 (`CallNotificationListener` PendingIntent Cache)**: Triggers the system dialer's own Answer/Decline notification action `PendingIntent`s captured from incoming call notifications.
   - **Layer 3 (`TelecomManager`)**: Invokes `TelecomManager.acceptRingingCall()`, `endCall()`, and `placeCall(uri, extras)` with resolved `PhoneAccountHandle`.
   - **Layer 4 (`Intent.ACTION_CALL` / `SmsManager`)**: Direct telephony intent for outgoing calls and `SmsManager.getDefault()` (or `createForSubscriptionId()`) for multi-part SMS sending (`sendMultipartTextMessage`).
4. **Spoken Caller ID & SMS-to-Voice (`VoiceAnnouncementEngine.kt`)**:
   - Uses Android `TextToSpeech` with transient audio ducking (`AudioFocusRequest`) to speak incoming caller names/numbers and optionally read incoming SMS messages aloud on receiver devices or connected headphones.

---

### 2.5 Cinema Watch Party, Microsecond Clock Sync & Multi-Speaker Audio Studio

Implemented in `MultiSpeakerAudioEngine.kt`, `audio/MicrosecondClockSyncEngine.kt`, `audio/Media3WatchPartyPlayer.kt`, `audio/AdaptiveOpusCodecEngine.kt`, and `audio/SpatialAudioMixerEngine.kt`:

1. **NTP-Style Clock Synchronization (`MicrosecondClockSyncEngine`)**:
   - Computes round-trip network delay $\delta = (T_4 - T_1) - (T_3 - T_2)$ and clock offset $\theta = \frac{(T_2 - T_1) + (T_3 - T_4)}{2}$ using nanosecond monotonic clocks (`SystemClock.elapsedRealtimeNanos()`).
   - Maintains a statistical median/min-RTT window to reject Wi-Fi jitter spikes.
2. **2-Tier Pitch-Preserving Drift Correction (`Media3WatchPartyPlayer`)**:
   - Compares the receiver's local `ExoPlayer.currentPosition` against the host's projected position $P_{\text{target}} = P_{\text{host}} + (T_{\text{now}} - T_{\text{host}} - \theta)$:
     - **Drift `< 25 ms`**: No action (prevents micro-oscillation).
     - **Drift `25 ms – 150 ms` (Tier 1 Smooth Nudge)**: Sets `PlaybackParameters(speed = 0.97f..1.03f, pitch = 1.0f)` so Media3 time-stretches audio smoothly without pitch distortion.
     - **Drift `> 150 ms` (Tier 2 Hard Lock)**: Performs an immediate `seekTo(targetMs)` and resets playback speed to `1.0f`.
3. **Live System Audio, Microphone & Walkie-Talkie Pipeline**:
   - Captures internal playback via `AudioPlaybackCaptureConfiguration` (Android 10+) or voice via `AudioRecord`, frames low-latency packets with `AdaptiveOpusCodecEngine`, applies 2D spatial gain/delay via `SpatialAudioMixerEngine`, and renders via `AudioTrack.MODE_STREAM` using `PERFORMANCE_MODE_LOW_LATENCY`.

---

### 2.6 Embedded Local Servers (HTTP Media, WebSocket Screen, Proxy/VPN & FTP)

| Server / Service | Default Port | Core Class | Primary Function |
|---|---|---|---|
| **NanoHTTPD File & Media Server** | `TCP :45456` | `AuthenticatedNanoHttpServer.kt` / `RemoteFileAndStreamServer.kt` | JSON directory listing (`/api/files`), file download/upload, `HTTP 206` byte-range video streaming, WebP thumbnails, and `/drop` browser portal |
| **Remote Screen WebSocket Server** | `TCP :45457` | `RemoteScreenWebSocketServer.kt` / `RemoteScreenViewerClient.kt` | Streams `MediaProjection` screen frames to native or web viewers and receives normalized touch/swipe/key events for `AutoBypassAccessibilityService` injection |
| **Companion Internet Proxy & VPN** | `TCP :45458` | `InternetShareProxyServer.kt` / `CompanionInternetVpnService.kt` | HTTP `CONNECT` & SOCKS5 proxy on host phone paired with `VpnService` tunnel on companion device |
| **Standalone FTP Share Server** | `TCP :2121` | `StandaloneFtpShareServer.kt` | Standard FTP control/passive-data server for third-party file managers and desktop OS clients |

---

### 2.7 Bluetooth Audio Accessories & Desktop / AR Extensions

- **Bluetooth Audio Accessory Hub (`HeadphoneMultipointController.kt`, `BluetoothAudioAccessoryDetector.kt`, `RealmeRfcommProtocolAdapter.kt`)**:
  - Tracks real-time `BluetoothA2dp` and `BluetoothHeadset` connection states and battery levels (`ACTION_BATTERY_LEVEL_CHANGED` / reflection).
  - Clears active accessory state immediately on `ACTION_ACL_DISCONNECTED`.
  - Runs RFCOMM socket connections on `Dispatchers.IO` with a `2500ms` timeout (`withTimeoutOrNull`) to send vendor ANC/Transparency frames without blocking the UI thread, and reports `ancSupported = false` when connected to standard A2DP headphones that lack vendor RFCOMM SPP channels.
- **Desktop Presentation & AR Glasses (`CableDesktopPresentationEngine.kt`, `ArGlassesImuTracker.kt`, `SmartWebcamCameraEngine.kt`)**:
  - Renders a multi-window secondary display environment over HDMI/DisplayPort (`Presentation` API) and streams 6-DoF quaternion rotation vectors from `Sensor.TYPE_GAME_ROTATION_VECTOR` for AR glasses virtual screen pinning.

---

### 2.8 Security, Encryption & Financial App Protection Layer

- **Cryptographic Stack (`security/`)**:
  - `PairingCryptoEngine.kt` (`X25519` ECDH + `Ed25519` signatures via Google Tink / JCA fallback).
  - `LinkSealAndRatchetEngine.kt` & `XChaCha20Poly1305Engine.kt` (symmetric AEAD encryption and per-message key ratcheting).
  - `DeviceTlsKeystore.kt` (self-signed EC P-256 certificate generation and `PinnedDeviceTrustManager` TOFU fingerprint storage).
  - `ResourceTokenSealer.kt` (HMAC-SHA256 time-windowed tokens for HTTP media URLs).
- **Banking App Foreground Pause Guard (`BankingAppPauseGuard.kt`)**:
  - Watches active foreground window packages and immediately suspends `MediaProjection` screen streaming, microphone capture, and remote gesture injection whenever any of 35+ banking, UPI, payment wallet, or authenticator apps is on screen.

---

## 3. Open-Source Packages & Libraries Used

In accordance with project documentation standards, below is the complete reference of open-source packages and libraries compiled into SyncBridge:

| Package / Library | Artifact Coordinate | Version | Role in Working Model |
|---|---|---|---|
| **Jetpack Compose BOM** | `androidx.compose:compose-bom` | `2024.09.00` | Declarative UI toolkit, Material 3 components, adaptive `WindowSizeClass`, and canvas rendering |
| **Material Icons Extended** | `androidx.compose.material:material-icons-extended` | `1.7.0` (via BOM) | Vector icon symbols across navigation, comms, media, and settings |
| **AndroidX Core KTX** | `androidx.core:core-ktx` | `1.18.0` | Core OS extensions, `FileProvider`, notification builders, and permission helpers |
| **AndroidX Activity Compose** | `androidx.activity:activity-compose` | `1.10.1` | `enableEdgeToEdge()`, `BackHandler`, and Compose activity hosting |
| **AndroidX Lifecycle** | `androidx.lifecycle:lifecycle-runtime-compose` / `viewmodel-compose` | `2.8.7` | Lifecycle-aware `StateFlow` collection and `ViewModel` state retention |
| **Kotlinx Coroutines** | `org.jetbrains.kotlinx:kotlinx-coroutines-android` / `core` | `1.10.2` | Asynchronous socket I/O loops, audio DSP workers, and reactive state flows |
| **Kotlinx Serialization JSON** | `org.jetbrains.kotlinx:kotlinx-serialization-json` | `1.8.1` | Serialization of `ControlPacket` envelopes and persisted settings |
| **AndroidX Media3 (ExoPlayer)** | `androidx.media3:media3-exoplayer` / `ui` / `session` / `common` | `1.6.1` | Synchronized Cinema Watch Party video/audio playback and pitch-preserving speed nudging |
| **NanoHTTPD** | `org.nanohttpd:nanohttpd` | `2.3.1` | Embedded HTTP server (`:45456`) for directory browsing, `/drop` portal, and `HTTP 206` byte-range streaming |
| **Java-WebSocket** | `org.java-websocket:Java-WebSocket` | `1.5.7` | Low-latency WebSocket server/client (`:45457`) for remote screen streaming and touch injection |
| **ZXing Core** | `com.google.zxing:core` | `3.5.3` | Offline QR code bitmap generation and camera QR matrix decoding |
| **Google Tink Android** | `com.google.crypto.tink:tink-android` | `1.15.0` | Cryptographic primitives (`X25519`, `Ed25519`, `HKDF`, `XChaCha20-Poly1305`) |
| **AndroidX CameraX** | `androidx.camera:camera-core` / `camera2` / `lifecycle` / `view` | `1.5.0` | Bundled for `SmartWebcamCameraEngine` auto-framing (currently unreferenced by active UI navigation) |
| **Desugar JDK Libs** | `com.android.tools:desugar_jdk_libs` | `2.0.4` | Java 8+ API compatibility down to Android 8.0 (`minSdk 26`) |
| **JUnit 4 & Robolectric** | `junit:junit` / `org.robolectric:robolectric` | `4.13.2` / `4.16.1` | Local JVM unit testing and headless Android framework simulation |
