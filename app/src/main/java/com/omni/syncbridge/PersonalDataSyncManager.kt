package com.omni.syncbridge

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.ByteArrayOutputStream
import kotlin.math.abs

@Serializable
data class SentSmsCacheEntry(
    val requestId: String,
    val threadId: Long? = null,
    val recipient: String,
    val normalizedRecipient: String,
    val body: String,
    val timestampMs: Long,
    val simSlotIndex: Int = -1
)

@Serializable
data class PeerPersonalDataSnapshot(
    val contacts: List<SyncedContactEntry> = emptyList(),
    val callHistory: List<CallLogRecord> = emptyList(),
    val smsThreads: List<SmsThreadSummary> = emptyList(),
    val hasMoreContacts: Boolean = false,
    val hasMoreCallHistory: Boolean = false,
    val hasMoreSmsThreads: Boolean = false,
    val activeThreadId: Long? = null,
    val lastContactsSyncMs: Long = 0L,
    val lastCallHistorySyncMs: Long = 0L,
    val lastSmsSyncMs: Long = 0L
)

data class PersonalDataUiState(
    val isSmsSyncEnabled: Boolean = true,
    val activePeerId: String = "",
    val selectedSimSlotIndex: Int = -1,
    val contacts: List<SyncedContactEntry> = emptyList(),
    val compactContactsJson: String = "",
    val callHistory: List<CallLogRecord> = emptyList(),
    val smsThreads: List<SmsThreadSummary> = emptyList(),
    val hasMoreContacts: Boolean = false,
    val hasMoreCallHistory: Boolean = false,
    val hasMoreSmsThreads: Boolean = false,
    val activeThreadId: Long? = null,
    val activeThreadMessages: List<SmsMessageEntry> = emptyList(),
    val threadMessagesByThreadId: Map<Long, List<SmsMessageEntry>> = emptyMap(),
    val latestOtp: OtpMessagePayload? = null,
    val recentOtps: List<OtpMessagePayload> = emptyList(),
    val lastContactsSyncMs: Long = 0L,
    val lastCallHistorySyncMs: Long = 0L,
    val lastSmsSyncMs: Long = 0L,
    val lastStatusNote: String = "Personal data sync idle"
)

/**
 * Manages two-way Personal Data Synchronization between the SIM Host (bagged Tablet/Phone)
 * and Secondary Companion devices over Wi-Fi TCP or Bluetooth RFCOMM:
 *
 * 1. Contacts Sync (`ContactsContract.CommonDataKinds.Phone.CONTENT_URI`) with compact JSON + thumbnail.
 * 2. Call History Sync (`CallLog.Calls.CONTENT_URI`, latest 100 entries) on request or whenever a call ends.
 * 3. Two-Way SMS, Dual-SIM Selection & Live OTP Extractor:
 *    - Strictly partitions contacts, call logs, and SMS by `sourceDeviceId` so multiple connected
 *      phones never overwrite each other's data.
 *    - Supports Dual-SIM outgoing SMS via `SubscriptionManager` + `SmsManager.getSmsManagerForSubscriptionId`.
 *    - Auto-copies incoming 4-8 digit OTPs to clipboard when `autoCopyOtpEnabled` is true.
 */
