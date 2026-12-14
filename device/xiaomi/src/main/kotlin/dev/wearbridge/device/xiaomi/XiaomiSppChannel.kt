package dev.wearbridge.device.xiaomi

import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.Direction
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.ProtocolLogSink
import dev.wearbridge.core.model.Sensitivity
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import dev.wearbridge.core.protocol.bytes.toHex
import dev.wearbridge.core.protocol.engine.OperationTimeoutException
import dev.wearbridge.core.protocol.transport.BluetoothUuids
import dev.wearbridge.core.protocol.transport.LinkState
import dev.wearbridge.core.protocol.transport.StreamLink
import dev.wearbridge.device.xiaomi.crypto.AesCcm
import dev.wearbridge.device.xiaomi.crypto.XiaomiCrypto
import dev.wearbridge.device.xiaomi.crypto.XiaomiSessionKeys
import dev.wearbridge.device.xiaomi.proto.CommandType
import dev.wearbridge.device.xiaomi.proto.XiaomiCommand
import dev.wearbridge.device.xiaomi.spp.SppV1
import dev.wearbridge.device.xiaomi.spp.SppV2
import dev.wearbridge.device.xiaomi.spp.StreamDeframer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Xiaomi framing over Bluetooth Classic RFCOMM (SPP), versions 1 and 2.
 *
 * Connection sequence (Gadgetbridge XiaomiSppSupport, snapshot a0948ee):
 *  1. open RFCOMM to the SPP UUID 0x1101;
 *  2. send a v1 "version" read request; wait up to 5 s for the reply (timeout => v1);
 *  3. if the first version byte is >= 2 switch to v2 and send a session-config start request,
 *     waiting for the device's session-config reply;
 *  4. the caller then runs the auth handshake ([send] with auth commands) and calls [enableEncryption].
 */
