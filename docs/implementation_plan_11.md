# Implementation Plan 11: SyncBridge Unified Ecosystem Upgrade
### Universal Bluetooth Audio Accessory Control, PXS 4-Modality Desktop & Remote Screen Control, Zero-Trust Cryptography, and Dual-Radio Offline Mesh

This plan synthesizes all five engineering blueprints (`realme_buds_protocol_and_control.md`, `PXS_Desktop_Complete_Rebuild_Guide.md`, `Smart_Connect_Architecture_and_Rust_Engine.md`, `mobile_to_mobile_remote_ecosystem_blueprint.md`, and `mobile_to_mobile_security_mesh_webclient_deepdive.md`) and **superimposes** them cleanly onto the existing `com.omni.syncbridge` codebase. Existing SyncBridge subsystems that are partially implemented are upgraded to full production depth, while new subsystems are added as small, modular, cleanly separated UI and engine files.

---

## User Review & Critical Decisions

> [!IMPORTANT]
> All architectural preferences below were confirmed and extended to incorporate the complete **PXS Desktop** 4-modality projection stack and per-file superimposition strategy:

- **Confirmed Decision 1 — All Four Pillars + PXS Desktop Superimposition in Phased Milestones**: Deliver all five blueprints across 4 verifiable build milestones so the app compiles and runs cleanly after every single milestone with zero black-screen regressions.
- **Confirmed Decision 2 — Bluetooth-Only Audio Accessory Detector + Full Realme Protocol + Pluggable Multi-Brand Registry**: Strictly filter headphone/neckband/earbud detection to Bluetooth audio classes/profiles, ship complete local RFCOMM Channel 15 control for **realme Buds Wireless 5 ANC** (`051412`) and **realme Buds T200 Lite** (`065052`), ship a **Generic Bluetooth Audio** fallback adapter, and architect a pluggable **Adapter Registry** with reserved extension slots for future **Sony MDR**, **Samsung Galaxy Buds**, and **Nothing / CMF** adapters.
- **Confirmed Decision 3 — Dual Remote Screen Control + PXS Desktop 4 Projection Modalities**: Upgrade SyncBridge's existing `UniversalCastEngine` and `AutoBypassAccessibilityService` to deliver:
  1. **Native Android-to-Android Remote Screen & Touch Control** (`MediaCodec` H.264 decoder + `SurfaceView` touch injection + `AudioTrack` PCM),
  2. **Zero-Install Browser WebClient / AnyScreen** (`wss://:8765` + HTTP `:8766` WebCodecs canvas + 64KB chunked file drop),
  3. **Physical Cable (`DP Alt / HDMI`) & DirectScreen Floating Window Manager** (`android.app.Presentation`, resize/snap zones, task dock, rate-independent multi-touch trackpad), and
  4. **AR Smart Glasses 3DoF Spatial Anchor** (`USB HID` Viture `0x35ca` / XREAL `0x3318` 250Hz IMU quaternion tracker with dynamic gravity SLERP).
- **Confirmed Decision 4 — Zero-Trust Security & Dual-Radio Offline Mesh**: Upgrade SyncBridge's LAN TCP, Bluetooth RFCOMM, BLE Beacon, and Notification layers with Hardware `AndroidKeyStore` EC mTLS, mutual pinned certificates, HMAC-SHA256 cert-bound challenge-response, 40-digit Canonical Safety Numbers, rotating HKDF Blind Tags, BLE Insecure L2CAP CoC (`LinkSeal`), Wi-Fi Aware (NAN) coordination + ephemeral NDP, and X3DH + Double Ratchet Store-and-Forward Offline Mesh Chat.

---

## 1. Overview, Superimposition Audit & Platform Boundaries

### 1.1 Superimposition Strategy: What SyncBridge Already Has vs. What Gets Upgraded or Added

SyncBridge already includes a strong foundation across transport, audio, cast, clipboard, notifications, and adaptive UI. Rather than creating parallel duplicate features, Plan 11 **superimposes** the new capabilities directly onto existing architecture:

| Existing SyncBridge Subsystem | Current Capability Level | Plan 11 Superimposition / Upgrade Action |
|---|---|---|
| **Bluetooth Headphone Control** (`HeadphoneMultipointController`) | Manages OS A2DP/HFP proxies and Single-Point call handoff only; no vendor RFCOMM protocol, no ANC/EQ/touch remapping, no dedicated device card. | **UPGRADE + EXTEND**: Keep OS A2DP/HFP handoff as the fallback layer, add a dedicated **Bluetooth-Only Audio Detector**, pluggable **Multi-Brand Adapter Registry**, full **Realme RFCOMM Ch.15** engine, and coordinate Realme hardware multipoint swaps (`0x0429`) with call handoff. |
| **Universal Cast & Desktop** (`UniversalCastEngine`, `HardwareCastCodecPipeline`) | Supports Google Cast V2, Miracast RTSP, and basic `VirtualDisplay`; lacks browser WebCodecs streaming, live touch-back control, PXS floating WM, DP Alt `Presentation`, AR Glasses IMU, and Smart Webcam EMA framing. | **UPGRADE + EXTEND**: Upgrade `MediaCodec` to low-latency Annex-B (`0x00`/`0x01`/`0x02`/`0x11`), add WSS `:8765` + Browser WebClient `:8766`, Native Android H.264 Touch Viewer, PXS 4-Modality Desktop (`Presentation`, `DirectScreen`, `AnyScreen`, `AR Glasses 3DoF`), rate-independent Virtual Trackpad, and AOSP Lenovo/Samsung bypass advisor. |
| **Accessibility Service** (`AutoBypassAccessibilityService`) | Handles Truecaller scraping, Quick Settings hotspot toggle, and `BankingAppPauseGuard`; does not yet dispatch remote taps, swipes, scrolls, global keys, or IME text. | **UPGRADE**: Enable `flagInputMethodEditor`, add full `executeRemoteInputCommand()` (`dispatchGesture` tap/touch/swipe/scroll, global nav keys, API 33+ IME `commitText` + API 29–32 fallback, call button label clicker) strictly guarded by `BankingAppPauseGuard`. |
| **LAN & Bluetooth Transports** (`LanDiscoveryAndTcpTransport`, `BluetoothRfcommTransport`, `BleRoleBeaconAndHandoverManager`) | Plain TCP sockets, plaintext UDP discovery beacons, raw JSON-line RFCOMM, basic BLE role beacons; no hardware mTLS, no Blind Tags, no BLE L2CAP CoC, no Wi-Fi Aware NAN. | **UPGRADE + EXTEND**: Wrap LAN TCP in Hardware KeyStore mTLS + pinned cert verification, add rotating HKDF Blind Tags to beacons, add RFCOMM channel multiplexing + `LinkSeal`, and add parallel **BLE Insecure L2CAP CoC** + **Wi-Fi Aware NAN** transports for offline mesh. |
| **Clipboard & Quick Share** (`ClipboardAndQuickShareManager`) | Two-way SHA-256 loop-guarded clipboard sync + NanoHTTPD QR share; does not yet accept browser WebClient drag-and-drop file chunks or live WSS clipboard push. | **UPGRADE**: Add PXS 64KB `FileDropEnvelope` reassembly from WebClient/AnyScreen and live WSS clipboard sync bridge. |
| **Notifications, Calls & Walkie-Talkie** (`CallNotificationListener`, `WalkieTalkieController`) | Captures Truecaller/Dialer Answer & Decline intents and `RemoteInput` replies; Walkie-Talkie works over active LAN/BT only. | **UPGRADE**: Enforce `.setLocalOnly(true)` anti-loop guard, add remote ringer mute (`STREAM_RING`), add Accessibility fallback for call actions, and allow 16kHz 200ms Walkie-Talkie voice clips to relay over Offline Mesh. |
| **Devices UI, Comms UI & Settings Help** (`OverviewScreen`, `DeviceWorkspaceScreen`, `CommsHubScreen`, `VisualHelpGuideModal`) | Phone/tablet peers only; Comms has Recents/Contacts/SMS; Help Guide covers existing features. | **UPGRADE + EXTEND**: Add **Bluetooth Audio Devices** section & Bluetooth-only detector inside Add Device, new **Audio Accessory Workspace**, **Remote Control Viewer**, **PXS Desktop / Trackpad**, **Offline Mesh Chat**, **Safety Number Verification Modal**, and full **Settings Help Guide** entries while preserving minimalist UI (no sub-heading clutter). |

