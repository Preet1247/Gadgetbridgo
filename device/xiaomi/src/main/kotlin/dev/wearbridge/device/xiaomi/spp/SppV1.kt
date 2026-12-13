package dev.wearbridge.device.xiaomi.spp

import dev.wearbridge.core.protocol.bytes.ByteReader
import dev.wearbridge.core.protocol.bytes.ByteWriter

/**
 * Xiaomi SPP protocol version 1 framing (Gadgetbridge XiaomiSppPacketV1, snapshot a0948ee):
 *
 * ```
 * BA DC FE | channel(1, low nibble) | flags(1: 0x80 flag, 0x40 needsResponse) | len(u16 LE = payload+3)
 *          | opCode(1) | frameSerial(1) | dataType(1) | payload | EF
 * ```
 * Channels: 0 version, 1 proto RX, 2 proto TX, 3 fitness, 4 voice, 5 mass (data), 7 OTA.
 * Data types: 0 plain, 1 encrypted (AES-CCM), 2 auth.
 */
object SppV1 {
    val PREAMBLE = byteArrayOf(0xBA.toByte(), 0xDC.toByte(), 0xFE.toByte())
    const val EPILOGUE: Byte = 0xEF.toByte()
    const val HEADER_SIZE = 10 // preamble(3) + channel + flags + len(2) + opcode + serial + dataType
    const val OVERHEAD = 11

    const val CHANNEL_VERSION = 0
    const val CHANNEL_PROTO_RX = 1
    const val CHANNEL_PROTO_TX = 2
    const val CHANNEL_FITNESS = 3
    const val CHANNEL_MASS = 5

    const val DATA_TYPE_PLAIN = 0
    const val DATA_TYPE_ENCRYPTED = 1
    const val DATA_TYPE_AUTH = 2

    const val OPCODE_READ = 0
    const val OPCODE_SEND = 2

    data class Packet(
        val channel: Int,
        val flag: Boolean = true,
        val needsResponse: Boolean = false,
        val opCode: Int,
        val frameSerial: Int,
        val dataType: Int,
        val payload: ByteArray,
    ) {
        override fun equals(other: Any?) = other is Packet && channel == other.channel && flag == other.flag &&
            needsResponse == other.needsResponse && opCode == other.opCode && frameSerial == other.frameSerial &&
            dataType == other.dataType && payload.contentEquals(other.payload)

        override fun hashCode() = listOf(channel, flag, needsResponse, opCode, frameSerial, dataType).hashCode() * 31 +
            payload.contentHashCode()
    }

    fun encode(p: Packet): ByteArray = ByteWriter(OVERHEAD + p.payload.size)
        .bytes(PREAMBLE)
        .u8(p.channel and 0x0F)
        .u8((if (p.flag) 0x80 else 0) or (if (p.needsResponse) 0x40 else 0))
        .u16le(p.payload.size + 3)
        .u8(p.opCode)
        .u8(p.frameSerial and 0xFF)
        .u8(p.dataType)
        .bytes(p.payload)
        .u8(EPILOGUE.toInt())
        .toByteArray()

    /** Request for the device's SPP protocol version, sent first after the RFCOMM socket opens. */
    fun versionRequest(): ByteArray = encode(
        Packet(CHANNEL_VERSION, flag = true, needsResponse = true, opCode = OPCODE_READ, frameSerial = 0, dataType = DATA_TYPE_PLAIN, payload = ByteArray(0)),
    )

    fun parse(buffer: ByteArray): ParseResult<Packet> {
        if (buffer.size < OVERHEAD) return ParseResult.Incomplete
        if (!buffer.startsWith(PREAMBLE)) return ParseResult.Invalid
        val r = ByteReader(buffer, 3)
        val channelByte = r.u8()
        val flags = r.u8()
        val lenField = r.u16le()
        if (lenField < 3) return ParseResult.Invalid
        val total = lenField + 8
        if (buffer.size < total) return ParseResult.Incomplete
        val opCode = r.u8()
        val serial = r.u8()
        val dataType = r.u8()
        val payload = r.bytes(lenField - 3)
        if (r.u8().toByte() != EPILOGUE) return ParseResult.Invalid
        val channel = if (channelByte and 0xF0 != 0) 0x0F else channelByte
        return ParseResult.Complete(
            Packet(channel, flags and 0x80 != 0, flags and 0x40 != 0, opCode, serial, dataType, payload),
            total,
        )
    }
}

sealed interface ParseResult<out T> {
    data object Incomplete : ParseResult<Nothing>
    data object Invalid : ParseResult<Nothing>

    /** Correctly framed but failed integrity check; skip [size] bytes. */
    data class Corrupt(val size: Int) : ParseResult<Nothing>
    data class Complete<T>(val value: T, val size: Int) : ParseResult<T>
}

internal fun ByteArray.startsWith(prefix: ByteArray): Boolean =
    size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
