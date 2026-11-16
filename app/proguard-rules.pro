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

# Preserve all Protocol and UI Data Transfer Models
-keep class com.omni.syncbridge.ControlPacket** { *; }
-keep class com.omni.syncbridge.PeerCapabilityMatrix** { *; }
-keep class com.omni.syncbridge.PeerDeviceState** { *; }
-keep class com.omni.syncbridge.SavedPeerRecord** { *; }
-keep class com.omni.syncbridge.RemoteFileEntry** { *; }
-keep class com.omni.syncbridge.RemoteDirectoryListing** { *; }
-keep class com.omni.syncbridge.UploadResultResponse** { *; }
-keep class com.omni.syncbridge.PeerClockSyncResult** { *; }
-keep class com.omni.syncbridge.HotspotCredentials** { *; }
-keep class com.omni.syncbridge.AudioEngineState** { *; }
-keep class com.omni.syncbridge.CallBridgeState** { *; }
-keep class com.omni.syncbridge.PersonalDataUiState** { *; }
-keep class com.omni.syncbridge.TransportHealthState** { *; }
-keep class com.omni.syncbridge.MirroredNotificationPacket** { *; }
-keep class com.omni.syncbridge.ContactItem** { *; }
-keep class com.omni.syncbridge.CallLogItem** { *; }
-keep class com.omni.syncbridge.SmsThreadItem** { *; }
-keep class com.omni.syncbridge.SmsMessageItem** { *; }
-keep class com.omni.syncbridge.FileExplorerUiState** { *; }
-keep class com.omni.syncbridge.transport.PowerTierState** { *; }
-keep class com.omni.syncbridge.transport.IdlePowerSnapshot** { *; }

# ----------------------------------------------------------------------------
# Embedded NanoHTTPD File & Media Stream Server
# ----------------------------------------------------------------------------
-keep class fi.iki.elonen.** { *; }
-keepclassmembers class fi.iki.elonen.** { *; }
-dontwarn fi.iki.elonen.**

# ----------------------------------------------------------------------------
# Jetpack Media3 & ExoPlayer
# ----------------------------------------------------------------------------
-keep class androidx.media3.** { *; }
-keepclassmembers class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# ----------------------------------------------------------------------------
# ZXing QR Code Generation & Scanning
# ----------------------------------------------------------------------------
-keep class com.google.zxing.** { *; }
-keepclassmembers class com.google.zxing.** { *; }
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
-keepclassmembers class kotlinx.coroutines.** { *; }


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
