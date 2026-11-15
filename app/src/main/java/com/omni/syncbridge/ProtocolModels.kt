package com.omni.syncbridge

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Supported peer-to-peer transport layers ordered by link capability / power profile.
 */
@Serializable
enum class TransportType {
    NONE,
    BLUETOOTH_RFCOMM,
    BLE_GATT,
    WIFI_DIRECT,
    LAN_MDNS,
    HOTSPOT_AP
}

@Serializable
enum class HotspotBand(val label: String) {
    BAND_5GHZ("5 GHz"),
    BAND_2_4GHZ("2.4 GHz"),
    BAND_AUTO("Auto")
}

/**
 * Operating topology mode for SyncBridge V4.
 */
@Serializable
enum class TopologyMode(val label: String) {
    HOST("Host"),
    RECEIVER("Receiver"),
    SIMULTANEOUS("Simultaneous")
}

/**
 * Standard module identifiers for [ControlPacket.ModeToggleCommand.moduleToggles].
 */
object BridgeModuleKeys {
    const val AUDIO_ENGINE = "audio_engine"
    const val FILE_SERVER = "file_server"
    const val TRUECALLER_SCRAPER = "truecaller_scraper"
    const val SMS_SYNC = "sms_sync"
    const val HEARTBEAT_AUTO_HEAL = "heartbeat_auto_heal"
    const val SINGLE_HEADPHONE_BYPASS = "single_headphone_bypass"
    const val AUDIO_RELAY = "audio_relay"
    const val CALL_MIRROR = "call_mirror"
    const val MEDIA_SYNC = "media_sync"
    const val CLIPBOARD_SYNC = "clipboard_sync"
    const val HOTSPOT_AUTO = "hotspot_auto"
    const val NOTIFICATIONS = "notifications"
}

/**
 * Maximum simultaneous connected peers supported in SyncBridge V4.
 */
const val MAX_CONNECTED_PEERS = 2

/**
 * Computes Bluetooth signal percentage (0..100) from RSSI dBm.
 */
fun computeBtSignalPercent(rssi: Int): Int = ((rssi + 95) * 100 / 65).coerceIn(0, 100)

/**
 * Capability matrix exchanged between nodes in handshake and heartbeats.
 */
@Serializable
data class PeerCapabilityMatrix(
    val hasSimCard: Boolean = false,
    val isDefaultDialerApp: Boolean = false,
    val isDefaultSmsApp: Boolean = false,
    val hasCallPermissions: Boolean = false,
    val hasSmsPermissions: Boolean = false,
    val hasStoragePermission: Boolean = false,
    val hasNotificationAccess: Boolean = false,
    val sessionAuthToken: String = "",
    val supports5Ghz: Boolean = false,
    val androidSdkVersion: Int = 26,
    val canCaptureSystemAudio: Boolean = false
)

/**
 * Real-time telemetry and capability snapshot of a peer Android device in the SyncBridge mesh.
 */
@Serializable
data class PeerDeviceState(
    val deviceId: String,
    val deviceName: String,
    val batteryPct: Int,
    val tempCelsius: Float,
    val isCharging: Boolean,
    val isBackpackMode: Boolean,
    val activeTransport: TransportType,
    val connectedHeadsetName: String? = null,
    val isMultipointEnabled: Boolean = false,
    val ipAddress: String? = null,
    val httpStreamPort: Int = 45457,
    val clockOffsetMs: Long = 0L,
    val rttMs: Long = 0L,
    val lastSeenEpochMs: Long = 0L,
    val isTablet: Boolean = false,
    val isAudioPlaying: Boolean = false,
    val hasSimCard: Boolean = false,
    val cellularSignalBars: Int = 0,
    val wifiSignalPercent: Int = 0,
    val btSignalPercent: Int = 0,
    val isDefaultPeer: Boolean = false,
    val isSavedPeer: Boolean = false,
    val customAliasName: String? = null,
    val capabilities: PeerCapabilityMatrix = PeerCapabilityMatrix()
)