class PersonalDataSyncManager(
    private val context: Context,
    private val localDeviceIdProvider: () -> String = { "" },
    private val autoCopyOtpProvider: () -> Boolean = { true },
    private val isBluetoothOnlyProvider: () -> Boolean = { false },
    private val onSendPacket: (ControlPacket) -> Boolean
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val cachePrefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_PERSONAL_DATA_CACHE, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(PersonalDataUiState())
    val state: StateFlow<PersonalDataUiState> = _state.asStateFlow()

    private val sentViaSyncBridgeCache = mutableListOf<SentSmsCacheEntry>()
    private val perPeerSnapshots = mutableMapOf<String, PeerPersonalDataSnapshot>()

    private var smsReceiverRegistered = false

    @Volatile
    private var smsSyncEnabled: Boolean = true

    init {
        loadSentSmsCacheFromDisk()
        loadPerPeerSnapshotsFromDisk()
    }

    private val smsReceivedReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (!smsSyncEnabled) return
            if (intent?.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
            val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
            if (messages.isNullOrEmpty()) return

            val sender = messages.firstOrNull()?.displayOriginatingAddress
                ?: messages.firstOrNull()?.originatingAddress
                ?: "Unknown"
            val combinedBody = messages.joinToString(separator = "") { it.displayMessageBody.orEmpty() }
            val timestamp = messages.firstOrNull()?.timestampMillis ?: System.currentTimeMillis()

            if (combinedBody.isNotBlank()) {
                onIncomingSmsCaptured(
                    sender = sender,
                    body = combinedBody,
                    timestampMs = timestamp
                )
            }
        }
    }

    fun start() {
        ensureOtpNotificationChannel()
        registerSmsReceiver()
    }

    fun stop() {
        unregisterSmsReceiver()
    }

    fun destroy() {
        stop()
        scope.cancel()
    }

    private fun adaptivePageSize(): Int =
        if (isBluetoothOnlyProvider()) BT_COMPACT_PAGE_SIZE else DEFAULT_PAGE_SIZE

    fun setSmsSyncEnabled(enabled: Boolean) {
        smsSyncEnabled = true
        registerSmsReceiver()
        _state.value = _state.value.copy(
            isSmsSyncEnabled = true,
            lastStatusNote = "SMS & OTP Sync active"
        )
    }

    fun setSelectedSimSlotIndex(slotIndex: Int) {
        _state.value = _state.value.copy(selectedSimSlotIndex = slotIndex.coerceIn(-1, 1))
    }

    // =========================================================================
    // Role-Aware Sync Direction Helpers (Host vs. Companion)
    // =========================================================================

    fun requestDataSyncFromHost(
        requestContacts: Boolean = false,
        requestCallLogs: Boolean = false,
        requestSms: Boolean = false,
        threadId: Long? = null,
        address: String? = null
    ): Boolean {
        val resolvedScope = when {
            threadId != null -> DataSyncScope.GET_THREAD_MESSAGES
            requestContacts && requestCallLogs && requestSms -> DataSyncScope.ALL
            requestContacts && !requestCallLogs && !requestSms -> DataSyncScope.CONTACTS
            requestCallLogs && !requestContacts && !requestSms -> DataSyncScope.CALL_HISTORY
            requestSms && !requestContacts && !requestCallLogs -> DataSyncScope.SMS_THREADS
            else -> DataSyncScope.ALL
        }
        val packet = DataSyncRequestPacket(
            scope = resolvedScope,
            requestContacts = requestContacts,
            requestCallLogs = requestCallLogs,
            requestSms = requestSms || threadId != null,
            threadId = threadId,
            address = address,
            requestedAtMs = System.currentTimeMillis()
        )
        val sent = onSendPacket(packet)
        val label = when {
            threadId != null -> "thread #$threadId messages"
            requestContacts && !requestCallLogs && !requestSms -> "Contacts"
            requestCallLogs && !requestContacts && !requestSms -> "Call Logs"
            requestSms && !requestContacts && !requestCallLogs -> "SMS conversations"
            else -> "all personal data"
        }
        _state.value = _state.value.copy(
            lastStatusNote = if (sent) {
                "Requested $label from SIM Host"
            } else {
                "SIM Host unreachable for $label request"
            }
        )
        return sent
    }

    fun setActivePeerId(peerId: String) {
        val cleanId = peerId.trim()
        if (cleanId == _state.value.activePeerId) return
        persistCurrentPeerSnapshot()
        val restored = perPeerSnapshots[cleanId]
        if (restored != null) {
            val map = restored.smsThreads.associate { it.threadId to it.recentMessages }
            val activeTid = restored.activeThreadId ?: restored.smsThreads.firstOrNull()?.threadId
            _state.value = _state.value.copy(
                activePeerId = cleanId,
                contacts = restored.contacts,
                callHistory = restored.callHistory,
                smsThreads = restored.smsThreads,
                threadMessagesByThreadId = map,
                activeThreadId = activeTid,
                activeThreadMessages = activeTid?.let { map[it] } ?: restored.smsThreads.firstOrNull()?.recentMessages ?: emptyList(),
                lastContactsSyncMs = restored.lastContactsSyncMs,
                lastCallHistorySyncMs = restored.lastCallHistorySyncMs,
                lastSmsSyncMs = restored.lastSmsSyncMs,
                hasMoreContacts = restored.hasMoreContacts,
                hasMoreCallHistory = restored.hasMoreCallHistory,
                hasMoreSmsThreads = restored.hasMoreSmsThreads,
                lastStatusNote = "Restored cached data for peer $cleanId"
            )
        } else {
            _state.value = _state.value.copy(activePeerId = cleanId)
        }
    }

    fun requestDeltaSync(
        scope: DataSyncScope,
        sinceTimestampMs: Long = resolveSinceTimestamp(scope),
        pageOffset: Int = 0,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        threadId: Long? = null
    ): Boolean {
        val pkt = ControlPacket.DeltaSyncRequestPacket(
            scope = scope,
            sinceTimestampMs = sinceTimestampMs,
            pageOffset = pageOffset.coerceAtLeast(0),
            pageSize = pageSize.coerceIn(1, 100),
            threadId = threadId
        )
        val sent = onSendPacket(pkt)
        _state.value = _state.value.copy(
            lastStatusNote = if (sent) {
                "Requested ${scope.name} delta sync (offset $pageOffset)"
            } else {
                "SIM Host unreachable for ${scope.name} delta sync"
            }
        )
        return sent
    }

    fun loadNextPage(scope: DataSyncScope, isHubRole: Boolean): Boolean {
        val currentState = _state.value
        val offset = when (scope) {
            DataSyncScope.CONTACTS -> currentState.contacts.size
            DataSyncScope.CALL_HISTORY -> currentState.callHistory.size
            DataSyncScope.SMS_THREADS -> currentState.smsThreads.size
            else -> 0
        }
        val pageSize = adaptivePageSize()
        return if (isHubRole) {
            handleDeltaSyncRequest(
                ControlPacket.DeltaSyncRequestPacket(
                    scope = scope,
                    sinceTimestampMs = 0L,
                    pageOffset = offset,
                    pageSize = pageSize
                )
            )
            true
        } else {
            requestDeltaSync(
                scope = scope,
                sinceTimestampMs = 0L,
                pageOffset = offset,
                pageSize = pageSize
            )
        }
    }

    fun syncOrRequestContacts(isHubRole: Boolean): Boolean {
        val pageSize = adaptivePageSize()
        return if (isHubRole) {
            syncContactsToPeers(pageOffset = 0, pageSize = pageSize).isNotEmpty()
        } else {
            val lastTs = _state.value.lastContactsSyncMs
            if (lastTs > 0L) {
                requestDeltaSync(DataSyncScope.CONTACTS, sinceTimestampMs = lastTs, pageOffset = 0, pageSize = pageSize)
            } else {
                requestDataSyncFromHost(requestContacts = true)
            }
        }
    }

    fun syncOrRequestCallHistory(isHubRole: Boolean): Boolean {
        val pageSize = adaptivePageSize()
        return if (isHubRole) {
            syncCallHistoryToPeers(pageOffset = 0, pageSize = pageSize).isNotEmpty()
        } else {
            val lastTs = _state.value.lastCallHistorySyncMs
            if (lastTs > 0L) {
                requestDeltaSync(DataSyncScope.CALL_HISTORY, sinceTimestampMs = lastTs, pageOffset = 0, pageSize = pageSize)
            } else {
                requestDataSyncFromHost(requestCallLogs = true)
            }
        }
    }

    fun syncOrRequestSmsThreads(isHubRole: Boolean): Boolean {
        val pageSize = adaptivePageSize()
        return if (isHubRole) {
            syncSmsThreadsToPeers(pageOffset = 0, pageSize = pageSize).isNotEmpty()
        } else {
            val lastTs = _state.value.lastSmsSyncMs
            if (lastTs > 0L) {
                requestDeltaSync(DataSyncScope.SMS_THREADS, sinceTimestampMs = lastTs, pageOffset = 0, pageSize = pageSize)
            } else {
                requestDataSyncFromHost(requestSms = true)
            }
        }
    }

    fun loadOrRequestThreadMessages(
        threadId: Long,
        address: String? = null,
        isHubRole: Boolean = true
    ): List<SmsMessageEntry> {
        if (!isHubRole) {
            val cached = _state.value.threadMessagesByThreadId[threadId]
                ?: _state.value.smsThreads.firstOrNull { it.threadId == threadId }?.recentMessages
                ?: emptyList()
            _state.value = _state.value.copy(
                activeThreadId = threadId,
                activeThreadMessages = cached
            )
            requestDataSyncFromHost(
                requestContacts = false,
                requestCallLogs = false,
                requestSms = true,
                threadId = threadId,
                address = address
            )
            return cached
        }

        val messages = querySmsThreadMessages(threadId = threadId, limit = MAX_MESSAGES_PER_THREAD_DRILLDOWN)
        val threads = querySmsConversations()
        val updatedMap = _state.value.threadMessagesByThreadId + (threadId to messages)
        _state.value = _state.value.copy(
            smsThreads = threads,
            activeThreadId = threadId,
            activeThreadMessages = messages,
            threadMessagesByThreadId = updatedMap,
            lastSmsSyncMs = System.currentTimeMillis(),
            lastStatusNote = "Loaded ${messages.size} messages for thread #$threadId"
        )
        onSendPacket(
            ControlPacket.SmsSyncPacket(
                threads = threads,
                incomingOtp = null,
                threadId = threadId,
                threadMessages = messages,
                sourceDeviceId = localDeviceIdProvider()
            )
        )
        return messages
    }

    // =========================================================================
    // 1. Contacts Sync
    // =========================================================================

    @SuppressLint("Range")
    fun queryLocalContacts(
        maxContacts: Int = Int.MAX_VALUE,
        includeThumbnails: Boolean = !isBluetoothOnlyProvider()
    ): List<SyncedContactEntry> {
        if (!hasPermission(Manifest.permission.READ_CONTACTS)) return emptyList()

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI
        )

        val deduped = LinkedHashMap<String, SyncedContactEntry>()
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY} ASC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val photoIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI)

                while (cursor.moveToNext() && deduped.size < maxContacts) {
                    val contactId = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else ""
                    val displayName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val rawNumber = if (numIdx >= 0) cursor.getString(numIdx).orEmpty() else ""
                    val photoUri = if (photoIdx >= 0) cursor.getString(photoIdx) else null

                    val normalizedNumber = normalizePhone(rawNumber)
                    if (displayName.isBlank() || normalizedNumber.isBlank()) continue

                    val key = "${contactId}_$normalizedNumber"
                    if (!deduped.containsKey(key)) {
                        val thumbBase64 = if (includeThumbnails && deduped.size < MAX_THUMBNAIL_CONTACTS && !photoUri.isNullOrBlank()) {
                            loadCompactThumbnailBase64(photoUri)
                        } else {
                            null
                        }
                        deduped[key] = SyncedContactEntry(
                            contactId = contactId.ifBlank { key },
                            displayName = displayName,
                            phoneNumber = rawNumber.trim(),
                            photoUri = photoUri,
                            thumbnailBase64 = thumbBase64
                        )
                    }
                }
            }
        }
        return deduped.values.toList()
    }

    fun syncContactsToPeers(
        pageOffset: Int = 0,
        pageSize: Int = adaptivePageSize()
    ): List<SyncedContactEntry> {
        val includeThumbs = !isBluetoothOnlyProvider()
        val allContacts = queryLocalContacts(maxContacts = Int.MAX_VALUE, includeThumbnails = includeThumbs)
        val safeOffset = pageOffset.coerceAtLeast(0)
        val page = allContacts.drop(safeOffset).take(pageSize.coerceAtLeast(1))
        val hasMore = (safeOffset + page.size) < allContacts.size
        val now = System.currentTimeMillis()
        val packet = ControlPacket.ContactsSyncPacket(
            contacts = page,
            syncedAtMs = now,
            pageOffset = safeOffset,
            hasMore = hasMore,
            sourceDeviceId = localDeviceIdProvider()
        )
        val sent = onSendPacket(packet)
        val merged = if (safeOffset > 0) {
            (_state.value.contacts + page).distinctBy { "${it.contactId}_${normalizePhone(it.phoneNumber)}" }
        } else {
            page
        }
        _state.value = _state.value.copy(
            contacts = merged,
            hasMoreContacts = hasMore,
            lastContactsSyncMs = now,
            lastStatusNote = if (sent) {
                "Synced ${page.size} contacts to peer(s)"
            } else {
                "Loaded ${merged.size} local contacts"
            }
        )
        persistCurrentPeerSnapshot()
        return merged
    }

    fun onRemoteContactsReceived(packet: ControlPacket.ContactsSyncPacket, fallbackPeerId: String = "") {
        val sourceId = packet.sourceDeviceId.ifBlank { fallbackPeerId }.trim()
        val merged = if (packet.pageOffset > 0) {
            (_state.value.contacts + packet.contacts)
                .distinctBy { "${it.contactId}_${normalizePhone(it.phoneNumber)}" }
        } else if (packet.contacts.isNotEmpty()) {
            (packet.contacts + _state.value.contacts)
                .distinctBy { "${it.contactId}_${normalizePhone(it.phoneNumber)}" }
        } else {
            _state.value.contacts
        }
        val now = if (packet.syncedAtMs > 0L) packet.syncedAtMs else System.currentTimeMillis()
        if (sourceId.isNotEmpty()) {
            val prev = perPeerSnapshots[sourceId] ?: PeerPersonalDataSnapshot()
            perPeerSnapshots[sourceId] = prev.copy(contacts = merged, lastContactsSyncMs = now)
        }
        _state.value = _state.value.copy(
            activePeerId = sourceId.ifBlank { _state.value.activePeerId },
            contacts = merged,
            hasMoreContacts = packet.hasMore,
            lastContactsSyncMs = now,
            lastStatusNote = "Received ${packet.contacts.size} contacts from SIM Host"
        )
        persistCurrentPeerSnapshot()
    }

    // =========================================================================
    // 2. Call History Sync (Latest 100 entries)
    // =========================================================================

    @SuppressLint("MissingPermission")
    fun queryCallHistory(limit: Int = Int.MAX_VALUE): List<CallLogRecord> {
        if (!hasPermission(Manifest.permission.READ_CALL_LOG)) return emptyList()

        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION
        )

        val entries = ArrayList<CallLogRecord>(limit.coerceIn(16, 256))
        runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                null,
                null,
                "${CallLog.Calls.DATE} DESC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(CallLog.Calls._ID)
                val numIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER)
                val nameIdx = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val typeIdx = cursor.getColumnIndex(CallLog.Calls.TYPE)
                val dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE)
                val durIdx = cursor.getColumnIndex(CallLog.Calls.DURATION)

                while (cursor.moveToNext() && entries.size < limit) {
                    val id = if (idIdx >= 0) cursor.getLong(idIdx) else entries.size.toLong()
                    val number = if (numIdx >= 0) cursor.getString(numIdx).orEmpty() else "Unknown"
                    val cachedName = if (nameIdx >= 0) cursor.getString(nameIdx)?.takeIf { it.isNotBlank() } else null
                    val rawType = if (typeIdx >= 0) cursor.getInt(typeIdx) else CallLog.Calls.INCOMING_TYPE
                    val dateMs = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                    val durationSec = if (durIdx >= 0) cursor.getLong(durIdx) else 0L

                    val mappedType = when (rawType) {
                        CallLog.Calls.INCOMING_TYPE -> CallLogEntryType.INCOMING
                        CallLog.Calls.OUTGOING_TYPE -> CallLogEntryType.OUTGOING
                        CallLog.Calls.MISSED_TYPE -> CallLogEntryType.MISSED
                        CallLog.Calls.REJECTED_TYPE -> CallLogEntryType.REJECTED
                        else -> CallLogEntryType.OTHER
                    }

                    entries.add(
                        CallLogRecord(
                            id = id,
                            number = number.ifBlank { "Unknown" },
                            cachedName = cachedName,
                            callType = mappedType,
                            timestampMs = dateMs,
                            durationSec = durationSec
                        )
                    )
                }
            }
        }
        return entries
    }

    fun syncCallHistoryToPeers(
        sinceTimestampMs: Long = 0L,
        pageOffset: Int = 0,
        pageSize: Int = adaptivePageSize()
    ): List<CallLogRecord> {
        val allHistory = queryCallHistory(Int.MAX_VALUE)
            .filter { sinceTimestampMs <= 0L || it.timestampMs > sinceTimestampMs }
        val safeOffset = pageOffset.coerceAtLeast(0)
        val page = allHistory.drop(safeOffset).take(pageSize.coerceAtLeast(1))
        val hasMore = (safeOffset + page.size) < allHistory.size
        val now = System.currentTimeMillis()
        val packet = ControlPacket.CallHistorySyncPacket(
            entries = page,
            syncedAtMs = now,
            pageOffset = safeOffset,
            hasMore = hasMore,
            sourceDeviceId = localDeviceIdProvider()
        )
        val sent = onSendPacket(packet)
        val merged = if (safeOffset > 0) {
            (_state.value.callHistory + page).distinctBy { "${it.id}_${it.timestampMs}" }
        } else if (sinceTimestampMs > 0L) {
            (page + _state.value.callHistory).distinctBy { "${it.id}_${it.timestampMs}" }.sortedByDescending { it.timestampMs }
        } else {
            page
        }
        _state.value = _state.value.copy(
            callHistory = merged,
            hasMoreCallHistory = hasMore,
            lastCallHistorySyncMs = now,
            lastStatusNote = if (sent) {
                "Synced ${page.size} call log entries to peer(s)"
            } else {
                "Loaded ${merged.size} local call log entries"
            }
        )
        persistCurrentPeerSnapshot()
        return merged
    }

    fun onCallEnded() {
        scope.launch {
            delay(700L)
            syncCallHistoryToPeers()
        }
    }

    fun onRemoteCallHistoryReceived(packet: ControlPacket.CallHistorySyncPacket, fallbackPeerId: String = "") {
        val sourceId = packet.sourceDeviceId.ifBlank { fallbackPeerId }.trim()
        val merged = when {
            packet.pageOffset > 0 ->
                (_state.value.callHistory + packet.entries).distinctBy { "${it.id}_${it.timestampMs}" }
            packet.entries.isEmpty() -> _state.value.callHistory
            else ->
                (packet.entries + _state.value.callHistory)
                    .distinctBy { "${it.id}_${it.timestampMs}" }
                    .sortedByDescending { it.timestampMs }
        }
        val now = if (packet.syncedAtMs > 0L) packet.syncedAtMs else System.currentTimeMillis()
        if (sourceId.isNotEmpty()) {
            val prev = perPeerSnapshots[sourceId] ?: PeerPersonalDataSnapshot()
            perPeerSnapshots[sourceId] = prev.copy(callHistory = merged, lastCallHistorySyncMs = now)
        }
        _state.value = _state.value.copy(
            activePeerId = sourceId.ifBlank { _state.value.activePeerId },
            callHistory = merged,
            hasMoreCallHistory = packet.hasMore,
            lastCallHistorySyncMs = now,
            lastStatusNote = "Received ${packet.entries.size} call log entries from SIM Host"
        )
        persistCurrentPeerSnapshot()
    }

    // =========================================================================
    // 3. Two-Way SMS, Drill-Down Thread History & Live OTP Extractor
    // =========================================================================

    fun querySmsThreadMessages(
        threadId: Long,
        limit: Int = MAX_MESSAGES_PER_THREAD_DRILLDOWN
    ): List<SmsMessageEntry> {
        if (!hasPermission(Manifest.permission.READ_SMS)) return emptyList()

        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.TYPE,
            Telephony.Sms.READ
        )

        val newestFirst = ArrayList<SmsMessageEntry>(limit.coerceIn(16, 256))
        runCatching {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                projection,
                "${Telephony.Sms.THREAD_ID} = ?",
                arrayOf(threadId.toString()),
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(Telephony.Sms._ID)
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                val dateIdx = cursor.getColumnIndex(Telephony.Sms.DATE)
                val typeIdx = cursor.getColumnIndex(Telephony.Sms.TYPE)
                val readIdx = cursor.getColumnIndex(Telephony.Sms.READ)

                while (cursor.moveToNext() && newestFirst.size < limit) {
                    val msgId = if (idIdx >= 0) cursor.getLong(idIdx) else 0L
                    val address = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty() else "Unknown"
                    val body = if (bodyIdx >= 0) cursor.getString(bodyIdx).orEmpty() else ""
                    val dateMs = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                    val msgType = if (typeIdx >= 0) cursor.getInt(typeIdx) else Telephony.Sms.MESSAGE_TYPE_INBOX
                    val isRead = if (readIdx >= 0) cursor.getInt(readIdx) != 0 else true
                    val isOutgoing = msgType == Telephony.Sms.MESSAGE_TYPE_SENT ||
                        msgType == Telephony.Sms.MESSAGE_TYPE_OUTBOX

                    newestFirst.add(
                        SmsMessageEntry(
                            messageId = msgId,
                            sender = address.ifBlank { "Unknown" },
                            body = body,
                            timestampMs = dateMs,
                            isOutgoing = isOutgoing,
                            isRead = isRead
                        )
                    )
                }
            }
        }
        return mergeSentSmsCacheIntoThreadMessages(
            threadId = threadId,
            providerMessages = newestFirst.asReversed()
        )
    }

    fun querySmsConversations(
        maxThreads: Int = Int.MAX_VALUE,
        maxMessagesPerThread: Int = MAX_MESSAGES_PER_THREAD
    ): List<SmsThreadSummary> {
        if (!hasPermission(Manifest.permission.READ_SMS)) {
            return mergeSentSmsCacheIntoThreads(emptyList())
        }

        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.TYPE,
            Telephony.Sms.READ
        )

        val threadBuilders = LinkedHashMap<Long, MutableThreadAccumulator>()
        runCatching {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(Telephony.Sms._ID)
                val threadIdx = cursor.getColumnIndex(Telephony.Sms.THREAD_ID)
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                val dateIdx = cursor.getColumnIndex(Telephony.Sms.DATE)
                val typeIdx = cursor.getColumnIndex(Telephony.Sms.TYPE)
                val readIdx = cursor.getColumnIndex(Telephony.Sms.READ)

                var scanned = 0
                while (cursor.moveToNext() && scanned < MAX_SMS_ROWS_SCAN) {
                    scanned++
                    val msgId = if (idIdx >= 0) cursor.getLong(idIdx) else scanned.toLong()
                    val threadId = if (threadIdx >= 0) cursor.getLong(threadIdx) else 0L
                    val address = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty() else "Unknown"
                    val body = if (bodyIdx >= 0) cursor.getString(bodyIdx).orEmpty() else ""
                    val dateMs = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                    val msgType = if (typeIdx >= 0) cursor.getInt(typeIdx) else Telephony.Sms.MESSAGE_TYPE_INBOX
                    val isRead = if (readIdx >= 0) cursor.getInt(readIdx) != 0 else true
                    val isOutgoing = msgType == Telephony.Sms.MESSAGE_TYPE_SENT ||
                        msgType == Telephony.Sms.MESSAGE_TYPE_OUTBOX

                    val acc = threadBuilders[threadId] ?: if (threadBuilders.size < maxThreads) {
                        MutableThreadAccumulator(
                            threadId = threadId,
                            address = address.ifBlank { "Unknown" },
                            snippet = body,
                            lastTimestampMs = dateMs
                        ).also { threadBuilders[threadId] = it }
                    } else {
                        continue
                    }

                    if (!isRead && !isOutgoing) {
                        acc.unreadCount++
                    }
                    if (acc.messages.size < maxMessagesPerThread) {
                        acc.messages.add(
                            SmsMessageEntry(
                                messageId = msgId,
                                sender = address.ifBlank { "Unknown" },
                                body = body,
                                timestampMs = dateMs,
                                isOutgoing = isOutgoing,
                                isRead = isRead
                            )
                        )
                    }
                }
            }
        }

        val rawThreads = threadBuilders.values.map { acc ->
            SmsThreadSummary(
                threadId = acc.threadId,
                address = acc.address,
                contactName = lookupContactNameByNumber(acc.address),
                snippet = acc.snippet,
                lastTimestampMs = acc.lastTimestampMs,
                unreadCount = acc.unreadCount,
                recentMessages = acc.messages.asReversed()
            )
        }
        return mergeSentSmsCacheIntoThreads(rawThreads)
    }

    fun syncSmsThreadsToPeers(
        incomingOtp: OtpMessagePayload? = null,
        sinceTimestampMs: Long = 0L,
        pageOffset: Int = 0,
        pageSize: Int = adaptivePageSize()
    ): List<SmsThreadSummary> {
        val allThreads = querySmsConversations()
            .filter { sinceTimestampMs <= 0L || it.lastTimestampMs > sinceTimestampMs }
        val safeOffset = pageOffset.coerceAtLeast(0)
        val page = allThreads.drop(safeOffset).take(pageSize.coerceAtLeast(1))
        val hasMore = (safeOffset + page.size) < allThreads.size
        val now = System.currentTimeMillis()
        val activeTid = _state.value.activeThreadId ?: page.firstOrNull()?.threadId
        val activeMessages = if (activeTid != null) {
            querySmsThreadMessages(activeTid, MAX_MESSAGES_PER_THREAD_DRILLDOWN).ifEmpty {
                page.firstOrNull { it.threadId == activeTid }?.recentMessages ?: emptyList()
            }
        } else {
            emptyList()
        }
        val packet = ControlPacket.SmsSyncPacket(
            threads = page,
            incomingOtp = incomingOtp,
            threadId = activeTid,
            threadMessages = activeMessages,
            pageOffset = safeOffset,
            hasMore = hasMore,
            sourceDeviceId = localDeviceIdProvider()
        )
        val sent = onSendPacket(packet)
        val mergedThreads = when {
            safeOffset > 0 -> (_state.value.smsThreads + page).distinctBy { it.threadId }
            sinceTimestampMs > 0L -> (page + _state.value.smsThreads)
                .distinctBy { it.threadId }
                .sortedByDescending { it.lastTimestampMs }
            else -> page
        }
        val updatedThreadMap = if (activeTid != null && activeMessages.isNotEmpty()) {
            _state.value.threadMessagesByThreadId + (activeTid to activeMessages)
        } else {
            _state.value.threadMessagesByThreadId
        }
        _state.value = _state.value.copy(
            smsThreads = mergedThreads,
            hasMoreSmsThreads = hasMore,
            activeThreadId = activeTid,
            activeThreadMessages = activeMessages,
            threadMessagesByThreadId = updatedThreadMap,
            latestOtp = incomingOtp ?: _state.value.latestOtp,
            lastSmsSyncMs = now,
            lastStatusNote = if (incomingOtp != null) {
                "OTP ${incomingOtp.code} forwarded from ${incomingOtp.sender}"
            } else if (sent) {
                "Synced ${page.size} SMS threads to peer(s)"
            } else {
                "Loaded ${mergedThreads.size} local SMS threads"
            }
        )
        persistCurrentPeerSnapshot()
        return mergedThreads
    }

    fun onIncomingSmsCaptured(
        sender: String,
        body: String,
        timestampMs: Long = System.currentTimeMillis()
    ): OtpMessagePayload? {
        if (!smsSyncEnabled) return null
        val otpCode = extractOtpCode(body)
        val otpPayload = if (otpCode != null) {
            OtpMessagePayload(
                code = otpCode,
                sender = sender,
                rawMessage = body,
                receivedAtMs = timestampMs,
                sourcePackage = "android.provider.Telephony.SMS_RECEIVED"
            )
        } else {
            null
        }

        val currentThreads = querySmsConversations().toMutableList()
        val syntheticEntry = SmsMessageEntry(
            messageId = timestampMs,
            sender = sender,
            body = body,
            timestampMs = timestampMs,
            isOutgoing = false,
            isRead = false
        )
        val existingIdx = currentThreads.indexOfFirst {
            normalizePhone(it.address).endsWith(normalizePhone(sender).takeLast(10)) &&
                normalizePhone(sender).isNotEmpty()
        }
        if (existingIdx >= 0) {
            val existing = currentThreads[existingIdx]
            currentThreads[existingIdx] = existing.copy(
                snippet = body,
                lastTimestampMs = timestampMs,
                unreadCount = existing.unreadCount + 1,
                recentMessages = (existing.recentMessages + syntheticEntry).takeLast(MAX_MESSAGES_PER_THREAD)
            )
        } else {
            currentThreads.add(
                0,
                SmsThreadSummary(
                    threadId = timestampMs,
                    address = sender,
                    contactName = lookupContactNameByNumber(sender),
                    snippet = body,
                    lastTimestampMs = timestampMs,
                    unreadCount = 1,
                    recentMessages = listOf(syntheticEntry)
                )
            )
        }

        val packet = ControlPacket.SmsSyncPacket(
            threads = currentThreads,
            incomingOtp = otpPayload,
            sourceDeviceId = localDeviceIdProvider()
        )
        onSendPacket(packet)

        val updatedRecentOtps = if (otpPayload != null) {
            (listOf(otpPayload) + _state.value.recentOtps).distinctBy { "${it.code}_${it.receivedAtMs}" }.take(10)
        } else {
            _state.value.recentOtps
        }

        _state.value = _state.value.copy(
            smsThreads = currentThreads,
            latestOtp = otpPayload ?: _state.value.latestOtp,
            recentOtps = updatedRecentOtps,
            lastSmsSyncMs = timestampMs,
            lastStatusNote = if (otpPayload != null) {
                "Live OTP ${otpPayload.code} from $sender pushed to Secondary device"
            } else {
                "Incoming SMS from $sender synced"
            }
        )
        return otpPayload
    }

    fun onRemoteSmsSyncReceived(packet: ControlPacket.SmsSyncPacket, fallbackPeerId: String = "") {
        if (!smsSyncEnabled) return
        val sourceId = packet.sourceDeviceId.ifBlank { fallbackPeerId }.trim()
        val otp = packet.incomingOtp
        val updatedOtps = if (otp != null) {
            (listOf(otp) + _state.value.recentOtps).distinctBy { "${it.code}_${it.receivedAtMs}" }.take(10)
        } else {
            _state.value.recentOtps
        }

        val incomingThreads = when {
            packet.pageOffset > 0 ->
                (_state.value.smsThreads + packet.threads).distinctBy { it.threadId }
            packet.threads.isNotEmpty() ->
                (packet.threads + _state.value.smsThreads)
                    .distinctBy { it.threadId }
                    .sortedByDescending { it.lastTimestampMs }
            else -> _state.value.smsThreads
        }
        val updatedThreadMap = _state.value.threadMessagesByThreadId.toMutableMap()
        incomingThreads.forEach { summary ->
            if (summary.recentMessages.isNotEmpty()) {
                val existing = updatedThreadMap[summary.threadId]
                if (existing == null || summary.recentMessages.size >= existing.size) {
                    updatedThreadMap[summary.threadId] = summary.recentMessages
                }
            }
        }
        if (packet.threadId != null && packet.threadMessages.isNotEmpty()) {
            updatedThreadMap[packet.threadId] = packet.threadMessages
        }

        val resolvedActiveThreadId = packet.threadId
            ?: _state.value.activeThreadId
            ?: incomingThreads.firstOrNull()?.threadId
        val resolvedActiveMessages = when {
            packet.threadId != null && packet.threadMessages.isNotEmpty() -> packet.threadMessages
            resolvedActiveThreadId != null -> updatedThreadMap[resolvedActiveThreadId]
                ?: incomingThreads.firstOrNull { it.threadId == resolvedActiveThreadId }?.recentMessages
                ?: emptyList()
            else -> emptyList()
        }

        val now = System.currentTimeMillis()
        if (sourceId.isNotEmpty()) {
            val prev = perPeerSnapshots[sourceId] ?: PeerPersonalDataSnapshot()
            perPeerSnapshots[sourceId] = prev.copy(smsThreads = incomingThreads, lastSmsSyncMs = now)
        }

        _state.value = _state.value.copy(
            activePeerId = sourceId.ifBlank { _state.value.activePeerId },
            smsThreads = incomingThreads,
            hasMoreSmsThreads = packet.hasMore,
            activeThreadId = resolvedActiveThreadId,
            activeThreadMessages = resolvedActiveMessages,
            threadMessagesByThreadId = updatedThreadMap,
            latestOtp = otp ?: _state.value.latestOtp,
            recentOtps = updatedOtps,
            lastSmsSyncMs = now,
            lastStatusNote = when {
                otp != null -> "OTP ${otp.code} received from ${otp.sender}"
                packet.threadId != null && packet.threadMessages.isNotEmpty() ->
                    "Loaded ${packet.threadMessages.size} messages for thread #${packet.threadId}"
                else -> "Received ${packet.threads.size} SMS conversations from SIM Host"
            }
        )
        persistCurrentPeerSnapshot()

        if (otp != null) {
            if (autoCopyOtpProvider()) {
                runCatching {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("OTP", otp.code))
                }
            }
            postHighPriorityOtpNotification(otp)
        }
    }

    fun sendReplyFromSecondary(
        recipient: String,
        body: String,
        threadId: Long? = null,
        simSlotIndex: Int = _state.value.selectedSimSlotIndex
    ): Boolean {
        val cleanRecipient = recipient.trim()
        val cleanBody = body.trim()
        if (cleanRecipient.isEmpty() || cleanBody.isEmpty()) return false

        val now = System.currentTimeMillis()
        val resolvedThreadId = threadId?.takeIf { it > 0L }
            ?: _state.value.smsThreads.firstOrNull {
                normalizePhone(it.address).takeLast(10) == normalizePhone(cleanRecipient).takeLast(10)
            }?.threadId
            ?: 0L

        val cmd = ControlPacket.SendSmsCommand(
            recipient = cleanRecipient,
            body = cleanBody,
            threadId = resolvedThreadId,
            requestId = "sms-$now",
            simSlotIndex = simSlotIndex
        )
        val sent = onSendPacket(cmd)

        val optimisticMsg = SmsMessageEntry(
            messageId = now,
            sender = cleanRecipient,
            body = cleanBody,
            timestampMs = now,
            isOutgoing = true,
            isRead = true,
            simSlotIndex = simSlotIndex
        )
        val updatedActiveMessages = _state.value.activeThreadMessages + optimisticMsg
        val updatedMap = _state.value.threadMessagesByThreadId +
            (resolvedThreadId to ((_state.value.threadMessagesByThreadId[resolvedThreadId].orEmpty()) + optimisticMsg))

        val existingThreads = _state.value.smsThreads.toMutableList()
        val existingIdx = existingThreads.indexOfFirst {
            it.threadId == resolvedThreadId ||
                (normalizePhone(it.address).takeLast(10) == normalizePhone(cleanRecipient).takeLast(10) && normalizePhone(cleanRecipient).isNotEmpty())
        }
        if (existingIdx >= 0) {
            val prev = existingThreads[existingIdx]
            existingThreads[existingIdx] = prev.copy(
                snippet = cleanBody,
                lastTimestampMs = now,
                recentMessages = (prev.recentMessages + optimisticMsg).takeLast(MAX_MESSAGES_PER_THREAD)
            )
        } else {
            existingThreads.add(
                0,
                SmsThreadSummary(
                    threadId = resolvedThreadId,
                    address = cleanRecipient,
                    contactName = lookupContactNameByNumber(cleanRecipient),
                    snippet = cleanBody,
                    lastTimestampMs = now,
                    unreadCount = 0,
                    recentMessages = listOf(optimisticMsg)
                )
            )
        }

        val simNote = if (simSlotIndex >= 0) " (SIM ${simSlotIndex + 1})" else ""
        _state.value = _state.value.copy(
            smsThreads = existingThreads,
            activeThreadId = resolvedThreadId,
            activeThreadMessages = updatedActiveMessages,
            threadMessagesByThreadId = updatedMap,
            lastStatusNote = if (sent) {
                "Sent SMS reply to $cleanRecipient$simNote via SIM Host"
            } else {
                "Queued SMS reply to $cleanRecipient$simNote"
            }
        )
        return sent
    }

    fun sendOrDispatchSms(
        recipient: String,
        body: String,
        threadId: Long? = null,
        simSlotIndex: Int = _state.value.selectedSimSlotIndex,
        isHubRole: Boolean = false
    ): Boolean {
        val cleanRecipient = recipient.trim()
        val cleanBody = body.trim()
        if (cleanRecipient.isEmpty() || cleanBody.isEmpty()) return false
        return if (isHubRole && hasPermission(Manifest.permission.SEND_SMS)) {
            val now = System.currentTimeMillis()
            val resolvedThreadId = threadId?.takeIf { it > 0L }
                ?: _state.value.smsThreads.firstOrNull {
                    normalizePhone(it.address).takeLast(10) == normalizePhone(cleanRecipient).takeLast(10)
                }?.threadId
                ?: now
            val dispatched = handleIncomingSendSmsCommand(
                ControlPacket.SendSmsCommand(
                    recipient = cleanRecipient,
                    body = cleanBody,
                    threadId = resolvedThreadId,
                    requestId = "sms-$now",
                    simSlotIndex = simSlotIndex
                )
            )
            val optimisticMsg = SmsMessageEntry(
                messageId = now,
                sender = cleanRecipient,
                body = cleanBody,
                timestampMs = now,
                isOutgoing = true,
                isRead = true,
                simSlotIndex = simSlotIndex
            )
            val updatedActiveMessages = _state.value.activeThreadMessages + optimisticMsg
            val updatedMap = _state.value.threadMessagesByThreadId +
                (resolvedThreadId to ((_state.value.threadMessagesByThreadId[resolvedThreadId].orEmpty()) + optimisticMsg))
            _state.value = _state.value.copy(
                activeThreadId = resolvedThreadId,
                activeThreadMessages = updatedActiveMessages,
                threadMessagesByThreadId = updatedMap
            )
            dispatched
        } else {
            sendReplyFromSecondary(cleanRecipient, cleanBody, threadId, simSlotIndex)
        }
    }

    @SuppressLint("MissingPermission")
    fun handleIncomingSendSmsCommand(command: ControlPacket.SendSmsCommand): Boolean {
        val recipient = command.recipient.trim()
        val body = command.body.trim()
        if (recipient.isEmpty() || body.isEmpty()) return false

        if (!hasPermission(Manifest.permission.SEND_SMS)) {
            _state.value = _state.value.copy(
                lastStatusNote = "Cannot send SMS to $recipient: SEND_SMS permission missing"
            )
            return false
        }

        return runCatching {
            val smsManager: SmsManager = resolveSmsManagerForSimSlot(command.simSlotIndex)

            val parts = smsManager.divideMessage(body)
            if (parts.size > 1) {
                smsManager.sendMultipartTextMessage(recipient, null, parts, null, null)
            } else {
                smsManager.sendTextMessage(recipient, null, body, null, null)
            }

            recordSentSmsInCache(
                recipient = recipient,
                body = body,
                threadId = command.threadId,
                requestId = command.requestId.ifBlank { "sms-${System.currentTimeMillis()}" },
                simSlotIndex = command.simSlotIndex
            )

            val simLabel = if (command.simSlotIndex >= 0) " via SIM ${command.simSlotIndex + 1}" else ""
            _state.value = _state.value.copy(
                lastStatusNote = "Sent SMS to $recipient$simLabel (${parts.size} part(s))"
            )
            scope.launch {
                syncSmsThreadsToPeers()
            }
            true
        }.getOrElse { e ->
            _state.value = _state.value.copy(
                lastStatusNote = "SMS send failed: ${e.message}"
            )
            false
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun resolveSmsManagerForSimSlot(simSlotIndex: Int): SmsManager {
        if (simSlotIndex >= 0 && hasPermission(Manifest.permission.READ_PHONE_STATE)) {
            val subId = runCatching {
                val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
                sm?.getActiveSubscriptionInfoForSimSlotIndex(simSlotIndex)?.subscriptionId
            }.getOrNull()
            if (subId != null && subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(SmsManager::class.java)?.createForSubscriptionId(subId)
                        ?: SmsManager.getSmsManagerForSubscriptionId(subId)
                } else {
                    @Suppress("DEPRECATION")
                    SmsManager.getSmsManagerForSubscriptionId(subId)
                }
            }
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java) ?: SmsManager.getDefault()
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
    }

    fun requestAllDataFromHost(scopeFilter: DataSyncScope = DataSyncScope.ALL): Boolean {
        return requestDataSyncFromHost(
            requestContacts = scopeFilter == DataSyncScope.ALL || scopeFilter == DataSyncScope.CONTACTS,
            requestCallLogs = scopeFilter == DataSyncScope.ALL || scopeFilter == DataSyncScope.CALL_HISTORY,
            requestSms = scopeFilter == DataSyncScope.ALL ||
                scopeFilter == DataSyncScope.SMS_THREADS ||
                scopeFilter == DataSyncScope.GET_THREAD_MESSAGES
        )
    }

    fun handleDataSyncRequest(request: ControlPacket.DataSyncRequest) {
        scope.launch {
            if (request.scope == DataSyncScope.GET_THREAD_MESSAGES || request.threadId != null) {
                val targetTid = request.threadId ?: querySmsConversations().firstOrNull()?.threadId
                if (targetTid != null) {
                    loadOrRequestThreadMessages(
                        threadId = targetTid,
                        address = request.address,
                        isHubRole = true
                    )
                } else {
                    syncSmsThreadsToPeers()
                }
                return@launch
            }

            val wantsContacts = request.requestContacts ||
                request.scope == DataSyncScope.ALL ||
                request.scope == DataSyncScope.CONTACTS
            val wantsCallLogs = request.requestCallLogs ||
                request.scope == DataSyncScope.ALL ||
                request.scope == DataSyncScope.CALL_HISTORY
            val wantsSms = request.requestSms ||
                request.scope == DataSyncScope.ALL ||
                request.scope == DataSyncScope.SMS_THREADS

            if (wantsContacts) syncContactsToPeers()
            if (wantsCallLogs) syncCallHistoryToPeers()
            if (wantsSms) syncSmsThreadsToPeers()
        }
    }

    fun handleDeltaSyncRequest(request: ControlPacket.DeltaSyncRequestPacket) {
        scope.launch {
            val pageSize = request.pageSize.coerceIn(1, 100)
            val pageOffset = request.pageOffset.coerceAtLeast(0)
            when (request.scope) {
                DataSyncScope.CONTACTS ->
                    syncContactsToPeers(pageOffset = pageOffset, pageSize = pageSize)
                DataSyncScope.CALL_HISTORY ->
                    syncCallHistoryToPeers(
                        sinceTimestampMs = request.sinceTimestampMs,
                        pageOffset = pageOffset,
                        pageSize = pageSize
                    )
                DataSyncScope.SMS_THREADS ->
                    syncSmsThreadsToPeers(
                        sinceTimestampMs = request.sinceTimestampMs,
                        pageOffset = pageOffset,
                        pageSize = pageSize
                    )
                DataSyncScope.GET_THREAD_MESSAGES -> {
                    val targetTid = request.threadId
                        ?: _state.value.activeThreadId
                        ?: querySmsConversations().firstOrNull()?.threadId
                    if (targetTid != null) {
                        loadOrRequestThreadMessages(threadId = targetTid, isHubRole = true)
                    }
                }
                DataSyncScope.ALL -> {
                    syncContactsToPeers(pageOffset = pageOffset, pageSize = pageSize)
                    syncCallHistoryToPeers(
                        sinceTimestampMs = request.sinceTimestampMs,
                        pageOffset = pageOffset,
                        pageSize = pageSize
                    )
                    syncSmsThreadsToPeers(
                        sinceTimestampMs = request.sinceTimestampMs,
                        pageOffset = pageOffset,
                        pageSize = pageSize
                    )
                }
            }
        }
    }

    fun recordSentSmsInCache(
        recipient: String,
        body: String,
        threadId: Long? = null,
        requestId: String = "sms-${System.currentTimeMillis()}",
        timestampMs: Long = System.currentTimeMillis(),
        simSlotIndex: Int = -1
    ) {
        val cleanRecipient = recipient.trim()
        val cleanBody = body.trim()
        if (cleanRecipient.isEmpty() || cleanBody.isEmpty()) return
        val normalized = normalizePhone(cleanRecipient).takeLast(10)
        synchronized(sentViaSyncBridgeCache) {
            sentViaSyncBridgeCache.add(
                0,
                SentSmsCacheEntry(
                    requestId = requestId,
                    threadId = threadId,
                    recipient = cleanRecipient,
                    normalizedRecipient = normalized,
                    body = cleanBody,
                    timestampMs = timestampMs,
                    simSlotIndex = simSlotIndex
                )
            )
            if (sentViaSyncBridgeCache.size > MAX_SENT_CACHE_SIZE) {
                sentViaSyncBridgeCache.removeAt(sentViaSyncBridgeCache.lastIndex)
            }
            persistSentSmsCacheToDiskLocked()
        }
    }

    fun mergeSentSmsCacheIntoThreadMessages(
        threadId: Long,
        providerMessages: List<SmsMessageEntry>,
        threadAddress: String? = null
    ): List<SmsMessageEntry> {
        val cachedSnapshot = synchronized(sentViaSyncBridgeCache) { sentViaSyncBridgeCache.toList() }
        if (cachedSnapshot.isEmpty()) return providerMessages

        val resolvedPhone = threadAddress?.let { normalizePhone(it).takeLast(10) }
            ?: providerMessages.firstOrNull()?.sender?.let { normalizePhone(it).takeLast(10) }
            ?: ""

        val missingEntries = cachedSnapshot.filter { cached ->
            val matchesThread = (cached.threadId != null && cached.threadId == threadId) ||
                (resolvedPhone.isNotEmpty() && cached.normalizedRecipient == resolvedPhone)
            if (!matchesThread) return@filter false
            val alreadyInProvider = providerMessages.any { msg ->
                msg.isOutgoing &&
                    msg.body.trim() == cached.body &&
                    abs(msg.timestampMs - cached.timestampMs) <= 60_000L
            }
            !alreadyInProvider
        }.map { cached ->
            SmsMessageEntry(
                messageId = cached.timestampMs,
                sender = cached.recipient,
                body = cached.body,
                timestampMs = cached.timestampMs,
                isOutgoing = true,
                isRead = true,
                simSlotIndex = cached.simSlotIndex
            )
        }

        if (missingEntries.isEmpty()) return providerMessages
        return (providerMessages + missingEntries).sortedBy { it.timestampMs }
    }

    fun mergeSentSmsCacheIntoThreads(providerThreads: List<SmsThreadSummary>): List<SmsThreadSummary> {
        val cachedSnapshot = synchronized(sentViaSyncBridgeCache) { sentViaSyncBridgeCache.toList() }
        if (cachedSnapshot.isEmpty()) return providerThreads

        val result = providerThreads.toMutableList()
        cachedSnapshot.forEach { cached ->
            val targetIdx = result.indexOfFirst { summary ->
                (cached.threadId != null && summary.threadId == cached.threadId) ||
                    (cached.normalizedRecipient.isNotEmpty() &&
                        normalizePhone(summary.address).takeLast(10) == cached.normalizedRecipient)
            }
            val syntheticEntry = SmsMessageEntry(
                messageId = cached.timestampMs,
                sender = cached.recipient,
                body = cached.body,
                timestampMs = cached.timestampMs,
                isOutgoing = true,
                isRead = true,
                simSlotIndex = cached.simSlotIndex
            )
            if (targetIdx >= 0) {
                val existing = result[targetIdx]
                val alreadyPresent = existing.recentMessages.any { msg ->
                    msg.isOutgoing &&
                        msg.body.trim() == cached.body &&
                        abs(msg.timestampMs - cached.timestampMs) <= 60_000L
                }
                if (!alreadyPresent) {
                    val updatedMsgs = (existing.recentMessages + syntheticEntry)
                        .sortedBy { it.timestampMs }
                        .takeLast(MAX_MESSAGES_PER_THREAD)
                    val newestTs = maxOf(existing.lastTimestampMs, cached.timestampMs)
                    val newestSnippet = if (cached.timestampMs >= existing.lastTimestampMs) cached.body else existing.snippet
                    result[targetIdx] = existing.copy(
                        snippet = newestSnippet,
                        lastTimestampMs = newestTs,
                        recentMessages = updatedMsgs
                    )
                }
            } else {
                val syntheticTid = cached.threadId ?: (abs(cached.normalizedRecipient.hashCode().toLong()) + 900_000L)
                result.add(
                    SmsThreadSummary(
                        threadId = syntheticTid,
                        address = cached.recipient,
                        contactName = lookupContactNameByNumber(cached.recipient),
                        snippet = cached.body,
                        lastTimestampMs = cached.timestampMs,
                        unreadCount = 0,
                        recentMessages = listOf(syntheticEntry)
                    )
                )
            }
        }
        return result.sortedByDescending { it.lastTimestampMs }
    }

    private fun resolveSinceTimestamp(scope: DataSyncScope): Long = when (scope) {
        DataSyncScope.CONTACTS -> _state.value.lastContactsSyncMs
        DataSyncScope.CALL_HISTORY -> _state.value.lastCallHistorySyncMs
        DataSyncScope.SMS_THREADS, DataSyncScope.GET_THREAD_MESSAGES -> _state.value.lastSmsSyncMs
        DataSyncScope.ALL -> minOf(
            _state.value.lastContactsSyncMs,
            _state.value.lastCallHistorySyncMs,
            _state.value.lastSmsSyncMs
        )
    }

    private fun persistCurrentPeerSnapshot() {
        val cur = _state.value
        val pid = cur.activePeerId.trim()
        if (pid.isEmpty()) return
        perPeerSnapshots[pid] = PeerPersonalDataSnapshot(
            contacts = cur.contacts.take(150),
            callHistory = cur.callHistory.take(100),
            smsThreads = cur.smsThreads.take(60),
            hasMoreContacts = cur.hasMoreContacts,
            hasMoreCallHistory = cur.hasMoreCallHistory,
            hasMoreSmsThreads = cur.hasMoreSmsThreads,
            activeThreadId = cur.activeThreadId,
            lastContactsSyncMs = cur.lastContactsSyncMs,
            lastCallHistorySyncMs = cur.lastCallHistorySyncMs,
            lastSmsSyncMs = cur.lastSmsSyncMs
        )
        val encoded = runCatching {
            PacketCodec.json.encodeToString(perPeerSnapshots.toMap())
        }.getOrDefault("{}")
        cachePrefs.edit().putString(KEY_PER_PEER_SNAPSHOTS, encoded).apply()
    }

    private fun loadPerPeerSnapshotsFromDisk() {
        val raw = cachePrefs.getString(KEY_PER_PEER_SNAPSHOTS, "{}").orEmpty()
        val parsed = runCatching {
            PacketCodec.json.decodeFromString<Map<String, PeerPersonalDataSnapshot>>(raw)
        }.getOrDefault(emptyMap())
        perPeerSnapshots.clear()
        perPeerSnapshots.putAll(parsed)
    }

    private fun persistSentSmsCacheToDiskLocked() {
        val encoded = runCatching {
            PacketCodec.json.encodeToString(sentViaSyncBridgeCache.toList())
        }.getOrDefault("[]")
        cachePrefs.edit().putString(KEY_SENT_SMS_CACHE, encoded).apply()
    }

    private fun loadSentSmsCacheFromDisk() {
        val raw = cachePrefs.getString(KEY_SENT_SMS_CACHE, "[]").orEmpty()
        val parsed = runCatching {
            PacketCodec.json.decodeFromString<List<SentSmsCacheEntry>>(raw)
        }.getOrDefault(emptyList())
        synchronized(sentViaSyncBridgeCache) {
            sentViaSyncBridgeCache.clear()
            sentViaSyncBridgeCache.addAll(parsed.take(MAX_SENT_CACHE_SIZE))
        }
    }

    // =========================================================================
    // High-Priority OTP Notification with One-Tap "Copy OTP" Action
    // =========================================================================

    @SuppressLint("MissingPermission")
    fun postHighPriorityOtpNotification(otp: OtpMessagePayload) {
        ensureOtpNotificationChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !hasPermission(Manifest.permission.POST_NOTIFICATIONS)
        ) {
            return
        }

        val notifId = OTP_NOTIFICATION_ID + (otp.code.hashCode() and 0xFF)
        val copyIntent = Intent(context, OtpActionReceiver::class.java).apply {
            action = OtpActionReceiver.ACTION_COPY_OTP
            putExtra(OtpActionReceiver.EXTRA_OTP_CODE, otp.code)
            putExtra(OtpActionReceiver.EXTRA_NOTIFICATION_ID, notifId)
        }
        val copyPendingIntent = PendingIntent.getBroadcast(
            context,
            notifId,
            copyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            notifId + 1000,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val localOnlyExtras = android.os.Bundle().apply {
            putBoolean("syncbridge_mirrored_local_only", true)
        }
        val notification = NotificationCompat.Builder(context, OTP_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle("OTP ${otp.code} • ${otp.sender}")
            .setContentText(otp.rawMessage)
            .setStyle(NotificationCompat.BigTextStyle().bigText(otp.rawMessage))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setLocalOnly(true)
            .addExtras(localOnlyExtras)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .addAction(
                android.R.drawable.ic_menu_save,
                "Copy OTP (${otp.code})",
                copyPendingIntent
            )
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notifId, notification)
        }
    }

    private fun ensureOtpNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                OTP_CHANNEL_ID,
                "Live OTP & SMS Bridge",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "High-priority one-time passcode alerts synced from SIM Host"
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun registerSmsReceiver() {
        if (smsReceiverRegistered) return
        val filter = IntentFilter(Telephony.Sms.Intents.SMS_RECEIVED_ACTION).apply {
            priority = IntentFilter.SYSTEM_HIGH_PRIORITY
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(smsReceivedReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(smsReceivedReceiver, filter)
            }
            smsReceiverRegistered = true
        }
    }

    private fun unregisterSmsReceiver() {
        if (!smsReceiverRegistered) return
        runCatching { context.unregisterReceiver(smsReceivedReceiver) }
        smsReceiverRegistered = false
    }

    private fun lookupContactNameByNumber(phoneNumber: String): String? {
        if (phoneNumber.isBlank() || !hasPermission(Manifest.permission.READ_CONTACTS)) return null
        val uri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(phoneNumber)
        )
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        }.getOrNull()
    }

    private fun loadCompactThumbnailBase64(photoUriString: String): String? {
        return runCatching {
            val uri = Uri.parse(photoUriString)
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val bmp = BitmapFactory.decodeStream(stream) ?: return null
                val scaled = Bitmap.createScaledBitmap(bmp, 48, 48, true)
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
                Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            }
        }.getOrNull()
    }

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    private class MutableThreadAccumulator(
        val threadId: Long,
        val address: String,
        val snippet: String,
        val lastTimestampMs: Long,
        var unreadCount: Int = 0,
        val messages: MutableList<SmsMessageEntry> = ArrayList()
    )

    companion object {
        const val OTP_CHANNEL_ID = "syncbridge_otp_high_channel"
        const val OTP_NOTIFICATION_ID = 7100
        private const val PREFS_PERSONAL_DATA_CACHE = "syncbridge_personal_data_cache"
        private const val KEY_SENT_SMS_CACHE = "sent_via_syncbridge_cache"
        private const val KEY_PER_PEER_SNAPSHOTS = "per_peer_snapshots"

        const val DEFAULT_PAGE_SIZE = 30
        const val BT_COMPACT_PAGE_SIZE = 20
        const val MAX_SENT_CACHE_SIZE = 60
        const val MAX_THUMBNAIL_CONTACTS = 30
        const val MAX_MESSAGES_PER_THREAD = 30
        const val MAX_MESSAGES_PER_THREAD_DRILLDOWN = 200
        const val MAX_SMS_ROWS_SCAN = 600

        val OTP_CODE_REGEX = Regex("""(?:\b\d{4,8}\b)""")

        private val OTP_CONTEXT_KEYWORDS = listOf(
            "otp", "code", "verification", "verify", "passcode", "pin",
            "login", "bank", "auth", "one-time", "one time", "security", "transaction"
        )

        fun extractOtpCode(smsBody: String): String? {
            if (smsBody.isBlank()) return null
            val matches = OTP_CODE_REGEX.findAll(smsBody).map { it.value }.toList()
            if (matches.isEmpty()) return null

            val lower = smsBody.lowercase()
            val hasOtpContext = OTP_CONTEXT_KEYWORDS.any { lower.contains(it) }
            if (!hasOtpContext) return null
            return matches.firstOrNull { it.length in 4..8 && !it.startsWith("202") }
        }

        fun normalizePhone(raw: String): String =
            raw.filter { it.isDigit() || it == '+' }
    }
}
