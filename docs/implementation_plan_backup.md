# Omni SyncBridge — File-by-File Implementation Plan & Edit Log

## 1. Architecture & UX Overview

This plan converts every requirement from the reference specification into an exact, codebase-verified, **file-by-file edit log** for `package com.omni.syncbridge`.

### Core Experience Goals
- **Strict Offline Clarity**: Only `Devices` and `Settings` appear in the bottom navigation bar / tablet navigation rail while disconnected. `Studio`, `Phone`, and `Files` appear dynamically once `connectedPeers.isNotEmpty()`. No fake battery, temperature, Android version, SIM, or active-transport strings appear for offline devices.
- **Edge-to-Edge & Full-Screen Discipline**: Settings, Per-Device Workspace, and the new full-screen Cast Receiver respect `statusBarsPadding()` / `WindowInsets.safeDrawing` without clipping or colliding with the system status bar. The top app bar hides in Settings and full-screen views, and never truncates tab titles.
- **Scoped Permissions & Real Live-Socket Pairing**: Bluetooth flows request only Bluetooth permissions/radio; Wi-Fi flows request only Wi-Fi/Nearby permissions/radio. Scanning never posts a notification. Tapping a discovered peer opens a real RFCOMM/TCP socket first, shows live connecting feedback, and only then runs the 6-digit PIN handshake on both devices. QR pairing strictly follows role (`HOST` shows QR; `RECEIVER` auto-opens scanner with no tab switcher) and auto-closes/connects upon scan.
- **Center-Oriented Dialogs & Minimalist Surfaces**: All modals (`QuickShare`, `Device Manage`, `Studio Speakers / Cast / Tune`, `Peer Quick Switch`) become responsive centered `Dialog`s for phone and tablet. A single reusable `CompactSearchBar` (`40.dp` height, `10.dp` radius) standardizes search across Contacts, Messages, Files, and App Notification Filter. Sub-headings, numbered lists, and redundant settings (`Transport Priority`, `Default Operating Role`, permanent `Outgoing SIM:` row) are removed.

### UI & Transport State Flow

```text
+-----------------------------------------------------------------------------+
|                           OmniSyncAppUI (Root)                              |
|  connectedPeers.isEmpty()  ──► Nav: [Devices, Settings]                     |
|  connectedPeers.isNotEmpty()► Nav: [Devices, Studio, Phone, Files, Settings]|
|  TopBar hidden on: Settings | PhoneWorkspace | CastReceiverFullScreen       |
+-------------------+-------------------------+-------------------------------+
                    |                         |
      +-------------v-------------+     +-----v-------------------------+
      | AddDeviceGuidedSheet      |     | Studio & Universal Cast       |
      | - BT Tab -> CONNECT_BT    |     | - Offline guard (muted+toast) |
      | - Wi-Fi  -> CONNECT_WIFI  |     | - Centered Dialogs (8D/Cast/  |
      | - No scan notification    |     |   Tune/Create Group)          |
      | - Live socket -> PIN sync |     | - CastReceiverFullScreen      |
      | - Role QR:                |     |   (OLED black, SurfaceView)   |
      |   HOST -> Show QR only    |     +-------------------------------+
      |   RECEIVER -> Auto Camera |
      +---------------------------+
```

### Naming Alignment Note
The reference specification mentions three logical names whose actual paths in this repository are:
- `OmniSyncService.kt` → `/app/src/main/java/com/omni/syncbridge/HybridTransportService.kt`
- `BleRoleBeaconManager.kt` → `/app/src/main/java/com/omni/syncbridge/transport/BleRoleBeaconAndHandoverManager.kt`
- `CastReceiverFullScreen.kt` → **New file** at `/app/src/main/java/com/omni/syncbridge/ui/cast/CastReceiverFullScreen.kt`

---

## 2. New Files to Create

### File 1 (NEW): `/app/src/main/java/com/omni/syncbridge/ui/components/CompactSearchBar.kt`
- **Purpose**: Single reusable minimalist search bar used across Contacts, Messages, Remote Files, and App Notification Filter.
- **Design**:
  - Height `40.dp`, `RoundedCornerShape(10.dp)`, subtle tonal container (`surfaceContainerHigh`), `1.dp` border (`outlineVariant`), `BasicTextField` with `singleLine = true`, leading `Icons.Default.Search` (`18.dp`), short placeholder text, and trailing clear `Icons.Default.Close` icon button (`48.dp` touch target / accessible `contentDescription`) when query is non-empty.
  - Accepts `query: String`, `onQueryChange: (String) -> Unit`, `placeholder: String`, `testTag: String`, and `modifier: Modifier = Modifier`.
  - Works smoothly on compact phones and expanded tablets (`widthIn(max = 600.dp)` friendly).

