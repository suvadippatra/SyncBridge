package com.omni.syncbridge.mesh

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Build
import android.util.Log
import com.google.crypto.tink.subtle.X25519
import com.omni.syncbridge.security.LinkRole
import com.omni.syncbridge.security.LinkSeal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

data class BleL2capStatus(
    val isSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
    val isListening: Boolean = false,
    val listeningPsm: Int = 0,
    val activePeerCount: Int = 0,
    val statusNote: String = "Idle"
)

/**
 * Pairless BLE Insecure L2CAP Connection-Oriented Channel (CoC) transport (Android 10+ / API 29+).
 * Performs a per-session ephemeral 16-byte salt exchange and wraps every length-prefixed binary
 * frame inside directional [LinkSeal] (AES-256-GCM + distinct directional keys/nonces + anti-replay)
 * so confidentiality and integrity never rely on Bluetooth OS pairing.
 */
@SuppressLint("MissingPermission")
class BleL2capMeshTransport(
    private val context: Context,
    private val scope: CoroutineScope,
    private val linkKeyProvider: () -> ByteArray,
    private val onSealedPayloadReceived: (peerMac: String, plaintext: ByteArray) -> Unit,
    private val onPeerConnected: (peerMac: String) -> Unit = {}
) {
    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val btAdapter: BluetoothAdapter? = btManager?.adapter

    private val _status = MutableStateFlow(BleL2capStatus())
    val status: StateFlow<BleL2capStatus> = _status.asStateFlow()

    private var serverSocket: BluetoothServerSocket? = null
    private var acceptJob: Job? = null
    private val sessions = ConcurrentHashMap<String, L2capPeerSession>()

    private data class L2capPeerSession(
        val mac: String,
        val socket: BluetoothSocket,
        val outStream: DataOutputStream,
        val seal: LinkSeal,
        var readJob: Job? = null
    ) {
        private val writeLock = Any()

        fun sendPlaintext(plaintext: ByteArray): Boolean = runCatching {
            val sealed = seal.seal(plaintext)
            synchronized(writeLock) {
                outStream.writeInt(sealed.size)
                outStream.write(sealed)
                outStream.flush()
            }
            true
        }.getOrDefault(false)

        fun close() {
            readJob?.cancel()
            runCatching { socket.close() }
        }
    }

    fun startServer(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            _status.update { it.copy(isSupported = false, statusNote = "Requires Android 10+") }
            return 0
        }
        val adapter = btAdapter
        if (adapter == null || !adapter.isEnabled) {
            _status.update { it.copy(isListening = false, statusNote = "Bluetooth OFF") }
            return 0
        }
        if (serverSocket != null && _status.value.isListening) {
            return _status.value.listeningPsm
        }

        return runCatching {
            val srv = adapter.listenUsingInsecureL2capChannel()
            val psm = srv.psm
            serverSocket = srv
            _status.update {
                it.copy(
                    isSupported = true,
                    isListening = true,
                    listeningPsm = psm,
                    statusNote = "L2CAP PSM $psm"
                )
            }
            acceptJob?.cancel()
            acceptJob = scope.launch(Dispatchers.IO) {
                while (isActive) {
                    val sock = runCatching { srv.accept() }.getOrNull() ?: break
                    attachSocket(sock, isInitiator = false)
                }
            }
            psm
        }.getOrElse { err ->
            Log.w(TAG, "L2CAP server start failed: ${err.message}")
            _status.update { it.copy(isListening = false, statusNote = "L2CAP unavailable") }
            0
        }
    }

    fun connectToPeerPsm(macAddress: String, psm: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || psm <= 0) return false
        val adapter = btAdapter ?: return false
        val normalized = macAddress.uppercase()
        if (sessions.containsKey(normalized)) return true

        scope.launch(Dispatchers.IO) {
            runCatching {
                val device = adapter.getRemoteDevice(normalized)
                val sock = device.createInsecureL2capChannel(psm)
                sock.connect()
                attachSocket(sock, isInitiator = true)
            }.onFailure { err ->
                Log.w(TAG, "L2CAP connect failed to $normalized:$psm: ${err.message}")
            }
        }
        return true
    }

    fun sendPlaintextToPeer(peerMac: String, plaintext: ByteArray): Boolean {
        val session = sessions[peerMac.uppercase()] ?: return false
        return session.sendPlaintext(plaintext)
    }

    fun broadcastPlaintext(plaintext: ByteArray): Int {
        var count = 0
        sessions.values.forEach { session ->
            if (session.sendPlaintext(plaintext)) count++
        }
        return count
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        sessions.values.forEach { it.close() }
        sessions.clear()
        _status.update {
            it.copy(
                isListening = false,
                listeningPsm = 0,
                activePeerCount = 0,
                statusNote = "Stopped"
            )
        }
    }

    private fun attachSocket(socket: BluetoothSocket, isInitiator: Boolean) {
        val mac = socket.remoteDevice?.address?.uppercase() ?: "L2CAP-${System.nanoTime()}"
        scope.launch(Dispatchers.IO) {
            var session: L2capPeerSession? = null
            try {
                val out = DataOutputStream(socket.outputStream)
                val input = DataInputStream(socket.inputStream)

                // Ephemeral per-session 16-byte salt + 32-byte X25519 DH key exchange so pairless
                // devices establish matching forward-secret LinkSeal keys without pre-shared secrets.
                val localSalt = ByteArray(SESSION_SALT_BYTES).also { SecureRandom().nextBytes(it) }
                val localEphPriv = X25519.generatePrivateKey()
                val localEphPub = X25519.publicFromPrivate(localEphPriv)
                val remoteSalt = ByteArray(SESSION_SALT_BYTES)
                val remoteEphPub = ByteArray(X25519_PUB_BYTES)
                if (isInitiator) {
                    out.write(localSalt)
                    out.write(localEphPub)
                    out.flush()
                    input.readFully(remoteSalt)
                    input.readFully(remoteEphPub)
                } else {
                    input.readFully(remoteSalt)
                    input.readFully(remoteEphPub)
                    out.write(localSalt)
                    out.write(localEphPub)
                    out.flush()
                }
                val combinedSalt = ByteArray(SESSION_SALT_BYTES * 2)
                if (isInitiator) {
                    System.arraycopy(localSalt, 0, combinedSalt, 0, SESSION_SALT_BYTES)
                    System.arraycopy(remoteSalt, 0, combinedSalt, SESSION_SALT_BYTES, SESSION_SALT_BYTES)
                } else {
                    System.arraycopy(remoteSalt, 0, combinedSalt, 0, SESSION_SALT_BYTES)
                    System.arraycopy(localSalt, 0, combinedSalt, SESSION_SALT_BYTES, SESSION_SALT_BYTES)
                }

                val sharedDhSecret = X25519.computeSharedSecret(localEphPriv, remoteEphPub)
                val seal = LinkSeal(
                    masterKey = sharedDhSecret,
                    role = if (isInitiator) LinkRole.INITIATOR else LinkRole.RESPONDER,
                    sessionSalt = combinedSalt
                )
                val created = L2capPeerSession(mac, socket, out, seal)
                created.readJob = coroutineContext[Job]
                session = created
                sessions.put(mac, created)?.close()
                _status.update { it.copy(activePeerCount = sessions.size) }
                onPeerConnected(mac)

                while (isActive) {
                    val len = input.readInt()
                    if (len <= 0 || len > MAX_FRAME_BYTES) break
                    val frame = ByteArray(len)
                    input.readFully(frame)
                    val plaintext = seal.open(frame)
                    if (plaintext != null) {
                        onSealedPayloadReceived(mac, plaintext)
                    }
                }
            } catch (_: Throwable) {
                // Socket closed or handshake failed
            } finally {
                val active = session
                if (active != null && sessions[mac] === active) {
                    sessions.remove(mac)
                    _status.update { it.copy(activePeerCount = sessions.size) }
                }
                active?.close() ?: runCatching { socket.close() }
            }
        }
    }

    companion object {
        private const val TAG = "BleL2capMesh"
        private const val SESSION_SALT_BYTES = 16
        private const val X25519_PUB_BYTES = 32
        private const val MAX_FRAME_BYTES = 256 * 1024
    }
}
