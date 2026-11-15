package com.omni.syncbridge.ui.viewmodel

import com.omni.syncbridge.CallActionType
import com.omni.syncbridge.CallLogRecord
import com.omni.syncbridge.ControlPacket
import com.omni.syncbridge.DataSyncScope
import com.omni.syncbridge.FileExplorerUiState
import com.omni.syncbridge.PeerCapabilityMatrix
import com.omni.syncbridge.PeerDeviceState
import com.omni.syncbridge.PersonalDataSyncManager
import com.omni.syncbridge.PersonalDataUiState
import com.omni.syncbridge.RemoteDirectoryListing
import com.omni.syncbridge.RemoteFileAndStreamServer
import com.omni.syncbridge.RemoteFileEntry
import com.omni.syncbridge.SavedPeerRecord
import com.omni.syncbridge.SmsMessageEntry
import com.omni.syncbridge.SmsThreadSummary
import com.omni.syncbridge.SyncedContactEntry
import com.omni.syncbridge.transport.TransportRouter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/**
 * Isolated UI State for a single connected or saved companion peer device.
 * Zero cross-talk between devices: notifications, contacts, SMS, files, and capabilities
 * are strictly partitioned by [peerId].
 */
data class PeerWorkspaceUiState(
    val peerId: String,
    val mirroredNotifications: List<ControlPacket.MirroredNotificationPacket> = emptyList(),
    val contacts: List<SyncedContactEntry> = emptyList(),
    val callLogs: List<CallLogRecord> = emptyList(),
    val smsThreads: List<SmsThreadSummary> = emptyList(),
    val activeThreadMessages: List<SmsMessageEntry> = emptyList(),
    val activeThreadId: Long? = null,
    val currentDirectoryPath: String = "",
    val parentDirectoryPath: String? = null,
    val directoryEntries: List<RemoteFileEntry> = emptyList(),
    val storageFreeBytes: Long = 0L,
    val storageTotalBytes: Long = 0L,
    val capabilityMatrix: PeerCapabilityMatrix = PeerCapabilityMatrix(),
    val personalData: PersonalDataUiState = PersonalDataUiState(activePeerId = peerId),
    val fileState: FileExplorerUiState = FileExplorerUiState(),
    val isLoading: Boolean = false,
    val statusNote: String = ""
)

/**
 * Controller managing isolated per-peer workspace states (<400 lines).
 * Eliminates cross-talk between connected devices A and B by explicitly scoping
 * every notification, contact, message, and file action to a [peerId].
 */
