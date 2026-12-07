# SyncBridge

[![ARM64 build](https://img.shields.io/github/actions/workflow/status/suvadippatra/SyncBridge/build-apk.yml?label=ARM64%20build)](https://github.com/suvadippatra/SyncBridge/actions/workflows/build-apk.yml)
[![minSdk 26](https://img.shields.io/badge/minSdk-26%20(Android%208.0)-blue.svg)](https://developer.android.com/about/versions/oreo)
[![targetSdk 36](https://img.shields.io/badge/targetSdk-36%20(Android%2016)-green.svg)](https://developer.android.com)
[![Architecture](https://img.shields.io/badge/Architecture-Clean%20P2P%20%7C%20Zero%20Cloud-orange.svg)](#build--architecture)

SyncBridge is a private, high-performance peer-to-peer device bridge for Android. It unites phone calls, SMS/OTP sync, voice announcements, notification mirroring, synchronized multi-speaker media playback, Bluetooth audio accessory controls, remote screen streaming, and file sharing across phones, tablets, and companion devices over **Bluetooth RFCOMM**, **BLE**, **Wi-Fi Direct**, **Local Hotspot**, **LAN/mDNS**, and **Offline Mesh**—with **zero cloud servers** and **zero internet dependency**.

---

## Key Features

### 1. Multi-Transport P2P Engine & Persistent Background Sync
- **Smart On-Demand Transport Escalation:** Stays strictly on Bluetooth RFCOMM when Bluetooth is selected, automatically escalating to high-bandwidth Wi-Fi Direct or LAN TCP only when heavy transfers (files, cinema streaming, or screen cast) require it.
- **Mutual QR Pairing & Nearby Discovery:** Fast offline ZXing QR code pairing with symmetric handshake confirmation so both host and receiver verify and save each other reliably, alongside BLE role beacons and LAN mDNS discovery.
- **Background Foreground Service & Auto-Heal:** Persistent `HybridTransportService` keeps connections alive in the background with watchdog recovery (`TransportWatchdogHealer`) and strict `bindProcessToNetwork(null)` cleanup on Wi-Fi teardown.
- **Offline Mesh & Internet Sharing:** Supports Wi-Fi Aware (NAN) and BLE L2CAP mesh relays plus local companion internet proxy/VPN sharing.

### 2. 3-Tier Battery & Thermal Power Management
- **Active Tier (5s Heartbeat):** Full-speed link ready for instant media streaming, screen cast, and file browsing.
- **Standby Tier (5m Idle):** Steps down high-power Wi-Fi radios while maintaining an instant Bluetooth RFCOMM control link.
- **Connected Eco Tier (30m Idle or Battery < 20%):** Throttles heartbeats to 45s while keeping blocking reads active for sub-400ms wake-ups on incoming calls, SMS, or manual actions.

### 3. Comms Hub, Dual-Persona Dialer & Voice Announcements
- **Full Dialer & Call Handoff:** Responsive T9 keypad, live contact search, call log sync, explicit dual-SIM slot selection, and floating/overlay in-call controls.
- **Smart SMS & OTP Extraction:** Real-time SMS/MMS conversations with automatic OTP detection and one-tap clipboard copy.
- **Caller ID & SMS-to-Voice Announcements:** Optional hands-free spoken Caller ID on receiver devices and host-connected audio accessories, plus automatic SMS-to-voice read-aloud (`VoiceAnnouncementEngine`).
- **Per-App Notification Filtering:** Mirror only chosen apps with clean formatting and live filter search.

### 4. Cinema Watch Party, Multi-Speaker Studio & Bluetooth Accessories
- **Microsecond Clock Sync & 2-Tier Drift Correction:** NTP-style round-trip clock alignment with pitch-preserving smooth playback nudging (`25ms–150ms`) and hard-lock correction (`>150ms`) via Media3.
- **Live Audio & Spatial Studio:** Multi-speaker group playback, live microphone/system audio capture, spatial audio mixing, and Walkie-Talkie mode.
- **Bluetooth Audio Accessory Bridge:** Live connection tracking, battery readout, and non-blocking hardware accessory controls (including Realme RFCOMM protocol framing and generic Bluetooth audio profiles) that clear immediately upon disconnect and honestly report unsupported features.

### 5. Remote Screen, Universal Cast, Files & Clipboard
- **Remote Screen & Touch Injection:** Embedded WebSocket screen streamer with remote touch gestures and native viewer client.
- **Universal Cast & Desktop Extensions:** Hardware-accelerated screen casting, CameraX Smart Webcam with auto-framing, external display desktop presentation, and AR glasses IMU tracking.
- **Authenticated File Explorer & Quick Share:** Byte-range HTTP file/video streaming via NanoHTTPD, WebP thumbnail caching, standalone FTP share server, and instant cross-device clipboard sync.

### 6. Zero-Trust Security & Privacy Guard
- **Modern End-to-End Cryptography:** Built on Google Tink (`X25519` / `Ed25519` key exchange, `HKDF`, and `XChaCha20-Poly1305` ratcheting), per-device TLS keystores, and token-sealed resource endpoints (`403 Forbidden` enforcement for unauthorized IPs or tokens).
- **Banking App Pause Guard:** Automatically pauses `MediaProjection` and microphone capture whenever UPI or banking apps enter the foreground.
- **Per-Peer Isolated Workspaces:** Strictly partitions notifications, call logs, SMS threads, and file views by `peerId`, with SIM-less tablet gating.

### 7. Minimalist Material 3 UI & Android 8–16 Compatibility
- **Adaptive Layouts:** Optimized across phones, foldables, tablets, and desktop/DeX screens using Material 3 `WindowSizeClass` and a tablet workspace shell.
- **Customizable Appearance:** Dynamic Material 3 color theming with Day / Night / Auto theme modes, selectable font styles (Normal, Bold, Premium), and an in-Settings visual help guide instead of cluttered inline subtitles.
- **Smooth Android 8.0 (`minSdk 26`) to Android 16 (`targetSdk 36`) Experience:** Auto-adapting OS capability matrix, core library desugaring, reflection fallbacks for legacy telecom APIs, and full-card onboarding animations with flicker-free 2D parallax transitions tuned for older devices.

---

## Open Source Dependencies

| Dependency | Version | Purpose |
|---|---|---|
| **[Jetpack Compose & Material 3](https://developer.android.com/jetpack/compose)** | `BOM 2024.09.00` | Declarative UI, Material 3 theming, adaptive `WindowSizeClass`, and animations |
| **[AndroidX Core, Activity & Lifecycle](https://developer.android.com/jetpack/androidx)** | `1.18.0` / `1.10.1` / `2.8.7` | Core Android KTX extensions, Compose activity host, and lifecycle-aware `ViewModel` state |
| **[AndroidX Media3 (ExoPlayer)](https://github.com/androidx/media)** | `1.6.1` | Low-latency synchronized audio/video playback, media sessions, and drift correction |
| **[AndroidX CameraX](https://developer.android.com/training/camerax)** | `1.5.0` | Camera preview, QR scanner pipeline, and Smart Webcam auto-framing |
| **[Google Tink Android](https://github.com/tink-crypto/tink-java)** | `1.15.0` | Zero-trust cryptography (`X25519`, `Ed25519`, `HKDF`, `XChaCha20-Poly1305`) |
| **[NanoHTTPD](https://github.com/NanoHttpd/nanohttpd)** | `2.3.1` | Embedded HTTP server for authenticated byte-range media streaming and file browsing |
| **[Java-WebSocket](https://github.com/TooTallNate/Java-WebSocket)** | `1.5.7` | Low-latency WebSocket server and client for remote screen streaming and touch input |
| **[ZXing Core](https://github.com/zxing/zxing)** | `3.5.3` | Offline QR code generation and barcode decoding for P2P pairing |
| **[Kotlinx Serialization JSON](https://github.com/Kotlin/kotlinx.serialization)** | `1.8.1` | Type-safe control packet and settings serialization |
| **[Kotlinx Coroutines](https://github.com/Kotlin/kotlinx.coroutines)** | `1.10.2` | Concurrent transport pipelines, audio DSP loops, and reactive state flows |
| **[Desugar JDK Libs](https://github.com/google/desugar_jdk_libs)** | `2.0.4` | Java 8+ standard library APIs on Android 8.0/8.1 |
| **[JUnit 4](https://junit.org/junit4/) & [Robolectric](https://robolectric.org/)** | `4.13.2` / `4.16.1` | Fast local JVM unit and Compose UI test verification |

---

## Build & Architecture

```
app/src/main/java/com/omni/syncbridge/
├── MainActivity.kt                    # Adaptive entry point & permission/overlay wiring
├── ProtocolModels.kt                  # Unified control packets, capability matrices, and models
├── HybridTransportService.kt          # Persistent multi-transport foreground service
├── audio/                             # Multi-speaker engine, cinema sync, spatial mixer, TTS voice announcements
├── audioaccessory/                    # Bluetooth audio accessory detection & RFCOMM protocol adapters
├── cast/                              # Universal Cast & hardware codec pipeline
├── clipboard/                         # Cross-device clipboard sync, Quick Share, and standalone FTP server
├── data/                              # Settings persistence & activity log store
├── desktop/                           # Desktop presentation, Smart Webcam (CameraX), AR glasses IMU tracker
├── files/                             # Authenticated NanoHTTPD file server & WebP thumbnail engine
├── mesh/                              # Wi-Fi Aware (NAN) & BLE L2CAP offline mesh routing
├── network/                           # Companion internet proxy & VPN service
├── power/                             # OS version & power capability gate monitor
├── remote/                            # WebSocket remote screen streamer, viewer client & touch injector
├── security/                          # Tink crypto, ratchet engine, device TLS keystore & banking app guard
├── service/                           # Audio capture foreground service & InCallService bridge
├── telephony/                         # Contacts, calls, SMS/MMS engines & content observers
├── transport/                         # Transport router, BLE beacons, RFCOMM mux, watchdog & QR pairing
└── ui/                                # Material 3 adaptive screens, onboarding, comms, settings & ViewModels
```

### Compiling via GitHub Actions (ARM64-v8a with R8 Shrinking)

SyncBridge includes manually triggered (`workflow_dispatch`) workflows in [`.github/workflows/`](.github/workflows):
- [`build-apk.yml`](.github/workflows/build-apk.yml) — Builds the R8-shrunk release APK (`arm64-v8a`) and publishes to `ci-latest`.
- [`release-apk.yml`](.github/workflows/release-apk.yml) — Builds and publishes a versioned GitHub Release APK.
- [`create-signing-key.yml`](.github/workflows/create-signing-key.yml) — Utility workflow for generating a release signing keystore.

### Compiling Locally

```bash
# Clone the repository
git clone https://github.com/suvadippatra/SyncBridge.git
cd SyncBridge

# Build the release APK
./gradlew assembleRelease

# Run local JVM unit & Robolectric UI tests
./gradlew :app:testDebugUnitTest

# Output APK location:
# app/build/outputs/apk/release/app-release.apk
```

---

## License

SyncBridge is released under the [Apache 2.0 License](LICENSE).