/**
 * Persistent device record for remembered/trusted peers across restarts.
 */
@Serializable
data class SavedPeerRecord(
    val deviceId: String,
    val customName: String? = null,
    val btMac: String = "",
    val wifiDirectMac: String = "",
    val lastIp: String? = null,
    val isDefault: Boolean = false,
    val savedHotspotSsid: String? = null,
    val savedHotspotPassword: String? = null,
    val hasSimCard: Boolean = false,
    val sessionAuthToken: String = ""
)

@Serializable
enum class StudioStreamType {
    LOCAL_AUDIO,
    LOCAL_VIDEO,
    LIVE_MIC,
    SYSTEM_AUDIO
}

@Serializable
enum class MediaSyncAction {
    PREPARE,
    LOAD_URL,
    READY,
    PLAY,
    PAUSE,
    SEEK,
    SEEK_TO,
    SKIP_FORWARD_10S,
    SKIP_BACKWARD_10S,
    STOP,
    SYNC_DRIFT_CHECK
}

@Serializable
enum class CallSyncState {
    IDLE,
    RINGING,
    DIALING,
    ACTIVE,
    HOLDING,
    DISCONNECTED
}

@Serializable
enum class CallActionType {
    ANSWER,
    REJECT,
    HANGUP,
    DIAL,
    HOLD,
    UNHOLD,
    MUTE,
    UNMUTE,
    SWITCH_AUDIO_ROUTE,
    SEND_DTMF
}

@Serializable
enum class AudioRouteTarget {
    AUTO,
    EARPIECE,
    SPEAKER,
    BLUETOOTH_HEADSET,
    BRIDGE_AUDIO_RELAY
}

@Serializable
data class SmsMessageEntry(
    val messageId: Long,
    val sender: String,
    val body: String,
    val timestampMs: Long,
    val isOutgoing: Boolean,
    val isRead: Boolean = true
)

@Serializable
data class SmsThreadSummary(
    val threadId: Long,
    val address: String,
    val contactName: String? = null,
    val snippet: String,
    val lastTimestampMs: Long,
    val unreadCount: Int = 0,
    val recentMessages: List<SmsMessageEntry> = emptyList()
)

@Serializable
data class OtpMessagePayload(
    val code: String,
    val sender: String,
    val rawMessage: String,
    val receivedAtMs: Long,
    val sourcePackage: String? = null
)

@Serializable
data class SyncedContactEntry(
    val contactId: String,
    val displayName: String,
    val phoneNumber: String,
    val photoUri: String? = null,
    val thumbnailBase64: String? = null
)

@Serializable
enum class CallLogEntryType {
    INCOMING,
    OUTGOING,
    MISSED,
    REJECTED,
    OTHER
}

@Serializable
data class CallLogRecord(
    val id: Long,
    val number: String,
    val cachedName: String? = null,
    val callType: CallLogEntryType,
    val timestampMs: Long,
    val durationSec: Long
)

@Serializable
enum class DataSyncScope {
    ALL,
    CONTACTS,
    CALL_HISTORY,
    SMS_THREADS,
    GET_THREAD_MESSAGES
}

typealias DataSyncRequestPacket = ControlPacket.DataSyncRequest
typealias TransportHealthState = com.omni.syncbridge.transport.TransportHealthState
typealias PowerTierState = com.omni.syncbridge.transport.PowerTierState


/**
 * Unified peer-to-peer control and telemetry packet protocol for SyncBridge.
 * Uses Kotlinx Serialization polymorphic discrimination via [packetType].
 */
@Serializable
sealed interface ControlPacket {

