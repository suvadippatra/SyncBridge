# SyncBridge Engineering Audit & Architecture Reports

This folder contains the complete, read-only engineering audit of **SyncBridge** (`package com.omni.syncbridge`, **143** Kotlin files / **84,652** lines of code). All findings, metrics, line numbers, permission counts, and APK byte measurements were verified directly against the current repository source and compiled debug APK (`app-debug.apk`) without modifying any application code.

---

## Audit Report Index

1. **[01 — App Working Model & Plain-Language Feature Guide](01_APP_WORKING_MODEL_AND_FEATURE_GUIDE.md)**
   - Plain-language overview of everything SyncBridge can do for end users.
   - Deep technical working model across all 8 runtime subsystems:
     - Process bootstrap & two-stage foreground services (`HybridTransportService` & `AudioCaptureForegroundService`).
     - Multi-transport discovery, mutual ZXing QR pairing, `SBMX` Bluetooth RFCOMM multiplexing, and on-demand Wi-Fi Direct / LAN TCP escalation.
     - 3-tier battery & thermal power state machine (`Active` 5s, `Standby` 5m, `Connected Eco` 30m / `<20%` battery).
     - Telecom dialer, 4-layer call control fallback chain, per-peer SMS/OTP sync, and TTS voice announcements.
     - Cinema Watch Party microsecond NTP clock sync & 2-tier pitch-preserving Media3 drift correction.
     - Embedded local servers (NanoHTTPD `:45456`, WebSocket Remote Screen `:45457`, Companion Proxy `:45458`, Standalone FTP `:2121`).
     - Bluetooth headphone/accessory RFCOMM control & external desktop / AR IMU extensions.
     - Cryptographic boundaries and `BankingAppPauseGuard`.

2. **[02 — Permissions Inventory, Privacy Assessment & Malware / Play Protect Management](02_PERMISSIONS_PRIVACY_AND_MALWARE_MANAGEMENT.md)**
   - Categorized reference of all **42 `<uses-permission>` entries**, **3 privileged OS-bound services** (`AutoBypassAccessibilityService`, `CallNotificationListener`, `BridgeInCallService`), **`CompanionInternetVpnService`**, and **5 foreground service types**.
   - Privacy impact analysis covering SMS/OTP forwarding, notification mirroring, contacts/clipboard exposure, local server endpoints, and `android:allowBackup="true"` key exposure.
   - Malware & Google Play Protect heuristic risk matrix contrasting high-risk automation triggers (`autoAcceptSystemDialogs`, Quick Settings hotspot clicking, third-party UI scraping, hidden-API reflection) against built-in defensive guards (`BankingAppPauseGuard`, local-only zero-cloud architecture).

3. **[03 — Encryption Model Audit & Application Weak Points Register](03_ENCRYPTION_MODEL_AND_WEAK_POINTS.md)**
   - Layer-by-layer cryptographic review (`X25519`, `Ed25519`, `HKDF-SHA256`, `XChaCha20-Poly1305` ratcheting, EC P-256 TLS TOFU pinning, and HMAC resource sealing).
   - Prioritized register of **12 verified weak points (WP-01 through WP-12)**:
     - **Critical:** `AuthenticatedNanoHttpServer` auth bypasses (`reqToken.length >= 8`, unauthenticated `/drop`, subnet-wide IP whitelisting, hardcoded fallback secret), unauthenticated `:45458` HTTP/SOCKS5 proxy, and anonymous `:2121` FTP server.
     - **High:** Hardcoded `PUBLIC_OFFLINE_MESH_CHANNEL_KEY`, non-strict TLS pinning (`strictPinning = false`), silent cleartext TCP/RFCOMM downgrades, committed `release-key.jks` with fallback password `"SyncBridgeRelease2026"`, and raw private keys in `SharedPreferences` with `allowBackup="true"`.
     - **Functional Bugs:** Always-true setter bugs in `RemoteFileAndStreamServer.setModuleEnabled(enabled)` and `PersonalDataSyncManager.setSmsSyncEnabled(enabled)`.

