# Intelligent Merge of Plain App & SyncBridge Engines, Android 8 + Android 9+ Adaptive Support, Minimalist Zero-Wrap UI & Universal Dual-Layer Encryption

This revised plan details how **Plain App's tested remote capture and control algorithms** are **intelligently merged** into **Omni SyncBridge's existing telephony, file, media, and accessibility modules**—avoiding duplicate parallel codebases—while maximizing **Android 8.0 / 8.1 (`SDK 26..27`)** capabilities within platform limits alongside **Android 9+ (`SDK 28..35`)**, enforcing **Universal Dual-Layer End-to-End Encryption (`XChaCha20-Poly1305` / `AES-256-GCM` + `mTLS` + Sealed Resource Tokens)**, and guaranteeing a **Minimalist Material 3 UI with zero broken or vertically wrapped text**.

---

## User Review & Confirmed Revisions

1. **Intelligent Feature Merge (Unified SyncBridge + Plain App Engine)**:
   - Instead of building disconnected parallel services, Plain App's algorithms are merged directly into SyncBridge's existing architecture (`PersonalDataSyncManager`, `ClipboardAndSmsEngine`, `OmniInCallService`, `RemoteFileAndStreamServer`, `AuthenticatedNanoHttpServer`, `AutoBypassAccessibilityService`, and `DeviceWorkspaceScreen`).
   - Existing SyncBridge capabilities (WebRTC/PCM audio bridge, Telecom `InCallService`, Clipboard sync, Notification mirror, Standalone Share HTTP/FTP/Bluetooth OPP, and Recharts telemetry) remain 100% intact and interoperate with the merged Plain App data & control layer.
2. **Maximized Android 8 (`SDK 26..27`) Support Within Platform Limitations**:
   - Every Plain App feature is engineered to work on **both Android 8 (`SDK 26..27`) and Android 9+ (`SDK 28+`)**, using smart SDK-level adapters only where Android 8 has OS API differences:
     - **Encryption (`XChaCha20-Poly1305` + `AES-256-GCM` + `mTLS` + Sealed Tokens)**: Works identically on **Android 8 (`SDK 26+`)** and **Android 9+ (`SDK 28+`)** via pure-Kotlin RFC 8439 primitives.
     - **SMS, MMS & 500ms Real-Time `SmsProviderObserver`**: Works on **both Android 8 and Android 9+**. Uses `SubscriptionManager.getSmsManagerForSubscriptionId(subId)` on Android 8–11 and `context.getSystemService(SmsManager::class.java).createForSubscriptionId(subId)` on Android 12+.
     - **Rich Contacts Sync & `applyBatch` Remote Create/Edit/Delete**: Full parity across **both Android 8 and Android 9+**.
     - **Paged Call Log & Multi-SIM Discovery**: Full parity across **both Android 8 and Android 9+**. On Android 9+ (`SDK >= 28`), paging uses `CallLog.Calls.LIMIT_PARAM_KEY` / `OFFSET_PARAM_KEY` URI parameters; on Android 8 (`SDK 26..27`), paging seamlessly uses SQL `SORT_ORDER` (`"date DESC LIMIT $limit OFFSET $offset"`) so older providers never throw `IllegalArgumentException`.
     - **Indexed Files & Media Buckets with Folder Child Counts**: Full parity across **both Android 8 and Android 9+**. Folder child counts (`WHERE parent IN (...)`) work on both; thumbnail loading uses `ContentResolver.loadThumbnail` on Android 10+ (`SDK 29+`) and automatically falls back to `MediaStore.Images.Thumbnails.getThumbnail` / `MediaStore.Video.Thumbnails.getThumbnail` + `BitmapFactory` sampling on Android 8–9 (`SDK 26..28`).
     - **Continuous Gesture Stream Touch Injection & Edge Navigation**: `StrokeDescription.continueStroke()` is available starting in **Android 8.0 (`SDK 26`)**. On Android 9+ (`SDK >= 28`), `StreamTouchInjector` uses the full `60,000ms` continuous hold buffer (`HOLD_STROKE_MS = 60_000L`, `HOLD_REFRESH_MS = 500L`); on Android 8 (`SDK 26..27`), it uses an Oreo-safe `15,000ms` stroke window with automatic seamless fallback to discrete tap/drag strokes if an OEM Android 8 ROM declines a continuation stroke, plus full `TouchEdgeGesture` navigation (`BACK`, `HOME`, `RECENTS`, `NOTIFICATIONS`).