### File 2 (NEW): `/app/src/main/java/com/omni/syncbridge/ui/cast/CastReceiverFullScreen.kt`
- **Purpose**: Dedicated OLED-friendly full-screen Cast Receiver display launched whenever Cast Receiver mode is active.
- **Design**:
  - Full-screen pure black (`Color.Black`) container with `BackHandler { onClose() }`, `statusBarsPadding()`, and `navigationBarsPadding()`.
  - Acquires `WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON` via `DisposableEffect` while open and clears it on dispose.
  - Hosts `AndroidView` wrapping a `SurfaceView` whose `SurfaceHolder.Callback` calls `onAttachReceiverSurface(holder.surface)` / `onAttachReceiverSurface(null)` on creation/destruction.
  - Top floating translucent pill bar showing live cast protocol (`Google Cast V2` / `Miracast WFD` / `Direct Cast`), resolution/FPS telemetry (`telemetry.resolutionLabel`), mute/volume toggle, and a `Close` icon button (`testTag = "cast_receiver_close_button"`).
  - Centered waiting indicator when `mode == CastOperatingMode.RECEIVER_READY` (displaying receiver device name and ready status) that fades out as soon as video frames stream (`CastOperatingMode.RECEIVER_STREAMING`).

---

## 3. File-by-File Edit Log (Existing Files)

### Section A — Navigation Bar, Insets, Top Bar, Dialogs & ViewModel State

