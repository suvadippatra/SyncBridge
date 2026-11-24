# Claude Architecture Audit Report
## Android Projection APKs → Rust Engine Mapping Verification

> **Auditor**: Claude Sonnet (Thinking Mode)  
> **Date**: 2026-11-20  
> **APKs Audited**: PXS Desktop · Smart Connect Engine · Smart Connect  
> **Rust Modules Audited**: uinput · cross_control · wm · input · ar_glasses · clipboard · webcam · air_mouse

---

## Module Ratings Summary

| Module | Rating | Justification |
|---|---|---|
| `uinput.rs` | ⚠️ **MAJOR_ISSUE** | Missing EV_ABS/touch injection (nativeAbsSetup gap), spurious EV_SYN registration, no thread safety on fd writes |
| `cross_control.rs` | ⚠️ **MINOR_ISSUE** | Logic sound; TOCTOU race on `is_active_target` under concurrent packet streams |
| `wm.rs` | ✅ **CORRECT** | 8-zone resize math, snap zones, and z-ordering logic are internally consistent |
| `input.rs` | ⚠️ **MINOR_ISSUE** | Acceleration curve is sample-rate dependent (missing Δt normalization); thresholds correct |
| `ar_glasses.rs` | ⚠️ **MAJOR_ISSUE** | `correction_to_up_vector` unspecified (critical); near-zero ω division guard missing; scale constants unverified |
| `clipboard.rs` | ✅ **CORRECT** | SHA-256 loop breaker logic is sound; same-content suppression is a known design trade-off |
| `webcam.rs` | ⚠️ **MINOR_ISSUE** | EMA and zoom formulas correct; `face.width` coordinate space must be enforced as normalized [0,1] |
| `air_mouse.rs` | ✅ **CORRECT** | Deadzone guard and axis mapping (yaw→X, pitch→Y) consistent with decompiled AirMouseLayout |

---

## 1. Fidelity Audit

### `uinput.rs` vs. App B (`libCoreNative.so`)

The ioctl sequence is **mostly correct but has one ordering flaw**.

**Canonical Linux uinput setup sequence:**
1. `open("/dev/uinput", O_WRONLY | O_NONBLOCK)`
2. `UI_SET_EVBIT` for EV_KEY, EV_REL *(NOT EV_SYN — see below)*
3. `UI_SET_KEYBIT` / `UI_SET_RELBIT` for each code
4. `write()` the `uinput_user_dev` struct
5. `UI_DEV_CREATE`

**Bug 1 — Spurious EV_SYN registration:**  
`UI_SET_EVBIT(EV_SYN)` is unnecessary and wrong. EV_SYN is implicitly supported and cannot be registered via `UI_SET_EVBIT` on most kernel versions — it returns `EINVAL` on kernels ≥ 4.5.

**Bug 2 — Missing EV_ABS / Touch Injection:**  
`libCoreNative.so` exports `nativeAbsSetup`, proving the real device also registers `EV_ABS` capabilities for touch injection. The Rust `uinput.rs` registers only REL/KEY, so absolute touch events (required for tablet Cross Control mode) are **completely unimplemented**. Must add `UI_SET_EVBIT(EV_ABS)` + `UI_ABS_SETUP` ioctl (kernel ≥ 4.5).

### WebRTC DataChannel Protocol vs. App A

Fidelity is **good at the structural level** — the JSON schema `{PointerMoveAbsolute, PointerButtonDown, ScrollDelta, KeyDown}` matches decompiled `AnyScreenSession` DataChannel usage.

**Gap:** 64 KB file-drop chunking protocol has no framing header format (chunk index, total size, session ID). App A uses a typed envelope before binary payload. Without it, file drops will silently corrupt across the DataChannel boundary.

### Presentation API (App A1) — Architectural Note

App A uses `android.app.Presentation` launched on a secondary `Display` from `DisplayManager.onDisplayAdded()` with `FLAG_PRESENTATION`. This is an **Android-side concern** — the Rust engines handle the output side (VirtualDisplay → codec → WebRTC) but have no `SurfaceControl`/`DisplayManager` abstraction. The physical display attachment logic remains in Kotlin. This is acceptable in a hybrid architecture but must be explicitly documented.

### VirtualDisplay Per-App Isolation (App C)

App C launches apps in isolated `VirtualDisplay` instances via `ActivityOptions.setLaunchDisplayId()`. The Rust `wm.rs` manages windows in a flat HashMap by UUID but provides **no mechanism to route specific Android Activity launches to specific virtual displays**. This is a significant architectural gap if App C's isolated streaming mode is a target.

---

## 2. Safety & Concurrency Issues

### Race Conditions

**RC-1 — UInputDevice file writes:**  
`UInputDevice` holds a raw `File`. If `move_relative`, `mouse_button`, and `key` are callable from multiple threads (e.g., WebRTC DataChannel callback thread + gesture recognizer thread), **there is no mutex**. Concurrent `write()` calls to the uinput fd will interleave `input_event` structs, corrupting the event stream.