### 1.2 Unrooted Android Platform Boundaries (Audit Ground Truth)

From the bytecode disassembly in `Smart_Connect_Architecture_and_Rust_Engine.md` and `PXS_Desktop_Complete_Rebuild_Guide.md`, three vendor features cannot execute on unrooted, non-OEM-signed APKs:
1. **`/dev/uinput` Kernel Input Injection**: Blocked by SELinux (`avc: denied` for `untrusted_app`). **SyncBridge Solution**: Use `AccessibilityService.dispatchGesture()` + Android 13+ `InputMethod` IME commit + PXS rate-independent virtual cursor/touchpad.
2. **Per-UID `CAPTURE_AUDIO_OUTPUT`**: Requires `signature|privileged` OS key. **SyncBridge Solution**: Use `AudioPlaybackCapture` (Android 10+ via `MediaProjection`) for clean internal audio mirroring.
3. **Foreign-App `ActivityOptions.setLaunchDisplayId()`**: Blocked by `ActivityTaskSupervisor.canLaunchOnDisplay()` without `INTERNAL_SYSTEM_WINDOW`. **SyncBridge Solution**: Run PXS-style 100% userland `android.app.Presentation` + `DirectScreen` floating Compose workspace, plus built-in AOSP Developer Options / ADB / Shizuku bypass instructions (`force_desktop_mode_on_external_displays = 1`, `enable_freeform_support = 1`, `force_resizable_activities = 1`) for Lenovo ZUI tablets and Samsung DeX devices.

---

## 2. Detailed Feature Breakdown & User Experience Design

### 2.1 Pillar 1 — Bluetooth-Only Audio Accessory Detector & Multi-Brand Hardware Controller

#### A. Bluetooth-Only Device Detection (`BluetoothAudioDetector`)
- **Strict Bluetooth Filtering**: Scans paired (`adapter.bondedDevices`) and active Bluetooth Classic/BLE discovery results, accepting **ONLY** devices whose `BluetoothClass.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO` (including `AUDIO_VIDEO_WEARABLE_HEADSET`, `AUDIO_VIDEO_HEADPHONES`, `AUDIO_VIDEO_HANDSFREE`, `AUDIO_VIDEO_PORTABLE_AUDIO`) OR whose SDP UUIDs advertise A2DP Sink (`0000110B`), HFP (`0000111E`), or vendor audio control UUIDs (such as Realme `0000079A-D102-11E1-9B23-00025B00A5A5`). Phones, tablets, laptops, watches, and Wi-Fi devices are strictly excluded from this detector.
- **Automatic Form-Factor & Brand Classification**:
  - Infers `NECKBAND`, `TWS_EARBUDS`, or `OVER_EAR_HEADPHONE` from device class, advertised name heuristics, and (once connected) exact vendor model handshake (`051412` -> `TYPE_NECK`, `065052` -> `TYPE_TWS`).
  - Matches MAC OUI / SDP UUID / model name against the **Pluggable Adapter Registry** so each candidate displays its detected protocol badge (e.g., `realme RFCOMM`, `Generic Bluetooth`, or `Future Adapter Slot: Sony / Samsung / Nothing`).

#### B. Pluggable Multi-Brand Adapter Registry (`AudioAccessoryAdapterRegistry`)
Designed explicitly so future vendor protocols drop in with zero changes to the detector, persistence store, ViewModel, or UI screens:
- **`AudioAccessoryProtocolAdapter` SPI Contract**:
  - Properties: `adapterId`, `brandLabel`, `priority`, `supportedUuids`, `namePatterns`
  - Discovery probe: `canHandle(candidate: BluetoothAudioCandidate): Boolean`
  - Session lifecycle: `connect(device: BluetoothDevice): Flow<AudioAccessoryLiveState>` and `disconnect()`
  - Standardized hardware commands returning `Result<Unit>`: ANC mode, Wind Noise Reduction, Vocal Boost, EQ preset, 10-band custom EQ, Dual-Device master switch, Paired host list query, Seamless secondary swap, Physical/Touch control mapping, Spatial Audio, Dynamic Bass (BassWave), Volume Enhancer, Game Mode, Auto-Answer, Earbud Fit Seal Test, Find Earbuds chime.
- **Registered Adapters & Reserved Future Slots**:
  1. **Active — `RealmeRfcommProtocolAdapter` (Priority 100)**: Complete binary protocol implementation for realme Buds Wireless 5 ANC (`051412`), realme Buds T200 Lite (`065052`), and other realme `VENDOR_TL` Channel 15 devices.
  2. **Reserved Extension Slots (Priority 90 — Descriptor Stubs Ready for Future Drop-In)**:
     - `SONY_MDR` (UUIDs `96CC203E-...` / `956C7B26-...`, WH/WF-1000XM series)
     - `SAMSUNG_BUDS` (RFCOMM SPP `00001101` + Samsung Galaxy Buds header `0xFD`/`0xFE`)
     - `NOTHING_CMF` (Fast Pair / Nothing Ear & CMF Neckband Pro RFCOMM UUID)
     *(Reserved descriptors allow the detector to accurately identify and tag these brands immediately while safely falling back to `GenericBluetoothAudioAdapter` until their dedicated protocol adapters are plugged in—never dead-end UI buttons!)*
  3. **Active Fallback — `GenericBluetoothAudioAdapter` (Priority 10)**: Always available for any standard Bluetooth headphone, neckband, or earbud—provides A2DP/HFP connect/disconnect, OS battery percentage telemetry, active audio routing/multipoint handoff, and media volume control.

#### C. Unbreakable Realme RFCOMM Engine (`RealmeProtocolFraming` + `RealmeRfcommProtocolAdapter`)
100% pure Kotlin Coroutines port of the hardened Rust client from `realme_buds_protocol_and_control.md`:
- **Transport Binding**: Connects via `device.createRfcommSocketToServiceRecord(UUID("0000079A-D102-11E1-9B23-00025B00A5A5"))` with automatic fallback to RFCOMM Channel 15 reflection (`createRfcommSocket(15)`) for firmware that omits SDP advertisements.
- **Binary Wire Framing (`0xAA` + VarInt)**:
  - Format: `[0xAA][VarInt TotalLen = 7 + PayLen][0x00 Slice][0x00 Reserved][Cmd LE 2B][Seq 1B][PayLen LE 2B][Payload]`
  - Resilient stream buffer parser handles fragmented TCP/RFCOMM reads and resyncs on `0xAA`.