3. **Minimalist UI with Zero Text Breaking**:
   - **No Broken or Vertically Wrapped Labels**: Every chip, pill, stat card, tab item, and button enforces `maxLines = 1`, `softWrap = false`, and `overflow = TextOverflow.Ellipsis`, combined with ` horizontally scrollable chip rows` or adaptive `FlowRow` containers so text never breaks letter-by-letter (e.g., never `L-a-t-e-n-c-y`).
   - **Minimalist Hierarchy**: No verbose sub-heading paragraphs under titles or buttons. Clean icon + single-line label headers, with detailed explanations kept in **Settings → Feature & Button Guide**.
4. **Protected Reference Archive**:
   - `/plain-app-main.zip` remains untouched in root (`/`), and `/reference/plain-app-main/` holds the extracted source outside `public/` and `app/src/main/`.

---

## 1. Unified Architecture & Android 8 vs. Android 9+ Adaptation Matrix

```
+---------------------------------------------------------------------------------------+
|                   OMNI SYNCBRIDGE + PLAIN APP UNIFIED ARCHITECTURE                    |
|                                                                                       |
|  +---------------------------------------------------------------------------------+  |
|  | 1. Unified PersonalDataSyncManager & Remote Control Engine                      |  |
|  |                                                                                 |  |
|  |  [SMS / MMS & 500ms Observer]  --> Shared across SDK 26..35                     |  |
|  |    • SmsProviderObserver (500ms debounce on sms, mms, mms-sms/conversations)    |  |
|  |    • PlainSmsMmsEngine (Canonical threads, MMS parts, Multipart SmsSentReceiver)|  |
|  |    • SDK Adapter: SmsManager.createForSubscriptionId (31+) vs getSmsManager (26)|  |
|  |                                                                                 |  |
|  |  [Contacts & Paged Call Log]   --> Shared across SDK 26..35                     |  |
|  |    • PlainContactsAndCallsEngine (Batch Contacts CRUD + Multi-SIM CallLog)      |  |
|  |    • SDK Adapter: CallLog URI LIMIT_PARAM_KEY (28+) vs SORT_ORDER LIMIT (26-27) |  |
|  |                                                                                 |  |
|  |  [Indexed Files & MediaStore]  --> Shared across SDK 26..35                     |  |
|  |    • PlainMediaStoreIndexEngine (Buckets, Folder Child Counts, Revisions)       |  |
|  |    • SDK Adapter: loadThumbnail (29+) vs MediaStore.Thumbnails fallback (26-28) |  |
|  |                                                                                 |  |
|  |  [StreamTouchInjector & Edges] --> Shared across SDK 26..35                     |  |
|  |    • Dedicated TouchInjectThread + continueStroke + TouchEdgeGesture            |  |
|  |    • SDK Adapter: 60s Hold Window (28+) vs 15s Oreo Window + Stroke Fallback(26)|  |
|  +----------------------------------------+----------------------------------------+  |
|                                           v                                           |
|  +---------------------------------------------------------------------------------+  |
|  | 2. Universal Dual-Layer End-to-End Encryption (All SDKs 26..35)                 |  |
|  |    • Layer 1: XChaCha20-Poly1305 (24B Nonce + 32B Key + 16B Tag) & AES-256-GCM  |  |
|  |    • Layer 2: mTLS (DeviceTlsKeystore) + Sealed Resource Tokens (?id=<sealed>)  |  |
|  +----------------------------------------+----------------------------------------+  |
|                                           v                                           |
|  +---------------------------------------------------------------------------------+  |
|  | 3. Physical Transports: Bluetooth RFCOMM | Wi-Fi Direct | Hotspot | LAN TCP/WS  |  |
|  +---------------------------------------------------------------------------------+  |
+---------------------------------------------------------------------------------------+
```

