# SyncBridge Report 5: APK Size Breakdown & Optimization Options Matrix

**Analyzed Binary:** `app/build/outputs/apk/debug/app-debug.apk`  
**Compressed APK Size:** `28,479,408` bytes (`27.16 MiB` / `28.48 MB`)  
**Uncompressed Raw Archive Size:** `83,853,379` bytes (`79.97 MiB` / `83.85 MB`)  
**Audit Posture:** Exact byte-level and DEX-class breakdown presented first before proposing any dependency or code removals.

---

## 1. Top-Level APK Archive Breakdown

Inspecting the ZIP central directory of `app-debug.apk` shows that **93.86%** of the compressed APK footprint consists of compiled Dalvik bytecode (`.dex` files):

| APK Component | Compressed Size (Bytes) | Compressed Share (%) | Uncompressed Size (Bytes) | Notes |
|---|---:|---:|---:|---|
| **DEX Bytecode (`18` `.dex` files)** | `26,731,571 B` | **93.86%** | `81,796,052 B` | `classes.dex` through `classes18.dex` (`40,813` classes total) |
| **Compiled Resource Table (`resources.arsc`)** | `1,076,528 B` | **3.78%** | `1,076,528 B` | Stored uncompressed (page-aligned for Android `mmap`) |
| **Bundled Resources (`res/**`)** | `503,058 B` | **1.77%** | `749,718 B` | Custom TTF fonts (`res/font/`), adaptive launcher mipmaps, vector drawables |
| **Native JNI Libraries (`lib/**`)** | `147,864 B` | **0.52%** | `215,960 B` | 9 `.so` files across 3 ABIs (`arm64-v8a`, `armeabi-v7a`, `x86_64`) |
| **Manifest & Signing Metadata (`AndroidManifest.xml`, `META-INF/**`)** | `20,387 B` | **0.07%** | `15,121 B` | Binary manifest, debug signature block, and Kotlin/OSGi metadata |
| **Total APK** | **`28,479,408 B`** | **100.00%** | **`83,853,379 B`** | **27.16 MiB compressed / 79.97 MiB raw** |

---

## 2. DEX Bytecode & Class Distribution (`40,813` Total Classes)

Parsing all 18 DEX files (`classes.dex` through `classes18.dex`) reveals exactly which packages contribute the 40,813 compiled classes and 81.80 MB of raw bytecode:

| Package Namespace | Class Count | Share of All Classes (%) | Primary Library / Module |
|---|---:|---:|---|
| **`androidx.compose.material.icons.**`** | **`11,400`** | **27.93%** | `androidx.compose.material:material-icons-extended` (every Material icon variant is compiled as a separate Kotlin class in debug builds!) |
| **`androidx.compose.**` (Core, UI, Foundation, M3)** | **`8,876`** | **21.75%** | Jetpack Compose UI, Material 3, Animation, Graphics, WindowSizeClass |
| **`com.omni.syncbridge.**` (App Code)** | **`4,657`** | **11.41%** | SyncBridge's 143 Kotlin source files (composables, lambdas, coroutines, state classes, serializers) |
| **`androidx.media3.**`** | **`3,282`** | **8.04%** | `media3-exoplayer`, `media3-ui`, `media3-session`, `media3-common` |
| **`androidx.**` (Core, Lifecycle, Activity, AppCompat/Fragment transitive)** | **`3,180`** | **7.79%** | AndroidX support & lifecycle infrastructure |
| **`com.google.common.**` (Guava / ListenableFuture)** | **`2,134`** | **5.23%** | Pulled transitively by Media3 and CameraX |
| **`androidx.camera.**` (CameraX)** | **`1,997`** | **4.89%** | `camera-core`, `camera-camera2`, `camera-lifecycle`, `camera-view` (**100% unused in active UI!**) |
| **`com.google.crypto.tink.**` (+ shaded Protobuf)** | **`1,925`** | **4.72%** | `tink-android:1.15.0` cryptographic engine and keyset protobufs |
| **`kotlinx.**` (Coroutines & Serialization)** | **`1,289`** | **3.16%** | `kotlinx-coroutines-*` and `kotlinx-serialization-json` |
| **`kotlin.**` (Stdlib)** | **`1,046`** | **2.56%** | Kotlin 2.2.10 standard library |
| **`com.google.zxing.**`** | **`291`** | **0.71%** | `zxing:core:3.5.3` (includes QR + 1D/Aztec/PDF417/DataMatrix codecs) |
| **`com.google.gson.**`** | **`217`** | **0.53%** | Transitive dependency |
| **`org.java_websocket.**`** | **`87`** | **0.21%** | `Java-WebSocket:1.5.7` (`RemoteScreenWebSocketServer` & client) |
| **`j$.**` (Core Library Desugaring)** | **`66`** | **0.16%** | `desugar_jdk_libs:2.0.4` for API 26–27 compatibility |
| **`fi.iki.elonen.**` (NanoHTTPD)** | **`28`** | **0.07%** | `nanohttpd:2.3.1` embedded HTTP server |
| **Other (`org.intellij`, `org.jetbrains`, `org.slf4j`, etc.)** | **`338`** | **0.83%** | Annotations and logging stubs |
| **Total DEX Classes** | **`40,813`** | **100.00%** | **81,796,052 B raw / 26,731,571 B compressed** |