- **Anti-Drop Watchdog & Concurrency Architecture**:
  - **Sub-Millisecond Autonomous Responder**: Dedicated `Dispatchers.IO` reader intercepts incoming firmware challenges before queueing:
    - `CMD 0x0500` (3-Second Firmware Watchdog) -> immediately writes `0x8500` + `[0x00]` + 4-byte LE Unix epoch seconds in `<1ms` so firmware never drops the link.
    - `CMD 0x050C` (App Check) -> replies `0x850C` + `[0x00, 0x01, 0x00]`.
    - `CMD 0x051C` (Capability Check) -> replies `0x851C` + `[0x00, 0x00, 0x00]`.
    - `CMD 0x0502` (Find My Phone Trigger) -> emits `findPhoneRinging = (payload[0] == 0x05)` to ring/stop phone alarm and replies `0x8502` + `[0x00]`.
  - **Atomic Sequence Dispatcher**: `ConcurrentHashMap<Pair<Int, Int>, CompletableDeferred<RealmeFrame>>` maps `(cmd or 0x8000, seq)` with per-command timeouts so async events never collide with synchronous commands.
  - **Periodic Liveness Heartbeat**: Sends `CMD 0x0109` (Wearing Status Query) every 20 seconds to prevent Android Doze / Bluetooth ACL idle teardown.
  - **Wear-Detection Error Guard**: Detects firmware error `0x0E` (`ERR_NOT_IN_EAR`) on ANC commands and surfaces a clear inline message ("Put earbuds in ear to change ANC") instead of failing silently.
- **Complete Model-Aware Hardware Controls**:
  - **Handshake & Auto-Detect**: `0x0100` (Handshake) -> `0x0103` (Product ID, reversed 3-byte hex `051412` vs `065052`) -> `0x0200` + `0x0205` (Subscribe to Push `0x01` Battery, `0x02` Wearing, `0x03` ANC, `0x04` Fit Test, `0x05` Game Mode, `0x06` Dual Devices).
  - **Battery Telemetry (`0x0106` / Push `0x01`)**: Decodes single Neckband battery (`level = raw & 0x7F`, `charging = (raw & 0x80) != 0`) OR Tri-Unit TWS Left (`0x01`), Right (`0x02`), Case (`0x03`).
  - **Active Noise Cancellation (`0x010C` / `0x0404`, Wireless 5 ANC)**: `Off (0x01)`, `Transparency (0x02)`, `Light (0x04)`, `Moderate (0x10)`, `Deep (0x08)`, `Smart (0x20)` + Wind Noise Reduction (`0x0403 [0x22, val]`) + Vocal Boost (`0x0403 [0x23, val]`).
  - **Equalizer & 10-Band Custom Curve (`0x010F`, `0x0406`, `0x0418`)**: Presets (`Original 0x00`, `Clear Vocals 0x01`, `Pure Bass 0x02`, `Deep Bass 0x03`, `Custom 0x04`) + 10 bands (`31Hz, 62Hz, 125Hz, 250Hz, 500Hz, 1kHz, 2kHz, 4kHz, 8kHz, 16kHz`) clamped `-6dB..+6dB`.
  - **Multipoint Dual-Device Manager (`0x0403 0x11`, `0x0413`, `0x0112`, `0x0429`)**: Master toggle + live paired history table (reversed 6-byte MAC decoding, `ThisDevice` lock guard, `Connected`, `NotConnected`) + **1-Tap Seamless Secondary Swap** (disconnect old secondary `0x02`, connect new target `0x01`, keeping host phone uninterrupted).
  - **Button & Touch Remapping (`0x0108` / `0x0401`)**:
    - Neckband (`051412`): MFK button (`0x04`) 1x/2x/3x/1s hold + Auto-Answer (`0x0403 0x08`) + Find My Phone (`0x0403 0x26`).
    - TWS (`065052`): Left (`0x01`) & Right (`0x02`) 2x/3x/1s hold + **Dual-Touch Simultaneous 1s Hold (`[0x03, 0x04, 0x11]`)** for Game Mode toggle!
  - **Audio Enhancements & Diagnostics**: Game Mode (`0x0403 0x06`), Volume Enhancer (`0x0407`), Spatial Audio 360° (`0x0403 0x1B` + `0x041E 0x00`), Dynamic Audio BassWave 1–5 (`0x0403 0x1D` + `0x041B [0xFB, 0x05, 1..5]`), Earbud Fit Seal Test (`0x0405 0x01` + Push `0x04` L/R seal result), Find Earbuds (`0x0400`).

---

### 2.2 Pillar 2 — PXS Desktop 4-Modality Projection, Remote Screen Control & Browser WebClient

#### A. Phone-to-Phone Remote Screen Casting & Touch Control (Native + Browser WebClient)
- **Host Media Pipeline (`RemoteScreenWebSocketServer` + upgraded `HardwareCastCodecPipeline`)**:
  - Uses `MediaProjection` -> `VirtualDisplay` -> `MediaCodec` H.264 encoder tuned for low latency (`KEY_LOW_LATENCY = 1` on API 30+, `KEY_MAX_FPS_TO_ENCODER = 60f`, `KEY_REPEAT_PREVIOUS_FRAME_AFTER = 100_000L`, `AVCProfileMain`, 6 Mbps CBR, 2s I-frame interval).
  - Streams binary frames over TLS WebSocket (`wss://<IP>:8765`) using the exact 9-byte header: `[Type: 1B (0x00=SPS/PPS Config, 0x01=Keyframe, 0x02=Delta, 0x11=AudioPCM)][TimestampMs: 4B BE][Length: 4B BE][Payload]`.
  - Streams live internal audio via `AudioPlaybackCapture` (`44.1kHz`/`48kHz` 16-bit Stereo PCM) on frame type `0x11`.
  - Runs an embedded HTTP/HTTPS static endpoint (`:8766`) serving a self-contained, responsive HTML5/JS **WebCodecs Browser Client** (`VideoDecoder` on `<canvas>` + Web Audio API playback + pointerdown/move/up touch & keyboard forwarding + 64KB chunked drag-and-drop file upload).
- **Host Touch & Input Execution (Upgraded `AutoBypassAccessibilityService`)**:
  - Adds `flagInputMethodEditor` to `accessibility_service_config.xml`.
  - Executes JSON commands received over WSS: `tap`, live `touch` (`down`/`move`/`up`/`cancel` continuous stroke or segmented gesture), `swipe`, `scroll`, `key` (`back`, `home`, `recents`, `notifications`, `quick_settings`, `power`), and `text` (API 33+ `inputMethod.currentInputConnection.commitText()` with API 29–32 `ACTION_SET_TEXT` fallback).
  - Strictly checks `BankingAppPauseGuard` on every frame and input command so sensitive banking/UPI screens automatically blank video and block remote input!
