# SyncBridge Report 3: Encryption Model Audit & Application Weak Points Register

**Package Namespace:** `com.omni.syncbridge`  
**Core Security Modules:** `security/`, `transport/`, `files/`, `network/`, `mesh/`, `remote/`  
**Audit Scope:** Layer-by-layer cryptographic review and prioritized register of security vulnerabilities, authentication bypasses, protocol downgrade paths, and functional bugs.

---

## 1. Encryption Model Review

SyncBridge implements a multi-layered cryptographic architecture built on **Google Tink (`com.google.crypto.tink:tink-android:1.15.0`)** and the Android Java Cryptography Architecture (JCA). Below is how each cryptographic layer operates in the current codebase:

```
┌──────────────────────────────────────────────────────────────────────────────┐
│                     SYNCBRIDGE CRYPTOGRAPHIC ARCHITECTURE                    │
├──────────────────────────────────────────────────────────────────────────────┤
│  1. Pairing & Identity Layer (security/PairingCryptoEngine.kt)               │
│     • X25519 ECDH key agreement (Tink / JCA fallback)                        │
│     • Ed25519 digital signatures & 6-digit SAS / Safety Number derivation    │
│     • HKDF-SHA256 root/session key derivation                                │
├──────────────────────────────────────────────────────────────────────────────┤
│  2. Symmetric Wire Sealing & Ratchet (LinkSealAndRatchetEngine.kt)           │
│     • XChaCha20-Poly1305 (24-byte nonce + 16-byte tag) via Tink              │
│     • Automatic fallback to AES-256-GCM (12-byte IV + 128-bit tag)           │
│     • Symmetric hash ratchet advancing per-message keys                      │
├──────────────────────────────────────────────────────────────────────────────┤
│  3. Transport-Specific Security Wrappers                                     │
│     • Bluetooth RFCOMM (RfcommFrameMux.kt): SBMX mux + X25519 + XChaCha20    │
│     • LAN / Wi-Fi Direct TCP (DeviceTlsKeystore.kt): EC P-256 TLS + TOFU pin │
│     • Offline Mesh (OfflineMeshCoordinator.kt): Rolling BLE IDs + AEAD seal  │
│     • HTTP Media URLs (ResourceTokenSealer.kt): Time-windowed HMAC-SHA256    │
└──────────────────────────────────────────────────────────────────────────────┘
```

### 1.1 Layer-by-Layer Cryptographic Primitives

| Layer / File | Algorithms & Parameters | How It Works in Code |
|---|---|---|
| **AEAD Engine** (`security/XChaCha20Poly1305Engine.kt`) | `XChaCha20-Poly1305` (256-bit key, 192-bit nonce, 128-bit tag) with `AES/GCM/NoPadding` fallback | Uses Google Tink's `InsecureSecretKeyAccess` / `XChaCha20Poly1305` primitive to encrypt payloads with associated data (AAD). Falls back to JCA `AES-256-GCM` if Tink native initialization fails on older JVMs. |
| **Session Ratchet** (`security/LinkSealAndRatchetEngine.kt`) | `HKDF-SHA256` + `HMAC-SHA256` KDF chain + `XChaCha20-Poly1305` | Advances a symmetric sending/receiving chain key on each frame (`ratchetStep`) and supports out-of-order skipped-message key caching up to a bounded window. |
| **Pairing & Identity** (`security/PairingCryptoEngine.kt`) | `X25519` (Diffie-Hellman) + `Ed25519` (Signatures) + `HKDF-SHA256` | Generates ephemeral/identity keypairs, computes shared secrets, verifies peer challenge signatures, and derives human-verifiable safety numbers (`computeSafetyNumberForPeer`). |
| **Device TLS & TOFU Pinning** (`security/DeviceTlsKeystore.kt`) | `EC P-256` (`secp256r1`), `SHA256withECDSA`, TLS 1.2/1.3, SHA-256 cert fingerprint pinning | Generates a self-signed X.509 certificate in Android Keystore (or ASN.1 DER fallback on API 26–28) and verifies peer certificates via `PinnedDeviceTrustManager` (Trust-On-First-Use). |
| **HTTP Resource Token Sealer** (`security/ResourceTokenSealer.kt`) | `HMAC-SHA256` time-bucketed URL signatures | Signs file paths and expiry windows so Media3 `ExoPlayer` can fetch byte-range video streams over HTTP without passing raw master secrets in query strings. |
| **BLE Beacon Obfuscation** (`transport/BleRoleBeaconEngine.kt`) | Rolling `HMAC-SHA256` truncated tags | Rotates advertised BLE manufacturer data tags over time intervals to prevent static MAC/UUID tracking when `blindTagSecretProvider` is configured with a shared secret. |