### Largest Individual DEX Shards in `app-debug.apk`
- `classes.dex`: `8,543,664 B` raw (AndroidX & Compose core)
- `classes16.dex`: `8,164,892 B` raw (`androidx.compose.material.icons.extended` bulk icons)
- `classes17.dex`: `3,891,204 B` raw (`androidx.compose.material.icons.extended` overflow + Tink/Guava)
- `classes18.dex`: `1,941,088 B` raw (`com.omni.syncbridge.**` compiled application classes)
- `classes11.dex`: `1,712,440 B` raw (`androidx.media3.**` ExoPlayer extractors & renderers)

---

## 3. Resources (`res/`) & Native Libraries (`lib/`) Breakdown

### 3.1 Custom Fonts & Launcher Icons (`res/**` = `503,058 B` compressed / `749,718 B` raw)

| Resource Category | Files | Raw Size (Bytes) | Details |
|---|---|---:|---|
| **Bundled TrueType Fonts (`res/font/`)** | 4 `.ttf` files | `151,148 B` | `jetbrains_mono.ttf` (`56,748 B`), `outfit.ttf` (`33,312 B`), `space_grotesk.ttf` (`31,792 B`), `plus_jakarta_sans.ttf` (`29,296 B`) — all actively used by the Settings font selector (Normal / Bold / Premium / Monospace) |
| **Launcher & Adaptive Icon Mipmaps (`res/mipmap-*`)** | 15 `.png`/`.webp` files | `218,420 B` | `ic_launcher.png`, `ic_launcher_round.png`, `ic_launcher_foreground.png` across `mdpi` to `xxxhdpi` (`xxxhdpi` PNGs ~`45 KB` each) |
| **Vector Drawables & XML Layouts (`res/drawable/`, `res/xml/`)** | ~45 XML files | `380,150 B` | Includes Compose/AndroidX vector resources and manifest config XMLs |

### 3.2 Native JNI Libraries (`lib/**` = `147,864 B` compressed / `215,960 B` raw)

`app/build.gradle.kts` (`line 43`) currently specifies:
```kotlin
ndk {
  abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64")
}
```
This bundles **3 ABI folders** (`arm64-v8a`, `armeabi-v7a`, `x86_64`), each containing 3 native `.so` libraries:
1. `libimage_processing_util_jni.so` — **Pulled by CameraX (`androidx.camera:camera-core`)**
2. `libsurface_util_jni.so` — **Pulled by CameraX (`androidx.camera:camera-core`)**
3. `libandroidx.graphics.path.so` — **Pulled by Jetpack Compose Graphics (`androidx.graphics:graphics-path`)**

---

## 4. Can You Free Up APK Size? — Ranked Optimization Options Matrix

