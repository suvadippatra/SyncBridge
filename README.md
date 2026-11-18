# SyncBridge

[![ARM64 build](https://img.shields.io/github/actions/workflow/status/suvadippatra/SyncBridge/build-apk.yml?label=ARM64%20build)](https://github.com/suvadippatra/SyncBridge/actions/workflows/build-apk.yml)

[![minSdk 26](https://img.shields.io/badge/minSdk-26%20(Android%208.0)-blue.svg)](https://developer.android.com/about/versions/oreo)

[![targetSdk 36](https://img.shields.io/badge/targetSdk-36%20(Android%2016)-green.svg)](https://developer.android.com)

[![Architecture](https://img.shields.io/badge/Architecture-Clean%20P2P%20%7C%20Zero%20Cloud-orange.svg)](#build--architecture)

SyncBridge is a high-performance, private peer-to-peer device bridge for Android. It seamlessly unites phone calls, SMS conversations, notification mirroring, multi-speaker synchronized audio/video playback, and remote file browsing across phones, tablets, and companion devices over local **Wi-Fi Direct**, **Local Hotspot**, **Bluetooth RFCOMM**, and **LAN**—with **zero cloud servers** and **zero internet dependency**.

---

## Key Features

### 1. Universal Android Compatibility (Android 8.0 Oreo to Android 15+)
- **Auto-Adapting Capability Matrix:** Automatically detects host and receiver OS capabilities upon connection.
- **Android 8.0/8.1 (`minSdk = 26`) Support:** Full backward compatibility using `ITelecomService` reflection fallbacks for call termination, legacy notification channels, and core library desugaring.
- **Android 14–16 Ready:** Compliant with single-use `MediaProjection` token lifecycles, runtime foreground service types (`connectedDevice`, `mediaPlayback`, `phoneCall`, `microphone`), and strict export rules.

### 2. Super Battery & Thermal Optimization Engine (3-Tier Power Management)
- **Active Tier (5s Heartbeat):** High-speed Wi-Fi Direct and Bluetooth active for instant streaming and file browsing.
- **Standby Tier (5m Idle):** Automatically steps down high-power Wi-Fi radios while keeping Bluetooth RFCOMM connected.
- **Connected (Eco) Tier (30m Idle or Battery < 20%):** Throttles heartbeat from 5s to 45s with Bluetooth blocking read active, allowing instant wake-ups (< 400ms) on incoming calls or manual taps.
- **Strict Process Unbind:** Guaranteed `bindProcessToNetwork(null)` on all Wi-Fi teardown paths to prevent stranding cellular internet.

### 3. 2-Tier Cinema Watch Party & Multi-Speaker Studio
- **Microsecond Clock Synchronization:** NTP 5-ping round-trip clock offset measurement and master speaker lead-delay adjustments.
- **2-Tier Smooth Drift Correction:**
  - *Zone 1 (< 25ms drift):* Pristine playback with zero intervention.
  - *Zone 2 (25ms–150ms drift):* Pitch-preserving smooth playback speed nudge (`1.03f` / `0.97f`) via Media3 without audio stutter.
  - *Zone 3 (> 150ms drift):* Hard seek synchronization lock.
- **Immediate Drift Reset:** Automatically restores `PlaybackParameters(1.0f)` on pause and stop.

### 4. Zero Cross-Talk Per-Peer Isolated Workspaces
- **Isolated Data Store:** Notifications, call logs, SMS threads, and directories are strictly partitioned by `peerId`.
- **SIM-Less Tablet Gating:** Seamlessly disables cellular call and SMS controls when connected to SIM-less tablets, falling back to persistent saved peer profiles when offline.

### 5. Bank-Grade Security & Privacy Guard
- **Automatic Banking Protection:** `BankingAppPauseGuard` detects when Google Pay, PhonePe, Paytm, or banking applications enter the foreground and immediately halts `MediaProjection` and microphone capture.
- **Token-Guarded Embedded Server:** `AuthenticatedNanoHttpServer` validates session auth tokens and authorized peer IPs across all file, media stream, and thumbnail endpoints (`403 Forbidden` protection).

### 6. Full Comms Hub & Dual-Persona Dialer
- **Integrated Dialer:** Responsive T9 keypad, live contact search, recent call log history, and in-call overlay dialog.
- **Smart SMS & OTP Extraction:** Real-time SMS conversation view with automatic OTP context detection and one-tap clipboard copy.
- **Honest Capability UI:** Gracefully dims Hold and DTMF controls with a lock badge when SyncBridge is not the active default dialer.

---

## Open Source Dependencies

| Dependency | Version | Purpose |
|---|---|---|
| **[Jetpack Compose & Material 3](https://developer.android.com/jetpack/compose)** | `BOM 2024.09.00` | Declarative, adaptive UI for phones, foldables, and tablets |
| **[AndroidX Media3 (ExoPlayer)](https://github.com/androidx/media)** | `1.6.1` | Ultra-low latency synchronized audio & video playback engine |
| **[NanoHTTPD](https://github.com/NanoHttpd/nanohttpd)** | `2.3.1` | Lightweight, embedded HTTP server for byte-range media streaming and file sharing |
| **[ZXing Core](https://github.com/zxing/zxing)** | `3.5.3` | Fast offline QR code generation and barcode scanning for instant P2P pairing |
| **[Kotlinx Serialization JSON](https://github.com/Kotlin/kotlinx.serialization)** | `1.8.1` | Type-safe, high-performance binary/JSON packet serialization |
| **[Kotlinx Coroutines](https://github.com/Kotlin/kotlinx.coroutines)** | `1.10.2` | High-concurrency reactive transport pipelines and event loops |
| **[Desugar JDK Libs](https://github.com/google/desugar_jdk_libs)** | `2.0.4` | Java 8+ API polyfills for Android 8.0/8.1 runtime compatibility |
| **[AndroidX Navigation Compose](https://developer.android.com/guide/navigation)** | `2.8.9` | Type-safe navigation routing across app screens |

---

## Build & Architecture

```
app/src/main/java/com/omni/syncbridge/
├── ProtocolModels.kt                  # Unified control packets, capability matrices, and UI models
├── HybridTransportService.kt          # Multi-transport foreground service (ConnectedDevice, Audio, Comms)
├── audio/                             # Multi-speaker audio engine, cinema sync, and live capture
│   ├── MultiSpeakerAudioEngine.kt
│   ├── LiveMicAndSystemCaptureEngine.kt
│   ├── SynchronizedMediaPlayerController.kt
│   ├── AudioClockSyncController.kt
│   ├── MediaSyncExecutionHelper.kt
│   ├── StudioGroupCoordinator.kt
│   ├── UdpAndBtAudioTransport.kt
│   └── ProportionalPlayerView.kt
├── transport/                         # P2P multi-transport orchestration & power engine
│   ├── TransportRouter.kt
│   ├── TransportPacketCoordinator.kt
│   ├── TransportWatchdogHealer.kt
│   ├── IdlePowerStateController.kt
│   ├── HotspotConnectionCoordinator.kt
│   └── WifiDirectQrPairingManager.kt
├── files/                             # Authenticated file server & WebP thumbnail generator
│   ├── AuthenticatedNanoHttpServer.kt
│   └── WebpThumbnailEngine.kt
├── security/                          # Financial app detection & privacy guards
│   └── BankingAppPauseGuard.kt
└── ui/                                # Material 3 adaptive screens & domain controllers
    ├── viewmodel/
    ├── comms/
    ├── onboarding/
    └── modals/
```

### Compiling via GitHub Actions (ARM64-v8a with R8 Shrinking)

SyncBridge includes manually triggered (`workflow_dispatch`) APK build workflows at [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml) (**Build APK (Manual)**) and [`.github/workflows/release-apk.yml`](.github/workflows/release-apk.yml) (**Release APK (Manual)**).

Running a workflow from the Actions tab performs:
1. Shallow checkout + Temurin JDK 21 and Gradle cache restore.
2. Fast release APK compilation (`assembleRelease -x lintVitalAnalyzeRelease`) with R8 optimization and resource shrinking—skipping debug builds and `testDebugUnitTest`.
3. Direct publishing of `SyncBridge-arm64-v8a-release.apk` to the `ci-latest` or versioned GitHub Release without redundant artifact uploads.

### Compiling Locally

```bash
# Clone the repository
git clone https://github.com/suvadippatra/SyncBridge.git
cd SyncBridge

# Build the release APK directly (skips testDebugUnitTest for faster local APK builds)
./gradlew assembleRelease

# Optional: run unit tests separately when validating changes
./gradlew testDebugUnitTest

# The compressed ARM64 APK will be generated at:
# app/build/outputs/apk/release/app-release.apk
```

---

## License

SyncBridge is released under the [Apache 2.0 License](LICENSE).
