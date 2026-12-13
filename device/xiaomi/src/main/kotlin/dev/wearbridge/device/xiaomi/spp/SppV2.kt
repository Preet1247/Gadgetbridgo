package dev.wearbridge.device.xiaomi.spp

import dev.wearbridge.core.protocol.bytes.ByteReader
import dev.wearbridge.core.protocol.bytes.ByteWriter
import dev.wearbridge.core.protocol.bytes.Crc

/**
 * Xiaomi SPP protocol version 2 framing (Gadgetbridge XiaomiSppPacketV2, snapshot a0948ee):
 *
 * ```
 * A5 A5 | type(1, low nibble: 1 ack, 2 session config, 3 data) | seq(1) | len(u16 LE) | crc16(u16 LE) | payload
 * ```
 * The checksum is CRC-16/ARC over the payload (verified equivalent to GB's bit loop).
 * Data payload: channel(1: 1 protobuf, 2 data, 5 activity) | opCode(1: 1 plaintext, 2 encrypted) | bytes.
 * Session config payload: opCode(1) followed by TLVs (key u8, len u16 LE, value).
 */
object SppV2 {
    val PREAMBLE = byteArrayOf(0xA5.toByte(), 0xA5.toByte())
    const val HEADER_SIZE = 8

    const val TYPE_ACK = 1
    const val TYPE_SESSION_CONFIG = 2
    const val TYPE_DATA = 3

    const val CHANNEL_PROTOBUF = 1
    const val CHANNEL_DATA = 2
    const val CHANNEL_ACTIVITY = 5

    const val OPCODE_PLAINTEXT = 1
    const val OPCODE_ENCRYPTED = 2

    const val SESSION_START_REQUEST = 1
    const val SESSION_START_RESPONSE = 2
    const val SESSION_STOP_REQUEST = 3
    const val SESSION_STOP_RESPONSE = 4

    const val KEY_VERSION = 1
    const val KEY_MAX_PACKET_SIZE = 2
    const val KEY_TX_WIN = 3
    const val KEY_SEND_TIMEOUT = 4

    data class Packet(val type: Int, val sequence: Int, val payload: ByteArray) {
        override fun equals(other: Any?) =
            other is Packet && type == other.type && sequence == other.sequence && payload.contentEquals(other.payload)

        override fun hashCode() = (type * 31 + sequence) * 31 + payload.contentHashCode()
    }

    data class DataPayload(val channel: Int, val opCode: Int, val data: ByteArray) {
        fun encode(): ByteArray = ByteWriter(2 + data.size).u8(channel and 0x0F).u8(opCode).bytes(data).toByteArray()

        override fun equals(other: Any?) =
            other is DataPayload && channel == other.channel && opCode == other.opCode && data.contentEquals(other.data)

        override fun hashCode() = (channel * 31 + opCode) * 31 + data.contentHashCode()

        companion object {
            fun decode(payload: ByteArray): DataPayload? {
                if (payload.size < 2) return null
                return DataPayload(payload[0].toInt() and 0x0F, payload[1].toInt() and 0xFF, payload.copyOfRange(2, payload.size))
            }
        }
    }

    data class SessionConfig(val opCode: Int, val values: Map<Int, ByteArray>) {
        fun encode(): ByteArray {
            val w = ByteWriter().u8(opCode)
            values.forEach { (k, v) -> w.u8(k).u16le(v.size).bytes(v) }
            return w.toByteArray()
        }

        companion object {
            /**
             * The exact start-session request Gadgetbridge sends (XiaomiSppPacketV2.SessionConfigPacket):
             * version 1.0.0, max packet size 0xFC00, tx window 32, send timeout 10000 ms.
             *
             * Note the quirk: the last entry's length is encoded in ONE byte (`04 02 10 27`) instead of
             * a u16, so the payload is not a well-formed TLV list. We replicate it byte-for-byte because
             * these are the bytes real watches have accepted from Gadgetbridge; a "corrected" encoding
             * has never been tested on hardware.
             */
            val GADGETBRIDGE_START_REQUEST: ByteArray = byteArrayOf(
                SESSION_START_REQUEST.toByte(),
                KEY_VERSION.toByte(), 0x03, 0x00, 0x01, 0x00, 0x00,
                KEY_MAX_PACKET_SIZE.toByte(), 0x02, 0x00, 0x00, 0xFC.toByte(),
                KEY_TX_WIN.toByte(), 0x02, 0x00, 0x20, 0x00,
                KEY_SEND_TIMEOUT.toByte(), 0x02, 0x10, 0x27,
            )

            fun decode(payload: ByteArray): SessionConfig? {
                if (payload.isEmpty()) return null
                val r = ByteReader(payload)
                val op = r.u8()
                val values = linkedMapOf<Int, ByteArray>()
                while (r.remaining >= 3) {
                    val key = r.u8()
                    val len = r.u16le()
                    if (r.remaining < len) break
                    values[key] = r.bytes(len)
                }
                return SessionConfig(op, values)
            }
        }
    }

    fun encode(p: Packet): ByteArray = ByteWriter(HEADER_SIZE + p.payload.size)
        .bytes(PREAMBLE)
        .u8(p.type and 0x0F)
        .u8(p.sequence and 0xFF)
        .u16le(p.payload.size)
        .u16le(Crc.crc16Arc(p.payload))
        .bytes(p.payload)
        .toByteArray()

    fun parse(buffer: ByteArray): ParseResult<Packet> {
        if (buffer.size < HEADER_SIZE) return ParseResult.Incomplete
        if (!buffer.startsWith(PREAMBLE)) return ParseResult.Invalid
        val r = ByteReader(buffer, 2)
        val type = r.u8() and 0x0F
        val seq = r.u8()
        val len = r.u16le()
        val crc = r.u16le()
        val total = HEADER_SIZE + len
        if (buffer.size < total) return ParseResult.Incomplete
        val payload = r.bytes(len)
        // Gadgetbridge drops a packet whose checksum does not match but keeps stream alignment.
        if (Crc.crc16Arc(payload) != crc) return ParseResult.Corrupt(total)
        return ParseResult.Complete(Packet(type, seq, payload), total)
    }
}

/**
 * Accumulates stream bytes and yields complete packets. On garbage it resynchronises at the next
 * occurrence of the first preamble byte (as Gadgetbridge does).
 */
class StreamDeframer<T>(
    private val parse: (ByteArray) -> ParseResult<T>,
    private val preambleFirstByte: Byte,
    private val maxBuffer: Int = 1 shl 20,
) {
    private var buffer = ByteArray(0)

    /** Number of well-framed packets dropped because of a checksum mismatch. */
    var corruptPackets: Int = 0
        private set

    fun feed(data: ByteArray): List<T> {
        buffer += data
        if (buffer.size > maxBuffer) buffer = ByteArray(0) // protect against unbounded growth
        val out = mutableListOf<T>()
        while (buffer.isNotEmpty()) {
            when (val r = parse(buffer)) {
                ParseResult.Incomplete -> break
                ParseResult.Invalid -> {
                    val next = (1 until buffer.size).firstOrNull { buffer[it] == preambleFirstByte }
                    buffer = if (next == null) ByteArray(0) else buffer.copyOfRange(next, buffer.size)
                }
                is ParseResult.Corrupt -> {
                    corruptPackets++
                    buffer = buffer.copyOfRange(r.size, buffer.size)
                }
                is ParseResult.Complete -> {
                    out += r.value
                    buffer = buffer.copyOfRange(r.size, buffer.size)
                }
            }
        }
        return out
    }
}
