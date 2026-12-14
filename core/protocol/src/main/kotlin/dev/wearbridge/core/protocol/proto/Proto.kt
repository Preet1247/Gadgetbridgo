package dev.wearbridge.core.protocol.proto

import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import java.io.ByteArrayOutputStream

/**
 * Minimal Protocol Buffers wire-format codec (proto2/proto3 compatible). WearBridge models the small
 * subset of each vendor schema it needs by hand: this keeps the dependency footprint at zero and
 * makes every field we send explicit and reviewable.
 *
 * Wire types: 0 = varint, 1 = 64-bit, 2 = length-delimited, 5 = 32-bit.
 */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    private fun tag(field: Int, wireType: Int) = varint((field.toLong() shl 3) or wireType.toLong())

    private fun varint(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    /** Encodes int32/int64/uint32/uint64/enum. Negative int32 values use 10 bytes, as protobuf mandates. */
    fun int(field: Int, value: Long) = apply { tag(field, 0); varint(value) }
    fun int(field: Int, value: Int) = int(field, value.toLong())
    fun bool(field: Int, value: Boolean) = int(field, if (value) 1L else 0L)
    fun sint(field: Int, value: Long) = apply { tag(field, 0); varint((value shl 1) xor (value shr 63)) }
    fun fixed32(field: Int, value: Int) = apply {
        tag(field, 5)
        for (i in 0 until 4) out.write((value ushr (8 * i)) and 0xFF)
    }
    fun fixed64(field: Int, value: Long) = apply {
        tag(field, 1)
        for (i in 0 until 8) out.write(((value ushr (8 * i)) and 0xFF).toInt())
    }
    fun float(field: Int, value: Float) = fixed32(field, java.lang.Float.floatToIntBits(value))
    fun bytes(field: Int, value: ByteArray) = apply { tag(field, 2); varint(value.size.toLong()); out.write(value) }
    fun string(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))
    fun message(field: Int, build: ProtoWriter.() -> Unit) = bytes(field, ProtoWriter().apply(build).toByteArray())

    /** Packed repeated varints. */
    fun packedInts(field: Int, values: List<Long>) = bytes(field, ProtoWriter().apply { values.forEach { varint(it) } }.toByteArray())

    fun toByteArray(): ByteArray = out.toByteArray()
}

/** A decoded field. Length-delimited fields keep their raw bytes; interpret with the accessors. */
class ProtoField(val number: Int, val wireType: Int, val varint: Long, val bytes: ByteArray?) {
    val asInt: Int get() = varint.toInt()
    val asLong: Long get() = varint
    val asBool: Boolean get() = varint != 0L
    val asString: String get() = String(requireBytes(), Charsets.UTF_8)
    val asMessage: ProtoMessage get() = ProtoMessage.parse(requireBytes())
    val asFloat: Float get() = java.lang.Float.intBitsToFloat(varint.toInt())
    val asSint: Long get() = (varint ushr 1) xor -(varint and 1)

    private fun requireBytes(): ByteArray =
        bytes ?: throw ProtocolFormatException("Field $number is not length-delimited (wire type $wireType)")
}

/** A parsed message: a multimap from field number to occurrences, preserving order. */
class ProtoMessage private constructor(val fields: List<ProtoField>) {
    fun has(number: Int): Boolean = fields.any { it.number == number }
    fun first(number: Int): ProtoField? = fields.firstOrNull { it.number == number }
    fun all(number: Int): List<ProtoField> = fields.filter { it.number == number }

    fun int(number: Int): Int? = first(number)?.asInt
    fun long(number: Int): Long? = first(number)?.asLong
    fun bool(number: Int): Boolean? = first(number)?.asBool
    fun string(number: Int): String? = first(number)?.asString
    fun bytes(number: Int): ByteArray? = first(number)?.bytes
    fun message(number: Int): ProtoMessage? = first(number)?.asMessage
    fun messages(number: Int): List<ProtoMessage> = all(number).map { it.asMessage }

    /** Repeated varint field, accepting both packed and unpacked encodings. */
    fun ints(number: Int): List<Long> = all(number).flatMap { f ->
        if (f.wireType == 2) {
            val data = f.bytes!!
            val out = mutableListOf<Long>()
            var pos = 0
            while (pos < data.size) {
                val (v, next) = readVarint(data, pos, data.size)
                out += v
                pos = next
            }
            out
        } else {
            listOf(f.varint)
        }
    }

    companion object {
        fun parse(data: ByteArray): ProtoMessage {
            val fields = mutableListOf<ProtoField>()
            var pos = 0
            while (pos < data.size) {
                val (key, afterKey) = readVarint(data, pos, data.size)
                pos = afterKey
                val number = (key ushr 3).toInt()
                val wireType = (key and 7).toInt()
                if (number <= 0) throw ProtocolFormatException("Invalid field number $number")
                when (wireType) {
                    0 -> {
                        val (v, next) = readVarint(data, pos, data.size)
                        fields += ProtoField(number, 0, v, null); pos = next
                    }
                    1 -> {
                        if (pos + 8 > data.size) throw ProtocolFormatException("Truncated fixed64")
                        var v = 0L
                        for (i in 7 downTo 0) v = (v shl 8) or (data[pos + i].toLong() and 0xFF)
                        fields += ProtoField(number, 1, v, null); pos += 8
                    }
                    2 -> {
                        val (len, next) = readVarint(data, pos, data.size)
                        // Compare without adding: next + len could overflow for a hostile length.
                        if (len < 0 || len > (data.size - next).toLong()) throw ProtocolFormatException("Truncated length-delimited field $number")
                        fields += ProtoField(number, 2, len, data.copyOfRange(next, next + len.toInt()))
                        pos = next + len.toInt()
                    }
                    5 -> {
                        if (pos + 4 > data.size) throw ProtocolFormatException("Truncated fixed32")
                        var v = 0L
                        for (i in 3 downTo 0) v = (v shl 8) or (data[pos + i].toLong() and 0xFF)
                        fields += ProtoField(number, 5, v, null); pos += 4
                    }
                    else -> throw ProtocolFormatException("Unsupported wire type $wireType for field $number")
                }
            }
            return ProtoMessage(fields)
        }

        internal fun readVarint(data: ByteArray, start: Int, end: Int): Pair<Long, Int> {
            var result = 0L
            var shift = 0
            var pos = start
            while (true) {
                if (pos >= end) throw ProtocolFormatException("Truncated varint")
                if (shift >= 64) throw ProtocolFormatException("Varint too long")
                val b = data[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result to pos
                shift += 7
            }
        }
    }
}

fun proto(build: ProtoWriter.() -> Unit): ByteArray = ProtoWriter().apply(build).toByteArray()