- **Native Android Client (`NativeRemoteViewerClient` + `RemoteScreenViewerScreen`)**:
  - Connects over pinned TLS WebSocket (`wss://`), feeds `0x00` SPS/PPS into hardware `MediaCodec` H.264 decoder bound directly to a `SurfaceView`, plays `0x11` PCM frames via low-latency `AudioTrack`, scales finger `MotionEvent` coordinates to host display dimensions, and provides a minimalist collapsible floating pill (`Back`, `Home`, `Recents`, `Lock`, `Keyboard`, `Mute`, `Close`).

#### B. PXS Desktop 4-Modality Projection Stack & Smart Connect Userland Tools
Superimposed directly into SyncBridge's Cast & Desktop workspace:
1. **Physical Cable Projection (`DP Alt Mode / HDMI`)**:
   - `DesktopPresentationManager` listens via `DisplayManager.DisplayListener` for hotplugged external displays (`Display.FLAG_PRESENTATION`), attaches a userland `android.app.Presentation` hosting SyncBridge's Compose Floating Window Manager + auto-hide Task Dock, and flips the phone screen into a **Rate-Independent Multi-Touch Trackpad**.
2. **AnyScreen Browser Projection**:
   - Shares the `:8765` / `:8766` server with a 6-character pairing code (`SB-XXXX`), supporting both full screen mirroring AND headless `VirtualDisplay` (`1920x1080`) presentation with framed 64KB `FileDropEnvelope` file drops straight into `ClipboardAndQuickShareManager`.
3. **DirectScreen On-Device Floating Window Mode**:
   - Launches the PXS floating window workspace directly on a tablet or phone screen with full 2D geometry (`Rect`, 8-edge `ResizeZone`, `WindowSnapZone` Left/Right/Top/Bottom/Maximize, z-order stacking, and Task Dock)—allowing instant desktop multitasking on Lenovo/Samsung tablets without vendor firmware locks.
4. **AR Smart Glasses 3DoF Spatial Anchor (`ArGlassesImuTracker`)**:
   - Monitors `UsbManager` for **Viture** (`VID 0x35ca`) and **XREAL** (`VID 0x3318`) glasses, claims Interface 2 Interrupt IN endpoint, polls 64-byte HID IMU reports at `250 Hz` (`dt = 0.004s`), runs quaternion integration with near-zero division guard (`omega_norm > 1e-6`) and dynamic gravity vector SLERP alignment (`norm_accel in 8.5..11.2`, `alpha = 0.015`), computes the 3DoF `viewMatrix` (`R(q)^-1 * T(0, 0, -distance)`), and offers a 1-tap **Recenter** button.
5. **Rate-Independent Virtual Trackpad & Smart Webcam**:
   - **`TouchpadGestureRecognizer`**: Normalizes velocity by `dt_ms` clamped to `4.0..50.0ms` (`20Hz–250Hz` display-rate independence) with non-linear acceleration (`1.0 + min(v / 0.8, 2.5)`), 1-finger tap = Left Click, 2-finger tap = Right Click, 2-finger drag = Scroll, 2-finger pinch = Zoom.
   - **`SmartWebcamTracker`**: EMA-smoothed (`alpha = 0.15`) normalized `[0.0..1.0]` face-box centering and `[1.0x..3.0x]` auto-zoom targeting 35% frame width for CameraX remote webcam streaming.
   - **Lenovo ZUI / Samsung DeX Wireless Desktop Helper**: Auto-detects tablet/OEM properties and offers 1-tap Developer Options deep-link + copyable ADB/Shizuku commands to unlock AOSP wireless freeform desktop.

---

### 2.3 Pillar 3 — Zero-Trust Cross-Medium Cryptography & Hardened Pairing

Superimposed across SyncBridge's existing pairing, LAN TCP, WSS, Bluetooth RFCOMM, and BLE layers:
- **Layer 1 — Transport Link Security (`DeviceTlsKeystore`)**:
  - Generates a persistent hardware-backed EC keypair & self-signed X.509 certificate inside `AndroidKeyStore` (`alias = "syncbridge-p2p-tls"`).
  - Upgrades `LanDiscoveryAndTcpTransport` and `RemoteScreenWebSocketServer` to TLS 1.2/1.3 using `PinnedDeviceTrustManager` (verifies exact encoded peer certificate bytes for paired devices; blocks silent MITM certificate replacement with an explicit security alert).
  - Upgrades `BluetoothRfcommTransport` with optional `[Channel UUID 16B][Length 4B BE][Payload]` logical channel multiplexing + `LinkSeal` encryption.
- **Layer 2 — MITM-Resistant Pairing & Anonymous Discovery (`PairingCryptoEngine`)**:
  - **HMAC-SHA256 Cert-Bound Challenge-Response**: Server sends 32-byte `SecureRandom` hex nonce; client computes `HMAC-SHA256(sharedSecret, "$nonce|$serverCertSha256")` verified in constant time via `MessageDigest.isEqual`.
  - **40-Digit Canonical Safety Numbers**: Canonically sorts `deviceId|pubKeyHex` for both peers, hashes with SHA-256, and formats 8 groups of 5 digits (`34211 98402 ...`) plus a scannable QR code in `SecurityVerificationDialog`.
  - **Rotating HKDF Blind Tags**: Derives ephemeral 8-byte tags per 60-second time slot (`HKDF-SHA256` with `±1` slot clock-drift matching) embedded into BLE & UDP beacons so passive scanners cannot track user devices across venues.
- **Layer 3 — Application E2E Encryption (`LinkSealAndRatchetEngine`)**:
  - **`LinkSeal`**: Wraps pairless BLE L2CAP frames in `ChaCha20-Poly1305` with a 12-byte nonce (`[4B "SBRG" salt | 8B monotonic seq]`) rejecting replayed or out-of-order frames (`seq < expected`).
  - **X3DH + Signal Double Ratchet + Ed25519**: Bootstraps pairwise sessions via 3-DH `X25519` (`DH1`, `DH2`, `DH3` -> HKDF root key), advances symmetric chain keys (`mk` / `ck`) per message for forward secrecy, and signs every mesh envelope with `Ed25519`.

---

### 2.4 Pillar 4 — Dual-Radio Offline Multi-Hop Mesh Chat & Communications Upgrades

- **Simultaneous Zero-Infrastructure Radios**:
  - **BLE Insecure L2CAP CoC (`BleL2capMeshTransport`, API 29+)**: Opens `listenUsingInsecureL2capChannel()`, advertises the dynamic `psm` + 8-byte `BlindTag` via `BleRoleBeaconAndHandoverManager`, connects via `createInsecureL2capChannel(psm)` with **zero Android OS pairing popups**, and seals every frame with `LinkSeal`.
  - **Wi-Fi Aware / NAN (`WifiAwareNanTransport`, API 29+)**: Gracefully checks `PackageManager.FEATURE_WIFI_AWARE`. Runs a two-plane architecture to respect Android's `maxNdiInterfaces == 1` limit:
    1. *Coordination Plane*: Zero-data-path `DiscoverySession.sendMessage()` (~255 bytes) exchanging `StoreDigest` vector clocks.
    2. *Ephemeral Data Plane*: On-demand `WifiAwareNetworkSpecifier` link-local IPv6 TCP socket spun up only when missing messages exist, then released immediately.