    /**
     * 512-byte timed probe burst transmitted over an active Bluetooth RFCOMM link every 5 seconds
     * during the Heartbeat cycle to measure true round-trip transfer duration (RTT) and compute
     * a smooth 0..100% Bluetooth Connection Strength percentage via a 3-sample EMA.
     */
    @Serializable
    @SerialName("heartbeat_burst_ping")
    data class HeartbeatBurstPing(
        val burstId: String = "burst-${System.nanoTime()}",
        val sentNanoTime: Long,
        val payload512B: String,
        val isEcho: Boolean = false
    ) : ControlPacket

    @Serializable
    @SerialName("clock_ping_pong")
    data class ClockPingPong(
        val t1: Long,
        val t2: Long = 0L,
        val t3: Long = 0L,
        val t4: Long = 0L
    ) : ControlPacket {
        val roundTripDelayMs: Long
            get() = if (t4 > t1 && t3 >= t2) (t4 - t1) - (t3 - t2) else 0L

        val clockOffsetMs: Long
            get() = if (t2 > 0L && t3 > 0L && t4 > 0L) ((t2 - t1) + (t3 - t4)) / 2L else 0L
    }

    @Serializable
    @SerialName("mode_toggle")
    data class ModeToggleCommand(
        val targetDeviceId: String,
        val enableBackpackMode: Boolean,
        val moduleToggles: Map<String, Boolean> = emptyMap(),
        val commandId: String = "mode-${System.nanoTime()}"
    ) : ControlPacket

    @Serializable
    @SerialName("media_sync")
    data class MediaSyncCommand(
        val action: MediaSyncAction,
        val executeAtSyncedTimeMs: Long,
        val mediaPositionMs: Long,
        val masterDelayMs: Long = 0L,
        val perDeviceOffsetMs: Map<String, Long> = emptyMap(),
        val mediaUrl: String? = null,
        val mediaTitle: String? = null,
        val senderDeviceId: String = "",
        val commandId: String = "media-${System.nanoTime()}"
    ) : ControlPacket

    @Serializable
    @SerialName("call_event")
    data class CallEventPacket(
        val state: CallSyncState,
        val phoneNumber: String,
        val contactName: String? = null,
        val cnapName: String? = null,
        val truecallerName: String? = null,
        val isSpam: Boolean = false,
        val callId: String = "",
        val timestampMs: Long = 0L,
        val isSpeakerphoneOn: Boolean = false,
        val isBluetoothScoOn: Boolean = false,
        val isMuted: Boolean = false,
        val isOnHold: Boolean = false,
        val callDurationSec: Int = 0,
        val isHostDefaultDialer: Boolean = true
    ) : ControlPacket

    @Serializable
    @SerialName("call_action")
    data class CallActionCommand(
        val cmd: CallActionType,
        val dialNumber: String? = null,
        val audioRoute: AudioRouteTarget = AudioRouteTarget.AUTO,
        val dtmfDigit: String? = null,
        val commandId: String = "call-${System.nanoTime()}"
    ) : ControlPacket

    @Serializable
    @SerialName("sms_sync")
    data class SmsSyncPacket(
        val threads: List<SmsThreadSummary> = emptyList(),
        val incomingOtp: OtpMessagePayload? = null,
        val threadId: Long? = null,
        val threadMessages: List<SmsMessageEntry> = emptyList(),
        val pageOffset: Int = 0,
        val hasMore: Boolean = false
    ) : ControlPacket

    @Serializable
    @SerialName("hotspot_wake")
    data class HotspotWakeCommand(
        val enableHotspot: Boolean,
        val preferredBand: HotspotBand = HotspotBand.BAND_5GHZ,
        val preferredSsid: String? = null,
        val preferredPassphrase: String? = null,
        val targetIp: String? = null
    ) : ControlPacket

    @Serializable
    @SerialName("bt_file_list")
    data class BtFileListPacket(
        val requestPath: String? = null,
        val listing: RemoteDirectoryListing? = null
    ) : ControlPacket

