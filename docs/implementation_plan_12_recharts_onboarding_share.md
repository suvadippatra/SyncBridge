# SyncBridge Visual Connection Dashboard, Onboarding Redesign & Standalone Sharing Plan

This plan upgrades SyncBridge with a real-time Recharts-style network throughput and latency visual dashboard for active WebSocket and peer transport sessions, a complete Material 3 visual and motion overhaul of the introductory setup tiles, and a redesigned top-right action bar with standalone connectionless sharing (Local HTTP/FTP Server, Ad-Hoc Bluetooth Push, and System App-to-App Share).

---

## User Review & Critical Decisions

> [!IMPORTANT]
> All four product and design decisions from our interactive review have been locked in and are reflected across the architecture below.

- **Confirmed Decision 1 — Introductory Tile Aesthetics, Navigation & Transitions**: Upgrade the onboarding cards to a refined Material 3 glass-and-tonal surface aesthetic with **Previous** and **Next** navigation buttons alongside page indicators, driven by smooth cubic-scale and depth-fade pager transitions.
- **Confirmed Decision 2 — Connectionless Standalone Share Methods**: When the user opens **Share** without an active SyncBridge peer connection, provide three working standalone sharing engines inside a redesigned Quick Share hub:
  1. **Local HTTP & Embedded FTP Server** over Wi-Fi/Hotspot with an instant scannable QR code and copyable `http://` and `ftp://` endpoints.
  2. **Direct Bluetooth OPP / Ad-Hoc File Push** to nearby Bluetooth devices without requiring prior SyncBridge pairing.
  3. **Native Android App-to-App Share Target** integration (`Intent.ACTION_SEND` / `ACTION_SEND_MULTIPLE`) for instant handoff to other apps.
- **Confirmed Decision 3 — Context-Aware Backpack Mode Button**: Hide the top-right **Backpack Mode** action button whenever no peer device is connected, and automatically disarm remote/bridge backpack locks on disconnect so the top bar remains clean and purposeful.
- **Confirmed Decision 4 — Real-Time Throughput & Latency Dashboard Placement**: Embed the interactive Recharts-inspired dual-series throughput (Mbps / KB/s) and latency (RTT ms / jitter) visual chart dashboard both inside the **Top-Bar Connection Status Popup** and as a live telemetry card on the **Devices Dashboard**.

---

## 1. Overview & Core Concept

- **What It Does**:
  1. **Real-Time Network Throughput & Latency Dashboard**: Continuously samples active WebSocket (Remote Screen / Cast / Control) and TCP/TLS/RFCOMM session metrics (TX/RX throughput in Mbps or KB/s, round-trip latency in ms, jitter, and packet loss) into a rolling 24-sample time-series buffer and renders an interactive Recharts-style dual-axis area and spline chart with tap-to-inspect data tooltips, legend toggles, and peak/average summary badges.
  2. **Polished Introductory Onboarding Experience**: Replaces the dark/black inner scene window and background triangles with animated Material 3 circular and pill-shaped ambient orbs, seamless tile-textured scene backgrounds, properly bounded sender wavelets that never clip, inline permission chips (removing the "Details ▸" dropdown toggle), a clean single-heading card header without redundant subtitle clutter above the scene, a redesigned Notification Mirror & Battery Shield animation matching the cohesive Material 3 aesthetic, cubic 3D page transitions, and explicit **Previous / Next** step buttons.
  3. **Smart Top-Right Action Bar & Standalone Share Hub**: Redefines the top-right controls so every button and popup adapts intelligently to connection state—hiding Backpack Mode when disconnected, upgrading the Connection Status pill into a live link-health and Recharts telemetry modal, and empowering the Share popup to transfer files and clipboard data even with zero connected SyncBridge peers via an embedded HTTP/FTP server, Bluetooth push, or Android system share.

---

## 2. Technical Architecture & File Implementation Map