- **Store-and-Forward Epidemic Mesh Router (`OfflineMeshRouter`)**:
  - Wire envelope (`Magic 0x5342`, Version, TTL, Type, PayloadLen, SenderNodeId, RecipientNodeId, RatchetPubKey, Ciphertext, Ed25519 Sig).
  - Exchanges `StoreDigest(nodeId, clockVersion, carriedMessageIds)` to transfer only missing encrypted envelopes (`carried - neighbor`).
  - Maintains LRU `SeenSet` SHA-256 hash cache and enforces `MAX_HOPS = 7` to eliminate broadcast storms.
  - Supports ephemeral typing indicators (`3s` inactivity auto-cancel, `5s` TTL, does not advance ratchet) and 16kHz 200ms Walkie-Talkie PTT voice chunks relayed hop-by-hop.
- **Notification & Call Control Enhancements**:
  - Enforces `.setLocalOnly(true)` on all mirrored notifications to prevent echo loops, adds remote ringer mute (`AudioManager.STREAM_RING`), and wires Accessibility label-click (`Answer`/`Decline`) as a fallback if notification actions are unavailable.

---

## 3. Visual Design, Minimalist UI Standards & Adaptive Layouts

- **Minimalist Anti-Clutter Rule**: Zero redundant sub-heading lines beneath buttons, section titles, or controls. Use crisp Material 3 iconography, concise 1–2 word labels, monospace numeric telemetry badges (`85%`, `45ms`, `-3dB`), and move all detailed button/feature descriptions into the expandable **Help Guide** in **Settings**.
- **Theme & Typography Continuity**:
  - Preserves SyncBridge's existing **Auto / Light / AMOLED Dark** theme toggle, **Dynamic Color** toggle, and **Normal / Bold / Premium** font presets inside Settings.
  - Uses semantic `MaterialTheme.colorScheme` tokens (`primary` Electric Cyan, `secondary` Slate, `tertiary` Mint Telemetry, layered `surfaceContainer*` elevation)—zero hardcoded hex strings in Composables.
- **Mobile + Tablet/Desktop Optimization**:
  - **Compact (Phones)**: Edge-to-edge `Scaffold` with `WindowInsets.safeDrawing` and `navigationBarsPadding()`, minimum `48.dp` interactive touch targets, scrollable horizontal 10-band EQ sliders, and full-screen Remote Touch Viewer.
  - **Medium / Expanded (Tablets, Foldables, DeX/Desktop)**: `NavigationRail` + two-pane **List-Detail** splits (Devices roster on left -> Audio Accessory Workspace or Peer Workspace on right; Mesh Peer List on left -> E2E Chat thread on right), with `widthIn(max = 600.dp)` constraints on cards and hover pointer feedback.
- **Motion & States**: Spring (`spring()`) segmented pill transitions, `<250ms` `AnimatedVisibility` reveals, clear empty states (e.g., "No Bluetooth Audio Devices Added"), live connecting pulse indicators, and inline non-blocking error recovery banners.

---

## 4. Architecture Diagram & Open-Source Libraries Knowledge List

### 4.1 Unified System Architecture Diagram

```
┌─────────────────────────────────────────────────────────────────────────────────────────────────┐
│                         SYNCBRIDGE ADAPTIVE COMPOSE UI (Mobile / Tablet / DeX)                  │
│  ┌──────────────────┐  ┌─────────────────────────┐  ┌────────────────────┐  ┌────────────────┐  │
│  │ Devices & Add    │  │ Audio Accessory         │  │ Remote Screen &    │  │ Comms, Mesh &  │  │
│  │ • Peer Phones    │  │   Workspace (BT-Only)   │  │   PXS Desktop UI   │  │   Security     │  │
│  │ • BT Audio Cards │  │ • Battery (Neck / TWS)  │  │ • Native H.264     │  │ • E2E Mesh Chat│  │
│  │ • BT Audio Scan  │  │ • ANC / 10-Band EQ      │  │   Touch Viewer     │  │ • Safety Num   │  │
│  │                  │  │ • Multipoint / Gestures │  │ • WebClient QR     │  │ • Help Guide   │  │
│  └────────┬─────────┘  └────────────┬────────────┘  │ • Trackpad / 3DoF  │  └───────┬────────┘  │
└───────────┼─────────────────────────┼───────────────┴─────────┬──────────┴──────────┼───────────┘
            │                         │                         │                     │
            ▼                         ▼                         ▼                     ▼
┌─────────────────────────────────────────────────────────────────────────────────────────────────┐
│                      HYBRID TRANSPORT SERVICE & FEATURE COORDINATORS (StateFlow)                │
├─────────────────────────────┬─────────────────────────────────┬─────────────────────────────────┤
│ PILLAR 1: BT AUDIO ENGINE   │ PILLAR 2: REMOTE SCREEN & PXS   │ PILLAR 3 & 4: SECURITY & MESH   │
│                             │                                 │                                 │
│ BluetoothAudioDetector      │ RemoteScreenWebSocketServer     │ DeviceTlsKeystore (HW mTLS)     │
│  (Major.AUDIO_VIDEO only)   │  (WSS :8765 + WebCodecs :8766)  │ PairingCryptoEngine             │
│           │                 │           │                     │  (HMAC, 40-Digit Safety, Blind) │
│           ▼                 │           ▼                     │ LinkSealAndRatchetEngine        │
│ AudioAccessoryAdapter       │ NativeRemoteViewerClient        │  (ChaCha20, X3DH, DoubleRatchet)│
│   Registry (Pluggable SPI)  │  (MediaCodec + SurfaceView)     │           │                     │
│  ├► RealmeRfcommAdapter     │           │                     │           ▼                     │
│  │   (0xAA, Ch.15, <1ms     │ DesktopPresentationManager      │ OfflineMeshCoordinator          │
│  │    0x0500 watchdog)      │  (DP Alt / DirectScreen / WM)   │  ├► BleL2capMeshTransport       │
│  ├► [Reserved: Sony MDR]    │ ArGlassesImuTracker (USB HID)   │  │   (Insecure CoC + LinkSeal)  │
│  ├► [Reserved: Samsung]     │ SmartWebcamTracker (EMA Zoom)   │  ├► WifiAwareNanTransport       │
│  ├► [Reserved: Nothing]     │ AutoBypassAccessibilityService  │  │   (255B Coord + Ephem NDP)   │
│  └► GenericBtAudioAdapter   │  (dispatchGesture + IME + Guard)│  └► OfflineMeshRouter           │
│      + MultipointController │                                 │      (StoreDigest, SeenSet, 7h) │
└─────────────────────────────┴─────────────────────────────────┴─────────────────────────────────┘
```

### 4.2 Open-Source Packages & Libraries Knowledge List

