package dev.wearbridge.testing.simulator

import dev.wearbridge.core.protocol.transport.BluetoothUuids
import dev.wearbridge.core.protocol.transport.LinkState
import dev.wearbridge.core.protocol.transport.StreamLink
import dev.wearbridge.device.xiaomi.crypto.AesCcm
import dev.wearbridge.device.xiaomi.crypto.XiaomiCrypto
import dev.wearbridge.device.xiaomi.proto.XiaomiCommand
import dev.wearbridge.device.xiaomi.spp.SppV1
import dev.wearbridge.device.xiaomi.spp.SppV2
import dev.wearbridge.device.xiaomi.spp.StreamDeframer
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random

/**
 * A software model of a Xiaomi protobuf-protocol wearable, seen from the phone as a [StreamLink]
 * (RFCOMM byte stream). It implements the *device side* of the handshake, SPP v1/v2 framing and a
 * subset of services ([SimulatedXiaomiWatchBase]), following the behaviour inferred from
 * Gadgetbridge's phone-side code.
 */
class SimulatedXiaomiWatch(
    override val address: String,
    authKey: ByteArray,
    val sppVersion: Int = 2,
    /** When false the watch never answers the version request (exercises the v1 fallback). */
    private val answersVersion: Boolean = true,
    random: Random = Random.Default,
) : SimulatedXiaomiWatchBase(authKey, random), StreamLink {
    /** SPP v1 only: send activity parts encrypted (data type 1) instead of plain. */
    var encryptActivityV1: Boolean = true

    // ---- StreamLink ----
    private val _state = MutableStateFlow(LinkState.DISCONNECTED)
    override val state: StateFlow<LinkState> = _state.asStateFlow()
    // Like a socket input stream: bytes are buffered until the (single) reader collects them.
    private var out = Channel<ByteArray>(Channel.UNLIMITED)
    override val incoming: Flow<ByteArray> get() = out.receiveAsFlow()

    private var phaseV2 = false
    private val v1 = StreamDeframer(SppV1::parse, SppV1.PREAMBLE[0])
    private val v2 = StreamDeframer(SppV2::parse, SppV2.PREAMBLE[0])
    private var v2Seq = 0

    override suspend fun connect(serviceUuid: java.util.UUID) {
        require(serviceUuid == BluetoothUuids.SPP) { "Simulator only exposes the SPP service" }
        resetSession()
        out = Channel(Channel.UNLIMITED)
        _state.value = LinkState.CONNECTED
    }

    override suspend fun close() {
        resetSession()
        out.close()
        _state.value = LinkState.DISCONNECTED
    }

    override fun dropConnection() {
        resetSession()
        out.close()
        _state.value = LinkState.DISCONNECTED
    }

    /** Robustness-test hook: the phone's read stream fails with an I/O error; the link state is unchanged. */
    fun failIncoming() {
        out.close(java.io.IOException("simulated read failure"))
    }

    override fun resetSession() {
        phaseV2 = false
        super.resetSession()
        v2Seq = 0
    }

    override suspend fun write(data: ByteArray) {
        check(_state.value == LinkState.CONNECTED) { "Simulated link not connected" }
        if (silent) return
        lock.withLock {
            if (phaseV2) v2.feed(data).forEach { onV2(it) } else v1.feed(data).forEach { onV1(it) }
        }
    }

    /** Robustness-test hook: writes [bytes] to the phone as they are, with no framing. */
    suspend fun sendRawBytes(bytes: ByteArray) = out.send(bytes)

    // ---- Framing ----
    private suspend fun onV1(p: SppV1.Packet) {
        when (p.channel) {
            SppV1.CHANNEL_VERSION -> {
                if (!answersVersion) return
                emit(SppV1.encode(SppV1.Packet(SppV1.CHANNEL_VERSION, opCode = SppV1.OPCODE_SEND, frameSerial = 0,
                    dataType = SppV1.DATA_TYPE_PLAIN, payload = byteArrayOf(sppVersion.toByte(), 0))))
                if (sppVersion >= 2) phaseV2 = true
            }
            SppV1.CHANNEL_PROTO_TX -> {
                val plain = when (p.dataType) {
                    SppV1.DATA_TYPE_ENCRYPTED -> {
                        val k = keys ?: return
                        val counter = (p.payload[0].toInt() and 0xFF) or ((p.payload[1].toInt() and 0xFF) shl 8)
                        AesCcm(k.encryptionKey, 4).decrypt(XiaomiCrypto.ccmNonce(k.encryptionNonce, counter), p.payload.copyOfRange(2, p.payload.size))
                    }
                    else -> p.payload
                }
                onCommand(XiaomiCommand.decode(plain))
            }
        }
    }

    private suspend fun onV2(p: SppV2.Packet) {
        when (p.type) {
            SppV2.TYPE_SESSION_CONFIG -> {
                val reply = SppV2.SessionConfig(SppV2.SESSION_START_RESPONSE, linkedMapOf(
                    SppV2.KEY_VERSION to byteArrayOf(1, 0, 0),
                    SppV2.KEY_MAX_PACKET_SIZE to byteArrayOf(0x00, 0x10),
                    SppV2.KEY_TX_WIN to byteArrayOf(0x08, 0x00),
                ))
                emit(SppV2.encode(SppV2.Packet(SppV2.TYPE_SESSION_CONFIG, v2Seq++ and 0xFF, reply.encode())))
            }
            SppV2.TYPE_DATA -> {
                emit(SppV2.encode(SppV2.Packet(SppV2.TYPE_ACK, p.sequence, ByteArray(0))))
                val d = SppV2.DataPayload.decode(p.payload) ?: return
                val plain = if (d.opCode == SppV2.OPCODE_ENCRYPTED) {
                    XiaomiCrypto.aesCtrKeyAsIv((keys ?: return).encryptionKey, d.data)
                } else {
                    d.data
                }
                if (d.channel == SppV2.CHANNEL_PROTOBUF) onCommand(XiaomiCommand.decode(plain))
            }
            SppV2.TYPE_ACK -> Unit
        }
    }

    override suspend fun emitCommandFrame(plain: ByteArray, isAuth: Boolean) = emit(frameFor(plain, isAuth))

    private fun frameFor(plain: ByteArray, isAuth: Boolean): ByteArray {
        return if (phaseV2) {
            val data = if (isAuth) {
                SppV2.DataPayload(SppV2.CHANNEL_PROTOBUF, SppV2.OPCODE_PLAINTEXT, plain)
            } else {
                SppV2.DataPayload(SppV2.CHANNEL_PROTOBUF, SppV2.OPCODE_ENCRYPTED, XiaomiCrypto.aesCtrKeyAsIv(keys!!.decryptionKey, plain))
            }
            SppV2.encode(SppV2.Packet(SppV2.TYPE_DATA, v2Seq++ and 0xFF, data.encode()))
        } else if (isAuth) {
            SppV1.encode(SppV1.Packet(SppV1.CHANNEL_PROTO_RX, opCode = SppV1.OPCODE_SEND, frameSerial = 0, dataType = SppV1.DATA_TYPE_AUTH, payload = plain))
        } else {
            val k = keys!!
            val ct = AesCcm(k.decryptionKey, 4).encrypt(XiaomiCrypto.ccmNonce(k.decryptionNonce, 0), plain)
            SppV1.encode(SppV1.Packet(SppV1.CHANNEL_PROTO_RX, opCode = SppV1.OPCODE_SEND, frameSerial = 0, dataType = SppV1.DATA_TYPE_ENCRYPTED, payload = ct))
        }
    }

    override suspend fun emitActivityPart(payload: ByteArray) {
        val k = keys!!
        val frame = if (phaseV2) {
            val data = SppV2.DataPayload(SppV2.CHANNEL_ACTIVITY, SppV2.OPCODE_ENCRYPTED, XiaomiCrypto.aesCtrKeyAsIv(k.decryptionKey, payload))
            SppV2.encode(SppV2.Packet(SppV2.TYPE_DATA, v2Seq++ and 0xFF, data.encode()))
        } else if (encryptActivityV1) {
            val ct = AesCcm(k.decryptionKey, 4).encrypt(XiaomiCrypto.ccmNonce(k.decryptionNonce, 0), payload)
            SppV1.encode(SppV1.Packet(SppV1.CHANNEL_FITNESS, opCode = SppV1.OPCODE_SEND, frameSerial = 0, dataType = SppV1.DATA_TYPE_ENCRYPTED, payload = ct))
        } else {
            SppV1.encode(SppV1.Packet(SppV1.CHANNEL_FITNESS, opCode = SppV1.OPCODE_SEND, frameSerial = 0, dataType = SppV1.DATA_TYPE_PLAIN, payload = payload))
        }
        emit(frame)
    }

    private suspend fun emit(bytes: ByteArray) {
        // Deliver in two pieces to exercise the phone-side reassembly.
        if (bytes.size > 4) {
            val cut = 1 + random.nextInt(bytes.size - 1)
            out.send(bytes.copyOfRange(0, cut)); out.send(bytes.copyOfRange(cut, bytes.size))
        } else {
            out.send(bytes)
        }
    }
}