4. **[04 — Unused Code, Outsider Terms Registry & Open-Source Library Inventory](04_UNUSED_CODE_OUTSIDER_TERMS_AND_OPEN_SOURCE_INVENTORY.md)**
   - Complete inventory of **3 unreferenced UI source files** (`SmartWebcamPreviewCard.kt`, `DevicesRoleAndRadarComponents.kt`, `ProtocolScreen.kt`), **11 unused top-level Composables/classes**, **63 unused public/internal methods**, **11 unused `strings.xml` keys**, and **20 unused `gradle/libs.versions.toml` entries**.
   - Strict 4-category **Outsider Terms Registry** with exact counts (`Truecaller`, `Quick Share`, `Miracast`, `Recharts`, `WhatsApp`, `Mi Share`, `Phone Link`, `Link to Windows`, `NectarLink`, `Microsoft`, `Pixel`, `Galaxy`, `Samsung`, `Realme`, `Sony`, `Viture`, payment app package lists, open-source library names, unfilled `LICENSE` template appendix, and `.gitignore` / starter test fingerprints).
   - Complete **Open-Source Packages & Libraries Reference Table**.

5. **[05 — APK Size Breakdown & Optimization Options Matrix](05_APK_SIZE_BREAKDOWN_AND_OPTIMIZATION_OPTIONS.md)**
   - Exact byte-level and DEX-class breakdown of `app-debug.apk` (**28.48 MB compressed / 83.85 MB raw / 18 DEX files / 40,813 classes**).
   - Ranked **Optimization Options Matrix** showing how **~11 MB–13 MB (40%–45%)** of debug APK size and **~2.0 MB–3.5 MB** of release R8 size can be reclaimed with zero loss to active features (led by replacing `material-icons-extended` [11,400 classes], removing unreferenced `CameraX` [1,997 classes + 6 JNI `.so` files], and tightening `proguard-rules.pro`).

6. **[06 — Studio Hub Redesign, Encrypted Quick Share / FTPS, Payment App Non-Access Policy, Cross-SDK Touchpad Control, 3-Tier Form Factors & Classroom Architecture](06_STUDIO_QUICKSHARE_ACCESSIBILITY_AND_CLASSROOM_ARCHITECTURE.md)**
   - Material 3 Expressive / Stock Android UI architecture for single & multi-file Quick Share, Save to Downloads, and 1-tap Share to Saved Devices (with auto Bluetooth-to-Wi-Fi escalation).
   - End-to-end encryption for Web Drop (`HTTPS` + in-browser WebCrypto `AES-256-GCM`) and Standalone FTP (`FTPS` Explicit TLS `AUTH TLS` / `PBSZ 0` / `PROT P` on `:2121`).
   - Strict Non-Access Policy for Payment, Banking, and Financial Apps enforced at the service boundary.
   - App & Screen Control explained, including Wireless Mouse, Multi-Touch Trackpad, and Laser Pointer control from Android 8.0 (`API 26`) to Android 9–16 targets (`TYPE_ACCESSIBILITY_OVERLAY`) and all legitimate applications of `AccessibilityService`.
   - Studio Tab redesign (moving Quick Share out of the top app bar into the Studio Hub, adding a Hosted Encrypted `/studio` Web Sync Play portal, and Classroom/Student features: Lecture PA & Hearing-Assist Stream, Assignment Receive-Only Drop-Box, Presenter Trackpad & Laser Pointer, Silent Group Study Watch Party, Live Q&A / Classroom Poll, and CameraX Document Visualizer).
   - **Homepage (`OverviewScreen.kt`) Accessibility Simplification** ("3-Block Zero-Clutter Rule" removing duplicate `Quick Drop` and `Quick Switch` strips, unifying radio discovery, and enforcing `>= 56.dp` TalkBack-friendly touch targets).
   - **Separate 3-Tier Form-Factor Optimization** across all 5 pages for **Mobile (`< 600.dp`)**, **Unfolded Foldable (`4:3` / `600.dp–839.dp` & Tabletop posture)**, and **Tablet / Desktop DeX (`>= 840.dp`)**.
   - **Settings Page & Subpages Simplification Matrix** (1-tap segmented pills for Theme `Auto | Day | Night` and Font `Normal | Bold | Premium`, consolidating 5 subpages into 3 clean subpages, removing duplicate `ReadinessScreen` cards, and eliminating dead code).