| Library / Package | License | Status in SyncBridge | Purpose in Plan 11 |
|---|---|---|---|
| **Jetpack Compose + Material 3 + WindowSizeClass** (`androidx.compose.*`) | Apache 2.0 | Existing | Adaptive Mobile / Tablet / DeX Compose UI, 10-band EQ canvas, PXS Floating Desktop & Trackpad |
| **AndroidX Navigation Compose** (`androidx.navigation:navigation-compose`) | Apache 2.0 | Existing | Type-safe routing between Devices, Audio Accessory Workspace, Remote Viewer, and Mesh Chat |
| **Kotlinx Coroutines & Serialization** (`org.jetbrains.kotlinx:*`) | Apache 2.0 | Existing | Lock-free RFCOMM watchdog loop, WSS async I/O, JSON protocol envelopes |
| **NanoHTTPD** (`org.nanohttpd:nanohttpd:2.3.1`) | BSD-3-Clause | Existing | Local file server & embedded HTTP host for Zero-Install Browser WebClient / AnyScreen SPA |
| **Jetpack Media3 ExoPlayer** (`androidx.media3:*`) | Apache 2.0 | Existing | Synchronized Studio audio & media playback |
| **ZXing Core** (`com.google.zxing:core:3.5.3`) | Apache 2.0 | Existing | Offline QR generation for 40-digit Safety Numbers, WebClient URLs, and Quick Share |
| **Java-WebSocket** (`org.java-websocket:Java-WebSocket:1.5.7`) | MIT | **New Dependency** | Lightweight pure-JVM TLS WebSocket Server (`:8765`) and Client for binary H.264/PCM + JSON touch streaming |
| **Google Tink Android** (`com.google.crypto.tink:tink-android:1.15.0`) | Apache 2.0 | **New Dependency** | Audited `X25519`, `Ed25519`, `Hkdf`, and `ChaCha20Poly1305` primitives for `LinkSeal`, `BlindTag`, `X3DH`, and Double Ratchet |
| **AndroidX CameraX** (`androidx.camera:camera-*` `1.5.0`) | Apache 2.0 | Existing in Catalog (Enable in Milestone 2) | Smart Webcam capture pipeline paired with `SmartWebcamTracker` EMA face-framing & auto-zoom |

---

## 5. Phased Execution Milestones (Zero Black-Screen Policy)

1. **Milestone 1 — Pillar 1 (Bluetooth Audio Detector, Pluggable Multi-Brand Registry, Full Realme Controller & Audio Workspace)**
   - Implement all `audioaccessory/*` engine files + `ui/audioaccessory/*` screens + superimpose Bluetooth Audio section into `OverviewScreen`, `DevicesRoleAndRadarComponents`, `HeadphoneMultipointController`, `SyncBridgeSettingsStore`, and `SyncBridgeViewModel`. Verify clean build with `compile_applet`.
2. **Milestone 2 — Pillar 2 (Remote Screen Casting, Accessibility Touch Control, Native Viewer, Browser WebClient & PXS 4-Modality Desktop)**
   - Add `Java-WebSocket` & enable `CameraX`, implement `remote/*`, `desktop/*`, `ui/remote/*`, `ui/desktop/*`, and upgrade `AutoBypassAccessibilityService`, `UniversalCastEngine`, `HardwareCastCodecPipeline`, `ClipboardAndQuickShareManager`, and `UniversalCastStudioCard`. Verify clean build with `compile_applet`.
3. **Milestone 3 — Pillar 3 (Zero-Trust Hardware mTLS, HMAC Auth, 40-Digit Safety Numbers & Rotating Blind Tags)**
   - Add `tink-android`, implement `security/DeviceTlsKeystore`, `PairingCryptoEngine`, `LinkSealAndRatchetEngine`, `SecurityVerificationDialog`, and upgrade `LanDiscoveryAndTcpTransport`, `BluetoothRfcommTransport`, `CallNotificationListener`, and `ProtocolModels`. Verify clean build with `compile_applet`.
4. **Milestone 4 — Pillar 4 (BLE Insecure L2CAP + Wi-Fi Aware NAN Offline Mesh Chat, Walkie-Talkie Relay & Settings Help Guide)**
   - Implement `mesh/*`, `ui/comms/OfflineMeshChatView`, upgrade `BleRoleBeaconAndHandoverManager`, `HybridTransportService`, `TransportRouter`, `WalkieTalkieController`, `CommsHubScreen`, `DeviceWorkspaceScreen`, `OmniSyncAppUI`, and `VisualHelpGuideModal`. Run final compilation & unit test verification.

---

## 6. Per-File Implementation Plan (Superimpose / Upgrade / Create Master List)

> [!NOTE]
> All files keep `package com.omni.syncbridge` (with focused sub-packages), separate UI from functional logic, and stay modular (targeting `<500` lines per file) for rapid future editing.

### Milestone 1 — Bluetooth Audio Accessory Detector & Multi-Brand Controller

