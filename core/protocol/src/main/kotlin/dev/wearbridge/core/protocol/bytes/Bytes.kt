package dev.wearbridge.core.protocol.bytes

private val HEX = "0123456789abcdef".toCharArray()

fun ByteArray.toHex(separator: String = ""): String = buildString(size * (2 + separator.length)) {
    this@toHex.forEachIndexed { i, b ->
        if (i > 0) append(separator)
        val v = b.toInt() and 0xFF
        append(HEX[v ushr 4]).append(HEX[v and 0x0F])
    }
}

fun String.hexToBytes(): ByteArray {
    val clean = filterNot { it.isWhitespace() || it == ':' || it == '-' }.removePrefix("0x").removePrefix("0X")
    require(clean.length % 2 == 0) { "Hex string must have an even number of digits" }
    return ByteArray(clean.length / 2) { i ->
        val hi = Character.digit(clean[2 * i], 16)
        val lo = Character.digit(clean[2 * i + 1], 16)
        require(hi >= 0 && lo >= 0) { "Invalid hex digit" }
        ((hi shl 4) or lo).toByte()
    }
}

fun ByteArray.u8(index: Int): Int = this[index].toInt() and 0xFF

/** Little-endian / big-endian cursor-based reader. Throws [ProtocolFormatException] on underflow. */
class ByteReader(private val data: ByteArray, private var pos: Int = 0, private val end: Int = data.size) {
    val position: Int get() = pos
    val remaining: Int get() = end - pos
    fun hasRemaining(): Boolean = pos < end

    private fun need(n: Int) {
        if (n < 0 || pos + n > end) throw ProtocolFormatException("Need $n bytes at $pos, only $remaining left")
    }

    fun u8(): Int { need(1); return data[pos++].toInt() and 0xFF }
    fun u16le(): Int { need(2); val v = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8); pos += 2; return v }
    fun u16be(): Int { need(2); val v = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF); pos += 2; return v }
    fun u32le(): Long { need(4); var v = 0L; for (i in 3 downTo 0) v = (v shl 8) or (data[pos + i].toLong() and 0xFF); pos += 4; return v }
    fun u32be(): Long { need(4); var v = 0L; for (i in 0 until 4) v = (v shl 8) or (data[pos + i].toLong() and 0xFF); pos += 4; return v }
    fun i32le(): Int = u32le().toInt()
    fun bytes(n: Int): ByteArray { need(n); val out = data.copyOfRange(pos, pos + n); pos += n; return out }
    fun rest(): ByteArray = bytes(remaining)
    fun skip(n: Int) { need(n); pos += n }
}

/** Growable byte buffer with little/big-endian writers. */
class ByteWriter(initialCapacity: Int = 32) {
    private var buf = ByteArray(initialCapacity)
    var size: Int = 0
        private set

    private fun ensure(extra: Int) {
        if (size + extra > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + extra))
    }

    fun u8(v: Int) = apply { ensure(1); buf[size++] = v.toByte() }
    /** Rejects values that do not fit: silently masking a length field corrupts the frame (audit M4). */
    fun u16le(v: Int) = apply { requireU16(v); u8(v and 0xFF); u8((v ushr 8) and 0xFF) }
    fun u16be(v: Int) = apply { requireU16(v); u8((v ushr 8) and 0xFF); u8(v and 0xFF) }
    fun u32le(v: Long) = apply { for (i in 0 until 4) u8(((v ushr (8 * i)) and 0xFF).toInt()) }
    fun u32be(v: Long) = apply { for (i in 3 downTo 0) u8(((v ushr (8 * i)) and 0xFF).toInt()) }
    fun bytes(b: ByteArray) = apply { ensure(b.size); b.copyInto(buf, size); size += b.size }
    fun toByteArray(): ByteArray = buf.copyOf(size)

    private fun requireU16(v: Int) = require(v in 0..0xFFFF) { "Value $v does not fit in 16 bits" }
}

class ProtocolFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)