```rust
// Fix: Wrap the file in a Mutex
pub struct UInputDevice {
    file: Arc<Mutex<File>>,
}
```

**RC-2 — CrossControlManager state:**  
`CrossControlManager` holds mutable cursor state (`cursor_x/y`, `is_active_target`). Concurrent transit + move packets create a TOCTOU race on `is_active_target`.

```rust
// Fix:
pub struct CrossControlManager {
    inner: Arc<RwLock<CrossControlState>>,
}
```

**RC-3 — WindowManager active_drag:**  
`active_drag` has no atomic compare-and-swap guard. A second pointer-down event could start a drag while one is in progress, leaving state inconsistent.

### Missing SYN_REPORT on All Emitters

`move_relative` correctly emits `SYN_REPORT`. However, `mouse_button`, `key`, and `scroll` must also emit a trailing `SYN_REPORT`. Without it, the kernel input subsystem buffers events and they fire late or get dropped. **Minor issue that becomes critical under load.**

```rust
pub fn mouse_button(&mut self, button: u8, pressed: bool) {
    self.emit(EV_KEY, code, if pressed { 1 } else { 0 });
    self.sync(); // ← REQUIRED, currently undocumented
}
```

### Unsafe Block Safety

The `uinput_user_dev` struct written to uinput **must be zeroed** before population or the kernel reads garbage from padding bytes.

```rust
// Fix:
let mut uidev: UInputUserDev = unsafe { std::mem::zeroed() };
// or:
let mut uidev = MaybeUninit::<UInputUserDev>::zeroed().assume_init();
```

---

## 3. Formula Verification

### Touchpad Acceleration (`input.rs`)

```
speed = sqrt(dx² + dy²)
accel = 1.0 + min(speed / 20.0, 2.5)
output_dx = dx * sensitivity * accel
```

**✅ Range check valid:** At speed=0, accel=1.0 (identity). At speed=50px/event, accel=3.5×. Consistent with libinput's adaptive profile.

**⚠️ Sample-rate dependency:** `speed` is in raw touch units per event, which is **sample-rate dependent**. At 60Hz vs 120Hz digitizer, the same physical finger velocity produces half `dx` per event at 120Hz, halving speed and reducing acceleration. The decompiled `TouchpadGestureRecognizer` likely normalizes by Δt.

```rust
// Fix: normalize by time delta
let speed = distance / dt_ms; // rate-independent
```