| Action | File Path | Detailed Responsibilities |
|---|---|---|
| **CREATE** | `app/src/main/java/com/omni/syncbridge/audioaccessory/AudioAccessoryModels.kt` | Defines `AudioFormFactor`, `AudioAccessoryBrand`, `AudioAccessoryCapabilities`, `BatteryTelemetry` (`SingleUnit` / `TriUnit`), `AncMode`, `EqPreset`, `PairedHostDevice`, `ControlTarget`, `GestureType`, `ActionFunction`, `ButtonConfigEntry`, `SavedAudioAccessory`, `BluetoothAudioCandidate`, and `AudioAccessoryLiveState`. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/audioaccessory/AudioAccessoryProtocolAdapter.kt` | Defines the pluggable `AudioAccessoryProtocolAdapter` SPI interface, `ReservedBrandSlot` descriptors (`SONY_MDR`, `SAMSUNG_BUDS`, `NOTHING_CMF`), and `AudioAccessoryAdapterRegistry` for priority-based adapter resolution so future brand adapters plug in cleanly. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/audioaccessory/BluetoothAudioDetector.kt` | Strict Bluetooth-only headphone/neckband/earbud detector inspecting `BluetoothClass.Device.Major.AUDIO_VIDEO`, minor audio classes, A2DP/HFP/vendor UUIDs, bonded state, and active discovery broadcasts; excludes phones, tablets, and non-audio devices. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/audioaccessory/RealmeProtocolFraming.kt` | Pure Kotlin `0xAA` + VarInt frame serializer/stream parser, all `0x01xx`/`0x02xx`/`0x04xx`/`0x05xx` command & feature IDs, model ID resolver (`051412`, `065052`), single/tri-unit battery parser, and dual-device reversed-MAC table parser. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/audioaccessory/RealmeRfcommProtocolAdapter.kt` | Hardened Kotlin Coroutines RFCOMM Channel 15 (`UUID 0000079A-...`) adapter: `<1ms` autonomous responder (`0x0500` Unix epoch watchdog, `0x050C`, `0x051C`, `0x0502` Find My Phone), atomic `(cmd\|0x8000, seq)` dispatcher, `0x0109` 20s heartbeat, `0x0204` async push stream, `0x0E` in-ear error handling, and every Wireless 5 ANC & T200 Lite control command. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/audioaccessory/GenericBluetoothAudioAdapter.kt` | Universal fallback adapter for any non-Realme Bluetooth headphone/neckband/earbud using Android `BluetoothA2dp`/`BluetoothHeadset` proxies, OS battery level reflection, audio routing control, and multipoint handoff integration. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/audioaccessory/AudioAccessoryCoordinator.kt` | Orchestrates `BluetoothAudioDetector`, `AudioAccessoryAdapterRegistry`, saved accessory persistence, active connection sessions, bounded reconnect backoff, Find My Phone alarm playback, and reactive `StateFlow` for UI. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/ui/audioaccessory/AudioAccessoryWorkspaceScreen.kt` | Dedicated minimalist adaptive workspace for an added Bluetooth headphone/neckband/earbud: Battery Strip (Single vs Tri-Unit L/R/Case), ANC + Wind/Vocal Boost card, Multipoint Dual-Device Swap card, Game Mode / Spatial Audio / Dynamic Bass / Volume Enhancer / Auto-Answer / Fit Test / Find Buds controls, and Generic BT fallback view. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/ui/audioaccessory/AudioAccessoryEqAndGestureComponents.kt` | Modular UI components for the EQ preset chips, interactive 10-band Graphic Equalizer (`31Hz–16kHz`, `-6dB..+6dB`), and Neckband physical button / TWS Left+Right+Dual-Touch 1s hold gesture remapper. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/HeadphoneMultipointController.kt` | Superimpose coordination hooks with `AudioAccessoryCoordinator` so OS A2DP/HFP single-point call handoff and Realme hardware dual-device swapping (`0x0429`) interoperate seamlessly without fighting for the ACL link. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/data/SyncBridgeSettingsStore.kt` | Add JSON persistence for `savedAudioAccessories` (`List<SavedAudioAccessory>`) alongside existing `savedPeers`. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/ui/OverviewScreen.kt` | Add a **Bluetooth Audio Devices** card group inside the Devices roster (showing form-factor icon, battery pill, adapter badge, connect/open workspace tap, rename/remove sheet) and integrate the Bluetooth-Only Audio scan tab into the Add Device flow. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/ui/DevicesRoleAndRadarComponents.kt` | Add compact Bluetooth Audio Candidate rows with form-factor icons (Neckband / TWS / Headphone) and 1-tap **Add** button. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/ui/viewmodel/SyncBridgeViewModel.kt` | Expose `audioAccessoryUiState`, scan/add/remove/connect actions, and all hardware control actions (ANC, EQ, 10-band, Multipoint swap, Touch remap, Game Mode, Fit Test, Find Buds) delegating to `AudioAccessoryCoordinator`. |

### Milestone 2 — Remote Screen Control, Browser WebClient & PXS 4-Modality Desktop

| Action | File Path | Detailed Responsibilities |
|---|---|---|
| **UPGRADE** | `gradle/libs.versions.toml` & `app/build.gradle.kts` | Add `org.java-websocket:Java-WebSocket:1.5.7` and activate existing `androidx.camera:camera-*` catalog entries for Smart Webcam. |
| **UPGRADE** | `app/src/main/AndroidManifest.xml` & `app/src/main/res/xml/accessibility_service_config.xml` | Declare non-required `android.hardware.usb.host` and `android.hardware.wifi.aware` features; add `flagInputMethodEditor` to `accessibility_service_config.xml`. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/AutoBypassAccessibilityService.kt` | Add `executeRemoteInputCommand(json)` supporting `tap`, live `touch` (`down`/`move`/`up`/`cancel`), `swipe`, `scroll`, global `key` actions (`back`/`home`/`recents`/`notifications`/`quick_settings`/`power`), API 33+ IME `commitText` (with API 29–32 `ACTION_SET_TEXT` fallback), and call button label clicking—strictly guarded by `BankingAppPauseGuard`. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/cast/HardwareCastCodecPipeline.kt` | Upgrade `MediaCodec` H.264 encoder with `KEY_LOW_LATENCY`, `KEY_MAX_FPS_TO_ENCODER`, `KEY_REPEAT_PREVIOUS_FRAME_AFTER`, SPS/PPS (`0x00`) config packet extraction, Key (`0x01`) / Delta (`0x02`) frame callbacks, and `AudioPlaybackCapture` PCM (`0x11`) hook. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/remote/RemoteScreenWebSocketServer.kt` | Embedded TLS WebSocket server (`wss://:8765`) + embedded HTTP SPA server (`:8766`) serving the zero-install WebCodecs HTML5/JS browser client, broadcasting 9-byte binary H.264/PCM frames, verifying 6-char pairing code / HMAC proofs, routing incoming JSON touch/key commands to `AutoBypassAccessibilityService`, and handling PXS 64KB `FileDropEnvelope` chunks. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/remote/NativeRemoteViewerClient.kt` | Native Android-to-Android WSS client with pinned TLS trust, hardware `MediaCodec` H.264 decoder rendering straight to `SurfaceView`, low-latency `AudioTrack` PCM player, and coordinate-scaled touch/key/text dispatcher. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/desktop/DesktopGeometryAndWm.kt` | Pure Kotlin port of PXS `Point`, `Rect`, 8-direction `ResizeZone`, `WindowSnapZone`, `PointerShape`, floating window z-order/snap state manager, Task Dock state, and rate-independent `TouchpadGestureRecognizer` (`dt_ms` clamped `4..50ms`, non-linear acceleration, 1F/2F taps, 2F scroll, pinch zoom). |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/desktop/DesktopPresentationManager.kt` | Manages `DisplayManager.DisplayListener` USB-C DP Alt/HDMI hotplug detection, launches `android.app.Presentation` secondary desktop shell, coordinates `DirectScreen` on-device floating desktop mode, and provides Lenovo ZUI / Samsung DeX AOSP wireless desktop bypass diagnostics & ADB/Shizuku commands. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/desktop/ArGlassesImuTracker.kt` | USB HID driver & 3DoF IMU tracker for Viture (`0x35ca`) and XREAL (`0x3318`) smart glasses: 250Hz 6-axis gyro/accel reader, near-zero division guard (`omega > 1e-6`), dynamic gravity vector SLERP drift filter (`alpha = 0.015`), 3DoF view matrix builder, and 1-tap Recenter. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/desktop/SmartWebcamTracker.kt` | Smart Connect EMA-smoothed (`alpha = 0.15`) normalized `[0.0..1.0]` face-box centering & `[1.0x..3.0x]` auto-zoom controller for CameraX remote webcam mode. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/cast/UniversalCastEngine.kt` & `UniversalCastModels.kt` | Superimpose Remote Screen Host/Client state, PXS 4 projection modality selectors (`CABLE_DP_ALT`, `ANYSCREEN_WEB`, `DIRECT_SCREEN`, `AR_GLASSES_3DOF`), and Lenovo/Samsung bypass status into the unified Cast/Desktop state machine. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/clipboard/ClipboardAndQuickShareManager.kt` | Add 64KB chunked `FileDropEnvelope` assembly for browser AnyScreen drag-and-drop uploads and live WSS clipboard sync forwarding. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/ui/remote/RemoteScreenViewerScreen.kt` | Full-screen native Android-to-Android touch control viewer (`SurfaceView` + scaled pointer handler + collapsible minimalist nav pill + soft keyboard + mute + latency pill) and Host WebClient QR/URL control dialog. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/ui/desktop/PxsDesktopAndTrackpadUi.kt` | Compose DirectScreen / External `Presentation` floating window canvas + Task Dock, full-bleed Rate-Independent Multi-Touch Trackpad surface, AR Glasses 3DoF status + Recenter HUD, and AOSP Wireless Desktop Bypass helper sheet. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/ui/cast/UniversalCastStudioCard.kt` & `CastReceiverFullScreen.kt` | Add 1-tap launch controls for **Remote Screen Host/WebClient**, **Native Control Screen**, **PXS Desktop Modes (Cable / AnyScreen / DirectScreen / AR Glasses)**, **Virtual Trackpad**, and **Smart Webcam**. |