| File Path | Implementation Role |
|---|---|
| `app/src/main/java/com/omni/syncbridge/transport/NetworkTelemetrySampler.kt` | 1Hz rolling 24-point sampler aggregating live WebSocket (`wss://` / `ws://`) frame byte counters, TCP/TLS/RFCOMM packet counters, file transfer byte deltas, and RTT latency/jitter measurements. |
| `app/src/main/java/com/omni/syncbridge/ui/components/RechartsConnectionDashboard.kt` | Hardware-accelerated Jetpack Compose Canvas chart inspired by Recharts (`AreaChart` + `LineChart` dual-axis monotone cubic Bézier splines, dashed `CartesianGrid`, interactive touch crosshair tooltip, and series filter chips). |
| `app/src/main/java/com/omni/syncbridge/clipboard/StandaloneFtpShareServer.kt` | Embedded user-space RFC-959 FTP server on port `2121` (`ftp://<local-ip>:2121/`) supporting anonymous LAN/Hotspot directory browse, download, and upload, plus static helpers for direct Bluetooth OPP push and native Android App-to-App sharing. |
| `app/src/main/java/com/omni/syncbridge/clipboard/ClipboardAndQuickShareManager.kt` | Integrates `StandaloneFtpShareServer` state and exposes connectionless sharing actions (`toggleFtpServer`, `shareFilesViaBluetoothOpp`, `shareViaSystemAppChooser`). |
| `app/src/main/java/com/omni/syncbridge/ui/onboarding/OnboardingScenes.kt` | Replaces the black inner animation box with a tile-matched tonal radial texture, insets Step 1 sender wavelets so nothing clips, and redesigns Step 5 (`BellAndBatteryShieldScene`) to match the cohesive Material 3 device-to-device aesthetic. |
| `app/src/main/java/com/omni/syncbridge/ui/onboarding/PermissionOnboardingScreen.kt` | Replaces background triangles with animated Material 3 circular rings/orbs, removes extra explanatory sub-heading text above scenes, places permission badges inline (removing the `"Details ▸"` dropdown), and adds **Previous / Next** buttons with cubic scale + 3D depth pager transitions. |
| `app/src/main/java/com/omni/syncbridge/ui/modals/QuickShareAndClipboardSheet.kt` | Redesigned Share hub exposing Wi-Fi HTTP & Embedded FTP Server (`ftp://<ip>:2121/`) with QR code, Direct Bluetooth Push, App-to-App Share, and Clipboard Sync. |
| `app/src/main/java/com/omni/syncbridge/ui/OmniSyncAppUI.kt` | Hides `top_bar_backpack_button` when `peers.isEmpty()`, opens a dedicated `BackpackModeQuickSheet` when connected, and embeds `RechartsConnectionDashboardCard` inside the top-bar connection status popup. |
| `app/src/main/java/com/omni/syncbridge/ui/OverviewScreen.kt` | Renders `RechartsConnectionDashboardCard` on the main Devices dashboard. |
| `app/src/test/java/com/omni/syncbridge/RechartsOnboardingAndStandaloneShareTest.kt` | Automated Robolectric & JVM verification test suite validating the Recharts connection dashboard, onboarding tiles, standalone Quick Share UI, and embedded RFC-959 FTP server. |

---

## 3. Verification Plan & Implementation Checklist

1. **Automated Compilation Verification (`compile_applet`)**:
   - Confirm zero Kotlin compiler, Compose UI, or resource linking errors across all modified and newly created files.
2. **Automated Unit & Robolectric Verification (`gradle :app:testDebugUnitTest`)**:
   - **Recharts Visual Connection Dashboard**: Verify `recharts_connection_dashboard`, `recharts_canvas`, `recharts_protocol_badge`, and filter chips (`recharts_filter_all`, `recharts_filter_throughput`, `recharts_filter_latency`) render and switch series cleanly.
   - **Introductory Onboarding Tiles**: Verify `onboarding_inline_permission_badges` are visible immediately without any `"Details ▸"` dropdown, verify `onboarding_prev_button` is disabled on Step 1 and enabled on Step 2+, and verify stepping through all 5 tiles via `onboarding_next_button` completes setup.
   - **Top-Bar Action Buttons & Standalone Quick Share**: Verify `top_bar_backpack_button` is hidden when `connectedPeers.isEmpty()`, and verify `QuickShareAndClipboardSheet` displays `Standalone Ready`, `quick_share_ftp_toggle_button`, `quick_share_bt_opp_button`, and `quick_share_system_app_button` when disconnected.
   - **Embedded RFC-959 FTP Server & Telemetry Sampler**: Verify `StandaloneFtpShareServer` binds to an unprivileged port, updates `ftpUrl`, and responds with an RFC-959 `220` greeting banner.