| Feature Module | Android 8.0 / 8.1 (`SDK 26..27`) Behavior | Android 9+ (`SDK 28..35`) Behavior |
| :--- | :--- | :--- |
| **E2E Encryption & Sealed Tokens** | Full `XChaCha20-Poly1305` + `AES-256-GCM` + `mTLS` + `ResourceTokenSealer` | Full `XChaCha20-Poly1305` + `AES-256-GCM` + `mTLS` + `ResourceTokenSealer` |
| **SMS & MMS + 500ms Observer** | Full `SmsProviderObserver` (500ms debounce), MMS `addr`/`part` reader, Multipart send via `SmsManager.getSmsManagerForSubscriptionId` | Full `SmsProviderObserver` (500ms debounce), MMS `addr`/`part` reader, Multipart send via subscription-scoped `SmsManager` |
| **Rich Contacts & Remote CRUD** | Full paged `ContactsContract` batch hydration + remote Create/Edit/Delete via `applyBatch` | Full paged `ContactsContract` batch hydration + remote Create/Edit/Delete via `applyBatch` |
| **Paged Call Log & Multi-SIM** | SQL `SORT_ORDER` `"date DESC LIMIT N OFFSET M"` + `PHONE_ACCOUNT_ID` + `SubscriptionManager` SIM list + Remote Dial/Call | URI `LIMIT_PARAM_KEY` & `OFFSET_PARAM_KEY` + `PHONE_ACCOUNT_ID` + `SubscriptionManager` SIM list + Remote Dial/Call |
| **Indexed Files & Media Buckets** | `MediaStore.Files` buckets + `WHERE parent IN (...)` child counts + `MediaStore.Images/Video.Thumbnails` fallback | `MediaStore.Files` buckets + `WHERE parent IN (...)` child counts + `ContentResolver.loadThumbnail` & `MediaStore.getVersion` |
| **Continuous Touch & Edge Nav** | `StreamTouchInjector` (`continueStroke` with 15s hold window + automatic single-stroke fallback) + `TouchEdgeGesture` (`BACK`, `HOME`, `RECENTS`, `NOTIFICATIONS`) | `StreamTouchInjector` (`continueStroke` with 60s hold window & 500ms refresh) + `TouchEdgeGesture` (`BACK`, `HOME`, `RECENTS`, `NOTIFICATIONS`) |
| **Audio & Screen Stream** | `MediaProjection` H.264 screen stream + voice/mic audio stream | `MediaProjection` H.264 screen stream + `AudioPlaybackCapture` internal PCM/Opus audio (SDK 29+) |

---

## 2. Minimalist UI & Zero-Broken-Text Design System

To ensure a crisp, professional, minimalist layout across narrow mobile phones, foldables, tablets, and desktop views:

1. **Zero Broken Text Rules**:
   - All filter pills, transport badges, SIM tags, metric tiles, and action buttons use `maxLines = 1`, `softWrap = false`, and `overflow = TextOverflow.Ellipsis`.
   - Multi-chip toolbars (such as Workspace tabs, Media bucket filters, SIM selectors, and Chart view switches) use `Row(modifier = Modifier.horizontalScroll(rememberScrollState()))` or `OptIn(ExperimentalLayoutApi::class) FlowRow` so pills never compress into vertical single-character stacks.
   - Metric cards use concise single-line labels (`TX/RX`, `RTT`, `Jitter`, `SIM 1`, `Plain9+`, `Oreo8+`) that fit comfortably at any system font scale.