    @Serializable
    @SerialName("bt_small_file")
    data class BtSmallFileTransferPacket(
        val transferId: String,
        val fileName: String,
        val remotePath: String,
        val mimeType: String = "application/octet-stream",
        val totalSizeBytes: Long = 0L,
        val chunkIndex: Int = 0,
        val totalChunks: Int = 1,
        val base64Chunk: String = "",
        val isDownloadRequest: Boolean = false,
        val errorText: String? = null
    ) : ControlPacket

    @Serializable
    @SerialName("heartbeat")
    data class HeartbeatPacket(
        val state: PeerDeviceState,
        val sentAtEpochMs: Long = 0L,
        val meshTelemetry: List<PeerDeviceState> = emptyList()
    ) : ControlPacket

    @Serializable
    @SerialName("system_alert")
    data class SystemAlertPacket(
        val deviceId: String,
        val category: AlertCategory,
        val severity: AlertSeverity,
        val title: String,
        val message: String,
        val tempCelsius: Float? = null,
        val batteryPct: Int? = null,
        val timestampMs: Long = 0L
    ) : ControlPacket

    @Serializable
    @SerialName("headset_handoff")
    data class HeadsetHandoffCommand(
        val action: HeadsetHandoffAction,
        val headphoneMac: String,
        val headphoneName: String? = null,
        val callId: String = "",
        val timestampMs: Long = 0L
    ) : ControlPacket

    @Serializable
    @SerialName("contacts_sync")
    data class ContactsSyncPacket(
        val contacts: List<SyncedContactEntry>,
        val syncedAtMs: Long = 0L,
        val pageOffset: Int = 0,
        val hasMore: Boolean = false
    ) : ControlPacket

    @Serializable
    @SerialName("call_history_sync")
    data class CallHistorySyncPacket(
        val entries: List<CallLogRecord>,
        val syncedAtMs: Long = 0L,
        val pageOffset: Int = 0,
        val hasMore: Boolean = false
    ) : ControlPacket

    @Serializable
    @SerialName("send_sms")
    data class SendSmsCommand(
        val recipient: String,
        val body: String,
        val threadId: Long? = null,
        val requestId: String = ""
    ) : ControlPacket

    @Serializable
    @SerialName("data_sync_request")
    data class DataSyncRequest(
        val scope: DataSyncScope = DataSyncScope.ALL,
        val requestContacts: Boolean = scope == DataSyncScope.ALL || scope == DataSyncScope.CONTACTS,
        val requestCallLogs: Boolean = scope == DataSyncScope.ALL || scope == DataSyncScope.CALL_HISTORY,
        val requestSms: Boolean = scope == DataSyncScope.ALL || scope == DataSyncScope.SMS_THREADS || scope == DataSyncScope.GET_THREAD_MESSAGES,
        val threadId: Long? = null,
        val address: String? = null,
        val requestedAtMs: Long = 0L
    ) : ControlPacket

    @Serializable
    @SerialName("handshake_hello")
    data class HandshakeHelloPacket(
        val deviceId: String,
        val deviceName: String,
        val isTablet: Boolean = false,
        val capabilities: PeerCapabilityMatrix = PeerCapabilityMatrix()
    ) : ControlPacket

    @Serializable
    @SerialName("qr_pairing_payload")
    data class QrPairingPayload(
        val deviceId: String,
        val deviceName: String,
        val topologyMode: TopologyMode = TopologyMode.SIMULTANEOUS,
        val wifiDirectSsid: String = "",
        val wifiDirectPassphrase: String = "",
        val groupOwnerIp: String = "",
        val controlPort: Int = 45455,
        val sessionAuthToken: String = "",
        val hasSimCard: Boolean = false,
        val btMac: String = "",
        val wifiDirectMac: String = "",
        val lastKnownIp: String? = null,
        val ipAddress: String? = lastKnownIp,
        val port: Int = controlPort,
        val sessionPin: String? = sessionAuthToken
    ) : ControlPacket

    @Serializable
    @SerialName("hotspot_password_request")
    data class HotspotPasswordRequestPacket(
        val requesterDeviceId: String,
        val requesterName: String = ""
    ) : ControlPacket