class PerPeerWorkspaceController(
    private val scope: CoroutineScope,
    private val routerProvider: () -> TransportRouter?,
    private val personalDataManagerProvider: () -> PersonalDataSyncManager?,
    private val fileServerProvider: () -> RemoteFileAndStreamServer?
) {
    private val _workspacesByPeerId = MutableStateFlow<Map<String, PeerWorkspaceUiState>>(emptyMap())
    val workspacesByPeerId: StateFlow<Map<String, PeerWorkspaceUiState>> = _workspacesByPeerId.asStateFlow()

    private val _selectedWorkspacePeerId = MutableStateFlow<String?>(null)
    val selectedWorkspacePeerId: StateFlow<String?> = _selectedWorkspacePeerId.asStateFlow()

    val activeWorkspace: StateFlow<PeerWorkspaceUiState?> = combine(
        _workspacesByPeerId,
        _selectedWorkspacePeerId
    ) { map, selectedId ->
        selectedId?.let { map[it] }
    }.stateIn(scope, SharingStarted.Eagerly, null)

    fun getWorkspace(peerId: String): PeerWorkspaceUiState {
        val cleanId = peerId.trim()
        return _workspacesByPeerId.value[cleanId] ?: PeerWorkspaceUiState(peerId = cleanId)
    }

    private fun updateWorkspace(peerId: String, transform: (PeerWorkspaceUiState) -> PeerWorkspaceUiState) {
        val cleanId = peerId.trim()
        if (cleanId.isEmpty()) return
        _workspacesByPeerId.update { map ->
            val current = map[cleanId] ?: PeerWorkspaceUiState(peerId = cleanId)
            map + (cleanId to transform(current))
        }
    }

    fun openDeviceWorkspace(peerId: String, peerDevice: PeerDeviceState? = null, savedPeer: SavedPeerRecord? = null) {
        val cleanId = peerId.trim()
        if (cleanId.isEmpty()) return
        _selectedWorkspacePeerId.value = cleanId

        updateWorkspace(cleanId) { current ->
            val initialCap = peerDevice?.capabilities
                ?: current.capabilityMatrix.copy(
                    hasSimCard = savedPeer?.hasSimCard ?: current.capabilityMatrix.hasSimCard
                )
            current.copy(
                capabilityMatrix = initialCap,
                statusNote = "Workspace loaded for $cleanId"
            )
        }

        // Initialize personal data sync manager for this peer
        personalDataManagerProvider()?.setActivePeerId(cleanId)

        // Request initial directory if peer host IP is available
        val peerIp = peerDevice?.ipAddress
        if (!peerIp.isNullOrBlank()) {
            fileServerProvider()?.let { server ->
                scope.launch {
                    val port = if (peerDevice.httpStreamPort > 0) peerDevice.httpStreamPort else RemoteFileAndStreamServer.HTTP_PORT
                    server.fetchRemoteDirectory(peerIp, port, "").onSuccess { listing ->
                        onDirectoryListingUpdated(cleanId, listing)
                    }
                }
            }
        }
    }

    fun closeDeviceWorkspace() {
        _selectedWorkspacePeerId.value = null
    }

    fun onNotificationReceived(notif: ControlPacket.MirroredNotificationPacket) {
        val peerId = notif.sourceDeviceId.trim()
        if (peerId.isBlank()) return // strictly filter out blank IDs to avoid leaks
        updateWorkspace(peerId) { ws ->
            val updated = listOf(notif) + ws.mirroredNotifications.filterNot { it.notifKey == notif.notifKey }
            ws.copy(mirroredNotifications = updated)
        }
    }

    fun onNotificationDismissed(peerId: String, notificationKey: String) {
        val cleanId = peerId.trim()
        updateWorkspace(cleanId) { ws ->
            ws.copy(mirroredNotifications = ws.mirroredNotifications.filterNot { it.notifKey == notificationKey })
        }
        routerProvider()?.sendPacket(
            ControlPacket.NotificationActionCommand(notifKey = notificationKey, dismiss = true),
            targetDeviceId = cleanId
        )
    }

    fun onClearAllNotifications(peerId: String) {
        val cleanId = peerId.trim()
        updateWorkspace(cleanId) { ws ->
            ws.copy(mirroredNotifications = emptyList())
        }
    }

    fun onPeerTelemetryUpdated(peer: PeerDeviceState, savedPeer: SavedPeerRecord?) {
        val peerId = peer.deviceId.trim()
        if (peerId.isEmpty()) return
        updateWorkspace(peerId) { ws ->
            val resolvedCaps = peer.capabilities.let {
                if (!it.hasSimCard && savedPeer?.hasSimCard == true) it.copy(hasSimCard = true) else it
            }
            ws.copy(capabilityMatrix = resolvedCaps)
        }
    }

    fun onPersonalDataUpdated(peerId: String, state: PersonalDataUiState) {
        val cleanId = peerId.trim()
        if (cleanId.isEmpty()) return
        updateWorkspace(cleanId) { ws ->
            ws.copy(
                contacts = state.contacts,
                callLogs = state.callHistory,
                smsThreads = state.smsThreads,
                activeThreadMessages = state.activeThreadMessages,
                activeThreadId = state.activeThreadId,
                personalData = state
            )
        }
    }

    fun onDirectoryListingUpdated(peerId: String, listing: RemoteDirectoryListing) {
        val cleanId = peerId.trim()
        if (cleanId.isEmpty()) return
        updateWorkspace(cleanId) { ws ->
            ws.copy(
                currentDirectoryPath = listing.currentPath,
                parentDirectoryPath = listing.parentPath,
                directoryEntries = listing.entries,
                storageFreeBytes = listing.freeSpaceBytes,
                storageTotalBytes = listing.totalSpaceBytes,
                fileState = ws.fileState.copy(
                    currentPath = listing.currentPath,
                    parentPath = listing.parentPath,
                    entries = listing.entries,
                    freeSpaceBytes = listing.freeSpaceBytes,
                    totalSpaceBytes = listing.totalSpaceBytes,
                    statusNote = "Loaded ${listing.entries.size} items"
                )
            )
        }
    }

    fun dialNumber(peerId: String, number: String) {
        val cleanId = peerId.trim()
        routerProvider()?.sendPacket(
            ControlPacket.CallActionCommand(cmd = CallActionType.DIAL, dialNumber = number.trim()),
            targetDeviceId = cleanId
        )
    }

    fun sendSms(peerId: String, address: String, body: String, threadId: Long? = null) {
        val cleanId = peerId.trim()
        routerProvider()?.sendPacket(
            ControlPacket.SendSmsCommand(
                recipient = address.trim(),
                body = body,
                threadId = threadId
            ),
            targetDeviceId = cleanId
        )
    }

    fun selectSmsThread(peerId: String, threadId: Long, recipientAddress: String? = null) {
        val cleanId = peerId.trim()
        updateWorkspace(cleanId) { ws -> ws.copy(activeThreadId = threadId) }
        val isHub = routerProvider()?.health?.value?.isHubRole ?: false
        personalDataManagerProvider()?.let { mgr ->
            mgr.setActivePeerId(cleanId)
            mgr.loadOrRequestThreadMessages(threadId, recipientAddress, isHubRole = isHub)
        }
    }

    fun openDirectory(peerId: String, peerHost: String?, peerPort: Int, path: String) {
        val cleanId = peerId.trim()
        if (peerHost.isNullOrBlank()) return
        updateWorkspace(cleanId) { it.copy(isLoading = true) }
        scope.launch {
            fileServerProvider()?.fetchRemoteDirectory(peerHost, peerPort, path)?.onSuccess { listing ->
                onDirectoryListingUpdated(cleanId, listing)
            }?.onFailure { err ->
                updateWorkspace(cleanId) { it.copy(isLoading = false, statusNote = err.message ?: "Browse failed") }
            }
        }
    }

    fun downloadEntry(peerHost: String?, peerPort: Int, entry: RemoteFileEntry, destination: File) {
        if (peerHost.isNullOrBlank()) return
        scope.launch {
            fileServerProvider()?.downloadFile(peerHost, peerPort, entry.path, destination)
        }
    }

    fun requestSync(peerId: String, scope: DataSyncScope) {
        val cleanId = peerId.trim()
        val isHub = routerProvider()?.health?.value?.isHubRole ?: false
        personalDataManagerProvider()?.let { mgr ->
            mgr.setActivePeerId(cleanId)
            when (scope) {
                DataSyncScope.CONTACTS -> mgr.syncOrRequestContacts(isHub)
                DataSyncScope.CALL_HISTORY -> mgr.syncOrRequestCallHistory(isHub)
                DataSyncScope.SMS_THREADS, DataSyncScope.GET_THREAD_MESSAGES -> mgr.syncOrRequestSmsThreads(isHub)
                DataSyncScope.ALL -> mgr.requestAllDataFromHost(DataSyncScope.ALL)
            }
        }
    }
}