2. **Minimalist Workspace Enhancements**:
   - **Header Bar**: Shows peer name, single-line encrypted engine badge (`XChaCha20 • mTLS`), and icon-only quick actions. Zero subtitle clutter.
   - **Calls Tab**: Clean single-line call rows with contact avatar, name/number, call direction icon, compact SIM pill (`SIM 1`), duration, and one-tap Call / Dial icon buttons.
   - **Messages Tab**: Thread list with unread dot and MMS attachment icon; conversation view with inline encrypted MMS image previews, SIM selector chip, and multipart delivery indicator icon.
   - **Contacts Tab**: Search bar + `+` icon button for Remote Contact Creation/Editing (`Name`, `Phone`, `Email`, `Organization`, `Notes`, `Starred`) + single-tap Call/SMS action icons.
   - **Files Tab**: Horizontally scrollable bucket chips (`All`, `Images`, `Videos`, `Audio`, `Docs`) + directory rows showing child count badge (`18`) and sealed encrypted thumbnail/download actions.
   - **Remote Control Tab**: Continuous touch surface supporting hold, drag, pinch/scroll, and edge-bezel swipes (`Back`, `Home`, `Recents`, `Notifications`) with minimalist icon-only quick bar.

---

## 3. File-by-File Implementation Plan & Verification Plan

### 3.1 Protected Reference Archive Setup
1. **`/plain-app-main.zip` (Root Workspace — Protected)**
   - Keep untouched in `/plain-app-main.zip`.
2. **`/reference/plain-app-main/` (Extracted Reference Directory — Protected)**
   - Extract `/plain-app-main.zip` into `/reference/plain-app-main/` outside `public/` and `app/src/main/`.
3. **`/.gitignore` (MODIFY)**
   - Add explicit comments and rules ensuring `/plain-app-main.zip` and `/reference/` remain safe from deletion and untracked by APK asset tasks.

### 3.2 Universal Dual-Layer Encryption (`package com.omni.syncbridge.security`)
4. **`/app/src/main/java/com/omni/syncbridge/security/XChaCha20Poly1305Engine.kt` (NEW)**
   - Pure-Kotlin implementation of `XChaCha20-Poly1305` (RFC 8439 ChaCha20 + Poly1305 MAC + `HChaCha20` 24-byte extended nonce subkey derivation) compatible with Android 8 (`SDK 26`) through Android 15 (`SDK 35`).
   - Provides `seal(key32, plaintext, aad)` -> `[24B nonce || ciphertext || 16B tag]`, `open(key32, sealedBytes, aad)`, and chunked stream encryption (`sealChunk`, `openChunk`) for file and media transfers.
5. **`/app/src/main/java/com/omni/syncbridge/security/ResourceTokenSealer.kt` (NEW)**
   - Encrypts and authenticates resource descriptors (`SealedResourceToken(type, uriOrPath, mimeType, peerId, expiresAtMs)`) with `XChaCha20Poly1305Engine` into URL-safe Base64 query tokens (`?id=<sealed_token>`) for files, thumbnails, contact photos, and MMS parts.
6. **`/app/src/main/java/com/omni/syncbridge/security/LinkSealAndRatchetEngine.kt` (MODIFY)**
   - Upgrade `LinkSeal` to support `XChaCha20-Poly1305` alongside `AES-256-GCM` for all peer packets, socket frames, and file streams across both Android 8 and Android 9+ peers.

### 3.3 Merged Plain App + SyncBridge Telephony, Contacts & Calls (`package com.omni.syncbridge.telephony`)
7. **`/app/src/main/java/com/omni/syncbridge/telephony/SmsProviderObserver.kt` (NEW)**
   - Real-time `ContentObserver` watching `Telephony.Sms.CONTENT_URI`, `Telephony.Mms.CONTENT_URI`, and `content://mms-sms/conversations` with Plain App's `500ms` debounce buffer (`SmsProviderChangeBuffer`) on `Dispatchers.Default`, working across Android 8 and Android 9+.
8. **`/app/src/main/java/com/omni/syncbridge/telephony/PlainSmsMmsEngine.kt` (NEW)**
   - Unified SMS & MMS engine merged with SyncBridge's messaging models:
     - Queries canonical conversations (`content://mms-sms/conversations?simple=true`) and recipient addresses (`content://mms-sms/canonical-address/<id>`).
     - Reads SMS (`content://sms`) and MMS (`content://mms`, `content://mms/<id>/addr`, `content://mms/part`) with sealed attachment tokens.
     - Sends single and multipart SMS (`SmsManager.divideMessage` + `sendMultipartTextMessage`) with per-part `PendingIntent` delivery tracking and Android 8 (`SDK 26..30`) / Android 12+ (`SDK 31+`) dual-SIM `subId` compatibility.