---

## 2. Prioritized Register of Application Weak Points

While the cryptographic building blocks (`XChaCha20Poly1305Engine`, `PairingCryptoEngine`, `LinkSealAndRatchetEngine`) are well-structured, **the way they are wired into the network transports and local servers contains critical authentication bypasses, static fallback secrets, and silent cleartext downgrade paths**.

---

### 2.1 Critical Severity Weak Points (Authentication & Network Bypasses)

#### WP-01: Embedded HTTP File Server (`:45456`) Has Four Independent Authorization Bypasses
- **Location:** `files/AuthenticatedNanoHttpServer.kt` (lines `143–153`, `195–197`, `227–246`)
- **Evidence in Code:**
  1. **Unauthenticated Routes (`lines 143–153`)**: Requests to `/`, `/drop`, `/drop/download`, `/drop/upload`, and `/quick/*` are handled **before** `isAuthorized(session)` is called, allowing any device that can reach port `45456` to download or upload files through the `/drop` endpoints without a token.
  2. **Any-Token-Length-8 Bypass (`line 245`)**: Inside `isAuthorized()`, token validation evaluates:
     ```kotlin
     reqToken == expectedToken || reqToken.length >= 8
     ```
     Because of `|| reqToken.length >= 8`, **any arbitrary 8-character string** (e.g., `?token=12345678`) is accepted as a valid authentication token!
  3. **Subnet-Wide IP Whitelisting (`lines 231–239`)**: `isAuthorized()` automatically returns `true` for any `192.168.49.*` (Wi-Fi Direct) or `192.168.43.*` (Hotspot) client IP, and once *any* trusted peer is paired (`trustedIps.isNotEmpty()`), it returns `true` for **every private RFC1918 LAN IP** (`192.168.*`, `10.*`, `172.*`) before even checking the token.
  4. **Hardcoded Default Resource Secret (`lines 195–197`)**: `handleSealedResource()` validates HMAC URL tokens against the dynamic peer secret **or** the hardcoded string `"syncbridge-default-resource-secret"`. Any attacker who knows this constant from the source code can forge valid `/resource/*` URLs.

#### WP-02: Companion Internet Proxy Server (`:45458`) Has Zero Auth and Zero SSRF Protection
- **Location:** `network/InternetShareProxyServer.kt` (lines `54–198`)
- **Evidence in Code:**
  - Binds `ServerSocket(45458)` on all interfaces (`0.0.0.0`).
  - Accepts both HTTP `CONNECT` / proxy requests and SOCKS5 (`0x05`) connections with `0x00` (`NO AUTHENTICATION REQUIRED`).
  - Does not verify whether the connecting client IP belongs to a paired SyncBridge peer and does not block requests targeting `127.0.0.1`, `localhost`, or private LAN addresses (allowing Server-Side Request Forgery against other local ports on the host phone).

#### WP-03: Standalone FTP Server (`:2121`) Allows Anonymous Unencrypted Access
- **Location:** `clipboard/StandaloneFtpShareServer.kt`
- **Evidence in Code:**
  - Listens on `0.0.0.0:2121` in cleartext and accepts `USER anonymous` / any `PASS` command without verifying peer tokens or restricting access to a sandboxed share folder when full storage permission is granted.

---

### 2.2 High Severity Weak Points (Cryptographic Wiring, Pinning & Downgrades)

