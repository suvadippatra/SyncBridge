# ============================================================================
# SyncBridge R8 / ProGuard Optimization & Shrink Rules
# Ensures maximum bytecode compression without breaking reflection,
# Kotlinx Serialization, NanoHTTPD server, Media3 ExoPlayer, or ZXing QR.
# ============================================================================

# Preserve line numbers and source attributes for production stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Preserve all Annotations and Inner Classes
-keepattributes *Annotation*,InnerClasses,EnclosingMethod,Signature

# ----------------------------------------------------------------------------
# Kotlinx Serialization
# ----------------------------------------------------------------------------
-dontnote kotlinx.serialization.SerializationKt
-keepclassmembers class * {
    @kotlinx.serialization.SerialName <fields>;
}
-keep,allowobfuscation,allowshrinking class com.omni.syncbridge.**$$serializer { *; }
-keepclassmembers class com.omni.syncbridge.** {
    *** Companion;
}
-keepclasseswithmembers class com.omni.syncbridge.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Preserve @Serializable protocol and data models without preventing R8 from shrinking unused UI classes
-keep @kotlinx.serialization.Serializable class com.omni.syncbridge.**
-keepclassmembers @kotlinx.serialization.Serializable class com.omni.syncbridge.** {
    !static <fields>;
    <init>(...);
}
-keep class com.omni.syncbridge.ControlPacket** { *; }

# ----------------------------------------------------------------------------
# Embedded NanoHTTPD File & Media Stream Server
# ----------------------------------------------------------------------------
-keep class fi.iki.elonen.** { *; }
-keepclassmembers class fi.iki.elonen.** { *; }
-dontwarn fi.iki.elonen.**

# ----------------------------------------------------------------------------
# Jetpack Media3 & ExoPlayer (Targeted keep so R8 strips unused extractors)
# ----------------------------------------------------------------------------
-keep class androidx.media3.exoplayer.ExoPlayer** { *; }
-keep class androidx.media3.ui.PlayerView** { *; }
-dontwarn androidx.media3.**

# ----------------------------------------------------------------------------
# ZXing QR Code Generation & Scanning (Keep QR classes; strip unused 1D barcodes)
# ----------------------------------------------------------------------------
-keep class com.google.zxing.qrcode.** { *; }
-keep class com.google.zxing.MultiFormatReader { *; }
-keep class com.google.zxing.MultiFormatWriter { *; }
-dontwarn com.google.zxing.**

# ----------------------------------------------------------------------------
# System Reflection Fallbacks (Android 8.0/8.1 Telecom & Telephony APIs)
# ----------------------------------------------------------------------------
-keepclassmembers class android.telecom.TelecomManager { *; }
-keepclassmembers class android.telephony.TelephonyManager { *; }
-dontwarn android.telecom.**
-dontwarn android.telephony.**

# ----------------------------------------------------------------------------
# Kotlin Coroutines
# ----------------------------------------------------------------------------
-dontwarn kotlinx.coroutines.**


# ----------------------------------------------------------------------------
# Reflected Tethering, SoftAp, VPN & Telecom System Classes (WP0)
# ----------------------------------------------------------------------------
-keep class android.net.TetheringManager** { *; }
-keep class android.net.wifi.SoftApConfiguration** { *; }
-keep class com.android.internal.telephony.ITelecomService** { *; }
-keep class com.omni.syncbridge.SpeakerPosition** { *; }
-keep class com.omni.syncbridge.SpeakerConfig** { *; }
-keep class com.omni.syncbridge.StudioGroupSummary** { *; }
-dontwarn android.net.**
-dontwarn com.android.internal.telephony.**