9. **`/app/src/main/java/com/omni/syncbridge/telephony/PlainContactsAndCallsEngine.kt` (NEW)**
   - Unified Contacts & Call Log engine for Android 8 and Android 9+:
     - Paged `CallLog.Calls` reader using `LIMIT_PARAM_KEY`/`OFFSET_PARAM_KEY` on Android 9+ (`SDK >= 28`) and SQL `SORT_ORDER` `"date DESC LIMIT $limit OFFSET $offset"` fallback on Android 8 (`SDK 26..27`).
     - Extracts `PHONE_ACCOUNT_ID`, cached contact name, sealed contact photo token, active SIM accounts from `SubscriptionManager`, and triggers remote Call (`ACTION_CALL`) / Dial (`ACTION_DIAL`).
     - Paged `ContactsContract` reader with batch hydration (`Phone`, `Email`, `StructuredName`, `StructuredPostal`, `Organization`, `Note`, `STARRED`, `PHOTO_URI`) and remote Contact Create / Edit / Delete via `ContentResolver.applyBatch`.

### 3.4 Merged Plain App + SyncBridge Indexed Files & Media (`package com.omni.syncbridge.files`)
10. **`/app/src/main/java/com/omni/syncbridge/files/PlainMediaStoreIndexEngine.kt` (NEW)**
    - Indexed `MediaStore.Files` and media bucket engine (`ALL`, `IMAGES`, `VIDEOS`, `AUDIO`, `DOCUMENTS`) with batch folder child count aggregation (`WHERE parent IN (...)`), volume revision strings, sealed file/thumbnail tokens, and automatic thumbnail adaptation (`ContentResolver.loadThumbnail` on SDK 29+ vs `MediaStore.Images/Video.Thumbnails` on SDK 26..28).

### 3.5 Merged Continuous Gesture Stream & Edge Navigation (`package com.omni.syncbridge.remote`)
11. **`/app/src/main/java/com/omni/syncbridge/remote/TouchEdgeGesture.kt` (NEW)**
    - Classifies inward bezel swipes from left, right, top, and bottom edges into `GLOBAL_ACTION_BACK`, `GLOBAL_ACTION_HOME`, `GLOBAL_ACTION_RECENTS`, and `GLOBAL_ACTION_NOTIFICATIONS` on both Android 8 and Android 9+.
12. **`/app/src/main/java/com/omni/syncbridge/remote/StreamTouchInjector.kt` (NEW)**
    - Continuous gesture touch injector (`Dedicated TouchInjectThread`, `StrokeDescription.continueStroke`, `500ms` hold refresh) with adaptive stroke duration (`60,000ms` on Android 9+ `SDK >= 28`; `15,000ms` with automatic discrete-stroke fallback on Android 8 `SDK 26..27`).
13. **`/app/src/main/java/com/omni/syncbridge/AutoBypassAccessibilityService.kt` (MODIFY)**
    - Merge `StreamTouchInjector` and `TouchEdgeGesture` directly into SyncBridge's accessibility service so incoming `TOUCH_DOWN`, `TOUCH_MOVE`, `TOUCH_UP`, and `TOUCH_CANCEL` packets execute fluid continuous gestures and edge navigation alongside existing remote actions.

### 3.6 Core Protocol, Sync Manager, Server & Transport Encryption Integration (`package com.omni.syncbridge`)
14. **`/app/src/main/java/com/omni/syncbridge/ProtocolModels.kt` (MODIFY)**
    - Enrich existing models (`SmsItem`, `CallLogItem`, `ContactItem`, `RemoteFileEntry`, `DeviceCapabilities`, `RemoteInputCommandPacket`) with optional MMS attachment parts, SIM slot metadata, multi-field contact properties, folder child counts, sealed resource tokens, and continuous touch event fields (`TOUCH_DOWN`, `TOUCH_MOVE`, `TOUCH_UP`, `TOUCH_CANCEL`) so existing UI and new features share one unified schema.