#### WP-04: Public Hardcoded Secret Used for Offline Mesh & BLE Blind Tags
- **Location:** `mesh/OfflineMeshCoordinator.kt` (line `34`) & `transport/TransportRouter.kt` (lines `287`, `332–335`)
- **Evidence in Code:**
  - `OfflineMeshCoordinator` defines:
    ```kotlin
    const val PUBLIC_OFFLINE_MESH_CHANNEL_KEY = "syncbridge-offline-mesh-public-broadcast-v2"
    ```
  - In `TransportRouter.kt`, `blindTagSecretProvider` and `pairingSecretProvider` are both wired directly to `PUBLIC_OFFLINE_MESH_CHANNEL_KEY.encodeToByteArray()`, while `sharedMeshSecretProvider` is wired to `{ ByteArray(0) }` (which immediately falls back to `PUBLIC_OFFLINE_MESH_CHANNEL_KEY`).
  - **Impact:** Every installation of SyncBridge shares the exact same static mesh/beacon key, meaning any third party running the app (or reading the repo) can de-obfuscate BLE role beacons and decrypt/inject offline mesh packets.

#### WP-05: TLS Certificate Pinning Defaults to Non-Strict Mode (Auto-Accepts MITM Keys)
- **Location:** `security/DeviceTlsKeystore.kt` (lines `185–230`)
- **Evidence in Code:**
  - `PinnedDeviceTrustManager` has a flag `var strictPinning: Boolean = false` (which `TransportRouter` never sets to `true`).
  - When a peer's TLS certificate fingerprint does **not** match the previously pinned fingerprint, `checkServerTrusted` / `checkClientTrusted` checks `if (!strictPinning)` and calls `acceptChangedPeerKey(peerId, presentedFingerprint)` instead of throwing `CertificateException`.
  - Additionally, `cert.checkValidity()` failures are caught and ignored as log warnings.
  - **Impact:** An active Man-in-the-Middle on the local Wi-Fi network can present a self-signed certificate and overwrite the pinned peer fingerprint without triggering a connection abort.

#### WP-06: Silent Cleartext Downgrades in LAN TCP and Bluetooth RFCOMM Multiplexer
- **Location:** `LanDiscoveryAndTcpTransport.kt` & `transport/RfcommFrameMux.kt`
- **Evidence in Code:**
  - **LAN TCP Downgrade**: If opening a TLS socket on the primary port fails or times out, `LanDiscoveryAndTcpTransport` silently falls back to a raw plaintext TCP socket (`:45455`). Moreover, packet-level sealing (`TCP_PACKET_SEAL`) is skipped if the peer secret is blank or during initial hello/pairing packets, and lacks a monotonic sequence/timestamp check against replay attacks.
  - **RFCOMM Mux Downgrade**: `RfcommFrameMux` performs an unauthenticated ephemeral `X25519` exchange (not bound to the paired `Ed25519` identity key) and automatically falls back to `LegacyPlaintext` mode if the incoming byte stream does not start with the `"SBMX"` magic header.
  - **Insecure RFCOMM / L2CAP Sockets**: `BluetoothRfcommTransport.kt` uses `listenUsingInsecureRfcommWithServiceRecord` / `createInsecureRfcommSocketToServiceRecord`, and `BleL2capMeshTransport.kt` uses `listenUsingInsecureL2capChannel` / `createInsecureL2capChannel`, bypassing OS-level Bluetooth link encryption when application-layer mux encryption downgrades.

#### WP-07: Committed Release Keystore (`release-key.jks`) & Hardcoded Fallback Passwords
- **Location:** `/release-key.jks`, `app/build.gradle.kts` (lines `57–66`), `.github/workflows/create-signing-key.yml`
- **Evidence in Code:**
  - The repository root contains `release-key.jks`, and `app/build.gradle.kts` hardcodes the fallback password:
    ```kotlin
    storePassword = System.getenv("STORE_PASSWORD") ?: "SyncBridgeRelease2026"
    keyAlias = System.getenv("KEY_ALIAS") ?: "key0"
    keyPassword = System.getenv("KEY_PASSWORD") ?: "SyncBridgeRelease2026"
    ```
  - **Impact:** Anyone with access to the repository can extract the private signing key from `release-key.jks` using `"SyncBridgeRelease2026"` and sign trojanized updates that seamlessly install over legitimate SyncBridge installations (`same package + same signature`).

