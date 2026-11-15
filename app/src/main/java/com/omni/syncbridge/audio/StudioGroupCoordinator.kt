package com.omni.syncbridge.audio

import com.omni.syncbridge.AudioEngineState
import com.omni.syncbridge.ControlPacket
import com.omni.syncbridge.MAX_CONNECTED_PEERS
import com.omni.syncbridge.MediaSyncAction
import com.omni.syncbridge.MultiSpeakerAudioEngine
import com.omni.syncbridge.StudioStreamType
import com.omni.syncbridge.TransportRouter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates Host Broadcast Group lifecycle (`createBroadcastGroup`, `StudioGroupInvitePacket`,
 * `StudioGroupJoinResponsePacket`), automatic peer disconnect pruning, and per-speaker mute
 * (`ControlPacket.StudioMemberMuteCommand`) across all 4 Studio broadcast modes.
 */
internal class StudioGroupCoordinator(
    private val localDeviceId: String,
    private val routerProvider: () -> TransportRouter?,
    private val getSyncedTimeMs: () -> Long,
    private val stateReader: () -> AudioEngineState,
    private val stateUpdater: (AudioEngineState.() -> AudioEngineState) -> Unit,
    private val onLocalMuteChanged: (isMuted: Boolean) -> Unit,
    private val onStartSecondaryReceiverRequested: () -> Unit,
    private val onPushLoadUrlToPeer: (peerId: String, proxyUrl: String) -> Unit,
    private val onAllPeersReady: (ControlPacket.MediaSyncCommand) -> Unit
) {
    private val groupSequence = AtomicInteger(0)

    val expectedReadyPeers = ConcurrentHashMap.newKeySet<String>()
    val readyPeers = ConcurrentHashMap.newKeySet<String>()
    val invitedGroupPeers = ConcurrentHashMap.newKeySet<String>()
    val joinedGroupMembers = ConcurrentHashMap.newKeySet<String>()
    val mutedGroupMembers = ConcurrentHashMap.newKeySet<String>()

    fun isLocalMuted(): Boolean =
        mutedGroupMembers.contains(localDeviceId) || mutedGroupMembers.contains("local")

    /**
     * Starts a fresh Host Broadcast Sharing Group with a brand-new `groupId` per session
     * and dispatches [ControlPacket.StudioGroupInvitePacket] to all connected secondary devices
     * so every connected device sees the group (either Open to all or Password-Protected).
     */
    fun createBroadcastGroup(
        streamType: StudioStreamType,
        mediaTitle: String? = stateReader().currentMediaTitle,
        targetPeerIds: Set<String>? = null,
        isPasswordProtected: Boolean = false,
        groupPassword: String = ""
    ): String {
        val router = routerProvider()
        val connectedPeers = router?.peers?.value.orEmpty()
            .map { it.deviceId }
            .filter { it.isNotBlank() && it != localDeviceId }
            .take(MAX_CONNECTED_PEERS)
            .toSet()

        val recipients = targetPeerIds
            ?.intersect(connectedPeers)
            ?.takeIf { it.isNotEmpty() }
            ?: connectedPeers

        val seq = groupSequence.incrementAndGet()
        val groupId = "grp-${System.currentTimeMillis()}-$seq"
        val cleanPassword = if (isPasswordProtected) groupPassword.trim() else ""
        val locked = isPasswordProtected && cleanPassword.isNotEmpty()

        invitedGroupPeers.clear()
        joinedGroupMembers.clear()
        mutedGroupMembers.clear()
        expectedReadyPeers.clear()
        readyPeers.clear()
        invitedGroupPeers.addAll(recipients)

        val invite = ControlPacket.StudioGroupInvitePacket(
            groupId = groupId,
            hostDeviceId = localDeviceId,
            hostName = router?.localDeviceName ?: "SyncBridge Host",
            streamType = streamType,
            mediaTitle = mediaTitle,
            isPasswordProtected = locked,
            groupPassword = cleanPassword
        )
        // Always broadcast the group invite to all connected secondary devices so the group
        // is shown on every secondary device in the network (with lock indicator if password-protected).
        val announceTargets = connectedPeers.ifEmpty { recipients }
        announceTargets.forEach { peerId ->
            router?.sendPacket(invite, targetDeviceId = peerId)
        }

        val isVideo = streamType == StudioStreamType.LOCAL_VIDEO
        stateUpdater {
            copy(
                activeGroupId = groupId,
                activeStreamType = streamType,
                isLocalVideoStream = isVideo,
                isGroupPasswordProtected = locked,
                groupPassword = cleanPassword,
                invitedGroupPeerIds = invitedGroupPeers.toSet(),
                joinedGroupMemberIds = emptySet(),
                mutedGroupMemberIds = emptySet(),
                expectedReadyPeerIds = emptySet(),
                readyPeerIds = emptySet(),
                statusMessage = if (announceTargets.isEmpty()) {
                    "Created ${if (locked) "Password" else "Open"} ${streamType.name} Group ($groupId)"
                } else {
                    "Broadcast ${if (locked) "Password-Protected" else "All-Devices"} Group to ${announceTargets.size} device(s)"
                }
            )
        }
        return groupId
    }

    fun leaveOrCloseBroadcastGroup() {
        invitedGroupPeers.clear()
        joinedGroupMembers.clear()
        mutedGroupMembers.clear()
        expectedReadyPeers.clear()
        readyPeers.clear()
        stateUpdater {
            copy(
                activeGroupId = null,
                isGroupPasswordProtected = false,
                groupPassword = "",
                invitedGroupPeerIds = emptySet(),
                joinedGroupMemberIds = emptySet(),
                mutedGroupMemberIds = emptySet(),
                expectedReadyPeerIds = emptySet(),
                readyPeerIds = emptySet(),
                incomingGroupInvite = null,
                statusMessage = "Broadcast group closed"
            )
        }
    }

    fun handleIncomingStudioGroupInvite(
        invite: ControlPacket.StudioGroupInvitePacket,
        engineEnabled: Boolean
    ) {
        if (!engineEnabled) return
        stateUpdater {
            copy(
                incomingGroupInvite = invite,
                statusMessage = "${invite.hostName} started ${
                    if (invite.isPasswordProtected) "a Password-Protected" else "an Open"
                } ${MultiSpeakerAudioEngine.formatStreamTypeLabel(invite.streamType)} Group"
            )
        }
    }

    fun respondToStudioGroupInvite(accept: Boolean, enteredPassword: String = ""): Boolean {
        val invite = stateReader().incomingGroupInvite ?: return false
        if (accept && invite.isPasswordProtected && invite.groupPassword.isNotBlank()) {
            if (enteredPassword.trim() != invite.groupPassword.trim()) {
                stateUpdater {
                    copy(statusMessage = "Incorrect group password — please try again")
                }
                return false
            }
        }
        val router = routerProvider()
        val response = ControlPacket.StudioGroupJoinResponsePacket(
            groupId = invite.groupId,
            peerDeviceId = localDeviceId,
            peerName = router?.localDeviceName ?: "SyncBridge Receiver",
            accepted = accept,
            enteredPassword = enteredPassword.trim()
        )
        router?.sendPacket(response, targetDeviceId = invite.hostDeviceId)

        if (accept) {
            val isVideo = invite.streamType == StudioStreamType.LOCAL_VIDEO
            stateUpdater {
                copy(
                    incomingGroupInvite = null,
                    activeGroupId = invite.groupId,
                    activeStreamType = invite.streamType,
                    isGroupPasswordProtected = invite.isPasswordProtected,
                    isLocalVideoStream = isVideo,
                    currentMediaTitle = invite.mediaTitle ?: currentMediaTitle,
                    statusMessage = "Joined ${invite.hostName}'s ${
                        MultiSpeakerAudioEngine.formatStreamTypeLabel(invite.streamType)
                    } Broadcast Group"
                )
            }
            if (invite.streamType == StudioStreamType.LIVE_MIC ||
                invite.streamType == StudioStreamType.SYSTEM_AUDIO
            ) {
                onStartSecondaryReceiverRequested()
            }
        } else {
            stateUpdater {
                copy(
                    incomingGroupInvite = null,
                    statusMessage = "Declined ${invite.hostName}'s Broadcast Group invite"
                )
            }
        }
        return true
    }

    fun handleIncomingStudioGroupJoinResponse(response: ControlPacket.StudioGroupJoinResponsePacket) {
        val peerId = response.peerDeviceId
        if (peerId.isBlank()) return
        val currentState = stateReader()
        val currentGroupId = currentState.activeGroupId
        if (currentGroupId != null && response.groupId != currentGroupId) {
            return
        }
        if (response.accepted) {
            if (currentState.isGroupPasswordProtected &&
                currentState.groupPassword.isNotBlank() &&
                response.enteredPassword.isNotBlank() &&
                response.enteredPassword.trim() != currentState.groupPassword.trim()
            ) {
                return
            }
            joinedGroupMembers.add(peerId)
            mutedGroupMembers.remove(peerId)
            stateUpdater {
                copy(
                    joinedGroupMemberIds = joinedGroupMembers.toSet(),
                    mutedGroupMemberIds = mutedGroupMembers.toSet(),
                    statusMessage = "${response.peerName} joined the Broadcast Group (${joinedGroupMembers.size} active)"
                )
            }
            val proxyUrl = currentState.currentProxyStreamUrl
            if (!proxyUrl.isNullOrBlank() &&
                (currentState.activeStreamType == StudioStreamType.LOCAL_AUDIO ||
                    currentState.activeStreamType == StudioStreamType.LOCAL_VIDEO)
            ) {
                expectedReadyPeers.add(peerId)
                onPushLoadUrlToPeer(peerId, proxyUrl)
            }
        } else {
            invitedGroupPeers.remove(peerId)
            joinedGroupMembers.remove(peerId)
            mutedGroupMembers.remove(peerId)
            stateUpdater {
                copy(
                    invitedGroupPeerIds = invitedGroupPeers.toSet(),
                    joinedGroupMemberIds = joinedGroupMembers.toSet(),
                    mutedGroupMemberIds = mutedGroupMembers.toSet(),
                    statusMessage = "${response.peerName} declined the Broadcast Group invite"
                )
            }
        }
    }

    /**
     * Automatically prunes any disconnected peer from group invitation, joined, ready, and mute sets.
     */
    fun onConnectedPeersUpdated(connectedPeerIds: Set<String>) {
        var changed = false
        changed = invitedGroupPeers.retainAll(connectedPeerIds) || changed
        changed = joinedGroupMembers.retainAll(connectedPeerIds) || changed
        changed = expectedReadyPeers.retainAll(connectedPeerIds) || changed
        changed = readyPeers.retainAll(connectedPeerIds) || changed
        val staleMutes = mutedGroupMembers.filter { id ->
            id != localDeviceId && id != "local" && !connectedPeerIds.contains(id)
        }
        if (staleMutes.isNotEmpty()) {
            mutedGroupMembers.removeAll(staleMutes.toSet())
            changed = true
        }
        if (changed) {
            stateUpdater {
                copy(
                    invitedGroupPeerIds = invitedGroupPeers.toSet(),
                    joinedGroupMemberIds = joinedGroupMembers.toSet(),
                    mutedGroupMemberIds = mutedGroupMembers.toSet(),
                    expectedReadyPeerIds = expectedReadyPeers.toSet(),
                    readyPeerIds = readyPeers.toSet()
                )
            }
        }
    }

    /**
     * Per-speaker mute toggle across all 4 Studio modes (`LOCAL_AUDIO`, `LOCAL_VIDEO`,
     * `LIVE_MIC`, `SYSTEM_AUDIO`). Sends [ControlPacket.StudioMemberMuteCommand] directly
     * to remote Receivers so their local `AudioTrack` / `ExoPlayer` volume drops to `0f`
     * without interrupting UDP multicast streaming or losing clock sync.
     */
    fun setGroupMemberMuted(peerId: String, isMuted: Boolean) {
        val resolvedId = if (peerId == "local") localDeviceId else peerId
        if (isMuted) {
            mutedGroupMembers.add(resolvedId)
        } else {
            mutedGroupMembers.remove(resolvedId)
            if (resolvedId == localDeviceId) {
                mutedGroupMembers.remove("local")
            }
        }
        stateUpdater {
            copy(
                mutedGroupMemberIds = mutedGroupMembers.toSet(),
                statusMessage = if (isMuted) "Speaker muted for $resolvedId" else "Speaker enabled for $resolvedId"
            )
        }

        if (resolvedId == localDeviceId) {
            onLocalMuteChanged(isMuted)
        } else {
            val router = routerProvider() ?: return
            val muteCmd = ControlPacket.StudioMemberMuteCommand(
                peerId = resolvedId,
                isMuted = isMuted
            )
            router.sendPacket(muteCmd, targetDeviceId = resolvedId)
        }
    }

    /**
     * Invoked on a Receiver when [ControlPacket.StudioMemberMuteCommand] arrives from Host.
     * Immediately sets local `AudioTrack` / `ExoPlayer` volume to `0f` (muted) or `1f` (unmuted)
     * without stopping playback or losing NTP/ExoPlayer clock sync.
     */
    fun handleIncomingMemberMuteCommand(command: ControlPacket.StudioMemberMuteCommand) {
        if (command.peerId.isNotBlank() &&
            command.peerId != localDeviceId &&
            command.peerId != "local"
        ) {
            return
        }
        if (command.isMuted) {
            mutedGroupMembers.add(localDeviceId)
        } else {
            mutedGroupMembers.remove(localDeviceId)
            mutedGroupMembers.remove("local")
        }
        onLocalMuteChanged(command.isMuted)
        stateUpdater {
            copy(
                mutedGroupMemberIds = mutedGroupMembers.toSet(),
                statusMessage = if (command.isMuted) {
                    "Speaker muted by Broadcast Host (sync active)"
                } else {
                    "Speaker unmuted by Broadcast Host"
                }
            )
        }
    }

    fun resolveActiveBroadcastTargetIds(): Set<String> {
        val router = routerProvider()
        val connectedIds = router?.peers?.value.orEmpty()
            .map { it.deviceId }
            .filter { it.isNotBlank() && it != localDeviceId }
            .toSet()
        val baseTargets = if (joinedGroupMembers.isNotEmpty()) {
            joinedGroupMembers.intersect(connectedIds)
        } else {
            connectedIds
        }
        return baseTargets - mutedGroupMembers
    }

    fun resolveMediaSyncTargetIds(): Set<String> {
        val router = routerProvider()
        val connectedIds = router?.peers?.value.orEmpty()
            .map { it.deviceId }
            .filter { it.isNotBlank() && it != localDeviceId }
            .toSet()
        return if (joinedGroupMembers.isNotEmpty()) {
            joinedGroupMembers.intersect(connectedIds)
        } else {
            connectedIds
        }
    }

    fun onPeerReportedReady(command: ControlPacket.MediaSyncCommand) {
        val peerId = command.senderDeviceId.ifBlank { "peer-ready" }
        readyPeers.add(peerId)
        val expected = if (expectedReadyPeers.isNotEmpty()) {
            expectedReadyPeers.toSet()
        } else {
            resolveMediaSyncTargetIds().ifEmpty { setOf(peerId) }
        }

        val allReady = expected.all { readyPeers.contains(it) }
        stateUpdater {
            copy(
                readyPeerIds = readyPeers.toSet(),
                statusMessage = if (allReady) {
                    "All ${readyPeers.size} Secondary device(s) READY — starting synchronized playback!"
                } else {
                    "Secondary READY (${readyPeers.size}/${expected.size}): $peerId"
                }
            )
        }
        if (allReady) {
            onAllPeersReady(command)
        }
    }

    fun resetReadyPeers(targetPeerIds: Set<String>) {
        expectedReadyPeers.clear()
        expectedReadyPeers.addAll(targetPeerIds)
        readyPeers.clear()
    }
}