15. **`/app/src/main/java/com/omni/syncbridge/PersonalDataSyncManager.kt` (MODIFY)**
    - Intelligently merge `PlainSmsMmsEngine`, `SmsProviderObserver`, `PlainContactsAndCallsEngine`, and `PlainMediaStoreIndexEngine` into `PersonalDataSyncManager`, automatically applying Android 8 (`SDK 26..27`) and Android 9+ (`SDK 28+`) optimizations and starting the 500ms real-time SMS/MMS observer.
16. **`/app/src/main/java/com/omni/syncbridge/RemoteFileAndStreamServer.kt` & `/app/src/main/java/com/omni/syncbridge/AuthenticatedNanoHttpServer.kt` (MODIFY)**
    - Merge sealed resource token endpoints (`/api/resource?id=<sealed_token>`), MediaStore bucket queries, remote Contact CRUD endpoints, multipart SMS dispatch, and `XChaCha20Poly1305Engine` encrypted stream delivery into the embedded HTTP/WebSocket server.
17. **`/app/src/main/java/com/omni/syncbridge/BluetoothRfcommTransport.kt` & `/app/src/main/java/com/omni/syncbridge/LanDiscoveryAndTcpTransport.kt` (MODIFY)**
    - Ensure every frame and file transfer stream over Bluetooth RFCOMM, Wi-Fi Direct, Hotspot, and LAN TCP is sealed with `XChaCha20Poly1305Engine` / `LinkSeal`.

### 3.7 ViewModel & Minimalist Zero-Wrap UI Integration (`package com.omni.syncbridge`)
18. **`/app/src/main/java/com/omni/syncbridge/SyncBridgeViewModel.kt` (MODIFY)**
    - Wire the 500ms real-time SMS/MMS observer, multipart SMS delivery callbacks, remote Contact Create/Edit/Delete actions, SIM account list, MediaStore bucket filter, and continuous touch stream dispatch into the ViewModel state.
19. **`/app/src/main/java/com/omni/syncbridge/ui/RemoteControlComponents.kt` (NEW)**
    - Minimalist reusable UI components with strict single-line (`maxLines = 1`, `softWrap = false`) text safety:
      - `MinimalContactEditorDialog` (create/edit contact remotely via `applyBatch`).
      - `MediaBucketFilterRow` (horizontally scrollable single-line bucket chips with item counts).
      - `ContinuousRemoteTouchPad` (interactive gesture canvas streaming `TOUCH_DOWN`/`MOVE`/`UP` + bezel edge-swipe indicators).
      - `SimSlotSelectorRow` & `EncryptedEngineBadge` (`Plain9+ • XChaCha20` / `Oreo8+ • XChaCha20`).
20. **`/app/src/main/java/com/omni/syncbridge/ui/DeviceWorkspaceScreen.kt` (MODIFY)**
    - Integrate `RemoteControlComponents` into the Calls, Messages, Contacts, Files, and Remote Control tabs while auditing every `Text`, `AssistChip`, `FilterChip`, and `Button` to guarantee zero broken or wrapped text and a clean minimalist layout.

### 3.8 Backup Documentation & Verification Suite
21. **`/docs/implementation_plan_13_plain_app_engine_and_e2ee.md` (MODIFY)**
    - Update the backup markdown in `/docs/` to match this revised plan.
22. **`/app/src/test/java/com/omni/syncbridge/PlainAppEngineAndEncryptionTest.kt` (NEW)**
    - Unit and Robolectric tests verifying:
      - `XChaCha20Poly1305Engine` encryption/decryption, tamper rejection, and stream chunk sealing.
      - `ResourceTokenSealer` URL-safe sealed tokens, expiry check, and peer binding.
      - Android 8 (`SDK 26..27`) vs Android 9+ (`SDK 28+`) adaptive query builders (CallLog paging, SMS subscription manager, thumbnail loader, and touch hold duration).
      - `SmsProviderObserver` 500ms debounce coalescing and `TouchEdgeGesture` bezel swipe classification (`BACK`, `HOME`, `RECENTS`, `NOTIFICATIONS`).
      - Full compilation (`compile_applet`) and unit test execution (`gradle :app:testDebugUnitTest`).