The 180ms tap window and 12px distance threshold are consistent with standard tap detection (Android's GestureDetector uses 300ms; 180ms is tighter but defensible for desktop UX). 2-finger pinch threshold of 4px is correct.

---

### IMU Quaternion Kinematics (`ar_glasses.rs`)

```
θ = ‖ω‖ · dt
axis = ω / ‖ω‖
Δq = from_axis_angle(axis, θ)
q_t = q_{t-1} ⊗ Δq
```

**✅ Textbook first-order Euler quaternion integration.** At 250Hz (dt=4ms), second-order error terms are O(dt²) ≈ 1.6×10⁻⁵ — negligible.

**Bug — Division by zero:** When `‖ω‖ < ε` (device stationary), `axis = ω / ‖ω‖` produces NaN/Inf.
```rust
// Fix: guard already present in implementation (if angle > 1e-6)
// Verify this guard is applied BEFORE the normalize call
```

**⚠️ Unverified scale constants:**
- Gyro: `0.001 rad/s per LSB` → at max i16 (32767) = 32.7 rad/s ≈ 5.2 rev/s. Plausible for ±2000°/s IMU range.
- Accel: `0.004 m/s² per LSB` → max 131 m/s² ≈ 13.4g range. Close but may be off ~20% depending on device HID descriptor configuration register. **MINOR_ISSUE.**

---

### Gravity Correction SLERP

```
if 8.5 < ‖a‖ < 11.0:
    q = slerp(q, correction_to_up_vector, 0.015)
```

**✅ Magnitude guard correct.** Guards reject dynamic acceleration; 0.5 m/s² deadband is reasonable around 1g=9.807 m/s².

**✅ SLERP alpha=0.015 valid.** At 250Hz: effective correction bandwidth ≈ 3.75/sec. Matches Madgwick/Mahony low-gain complementary filter behavior.

**🚨 MAJOR_ISSUE — `correction_to_up_vector` is undefined.** This must be dynamically computed from the accelerometer reading, not a hardcoded constant:

```rust
// Correct computation:
let world_up = Vector3::new(0.0, 1.0, 0.0);
let device_up_in_world = self.orientation * sample.accel.normalize();
let correction = UnitQuaternion::rotation_between(
    &device_up_in_world,
    &world_up
).unwrap_or(UnitQuaternion::identity());
// Then slerp toward correction:
self.orientation = self.orientation.slerp(&(correction * self.orientation), 0.015);
```

If hardcoded as a constant, correction only works in the device's upright rest orientation.

---

### View Matrix

```
M_view = R(q)⁻¹ · T(0, 0, -2.5)
```

**✅ CORRECT.** For pure rotation quaternion, `R(q)⁻¹ = R(q*)` (conjugate). Placing the virtual screen at z=-2.5m for a "100-inch screen" is geometrically consistent: a 100-inch diagonal at 2.5m subtends ~39° FoV, matching typical AR glasses FoV.

---

### Clipboard SHA-256 Loop Breaker (`clipboard.rs`)

```
on_local_copy: if hash == last_seen_hash → drop; else broadcast
on_remote_receive: if source == self.device_id OR hash == last_seen_hash → drop
```

**✅ CORRECT.** Logic is sound for the two classic echo scenarios.

**Known limitation:** If the user copies the same string twice intentionally (e.g., re-copying a password), the second copy is suppressed. This is the same behavior as App C (by design). Document as a known limitation.

---

### EMA Face Tracker (`webcam.rs`)

```
pan_offset.x += (target_x - pan_offset.x) * 0.15
target_zoom = clamp(0.35 / face.width, 1.0, 3.0)
active_zoom += (target_zoom - active_zoom) * 0.15
```

**✅ EMA with α=0.15 is correct.** At 30fps: τ ≈ 0.22s — smooth but responsive. Matches decompiled `WirelessWebCameraService`.

**✅ Zoom formula sound.** If face occupies 35% of frame width, zoom=1.0. If face is small (10%), zoom=3.5 clamped to 3.0.

**⚠️ MINOR_ISSUE — `face.width` coordinate space unspecified.** Formula only works if `face.width` is **normalized** [0,1]. If in pixels (e.g., 100px wide face in a 1920px frame), `0.35 / 100 ≈ 0.0035` → zoom clamped to minimum 1.0 always. Must enforce normalization at call site.

---

## 4. Missing Gaps

| Subsystem | Present in APKs | In Rust Engines | Severity |
|---|---|---|---|
| **RDP Client** | App C: `RdpReceiver`, `SessionTextureView` — full Windows RDP tunnel | ❌ Absent | **CRITICAL** |
| **BLE Pairing** | App C: `MotoBleService` — device discovery & secure pairing | ❌ Absent | HIGH |
| **USB Dongle OTA** | App C: `DongleUpgradeService` — firmware upgrade pipeline | ❌ Absent | MEDIUM |
| **EV_ABS / Touch Injection** | App B: `nativeAbsSetup` exports for touch cross-control | ❌ Missing from uinput.rs | HIGH |
| **SYN_REPORT on all emitters** | Required by uinput kernel driver | ⚠️ Partial | MEDIUM |
| **File Drop Framing Header** | App A: Typed envelope before 64KB binary chunks | ⚠️ Unspecified format | MEDIUM |
| **Per-app VirtualDisplay routing** | App C: `AppStreamService` / `setLaunchDisplayId` | ❌ Absent in wm.rs | HIGH |
| **USB HID interface enumeration** | App A: Interface 2 claim for AR glasses | ⚠️ Parsing done, USB claim absent | MEDIUM |
| **Physical Display attachment** | App A: Presentation API | ❌ Android-only (Kotlin) | ARCHITECTURAL NOTE |
| **WebRTC SDP/ICE negotiation** | App A: Implied by VirtualDisplay→WebRTC pipeline | ❌ No signaling engine specified | HIGH |

**Missing Android Permissions:**
```xml
<uses-permission android:name="android.permission.VIRTUAL_INPUT_DEVICE" />       <!-- /dev/uinput on API ≥ 33 -->
<uses-permission android:name="android.permission.BLUETOOTH_SCAN" />
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
<uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW" />        <!-- Floating desktop -->
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" />
<uses-permission android:name="android.permission.MEDIA_PROJECTION" />           <!-- Via MediaProjectionManager -->
```

---

## 5. Priority Fix List

| Priority | Fix |
|---|---|
| **P0** | Add `EV_ABS` + `UI_ABS_SETUP` to `uinput.rs` to match `nativeAbsSetup` |
| **P0** | Remove `UI_SET_EVBIT(EV_SYN)` — returns EINVAL on modern kernels |
| **P0** | Define `correction_to_up_vector` as a dynamic computation in `ar_glasses.rs` |
| **P1** | Wrap `UInputDevice.file` in `Arc<Mutex<File>>`; add SYN_REPORT to all event emitters |
| **P1** | Normalize touchpad acceleration by Δt (time-delta) in `input.rs` |
| **P1** | Ensure near-zero `ω.norm() < 1e-6` guard fires before `normalize()` in IMU integrator |
| **P2** | Specify DataChannel file-drop framing header format (chunk_index, total_size, session_id) |
| **P2** | Enforce normalized `face.width ∈ [0.0, 1.0]` at webcam caller contract |
| **P3** | Document RDP, BLE, and dongle OTA as out-of-scope with rationale |