### Milestone 3 — Zero-Trust Cryptography & Hardened Pairing

| Action | File Path | Detailed Responsibilities |
|---|---|---|
| **UPGRADE** | `gradle/libs.versions.toml` & `app/build.gradle.kts` | Add `com.google.crypto.tink:tink-android:1.15.0` for audited `X25519`, `Ed25519`, `Hkdf`, and `ChaCha20Poly1305` primitives. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/security/DeviceTlsKeystore.kt` | Hardware `AndroidKeyStore` EC keypair & 30-year certificate generator, SHA-256 fingerprint helper, server/client `SSLContext` factory, and `PinnedDeviceTrustManager` rejecting unpinned/MITM peer certificates. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/security/PairingCryptoEngine.kt` | `PairingChallengeAuth` (HMAC-SHA256 over `nonce|serverCertSha256` with constant-time verify), `SafetyNumberEngine` (canonical 40-digit 8×5-digit safety number), and `BlindTagGenerator` (60s time-slotted HKDF 8-byte anonymous discovery tags with `±1` slot tolerance). |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/security/LinkSealAndRatchetEngine.kt` | `LinkSeal` (ChaCha20-Poly1305 + 12-byte monotonic sequence nonce preventing replays), `X3dhProtocol` (3-DH X25519 root key derivation), symmetric HKDF Double Ratchet chain advancement, and Ed25519 envelope signing/verification. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/ProtocolModels.kt` | Add `@Serializable` packets: `SecurityChallengePacket`, `SecurityProofPacket`, `SafetyNumberSyncPacket`, `MeshEnvelopePacket`, `TypingIndicatorPacket`, `RemoteInputCommandPacket`, and `PeerTrustRecord`. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/LanDiscoveryAndTcpTransport.kt` | Upgrade LAN TCP sockets to Hardware KeyStore mTLS with pinned peer verification, add rotating `BlindTag` support to UDP discovery beacons, and execute HMAC cert-bound challenge-response on reconnect. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/BluetoothRfcommTransport.kt` | Add optional `[Channel UUID 16B][Len 4B BE][Payload]` logical channel multiplexing and `LinkSeal` encryption over Bluetooth Classic RFCOMM peer streams. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/CallNotificationListener.kt` | Enforce `.setLocalOnly(true)` loop protection on mirrored notifications, add remote `STREAM_RING` ringer mute handler, and wire `AutoBypassAccessibilityService` button-label click fallback for Answer/Decline. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/ui/modals/SecurityVerificationDialog.kt` | Minimalist modal displaying the 40-digit Canonical Safety Number (monospace 8×5 grid), scannable verification QR code, hardware TLS fingerprint, trust verification toggle, and MITM key-change warning state. |

### Milestone 4 — Dual-Radio Offline Mesh Chat, Service Integration & Final Polish

| Action | File Path | Detailed Responsibilities |
|---|---|---|
| **CREATE** | `app/src/main/java/com/omni/syncbridge/mesh/BleL2capMeshTransport.kt` | API 29+ pairless BLE `listenUsingInsecureL2capChannel()` server & `createInsecureL2capChannel(psm)` client wrapped in `LinkSeal`—zero OS pairing popups. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/mesh/WifiAwareNanTransport.kt` | API 29+ Wi-Fi Aware (NAN) two-plane transport: 255-byte `DiscoverySession.sendMessage()` coordination plane for `StoreDigest` exchange + ephemeral `WifiAwareNetworkSpecifier` IPv6 NDP data socket (respecting `maxNdiInterfaces == 1`), with graceful disable on devices lacking NAN hardware. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/mesh/OfflineMeshRouter.kt` | Epidemic `StoreDigest` vector diff calculator, LRU `SeenSet` SHA-256 duplicate suppressor, `MAX_HOPS = 7` multi-hop relay fanout, `TypingController` (`3s` auto-cancel), and local persistent message queue. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/mesh/OfflineMeshCoordinator.kt` | Coordinates BLE L2CAP, Wi-Fi Aware NAN, LAN fallback, `LinkSealAndRatchetEngine` E2E encryption, and `OfflineMeshRouter` into clean reactive `StateFlow` streams for UI and Walkie-Talkie relay. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/transport/BleRoleBeaconAndHandoverManager.kt` | Embed dynamic BLE L2CAP `psm` and 8-byte rotating `BlindTag` into the 24-byte BLE Extended Advertising payload (`PHY_LE_1M`/`PHY_LE_CODED`). |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/HybridTransportService.kt` & `transport/TransportRouter.kt` | Register `AudioAccessoryCoordinator`, `RemoteScreenWebSocketServer`, `DesktopPresentationManager`, and `OfflineMeshCoordinator` cleanly in the foreground service lifecycle and unified transport router. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/audio/WalkieTalkieController.kt` | Support optional 16kHz 200ms PTT voice burst chunking across `OfflineMeshCoordinator` for zero-infrastructure walkie-talkie relay. |
| **CREATE** | `app/src/main/java/com/omni/syncbridge/ui/comms/OfflineMeshChatView.kt` | Minimalist E2E Offline Mesh Chat UI (mobile single-pane & tablet/desktop split-pane) with active radio transport pills (`BLE`/`NAN`/`LAN`), live typing indicator, hop/delivery status badges (`Direct`, `Relayed`, `Queued`), and PTT voice burst button. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/ui/comms/CommsHubScreen.kt` & `ui/DeviceWorkspaceScreen.kt` | Add **Mesh Chat** segment to Comms Hub; add 1-tap **Control Screen** and **Security (Safety Number)** icon actions in the Device Workspace header. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/ui/OmniSyncAppUI.kt` | Wire navigation routes for `AudioAccessoryWorkspaceScreen`, `RemoteScreenViewerScreen`, `PxsDesktopAndTrackpadUi`, `SecurityVerificationDialog`, and adaptive `NavigationRail` / two-pane `List-Detail` layouts on Medium/Expanded screens. |
| **UPGRADE** | `app/src/main/java/com/omni/syncbridge/ui/VisualHelpGuideModal.kt` & `ui/SettingsAndHelpScreen.kt` | Add concise, clear Help Guide entries documenting every new button and mode (Bluetooth Audio Detector & Controls, Remote Screen Control & Browser WebClient, PXS 4-Modality Desktop & AR Glasses, Safety Numbers & Offline Mesh Chat) so main screens stay 100% minimalist. |
| **CREATE** | `app/src/test/java/com/omni/syncbridge/Plan11CoreEnginesUnitTest.kt` | Fast local JVM unit tests verifying Realme `0xAA` VarInt framing + battery/multipoint parsers, pluggable adapter registry matching, PXS rate-independent trackpad math & AR Glasses quaternion drift stability, 40-digit canonical Safety Numbers, HMAC cert-bound proofs, Blind Tag slot matching, `LinkSeal` anti-replay, and `OfflineMeshRouter` `SeenSet` + `MAX_HOPS` logic. |
