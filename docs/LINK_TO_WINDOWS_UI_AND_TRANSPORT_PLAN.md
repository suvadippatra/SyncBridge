# OmniSyncBridge: "Link to Windows" Resizable UI, Instant BT + Wi-Fi Direct Transport, & Complete Calls/SMS/Files Overhaul

## 1. Executive Summary & Architectural Goals

This document is the permanent repository backup of the approved architectural plan addressing tablet/mobile UI layout, instant bidirectional Bluetooth reconnect with automatic Wi-Fi Direct P2P elevation, complete remote call answer/in-call controls with duration metadata, end-to-end SMS/MMS sync with sent/delivered/received timestamps, and dual-path Wi-Fi Direct HTTP + Bluetooth chunked File Explorer.

1. **Tablet "Link to Windows" Shell & Resizable Split Panes + Clean Mobile Layout**:
   - Eliminate nested duplicate navigation bars on tablets and desktops (`width >= 600.dp`).
   - Introduce a **Link to Windows / Phone Link** architecture on tablet/desktop:
     - **Resizable Left Device & Status Panel**: Connected phone header, battery/signal telemetry, active transport pill (BT / Wi-Fi Direct / LAN), quick toggles (Audio Sink, Hotspot, Torch, Find Phone, Clipboard Sync), Saved Peers switcher, and connection initiator controls (Bluetooth Connect + Standalone Wi-Fi Direct Connect).
     - **Unified Top Workspace Tabs**: `Notifications`, `Messages`, `Calls`, `Contacts`, `Files`, `Screen & Studio`, and `Settings` in a single logical row with non-breaking single-line labels (`maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis`).
     - **Universal Draggable `ResizableSplitPane`**: Every side-by-side layout uses a smooth draggable vertical divider with visual grab handle, double-tap reset, and min/max fraction bounds.
   - **Mobile Layout (`width < 600.dp`)**: Clean 5-destination bottom navigation (`Devices`, `Messages`, `Calls`, `Files`, `Settings`) with logical button grouping and zero mid-word text wrapping.

2. **Instant Bidirectional Bluetooth Reconnect & Automatic Wi-Fi Direct P2P Bootstrap**:
   - Match previously paired peers in `SavedPeerStore` by **either `deviceId` OR normalized `btMac`**.
   - As soon as Bluetooth handshake completes, automatically create/bootstrap an autonomous Wi-Fi Direct P2P group and send encrypted group credentials over Bluetooth while keeping a standalone Wi-Fi Direct Connect action available.

3. **Remote Calls: Incoming Call Receive, Full Dialer Controls, & Call Metadata**:
   - Handle `TelephonyManager.EXTRA_STATE_RINGING` and `EXTRA_STATE_OFFHOOK` in `TelecomAndTruecallerBridge.phoneStateReceiver`.
   - 5-layer remote call answer & reject on SIM host (`BridgeInCallService`, `TelecomManager.acceptRingingCall`, Notification `PendingIntent`, Accessibility click, `KEYCODE_HEADSETHOOK`).
   - Floating Top Call Banner + Expandable Full In-Call Keypad Sheet with DTMF (`0–9`, `*`, `#`), Hold, Mute, Speaker, Audio Route, and live `MM:SS` call duration timer.

4. **End-to-End SMS & MMS Sync + Sent, Delivered, and Received Timestamps**:
   - Normalize `PersonalDataSyncManager` peer-ID indexing under both `peerId` and `"primary"` and auto-trigger sync on connect and tab switch.
   - Track `sentTimestampMs`, `deliveredTimestampMs`, `deliveryStatus` (`SENDING`, `SENT`, `DELIVERED`, `FAILED`), and `simSlotLabel` with `ACTION_MULTIPART_SMS_DELIVERED` broadcasts.

5. **Dual-Path Remote File Explorer (Wi-Fi Direct HTTP + Seamless Bluetooth Fallback)**:
   - Unify HTTP session token with peer link authentication, auto-elevate to Wi-Fi Direct when Files opens, and seamlessly fall back to Bluetooth directory listing (`BtFileListPacket`) and chunked file transfer (`BtSmallFileTransferPacket`).