Yes—you can significantly reduce both the **Debug APK size (currently 28.48 MB)** and the **Release R8-minified APK size**. Below are the concrete options ranked from highest impact + lowest risk to optional feature trade-offs, so you can decide which ones you want applied:

| Option | Target Component | Action Description | Estimated Savings (Debug APK) | Estimated Savings (Release R8 APK) | Feature Impact / Trade-Off |
|---|---|---|---:|---:|---|
| **Option 1 (Recommended)** | **`material-icons-extended`** (`11,400` classes) | Replace `libs.androidx.compose.material.icons.extended` with a small local icon helper or vector drawables for the ~45 distinct Material icons actually used in SyncBridge (keeping `material-icons-core`). | **`-8.5 MB to -10.5 MB`** (removes ~11,300 DEX classes & 2 full DEX shards!) | **`-150 KB to -300 KB`** (plus 40% faster build/R8 times) | **Zero UI or feature change** (every visible icon stays identical). |
| **Option 2 (Recommended if Smart Webcam is not needed)** | **Unused `CameraX` Dependencies** (`1,997` classes + 6 `.so` files) | Remove the 4 `androidx.camera:*` dependencies from `app/build.gradle.kts` along with unreferenced `SmartWebcamPreviewCard.kt` & `SmartWebcamCameraEngine.kt` (QR pairing already uses `android.hardware.camera2` directly). | **`-2.1 MB to -2.6 MB`** (removes 1,997 classes + 6 JNI `.so` files) | **`-600 KB to -950 KB`** | **Zero change to current UI or QR scanner** (only removes the unreferenced Smart Webcam engine). |
| **Option 3 (Recommended)** | **ProGuard / R8 Keep Rules** (`app/proguard-rules.pro`) | Narrow the blanket `-keep class com.omni.syncbridge.**` rule so R8 only keeps `@Serializable` classes (`ControlPacket`, models) and JNI/reflection entry points, and replace `MultiFormatReader`/`MultiFormatWriter` keeps with `QRCodeReader`/`QRCodeWriter`. | `0 B` (Debug does not run R8) | **`-1.2 MB to -2.4 MB`** | **Zero feature change**; allows R8 to strip 1D barcode codecs, unused methods, and dead Media3 extractors in release APKs. |
| **Option 4 (Recommended)** | **Unreferenced UI Files & Unused Strings** | Remove unreferenced `ui/DevicesRoleAndRadarComponents.kt`, `ui/ProtocolScreen.kt`, and the 11 unused `<string>` entries in `strings.xml`, plus clean up the 20 unused entries in `gradle/libs.versions.toml`. | **`-180 KB to -250 KB`** | **`-40 KB to -80 KB`** | **Zero feature change** (removes dead code paths with zero callers). |
| **Option 5 (Optional)** | **Media3 Module Trimming & PNG-to-WebP Mipmaps** | Convert `ic_launcher*.png` mipmaps to lossless WebP and configure Media3 with a `DefaultExtractorsFactory` / stripped DASH-HLS-RTSP rules if only local MP4/MKV/WebM/MP3/FLAC streaming is needed. | **`-120 KB`** | **`-500 KB to -900 KB`** | **Zero impact on local file Watch Party streaming**. |
| **Option 6 (Optional)** | **ABI Filter Alignment (`arm64-v8a` only vs. Universal)** | Restrict `ndk.abiFilters` to `listOf("arm64-v8a")` for 64-bit phone/tablet builds (matching the GitHub Actions `ARM64 build` badge), or keep `x86_64` in debug only for emulators. | **`-95 KB`** (or `-10 KB` if Option 2 removes CameraX JNI) | **`-95 KB`** | Drops 32-bit `armeabi-v7a` devices if restricted to `arm64-v8a`. |

### Combined Size Reduction Potential
- **Applying Options 1 + 2 + 3 + 4 (Zero active feature loss)**:
  - **Debug APK**: Drops from **`28.48 MB`** down to **`~15.5 MB – 17.0 MB`** (a **~40%–45% reduction**).
  - **Release R8 APK**: Drops by an additional **`~2.0 MB – 3.5 MB`** while cutting Gradle compilation and R8 minification time significantly.