#### 1. `/app/src/main/java/com/omni/syncbridge/ui/SyncBridgeViewModel.kt`
- **`SyncBridgeUiState`**:
  - Add `val hasConnectedInSession: Boolean = false` (latched `true` once `connectedPeers.isNotEmpty()` during the current app process lifetime; never reset to `false` on disconnect so the user can inspect the session's Activity Log).
  - Add `val isCastReceiverFullScreenOpen: Boolean = false` to coordinate launching/closing `CastReceiverFullScreen`.
  - Add `val isConnectingPeerId: String? = null` (or expose live connecting peer state from `TransportRouter`) so `AddDeviceGuidedSheet` renders a real `"Connecting..."` progress state on the tapped peer card.
- **Router / Peer Collection (`attachRouter`)**:
  - Whenever `router.peers` emits a non-empty list, update `_uiState.update { it.copy(hasConnectedInSession = true) }`.
- **Scoped Discovery & QR Auto-Connect**:
  - Ensure `startBluetoothDiscoveryScan()` and `startWifiDiscoveryScan()` remain strictly separated (BT scan does not trigger Wi-Fi scan or Wi-Fi prompts; Wi-Fi scan does not trigger BT scan or BT prompts).
  - Add/verify `openCastReceiverFullScreen(open: Boolean)` which toggles `setCastReceiverEnabled(true)` and opens/closes `isCastReceiverFullScreenOpen`.
  - Add `startCameraAndMicCast(targetIp: String)` or route `Audio Cast`, `Screen Cast`, and `Camera & Mic Cast` cleanly through `UniversalCastEngine` + `StudioController`.
  - Update `dialNumberWithSim(number: String, simSlotIndex: Int)` so the explicit SIM slot chosen in the dial dialog is passed directly to `workspaceController` / `TransportRouter` without stale-state race conditions.

#### 2. `/app/src/main/java/com/omni/syncbridge/ui/OmniSyncAppUI.kt`
- **Strict Offline Navigation Bar & Rail (lines ~175–215)**:
  - Change `visibleTabs` calculation to strictly check `connectedPeers.isNotEmpty()`:
    - When `connectedPeers.isEmpty()`: `listOf(PrimaryTab.DEVICES, PrimaryTab.SETTINGS)`.
    - When `connectedPeers.isNotEmpty()`: `listOf(PrimaryTab.DEVICES, PrimaryTab.STUDIO, PrimaryTab.COMMS, PrimaryTab.FILES, PrimaryTab.SETTINGS)`.
  - Ensure `LaunchedEffect(visibleTabs)` snaps `currentTab` back to `PrimaryTab.DEVICES` if the currently selected tab disappears on disconnect (or if `STUDIO` is accessed offline, the Studio guard applies).
- **Full-Screen Settings & Cast Receiver Overlay (lines ~318–350, ~1170–1215)**:
  - Hide `UltraSlimTopAppBar` when `currentTab == PrimaryTab.SETTINGS || isPhoneWorkspaceOpen || uiState.isCastReceiverFullScreenOpen`.
  - Render `CastReceiverFullScreen` as a top-level full-screen overlay when `uiState.isCastReceiverFullScreenOpen` is `true`.
- **Top Frozen Bar Truncation Fix (`UltraSlimTopAppBar`, lines ~1218–1410)**:
  - Remove rigid `height(56.dp)` clipping; use `heightIn(min = 56.dp)` with proper `statusBarsPadding()`.
  - Give the tab title (`Devices`, `Studio`, `Phone`, `Files`) priority width (`maxLines = 1`, `softWrap = false`) so it never truncates to `"De..."` or `"Ph..."`.
  - Cap the peer status pill (`Modifier.widthIn(max = 148.dp)`) and simplify its text to a clean status label (peer alias when connected, `"Standby"` when idle) — remove cluttered inline battery/temp/signal strings from the top bar pill.
- **Remove Own-Device Telemetry Fallback (`PeerAndBackpackQuickSheet` & `BackpackLockOverlay` call, lines ~1171–1180, ~1538–1594)**:
  - Convert `PeerAndBackpackQuickSheet` from `ModalBottomSheet` to a responsive centered `Dialog` (`widthIn(max = 440.dp)`, `RoundedCornerShape(24.dp)`).
  - Remove `(primaryPeer ?: localNode).batteryPct` and `(primaryPeer ?: localNode).tempCelsius` fallback; display peer battery/temp **only** when `primaryPeer != null && primaryPeer.hasLiveTelemetry`.
- **Scoped Pre-Connect Permission Routing (lines ~590–735)**:
  - Replace all `PreConnectScope.CONNECT` calls with `PreConnectScope.CONNECT_BLUETOOTH` for Bluetooth scan/connect/QR actions and `PreConnectScope.CONNECT_WIFI` for Wi-Fi scan/connect/QR actions.
  - Pass `selectedRole = uiState.topologyMode` into `QrPairingModal` and auto-close both `QrPairingModal` and `AddDeviceGuidedSheet` inside the QR payload scanned callback immediately after calling `viewModel.connectFromQrPayload(payload)`.
- **Auto-Arising / Auto-Closing Offline Toast**:
  - Maintain a lightweight floating centered/bottom toast banner in `OmniSyncAppUI` (or inside `AudioSyncScreen`) with `LaunchedEffect(toastMessage) { delay(2200L); toastMessage = null }` for `"Connect a device first"`.

#### 3. `/app/src/main/java/com/omni/syncbridge/ui/BackpackLockOverlay.kt`
- Make `batteryPercent: Int?` and `temperatureCelsius: Float?` nullable; only render the battery/temperature telemetry row when non-null (so disconnected Backpack Mode never impersonates peer telemetry).

---

### Section B — Devices Page, Per-Device Workspace & Guided Add-Device / QR Pairing

#### 4. `/app/src/main/java/com/omni/syncbridge/ui/OverviewScreen.kt`
- **Conditional `Activity Log` Button (lines ~310–330)**:
  - Accept `hasConnectedInSession: Boolean` (from `uiState.hasConnectedInSession`). Render the `Activity Log` button **only** when `hasConnectedInSession` is `true`.
- **Two-Row `MergedPeerDeviceCard` Redesign (lines ~615–801)**:
  - Row 1: Device form-factor icon (`PhoneAndroid` / `TabletMac`) + full-width device name (`Modifier.weight(1f)`, `maxLines = 1`, `overflow = TextOverflow.Ellipsis`) + `MoreVert` overflow menu button.
  - Row 2: Role & connection status pill (`Connected · Host` or `Saved Offline · Receiver`) + optional `DEFAULT` badge + compact single-line `Connect` / `Open` action button (`maxLines = 1`, `softWrap = false`).
  - Ensures long device names (e.g., `"Asus Zenfone 10"`) are never crushed to `"Asus ..."`.
- **Centered Device Management Dialog (`device_manage_sheet`, lines ~476–610)**:
  - Convert from `ModalBottomSheet` to a responsive centered `Dialog` (`DialogProperties(usePlatformDefaultWidth = false)`, `widthIn(max = 440.dp)`, `RoundedCornerShape(24.dp)`, `padding(16.dp)`).

#### 5. `/app/src/main/java/com/omni/syncbridge/ui/DeviceWorkspaceScreen.kt`
- **Safe System Insets (line ~135 & `PersistentDeviceTopHeader` lines ~363–478)**:
  - Apply `Modifier.statusBarsPadding()` to `PersistentDeviceTopHeader` and `Modifier.navigationBarsPadding()` to the workspace bottom bar so headers never overlap the system clock, notification icons, or camera cutout when full-screen on phones.
- **Eliminate Fake Offline Telemetry (`PersistentDeviceTopHeader`, lines ~363–478)**:
  - Remove hardcoded fallbacks `peer?.batteryPct ?: 100`, `peer?.cellularSignalBars ?: 0`, and `peerSdkVersion ?: 26` (`Android 8`).
  - When `peer == null` (offline saved device): render **only** the role badge (`Host` / `Receiver`) and a clean `Saved Offline` pill.
  - When `peer != null`: render SIM bars, battery %, temperature, and Android version badges **only** when real live telemetry (`peer.hasLiveTelemetry` / valid `androidSdkVersion > 0`) has been received.
- **Minimalist `PerDeviceSettingsPage` Cleanup (lines ~855–1307)**:
  - Fix line ~855/892: when `peer == null`, display `"Status: Offline"` instead of falling back to `TransportType.BLUETOOTH_RFCOMM` (`"Active Link: BLUETOOTH_RFCOMM"`).
  - Remove all numbered prefixes (`1.`, `2.`, `3.`, `4.`) from section headings.
  - Remove all verbose explanation paragraphs under buttons and toggles.
  - Tighten button labels (`"Turn On Hotspot"`, `"Request Password"`, `"Disconnect"`, `"Remove"`) with `maxLines = 1`, `softWrap = false`, and balanced button widths to prevent any text clipping.

#### 6. `/app/src/main/java/com/omni/syncbridge/ui/modals/AddDeviceGuidedSheet.kt`
- **Split Bluetooth vs Wi-Fi Scan Callbacks**:
  - Replace the single `onStartScan: () -> Unit` callback with `onStartBluetoothScan: () -> Unit` and `onStartWifiScan: () -> Unit`.
  - When the user selects the Bluetooth tab/tile, invoke `onStartBluetoothScan()` (gated only by `CONNECT_BLUETOOTH`). When the user selects the Wi-Fi tab/tile, invoke `onStartWifiScan()` (gated only by `CONNECT_WIFI`).
- **Live Socket Connecting Indicator**:
  - Pass `connectingPeerId: String?` and render an inline `CircularProgressIndicator(strokeWidth = 2.dp)` + `"Connecting..."` label on the tapped BT or Wi-Fi peer card while the RFCOMM/TCP socket handshake is in flight.
- **Friendly Name Display**:
  - Prefer friendly device names (`bt.name`, `lanPeer.deviceName`) and avoid showing raw MAC addresses as primary titles.
- **Role-Based QR Launch**:
  - Label the QR button contextually by role (`"Show Host QR"` when `HOST`, `"Scan Host QR"` when `RECEIVER`) and pass the active transport mode (`BLUETOOTH` vs `WIFI`) into `QrPairingModal`.

#### 7. `/app/src/main/java/com/omni/syncbridge/ui/modals/QrPairingModal.kt`
- **Strict Role-Based QR Behavior (Remove Tab Switcher)**:
  - Add `selectedRole: TopologyMode` parameter.
  - Remove the `TabRow` (`My QR` / `Scan QR`) completely (lines ~200–218).
  - If `selectedRole == TopologyMode.HOST` (or `SIMULTANEOUS`):
    - Directly render `ShowMinimalQrTabContent` showing the Host's Bluetooth/Wi-Fi QR code and automatically trigger `onPrepareWifiDirectQrGroup()` when in Wi-Fi mode.
  - If `selectedRole == TopologyMode.RECEIVER`:
    - Directly render `ScanMinimalQrTabContent` and auto-launch the camera scanner inside `LaunchedEffect(Unit)` (requesting `CAMERA` permission if needed) — remove the redundant `"Start Camera Scan"` button (lines ~374–387).
  - Immediately invoke `onQrPayloadScanned(payload)` and `onDismiss()` on first valid decode so the modal auto-closes and live connection starts immediately.

#### 8. `/app/src/main/java/com/omni/syncbridge/ui/modals/QuickShareAndClipboardSheet.kt`
- **Convert `ModalBottomSheet` to Centered `Dialog`**:
  - Replace `ModalBottomSheet` (line ~75) with `Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false))`.
  - Wrap content in a centered `Surface(shape = RoundedCornerShape(24.dp), modifier = Modifier.padding(16.dp).fillMaxWidth().widthIn(max = 440.dp))` with generous padding, clear close icon, and single-line action buttons (`maxLines = 1`, `softWrap = false`) for Clipboard Sync and Quick File Send with zero clipping on phones or tablets.

#### 9. `/app/src/main/java/com/omni/syncbridge/ui/onboarding/PermissionRequirementChecker.kt`
- **Verify Strict BT vs Wi-Fi Scope Isolation**:
  - Confirm `PreConnectScope.CONNECT_BLUETOOTH` checks **only** `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT` / `BLUETOOTH_ADVERTISE` (API 31+) or `ACCESS_FINE_LOCATION` (API 29–30) and Bluetooth adapter enabled — never Wi-Fi enabled or `NEARBY_WIFI_DEVICES`.
  - Confirm `PreConnectScope.CONNECT_WIFI` checks **only** `NEARBY_WIFI_DEVICES` (API 33+) / `ACCESS_FINE_LOCATION` (API 29–32) and Wi-Fi enabled — never Bluetooth permissions or Bluetooth adapter enabled.

---

### Section C — Transport Layer, BLE Advertising, Zero Scan Notifications & Real Handshake

#### 10. `/app/src/main/java/com/omni/syncbridge/HybridTransportService.kt`
- **Zero Notifications During Scanning**:
  - Verify `startBluetoothDiscoveryScan()` / `startWifiDiscoveryScan()` never call `startForeground(...)` or `NotificationManager.notify(...)`.
  - Ensure the persistent service notification is posted **only** when `connectedPeers.isNotEmpty() || health.isBackpackMode`, and automatically canceled when disconnected and not in Backpack Mode.
  - Preserve high-priority incoming pairing request notification (`observeIncomingPairingForBackgroundNotification`) so Device B alerts the user when a live socket `PairRequestPacket` arrives while backgrounded.

#### 11. `/app/src/main/java/com/omni/syncbridge/transport/BleRoleBeaconAndHandoverManager.kt`
- **Compact 31-Byte BLE Payload & Safe Fallback Retry**:
  - Keep primary advertising service data strictly compact (`magic [2B]` + `role/formFactor flags [1B]` + `6-byte deviceId hash` + up to `10B` UTF-8 short friendly name = max `19B` payload + UUID/header <= `29B` total) so `ADVERTISE_FAILED_DATA_TOO_LARGE` cannot occur on any OEM Bluetooth stack.
  - In `AdvertiseCallback.onStartFailure(errorCode)`: if `errorCode == ADVERTISE_FAILED_DATA_TOO_LARGE`, automatically retry advertising without `setIncludeDeviceName(true)` in the scan response.
  - Parse friendly device name from service data / scan response and pass it cleanly into the discovered BLE peer callback so raw MAC addresses are never displayed when a friendly name is available.

#### 12. `/app/src/main/java/com/omni/syncbridge/BluetoothRfcommTransport.kt`
- **Friendly Name Resolution & Live Socket Pairing**:
  - Ensure discovered devices merge friendly names from `BleRoleBeaconAndHandoverManager`, `BluetoothDevice.name`, and `HandshakeHelloPacket` without reverting to raw MAC strings.
  - Verify `connectToDevice(macAddress)` establishes the real RFCOMM socket and exchanges `HandshakeHelloPacket` before signaling connection ready to `TransportRouter` so pairing PIN packets always travel over a verified live socket.
  - Ensure `BluetoothRfcommTransport` socket loop forwards `PairRequestPacket`, `PairChallengeResponsePacket`, and `PairConfirmPacket` immediately to `TransportRouter`.

#### 13. `/app/src/main/java/com/omni/syncbridge/LanDiscoveryAndTcpTransport.kt`
- **NSD/mDNS + UDP Broadcast Discovery & Pairing Packet Pass-Through**:
  - Ensure `LanDiscoveryAndTcpTransport` broadcasts and resolves friendly `deviceName` + `topologyMode` reliably over both NSD (`_omnisync._tcp`) and UDP discovery beacons on the local Wi-Fi subnet.
  - Verify `processIncomingLine` accepts and routes `PairRequestPacket`, `PairChallengeResponsePacket`, and `PairConfirmPacket` over live TCP sockets before full peer authorization completes.
  - Verify `connectToHost(ip, port)` notifies `TransportRouter` on socket connect and on socket failure (clearing `connectingPeerId` cleanly on timeout/error).

#### 14. `/app/src/main/java/com/omni/syncbridge/transport/TransportRouter.kt` & `/app/src/main/java/com/omni/syncbridge/transport/TransportPacketCoordinator.kt`
- **Real Live-Socket Pairing & QR Direct-Connect**:
  - Expose `connectingPeerId: StateFlow<String?>` for UI progress feedback while RFCOMM/TCP connect is in flight.
  - Confirm `initiatePairingWithPeer(...)` does **not** display a fake local PIN before socket connection; it queues `OutboundPairIntent`, opens the real BT/TCP socket, and only emits `PairRequestPacket` + `PendingPairingSession` inside `dispatchPairRequestOnLiveSocket` once the socket is live.
  - On `PairChallengeResponsePacket(accepted = true)` and `PairConfirmPacket`: immediately promote the peer into `connectedPeers`, persist in `savedPeers`, clear `connectingPeerId`, and clear `pendingPairingSession`.
  - In `connectFromQrPayload(payload)`: actively initiate the BT RFCOMM or Wi-Fi Direct / TCP connection using the decoded credentials/address and promote directly into `connectedPeers` (never passively inserting an offline `SavedPeerRecord` without dialing the socket).
  - Ensure scanning methods (`startBtDiscoveryScan`, `startWifiDiscoveryScan`) stay cleanly decoupled and do not post notifications.

---

### Section D — Studio, Center Dialogs, Cast Options & Create Group

#### 15. `/app/src/main/java/com/omni/syncbridge/ui/AudioSyncScreen.kt`
- **Offline Disabled/Muted Guard**:
  - Check `val isOffline = connectedPeers.isEmpty()`.
  - When `isOffline`, apply `Modifier.alpha(0.45f)` to Studio deck cards/controls and intercept taps to show the auto-arising, auto-closing popup toast (`"Connect a device first"`).
- **Convert Bottom Sheets to Centered Dialogs (lines ~630–695)**:
  - Convert `studio_speakers_bottom_sheet`, `studio_cast_bottom_sheet`, and `studio_tune_bottom_sheet` from `ModalBottomSheet` to responsive centered `Dialog`s (`DialogProperties(usePlatformDefaultWidth = false)`, `widthIn(max = 460.dp)`, `RoundedCornerShape(24.dp)`, `padding(16.dp)`).
- **Fix `Create Group` Dialog Layout & Functionality (lines ~698–834)**:
  - Ensure `"Open Group"` and `"Password"` `FilterChip` items use equal widths (`Modifier.weight(1f)`), compact horizontal padding, `maxLines = 1`, `softWrap = false`, and centered alignment so zero line-break defects occur.
  - Ensure action buttons (`Cancel`, `Create`) use `maxLines = 1`, `softWrap = false` and invoke `onCreateGroup(...)` -> `StudioGroupCoordinator.createBroadcastGroup(...)` cleanly, reflecting active group status and member routing immediately.

#### 16. `/app/src/main/java/com/omni/syncbridge/ui/cast/UniversalCastStudioCard.kt`, `/app/src/main/java/com/omni/syncbridge/cast/UniversalCastModels.kt` & `/app/src/main/java/com/omni/syncbridge/cast/UniversalCastEngine.kt`
- **Complete Cast Options (`Audio Cast`, `Screen Cast`, `Camera & Mic Cast`) & Full-Screen Receiver Launch**:
  - Add a clean `CastContentMode` enum (`AUDIO_CAST`, `SCREEN_CAST`, `CAMERA_MIC_CAST`) in `UniversalCastModels.kt`.
  - In `UniversalCastStudioCard.kt`, present crisp single-line selectors for `Audio Cast`, `Screen Cast`, and `Camera & Mic Cast`, plus a prominent `"Open Cast Receiver"` button that enables receiver mode and triggers `onOpenCastReceiverFullScreen()` to launch `CastReceiverFullScreen`.
  - In `UniversalCastEngine.kt`, support starting audio-only relay (delegating/coordinating with `MultiSpeakerAudioEngine`), screen capture (`MediaProjection` + `HardwareVideoEncoder`), and camera+mic capture stream cleanly, and ensure `attachReceiverSurface(surface)` seamlessly binds to `CastReceiverFullScreen`'s `SurfaceView`.

---

### Section E — Phone Tab, Universal Compact Search & Minimalist Files Tab

#### 17. `/app/src/main/java/com/omni/syncbridge/ui/comms/CommsHubScreen.kt` & `/app/src/main/java/com/omni/syncbridge/ui/CommsHubScreen.kt`
- **Remove Permanent `"Outgoing SIM:"` Selector Bar**:
  - Delete `dual_sim_selector_row` (lines ~153–199 of `ui/comms/CommsHubScreen.kt`).
- **Fix SIM Picker AlertDialog & Stale Slot Bug**:
  - Keep the centered `AlertDialog` (`SIM 1` / `SIM 2`) triggered on dial when the connected Host has multiple SIMs and no default SIM is locked.
  - Update `onDialNumber` signature in `ui/comms/CommsHubScreen.kt` and `ui/CommsHubScreen.kt` to `onDialNumber: (number: String, simSlotIndex: Int) -> Unit` so choosing `SIM 1` or `SIM 2` passes `0` or `1` directly to `viewModel.dialNumberWithSim(number, slot)` instead of reading stale state.
- **Equal-Weight Segmented Navigation Row (`[Recents] [Contacts] [Messages]`)**:
  - Replace the `horizontalScroll` chip row (lines ~247–260) with a `Row(modifier = Modifier.fillMaxWidth())` where each tab uses `Modifier.weight(1f)`, compact padding, `maxLines = 1`, `softWrap = false`, and `TextOverflow.Ellipsis` so `"Messages"` is never cut off on narrow phones.

#### 18. `/app/src/main/java/com/omni/syncbridge/ui/comms/RecentsAndContactsView.kt`
- Replace the oversized `RoundedCornerShape(999.dp)` `OutlinedTextField` in `ContactsListView` (line ~220) with `CompactSearchBar(query = searchQuery, onQueryChange = { searchQuery = it }, placeholder = "Search contacts...", testTag = "contacts_search_input")` with real-time filtering by name and phone number.

#### 19. `/app/src/main/java/com/omni/syncbridge/ui/comms/SmsConversationAndChatView.kt`
- Add `CompactSearchBar(query = searchQuery, onQueryChange = { searchQuery = it }, placeholder = "Search messages...", testTag = "messages_search_input")` at the top of `SmsThreadsListView` with real-time filtering by contact name, address/number, and message snippet.

#### 20. `/app/src/main/java/com/omni/syncbridge/ui/FileExplorerScreen.kt`
- **Clean Permission & Offline Guard**:
  - Check `val hasStorageAccess = hasRemotePeer && (primaryPeer?.capabilities?.hasStoragePermission != false)`.
  - When `!hasRemotePeer` or `!hasStorageAccess`: **hide** `CleanFilesToolbarAndBreadcrumbsCard` (storage bar, Upload, Refresh, breadcrumbs), transfer queue clutter, and directory controls; display ONLY a single centered status/permission prompt card (with a clean `"Request Host Storage Access"` or `"Connect a Device"` action).
- **Minimalist Explorer + `CompactSearchBar`**:
  - When connected with permission: render clean breadcrumbs + `CompactSearchBar(placeholder = "Search files...", testTag = "files_search_input")` filtering `fileState.entries` in real time + single-line minimalist file/folder rows without verbose sub-headings.

#### 21. `/app/src/main/java/com/omni/syncbridge/ui/AppNotificationFilterUi.kt`
- Replace the oversized `RoundedCornerShape(999.dp)` `OutlinedTextField` (line ~281) with `CompactSearchBar(placeholder = "Search apps...", testTag = "notif_filter_search_input")` preserving real-time filtering by app name and package name.

---

### Section F — Settings & Pro Settings Cleanup

#### 22. `/app/src/main/java/com/omni/syncbridge/ui/SettingsAndHelpScreen.kt`
- Apply `Modifier.statusBarsPadding()` to the full-screen Settings header (since `UltraSlimTopAppBar` is hidden on Settings).
- Remove all `badgeText` arguments from `PixelSettingsCategoryRow` calls (lines ~521–581) so no right-side badge pills wrap or crowd category rows.

#### 23. `/app/src/main/java/com/omni/syncbridge/ui/SettingsComponents.kt`
- Remove `badgeText` parameter/rendering from `PixelSettingsCategoryRow` (lines ~915–932).
- Remove `"Transport Priority"` (`SettingsPopupMenuRow`) from `NetworkAndHotspotSettingsCard` (lines ~244–256) and `ConnectionAndRoleCategoryCard` (lines ~961–975).
- Remove `"Default Operating Role"` (`SettingsPopupMenuRow`) from `ProAdvancedSettingsCard` (lines ~1101–1115).
- Strip verbose sub-headings (`powerTaskGate.statusSummary` and API summary line) from `Low-Battery Sync Gate (≤20%)` in `PowerModulesCategoryCard` (lines ~557–577).

#### 24. `/app/src/main/java/com/omni/syncbridge/ui/VisualHelpGuideModal.kt`
- Remove verbose sub-headings from `ConnectionHealthKeepAliveCard` (line ~630) and the modal header (line ~218).
- Update `VISUAL_HELP_ITEMS` copy so the Settings Button Guide accurately documents the minimalist UI, role-based QR flow, centered dialogs, and full-screen Cast Receiver.

---

## 4. Open-Source Libraries & Dependencies Inventory

No new third-party dependencies are required for these changes; all modifications build cleanly on the project's existing open-source stack:
- **Jetpack Compose & Material 3** (`androidx.compose.*`, `androidx.compose.material3`) — UI, adaptive layouts, `Dialog`, `WindowInsets`, Material Icons.
- **AndroidX Activity Compose** (`androidx.activity.compose.BackHandler`) — Full-screen Cast Receiver & sub-screen back navigation.
- **AndroidX Lifecycle & ViewModel** (`androidx.lifecycle.*`) — `StateFlow` / `collectAsStateWithLifecycle`.
- **Kotlin Coroutines** (`kotlinx.coroutines.*`) — Live socket I/O, BLE/NSD discovery, and toast auto-dismiss timers.
- **AndroidX Media3 ExoPlayer** (`androidx.media3.exoplayer`) — Synchronized Studio playback.
- **ZXing / ML Kit Barcode & CameraX** (existing QR dependencies) — Host QR generation & Receiver auto-launched QR camera scanning.

---

## 5. Verification Plan

1. **Compilation Check**: Run `compile_applet` after completing all edits to confirm zero Kotlin, Compose, or resource errors.
2. **Unit & Robolectric Test Check**: Run `gradle :app:testDebugUnitTest` to verify existing protocol, audio engine, power gate, and UI/ViewModel unit tests pass with the updated signatures and state models.
3. **Manual Review Checklist**:
   - Offline navigation bar/rail renders strictly `[Devices, Settings]`.
   - Zero fake battery/temp/SIM/Android 8/BT transport text on offline devices or top bar.
   - `Activity Log` hidden before first session connection; visible after.
   - Settings, Device Workspace, and `CastReceiverFullScreen` clear the status bar cleanly.
   - BT and Wi-Fi discovery trigger only their scoped permissions and post zero notifications.
   - Role-based QR (`HOST` shows QR, `RECEIVER` auto-opens scanner) auto-closes and connects live.
   - All dialogs (`QuickShare`, `Device Manage`, `Peer Switch`, `Studio 8D / Cast / Tune`, `Create Group`) render centered on phones and tablets with no text clipping.
   - Phone tab has no permanent `Outgoing SIM:` row, non-clipped `[Recents][Contacts][Messages]`, and working `CompactSearchBar` across Contacts, Messages, Files, and App Notification Filter.