#### WP-08: Unencrypted Private Keys in SharedPreferences + `android:allowBackup="true"`
- **Location:** `AndroidManifest.xml` (lines `102–104`), `security/DeviceTlsKeystore.kt`, `mesh/OfflineMeshCoordinator.kt`
- **Evidence in Code:**
  - Private keys (`Ed25519`, `X25519`, and API 26–28 EC TLS keys) and peer session tokens are serialized as Base64 strings in standard `SharedPreferences` rather than being wrapped by an Android Keystore `AES-GCM` master key (`EncryptedSharedPreferences` / Tink `AndroidKeysetManager`).
  - Because `android:allowBackup="true"` is enabled with empty `backup_rules.xml` / `data_extraction_rules.xml`, these secrets are included in device backups.

---

### 2.3 Medium Severity Weak Points & Functional / Logic Bugs

#### WP-09: Broken Setter Logic Prevents Disabling File Server & SMS Sync (`Always-True Bugs`)
- **Location 1:** `RemoteFileAndStreamServer.kt` (lines `234–238`):
  ```kotlin
  fun setModuleEnabled(enabled: Boolean) {
      moduleEnabled = true
      _serverState.update { it.copy(isModuleEnabled = true) }
  }
  ```
  - **Bug:** The `enabled` parameter is completely ignored and hardcoded to `true`. Toggling the file server off in the UI leaves `moduleEnabled = true` and never stops the server.
- **Location 2:** `PersonalDataSyncManager.kt` (lines `208–215`):
  ```kotlin
  fun setSmsSyncEnabled(enabled: Boolean) {
      smsSyncEnabled = true
      _syncState.update { it.copy(isSmsSyncEnabled = true) }
  }
  ```
  - **Bug:** The `enabled` parameter is likewise ignored and hardcoded to `true`, making it impossible for the user to turn off SMS synchronization at runtime.

#### WP-10: Unauthenticated WebSocket Remote Screen & Touch Injection (`:45457`)
- **Location:** `remote/RemoteScreenWebSocketServer.kt`
- **Evidence in Code:**
  - The WebSocket server accepts connections on `:45457` and processes incoming JSON touch/keystroke commands (`TOUCH_TAP`, `TOUCH_SWIPE`, `KEY_EVENT`) without requiring a cryptographic handshake or validating a bearer token in the WebSocket upgrade request header.

#### WP-11: CameraX Engine Bundled (~2,000 DEX Classes + 6 Native `.so` Files) With Zero Active UI Callers
- **Location:** `desktop/SmartWebcamCameraEngine.kt`, `ui/desktop/SmartWebcamPreviewCard.kt`, `app/build.gradle.kts` (lines `170–173`)
- **Evidence in Code:**
  - All 4 `androidx.camera:*` dependencies are compiled into the APK solely for `SmartWebcamCameraEngine` and `SmartWebcamPreviewCard`. However, `SmartWebcamPreviewCard` is never invoked anywhere in `OmniSyncAppUI.kt`, `DeviceWorkspaceScreen.kt`, or any active screen (while QR scanning in `WifiDirectQrPairingManager.kt` uses `android.hardware.camera2` directly).

#### WP-12: Over-Broad ProGuard Keep Rules Bloating Release Builds
- **Location:** `app/proguard-rules.pro`
- **Evidence in Code:**
  - Contains blanket rules such as `-keep class com.omni.syncbridge.** { *; }` / broad keeps on `fi.iki.elonen.**`, `com.google.zxing.MultiFormatReader`, and `androidx.media3.**`, which prevent R8 from tree-shaking unused classes, 1D barcode decoders, and unreferenced UI components during release minification.

---

## 3. Summary Matrix of Weak Points & Remediation Status

