plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
}

val rawAppVersionName: String =
  providers.gradleProperty("appVersionName")
    .orElse(providers.environmentVariable("APP_VERSION_NAME"))
    .orElse("1.3.1")
    .get()
    .trim()
    .removePrefix("v")

fun computeVersionCode(versionName: String): Int {
  val core = versionName.substringBefore('-')
  val parts = core.split('.').mapNotNull { it.toIntOrNull() }
  return when {
    parts.size >= 3 -> (parts[0].coerceAtLeast(1) * 1_000_000) +
      (parts[1].coerceIn(0, 999) * 1_000) +
      (parts[2].coerceIn(0, 999))
    parts.size == 2 -> (parts[0].coerceAtLeast(1) * 1_000_000) +
      (parts[1].coerceIn(0, 999) * 1_000)
    parts.size == 1 -> parts[0].coerceAtLeast(1) * 1_000_000
    else -> 1_003_001
  }
}

android {
  namespace = "com.omni.syncbridge"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.omni.syncbridge"
    minSdk = 26
    targetSdk = 36
    versionName = rawAppVersionName
    versionCode = computeVersionCode(rawAppVersionName)

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    ndk {
      abiFilters += listOf("arm64-v8a", "x86_64")
    }
  }

  signingConfigs {
    create("debugConfig") {
      val debugKeyFile = rootProject.file("debug.keystore")
      if (debugKeyFile.exists()) {
        storeFile = debugKeyFile
        storePassword = "android"
        keyAlias = "androiddebugkey"
        keyPassword = "android"
      }
    }
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/release-key.jks"
      val keyFile = file(keystorePath)
      if (keyFile.exists()) {
        storeFile = keyFile
        storePassword = System.getenv("STORE_PASSWORD") ?: "SyncBridgeRelease2026"
        keyAlias = System.getenv("KEY_ALIAS") ?: "key0"
        keyPassword = System.getenv("KEY_PASSWORD") ?: "SyncBridgeRelease2026"
      }
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      val releaseSign = signingConfigs.getByName("release")
      val debugSign = signingConfigs.getByName("debugConfig")
      val hasKey = releaseSign.storeFile?.exists() == true
      if (System.getenv("CI") == "true" && !hasKey) {
        throw GradleException("Release signing keystore missing in CI. Ensure release-key.jks or KEYSTORE_BASE64 is present.")
      }
      signingConfig = when {
        hasKey -> releaseSign
        debugSign.storeFile?.exists() == true -> debugSign
        else -> signingConfigs.getByName("debug")
      }
    }
    debug {
      isMinifyEnabled = false
      val debugSign = signingConfigs.getByName("debugConfig")
      if (debugSign.storeFile?.exists() == true) {
        signingConfig = debugSign
      }
    }
  }

  compileOptions {
    isCoreLibraryDesugaringEnabled = true
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  buildFeatures {
    compose = true
    buildConfig = true
  }

  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all {
        it.maxHeapSize = "2048m"
        it.testLogging {
          events("started", "passed", "skipped", "failed")
          showStandardStreams = true
        }
      }
    }
  }

  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

dependencies {
  coreLibraryDesugaring(libs.desugar.jdk.libs)

  // Core AndroidX & Lifecycle
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.activity.compose)

  // Jetpack Compose & Material 3 (Adaptive Mobile/Tablet/Desktop)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.material3.window.size)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)

  // Navigation Compose (Type-safe @Serializable routes)
  implementation(libs.androidx.navigation.compose)

  // Kotlinx Serialization JSON & Coroutines
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.coroutines.android)

  // Embedded Local File & Byte-Range Video Streaming Server (NanoHTTPD)
  implementation(libs.nanohttpd)

  // Jetpack Media3 (ExoPlayer, UI, Session, Common)
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.ui)
  implementation(libs.androidx.media3.session)
  implementation(libs.androidx.media3.common)

  // Offline QR Code Generation & Barcode Decoding (ZXing Core)
  implementation(libs.zxing.core)

  // Low-Latency WebSocket Server & Client (AnyScreen WebClient & Native Remote Viewer)
  implementation(libs.java.websocket)

  // Modern Zero-Trust Cryptography (X25519, Ed25519, HKDF, ChaCha20-Poly1305)
  implementation(libs.tink.android)

  // CameraX for Smart Webcam Auto-Framing & Face Tracking
  implementation(libs.androidx.camera.core)
  implementation(libs.androidx.camera.camera2)
  implementation(libs.androidx.camera.lifecycle)
  implementation(libs.androidx.camera.view)

  // Unit & Robolectric Testing
  testImplementation(libs.junit)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  testImplementation(platform(libs.androidx.compose.bom))
  testImplementation(libs.androidx.compose.ui.test.junit4)

  // AndroidX Instrumentation & Compose UI Testing
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.tooling)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}