    @Serializable
    @SerialName("hotspot_password_response")
    data class HotspotPasswordResponsePacket(
        val allowed: Boolean,
        val ssid: String? = null,
        val passphrase: String? = null,
        val preferredBand: HotspotBand = HotspotBand.BAND_5GHZ,
        val targetIp: String? = null,
        val reason: String = ""
    ) : ControlPacket

    @Serializable
    @SerialName("studio_group_invite")
    data class StudioGroupInvitePacket(
        val groupId: String,
        val hostDeviceId: String,
        val hostName: String,
        val streamType: StudioStreamType = StudioStreamType.LOCAL_AUDIO,
        val mediaType: StudioStreamType = streamType,
        val mediaTitle: String? = null,
        val title: String = mediaTitle.orEmpty(),
        val isPasswordProtected: Boolean = false,
        val groupPassword: String = ""
    ) : ControlPacket

    @Serializable
    @SerialName("studio_group_join_response")
    data class StudioGroupJoinResponsePacket(
        val groupId: String,
        val peerDeviceId: String,
        val peerName: String = "",
        val accepted: Boolean,
        val enteredPassword: String = ""
    ) : ControlPacket

    @Serializable
    @SerialName("mirrored_notification")
    data class MirroredNotificationPacket(
        val notifKey: String,
        val packageName: String,
        val appName: String,
        val title: String,
        val text: String,
        val timestamp: Long,
        val canReply: Boolean,
        val isRemoved: Boolean = false,
        val sourceDeviceId: String = ""
    ) : ControlPacket

    @Serializable
    @SerialName("notification_action")
    data class NotificationActionCommand(
        val notifKey: String,
        val dismiss: Boolean = false,
        val replyText: String? = null,
        val commandId: String = "notif-${System.nanoTime()}"
    ) : ControlPacket

    @Serializable
    @SerialName("notification_dismiss")
    data class NotificationDismissCommand(
        val notificationKey: String,
        val commandId: String = "dismiss-${System.nanoTime()}"
    ) : ControlPacket

    @Serializable
    @SerialName("delta_sync_request")
    data class DeltaSyncRequestPacket(
        val scope: DataSyncScope = DataSyncScope.ALL,
        val sinceTimestampMs: Long = 0L,
        val pageOffset: Int = 0,
        val pageSize: Int = 30
    ) : ControlPacket

    @Serializable
    @SerialName("studio_member_mute")
    data class StudioMemberMuteCommand(
        val peerId: String,
        val isMuted: Boolean
    ) : ControlPacket
}

@Serializable
enum class HeadsetHandoffAction {
    CONNECT_FOR_CALL,
    RELEASE_FROM_CALL,
    RESTORE_COMPANION
}

@Serializable
enum class AlertCategory {
    HEADPHONE_DISCONNECTED,
    THERMAL_OVERHEAT,
    BATTERY_LOW,
    BACKPACK_FIREWALL_MUTED
}

@Serializable
enum class AlertSeverity {
    INFO,
    WARNING,
    CRITICAL
}

object PacketCodec {
    val json: Json = Json {
        classDiscriminator = "packetType"
        encodeDefaults = true
        ignoreUnknownKeys = true
        isLenient = true
        prettyPrint = false
    }

    val prettyJson: Json = Json {
        classDiscriminator = "packetType"
        encodeDefaults = true
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    fun encodePacket(packet: ControlPacket, pretty: Boolean = false): String =
        if (pretty) prettyJson.encodeToString(packet) else json.encodeToString(packet)

    fun decodePacket(raw: String): ControlPacket =
        json.decodeFromString(raw)

    fun encodeDeviceState(state: PeerDeviceState, pretty: Boolean = false): String =
        if (pretty) prettyJson.encodeToString(state) else json.encodeToString(state)

    fun decodeDeviceState(raw: String): PeerDeviceState =
        json.decodeFromString(raw)
}