class XiaomiSppChannel(
    private val link: StreamLink,
    private val scope: CoroutineScope,
    private val log: ProtocolLogSink,
    private val clock: () -> Long,
    private val verifyMac: Boolean = true,
    private val versionTimeoutMs: Long = 5_000,
    private val sessionTimeoutMs: Long = 5_000,
) : XiaomiChannel {
    private val _inbound = MutableSharedFlow<XiaomiInbound>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.SUSPEND)
    override val inbound: SharedFlow<XiaomiInbound> = _inbound

    /** State of the underlying RFCOMM link, used by the device to detect a dropped connection. */
    override val linkState: StateFlow<LinkState> get() = link.state

    /** SPP always uses the encrypted handshake (GB XiaomiSppSupport.java:291-293). */
    override val authMode: XiaomiAuthMode get() = XiaomiAuthMode.ENCRYPTED

    /** Negotiated SPP protocol version (1 or 2); valid after [open]. */
    var version: Int = 1
        private set

    private val writeMutex = Mutex()
    private var reader: Job? = null
    private val v1Deframer = StreamDeframer(SppV1::parse, SppV1.PREAMBLE[0])
    private val v2Deframer = StreamDeframer(SppV2::parse, SppV2.PREAMBLE[0])
    private val versionReply = CompletableDeferred<ByteArray>()
    private val sessionReply = CompletableDeferred<SppV2.SessionConfig>()

    private var keys: XiaomiSessionKeys? = null
    private var encryptCcm: AesCcm? = null
    private var decryptCcm: AesCcm? = null

    @Volatile
    private var encryptionActive = false

    @Volatile
    private var closed = false
    private var v1FrameSerial = 0
    private var v1EncryptionCounter = 0
    private var v2Sequence = 0

    override suspend fun open() {
        link.connect(BluetoothUuids.SPP)
        reader = scope.launch(start = CoroutineStart.UNDISPATCHED) { readLoop() }

        write("version request", SppV1.versionRequest(), Sensitivity.PUBLIC)
        val versionPayload = try {
            withTimeout(versionTimeoutMs) { versionReply.await() }
        } catch (e: TimeoutCancellationException) {
            internal("SPP version request timed out; assuming protocol v1")
            ByteArray(0)
        }
        version = if (versionPayload.isNotEmpty() && (versionPayload[0].toInt() and 0xFF) >= 2) 2 else 1
        internal("SPP protocol v$version (version payload ${versionPayload.toHex()})")

        if (version == 2) {
            write("session config", SppV2.encode(SppV2.Packet(SppV2.TYPE_SESSION_CONFIG, 0, SppV2.SessionConfig.GADGETBRIDGE_START_REQUEST)), Sensitivity.PUBLIC)
            try {
                withTimeout(sessionTimeoutMs) { sessionReply.await() }
            } catch (e: TimeoutCancellationException) {
                throw OperationTimeoutException("SPPv2 session config", sessionTimeoutMs)
            }
        }
    }

    /** Installs keys derived during the handshake (used for the auth step-3 payload and beyond). */
    override fun setSessionKeys(sessionKeys: XiaomiSessionKeys) {
        keys = sessionKeys
        encryptCcm = AesCcm(sessionKeys.encryptionKey, XiaomiCrypto.CCM_TAG_LENGTH)
        decryptCcm = AesCcm(sessionKeys.decryptionKey, XiaomiCrypto.CCM_TAG_LENGTH)
    }

    /** Called once the device confirmed authentication: from now on commands are encrypted. */
    fun enableEncryption() {
        check(keys != null) { "Session keys not set" }
        encryptionActive = true
    }

    override suspend fun onAuthenticated() = enableEncryption()

    /** CCM-encrypts with the phone's encryption key, as used for the AuthDeviceInfo in step 3. */
    override fun encryptCcm(plaintext: ByteArray, counter: Int): ByteArray =
        requireNotNull(encryptCcm) { "Session keys not set" }.encrypt(XiaomiCrypto.ccmNonce(keys!!.encryptionNonce, counter), plaintext)

    override suspend fun send(command: XiaomiCommand, description: String) {
        val isAuth = command.type == CommandType.AUTH
        val plain = command.encode()
        val sensitivity = if (isAuth) Sensitivity.SECRET else Sensitivity.PERSONAL
        // Both framings carry the length in a u16 (v1: payload + 3; v2: payload). A larger command
        // cannot be framed; masking the length would desynchronise the watch's deframer.
        val limit = if (version == 1) MAX_V1_COMMAND_BYTES else MAX_V2_COMMAND_BYTES
        if (plain.size > limit) {
            throw DeviceException(ConnectionError.ProtocolError("Command too large for one SPP frame (${plain.size} > $limit bytes)"))
        }
        writeMutex.withLock {
            // close() destroys the keys under this lock, so they cannot vanish mid-encryption.
            if (closed) throw DeviceException(ConnectionError.GattError(-1, "not connected"))
            val frame = when (version) {
                1 -> {
                    if (isAuth) {
                        SppV1.encode(SppV1.Packet(SppV1.CHANNEL_PROTO_TX, opCode = SppV1.OPCODE_SEND, frameSerial = v1FrameSerial++,
                            dataType = SppV1.DATA_TYPE_AUTH, payload = plain))
                    } else {
                        check(encryptionActive) { "Not authenticated" }
                        val counter = ++v1EncryptionCounter
                        val ct = encryptCcm(plain, counter)
                        val payload = byteArrayOf((counter and 0xFF).toByte(), ((counter ushr 8) and 0xFF).toByte()) + ct
                        SppV1.encode(SppV1.Packet(SppV1.CHANNEL_PROTO_TX, opCode = SppV1.OPCODE_SEND, frameSerial = v1FrameSerial++,
                            dataType = SppV1.DATA_TYPE_ENCRYPTED, payload = payload))
                    }
                }
                else -> {
                    val data = if (isAuth) {
                        SppV2.DataPayload(SppV2.CHANNEL_PROTOBUF, SppV2.OPCODE_PLAINTEXT, plain)
                    } else {
                        check(encryptionActive) { "Not authenticated" }
                        SppV2.DataPayload(SppV2.CHANNEL_PROTOBUF, SppV2.OPCODE_ENCRYPTED, XiaomiCrypto.aesCtrKeyAsIv(keys!!.encryptionKey, plain))
                    }
                    SppV2.encode(SppV2.Packet(SppV2.TYPE_DATA, v2Sequence++ and 0xFF, data.encode()))
                }
            }
            writeLocked("$description (${command.type},${command.subtype})", frame, sensitivity)
        }
    }

    /** Safe to call from a cancelled coroutine: the cleanup itself is not cancellable. */
    override suspend fun close(): Unit = withContext(NonCancellable) {
        closed = true
        reader?.cancel()
        // Closing the link first unblocks a write in progress, which releases [writeMutex].
        runCatching { link.close() }
        writeMutex.withLock {
            encryptionActive = false
            keys?.destroy()
            keys = null
        }
    }

    // ---------------------------------------------------------------------------------------------

    /**
     * The reader must never die from bad input: an exception escaping it would reach the thread's
     * uncaught-exception handler and kill the app (audit H1). Each packet is handled in isolation;
     * if the link's stream itself fails, the link is closed so the device sees a link loss.
     */
    private suspend fun readLoop() {
        try {
            link.incoming.collect { onBytes(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            internal("SPP reader stopped (${e.javaClass.simpleName})", error = true)
            runCatching { link.close() }
        }
    }

    private suspend fun onBytes(bytes: ByteArray) {
        // The device only speaks v2 after our session-config request, which is sent after the v1
        // version reply has switched [version], so a single deframer is active at any time.
        if (version == 2) {
            v2Deframer.feed(bytes).forEach { p -> guarded("v2 packet type ${p.type}") { handleV2(p) } }
        } else {
            v1Deframer.feed(bytes).forEach { p -> guarded("v1 packet channel ${p.channel}") { handleV1(p) } }
        }
    }

    private suspend inline fun guarded(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            internal("Dropped malformed $what (${e.javaClass.simpleName})", error = true)
        }
    }

    private suspend fun handleV1(p: SppV1.Packet) {
        when (p.channel) {
            SppV1.CHANNEL_VERSION -> {
                rx("version", p.payload, Sensitivity.PUBLIC)
                // Switch framing *before* completing, so no v2 byte can be parsed as v1.
                if (p.payload.isNotEmpty() && (p.payload[0].toInt() and 0xFF) >= 2) version = 2
                versionReply.complete(p.payload)
            }
            SppV1.CHANNEL_PROTO_RX, SppV1.CHANNEL_PROTO_TX -> {
                val plain = if (p.dataType == SppV1.DATA_TYPE_ENCRYPTED && encryptionActive) {
                    decryptCcmV1(p.payload) ?: return
                } else {
                    p.payload
                }
                emitCommand(plain)
            }
            SppV1.CHANNEL_FITNESS -> {
                // GB decrypts every channel the same way when the packet says ENCRYPTED and the
                // session is authenticated (XiaomiSppPacketV1.java:152-173, XiaomiSppProtocolV1.java:104).
                val plain = if (p.dataType == SppV1.DATA_TYPE_ENCRYPTED && encryptionActive) {
                    decryptCcmV1(p.payload) ?: return
                } else {
                    p.payload
                }
                emitActivity(plain)
            }
            else -> internal("Ignoring v1 packet on channel ${p.channel}")
        }
    }

    private suspend fun handleV2(p: SppV2.Packet) {
        when (p.type) {
            SppV2.TYPE_ACK -> Unit
            SppV2.TYPE_SESSION_CONFIG -> {
                val cfg = SppV2.SessionConfig.decode(p.payload)
                rx("session config op=${cfg?.opCode}", p.payload, Sensitivity.PUBLIC)
                if (cfg != null) sessionReply.complete(cfg)
            }
            SppV2.TYPE_DATA -> {
                // Gadgetbridge handles the packet first, catching any error, and then acknowledges it
                // with its sequence number (XiaomiSppProtocolV2.java:106-114). Packets with a bad
                // checksum never get here (the deframer drops them), so they are not acknowledged.
                guarded("v2 data packet ${p.sequence}") { handleV2Data(p) }
                try {
                    writeMutex.withLock { writeLocked("ack ${p.sequence}", SppV2.encode(SppV2.Packet(SppV2.TYPE_ACK, p.sequence, ByteArray(0))), Sensitivity.PUBLIC) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The link can drop while packets are still being read; a failed ACK must not kill
                    // the reader (an uncaught exception there would crash the app).
                    internal("Could not acknowledge v2 packet ${p.sequence}: ${e.javaClass.simpleName}", error = true)
                }
            }
            else -> internal("Ignoring v2 packet type ${p.type}")
        }
    }

    private suspend fun handleV2Data(p: SppV2.Packet) {
        val data = SppV2.DataPayload.decode(p.payload) ?: run { internal("v2 data packet ${p.sequence} too short", error = true); return }
        val plain = if (data.opCode == SppV2.OPCODE_ENCRYPTED) {
            val k = keys ?: run { internal("Encrypted v2 packet before key exchange; dropped", error = true); return }
            XiaomiCrypto.aesCtrKeyAsIv(k.decryptionKey, data.data)
        } else {
            data.data
        }
        when (data.channel) {
            SppV2.CHANNEL_PROTOBUF -> emitCommand(plain)
            SppV2.CHANNEL_ACTIVITY -> emitActivity(plain)
            else -> internal("Ignoring v2 data on channel ${data.channel}")
        }
    }

    private fun decryptCcmV1(payload: ByteArray): ByteArray? {
        val k = keys ?: return null
        return try {
            decryptCcm!!.decrypt(XiaomiCrypto.ccmNonce(k.decryptionNonce, 0), payload, verifyTag = verifyMac)
        } catch (e: Exception) {
            internal("Failed to decrypt v1 packet (${e.javaClass.simpleName})", error = true)
            null
        }
    }

    /** Activity file parts are health data: logged by size only, never with their bytes. */
    private suspend fun emitActivity(plain: ByteArray) {
        log.log(ProtocolEvent(clock(), link.address, Direction.RX, "spp v$version", "activity part", plain.size, Sensitivity.PERSONAL))
        _inbound.emit(XiaomiInbound.Activity(plain))
    }

    private suspend fun emitCommand(plain: ByteArray) {
        val cmd = try {
            XiaomiCommand.decode(plain)
        } catch (e: ProtocolFormatException) {
            internal("Undecodable command (${plain.size} bytes): ${e.message}", error = true)
            return
        } catch (e: Exception) {
            // Any other parser failure is also bad input from the watch, not a reason to crash.
            internal("Undecodable command (${plain.size} bytes): ${e.javaClass.simpleName}", error = true)
            return
        }
        log.log(ProtocolEvent(clock(), link.address, Direction.RX, "cmd ${cmd.type},${cmd.subtype}", cmd.toString(), plain.size,
            if (cmd.type == CommandType.AUTH) Sensitivity.SECRET else Sensitivity.PERSONAL, plain))
        _inbound.emit(XiaomiInbound.Command(cmd))
    }

    private suspend fun write(description: String, frame: ByteArray, sensitivity: Sensitivity) =
        writeMutex.withLock { writeLocked(description, frame, sensitivity) }

    private suspend fun writeLocked(description: String, frame: ByteArray, sensitivity: Sensitivity) {
        val start = clock()
        link.write(frame)
        log.log(ProtocolEvent(start, link.address, Direction.TX, "spp v$version", description, frame.size, sensitivity, frame,
            durationMs = clock() - start))
    }

    private fun rx(summary: String, payload: ByteArray, sensitivity: Sensitivity) =
        log.log(ProtocolEvent(clock(), link.address, Direction.RX, "spp v$version", summary, payload.size, sensitivity, payload))

    private fun internal(summary: String, error: Boolean = false) =
        log.log(ProtocolEvent(clock(), link.address, Direction.INTERNAL, "spp", summary, isError = error, sensitivity = Sensitivity.PUBLIC))

    companion object {
        /** v1 length field = payload + 3 in a u16; the encrypted payload adds a 2-byte counter and a 4-byte tag. */
        const val MAX_V1_COMMAND_BYTES = 0xFFFF - 3 - 2 - XiaomiCrypto.CCM_TAG_LENGTH

        /** v2 length field = data payload (channel + opcode + command) in a u16; AES-CTR adds nothing. */
        const val MAX_V2_COMMAND_BYTES = 0xFFFF - 2
    }
}