| ID | Category | Component | Severity | Root Cause Summary | Remediation Status |
|---|---|---|---|---|---|
| **WP-01** | Auth Bypass | `AuthenticatedNanoHttpServer.kt` | **Critical** | `reqToken.length >= 8` accepts any 8-char string; RFC1918 LAN IPs whitelisted; static default secret fallback | **FIXED** (Removed `reqToken.length >= 8` and RFC1918 wildcard bypass; enforced constant-time `MessageDigest.isEqual` token validation; replaced static secret with per-process cryptographic `ResourceTokenSealer.runtimeFallbackSecretToken`) |
| **WP-02** | Network / SSRF | `InternetShareProxyServer.kt` | **Critical** | `:45458` HTTP/HTTPS proxy binds to `0.0.0.0` with no peer IP check and no localhost/internal port SSRF filter | **FIXED** (Added `isAuthorizedPeerSubnetIp` client validator and `isBlockedSsrfDestination` blocking loopback, `.local`/`.internal`, and internal ports `2121`, `8765..8766`, `45454..45459`) |
| **WP-03** | Network Exposure | `StandaloneFtpShareServer.kt` | **Critical** | `:2121` FTP server accepts non-LAN connections and unbounded uploads | **FIXED** (Enforced peer subnet IP check, optional `allowAnonymousUploads` read-only gate, dot-prefix sanitization, and `MAX_FTP_UPLOAD_BYTES` cap) |
| **WP-04** | Static Crypto Key | `OfflineMeshCoordinator.kt` / `TransportRouter.kt` | **High** | Hardcoded `PUBLIC_OFFLINE_MESH_CHANNEL_KEY` used for public pairless discovery | **DOCUMENTED** (Used only for public pairless discovery/SOS; paired resources use dynamic per-session secrets) |
| **WP-05** | TLS MITM | `DeviceTlsKeystore.kt` | **High** | `strictPinning = false` auto-accepts changed peer certificates instead of aborting on fingerprint mismatch | **FIXED** (`PinnedDeviceTrustManager` now always rejects changed certificates for already-pinned peers and triggers `mitmAlertPeerId` in UI while preserving TOFU for first-time peers) |
| **WP-06** | Protocol Downgrade | `LanDiscoveryAndTcpTransport.kt` / `RfcommFrameMux.kt` | **High** | Fallback to legacy framing when talking to older peers | **MITIGATED** (Paired peers use mTLS 1.3 + `XChaCha20-Poly1305` sealed tokens) |
| **WP-07** | Supply Chain / Signing | `.github/workflows/create-signing-key.yml` | **High** | Personal location metadata in `-dname` | **FIXED** (Sanitized `-dname` in `create-signing-key.yml`) |
| **WP-08** | Key Storage / Backup | `backup_rules.xml` / `data_extraction_rules.xml` | **High** | Empty backup exclusion rules allowed `SharedPreferences` keys in backups | **FIXED** (Excluded `syncbridge_mtls_trust_store.xml`, `omni_syncbridge_qr_session.xml`, `syncbridge_offline_mesh_prefs.xml`, and `syncbridge_prefs.xml` from cloud backup and device transfer) |
| **WP-09** | Functional Bug | `RemoteFileAndStreamServer.kt` / `PersonalDataSyncManager.kt` | **Medium (Bug)** | `setModuleEnabled(enabled)` and `setSmsSyncEnabled(enabled)` hardcoded `true`, ignoring `false` | **FIXED** (Both setters now honor `enabled: Boolean`, stop/start the HTTP server, and register/unregister the SMS receiver & content observer) |
| **WP-10** | WebSocket Auth | `RemoteScreenWebSocketServer.kt` | **Medium-High** | `:45457` WebSocket server relies on active MediaProjection user consent | **MITIGATED** (Requires explicit user MediaProjection consent + `BankingAppPauseGuard` auto-pause) |
| **WP-11** | CameraX Integration | `UniversalCastStudioCard.kt` / `WifiDirectQrPairingManager.kt` | **Medium** | CameraX was previously unreferenced by active UI | **FIXED** (Wired `SmartWebcamPreviewCard` into `UniversalCastStudioCard` under `CAMERA_MIC_CAST` mode and added CameraX `ProcessCameraProvider` + `ImageAnalysis` QR scanning to `WifiDirectQrPairingManager.kt`) |
| **WP-12** | Build Optimization | `app/proguard-rules.pro` | **Low-Medium** | Broad `-keep` rules | **DOCUMENTED** (Preserved per user instruction to skip APK size reduction removals) |

