package dev.wearbridge.device.zeppos.transport

import dev.wearbridge.core.protocol.bytes.ByteReader
import dev.wearbridge.core.protocol.bytes.ByteWriter
import dev.wearbridge.core.protocol.bytes.Crc
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * The Huami 2021 "chunked" transport used by Zepp OS watches: messages for an endpoint (service id)
 * are split into chunks written to characteristic 0x0016 and received as notifications on 0x0017.
 *
 * CONFIRMED-SOURCE (GB snapshot a0948ee), all integers little-endian:
 *  - Chunk: `03 | flags | 00 | handle | count` and, in the first chunk only, `length u32 | endpoint u16`,
 *    then data (service/devices/huami/Huami2021ChunkedEncoder.java:115-151). The `00` byte is the
 *    "extended" header that Zepp OS devices use (:78-80, 142-145); WearBridge implements only that
 *    form. Chunk data = MTU - 3 - header (:116).
 *  - Flags: 0x01 first, 0x02 last, 0x04 needs ack (the encoder sets 0x06 on the last chunk, :137-139),
 *    0x08 encrypted (:121-123).
 *  - `handle` counts messages (one per write, byte-wrapping, :71); `count` counts chunks from 0 (:160).
 *  - `length` is the plaintext length, also when encrypted (:130-133).
 *  - Encryption: data || sequence u32 || CRC-32(data || sequence) u32, zero-padded to a multiple of
 *    16, AES-128-ECB with key = session key XOR handle for every byte (:82-111, CryptoUtils.java:44-56).
 *    The sequence number grows by one per encrypted message (:99).
 *  - Ack: `04 00 | handle | 01 | count` written to the read characteristic for a chunk with the
 *    needs-ack flag (HuamiSupport.java:2519-2535).
 *
 * Decoding follows Huami2021ChunkedDecoder.java:67-147, with deliberate differences (each one only
 * turns damaged input into a dropped message instead of a corrupted one):
 *  - A first chunk with a new handle replaces an unfinished message. GB ignores every other handle
 *    while a message is unfinished (:83-86), so one lost last chunk blocks all later messages.
 *  - Chunk counts must follow each other; GB does not check them, so a lost middle chunk yields a
 *    corrupted message.
 *  - The received size must match the declared length exactly; GB's buffer throws when there is too
 *    much and hands on zero bytes when there is too little.
 *  - A declared length above [MAX_MESSAGE_BYTES] is refused (WearBridge limit).
 *  - The trailing sequence number and CRC of a decrypted message are checked and reported, but not
 *    enforced: GB never reads them (:105-129), so whether watches fill them in is UNKNOWN.
 */
object Chunked2021 {
    const val CHUNK = 0x03
    const val ACK = 0x04
    const val FLAG_FIRST = 0x01
    const val FLAG_LAST = 0x02
    const val FLAG_NEEDS_ACK = 0x04
    const val FLAG_ENCRYPTED = 0x08
    const val FIRST_HEADER_SIZE = 11
    const val HEADER_SIZE = 5
    const val ATT_OVERHEAD = 3

    /** WearBridge safety limit for one message (not a protocol fact). */
    const val MAX_MESSAGE_BYTES = 1 shl 20

    /** Chunks for one message; [handle] is the caller's message counter (0..255). */
    fun encode(endpoint: Int, data: ByteArray, handle: Int, mtu: Int, cipher: SessionCipher? = null): List<ByteArray> {
        require(endpoint in 0..0xFFFF) { "endpoint out of range" }
        require(handle in 0..0xFF) { "handle out of range" }
        require(mtu >= 23) { "MTU below the BLE minimum" }
        require(data.size <= MAX_MESSAGE_BYTES) { "message too large" }
        val body = cipher?.encrypt(data, handle) ?: data
        val flagsBase = if (cipher != null) FLAG_ENCRYPTED else 0
        val chunks = mutableListOf<ByteArray>()
        var offset = 0
        var count = 0
        while (offset < body.size) {
            val header = if (count == 0) FIRST_HEADER_SIZE else HEADER_SIZE
            val n = minOf(body.size - offset, mtu - ATT_OVERHEAD - header)
            val last = offset + n == body.size
            val flags = flagsBase or (if (count == 0) FLAG_FIRST else 0) or (if (last) FLAG_LAST or FLAG_NEEDS_ACK else 0)
            val w = ByteWriter(header + n).u8(CHUNK).u8(flags).u8(0).u8(handle).u8(count and 0xFF)
            if (count == 0) w.u32le(data.size.toLong()).u16le(endpoint)
            chunks += w.bytes(body.copyOfRange(offset, offset + n)).toByteArray()
            offset += n
            count++
        }
        return chunks
    }

    fun ack(handle: Int, count: Int): ByteArray = byteArrayOf(ACK.toByte(), 0, handle.toByte(), 1, count.toByte())

    /** The size of the encrypted form of [plainLength] bytes: + sequence and CRC, padded to 16. */
    fun encryptedSize(plainLength: Long): Long = (plainLength + 8 + 15) / 16 * 16
}

/**
 * Per-session AES key and outgoing sequence number, set up by the 2021 authentication. Holds a secret:
 * never logged; [destroy] when the session ends.
 */
class SessionCipher(sessionKey: ByteArray, startSequence: Int) {
    private val key = sessionKey.copyOf().also { require(it.size == 16) { "session key must be 16 bytes" } }

    /** Sequence number of the next encrypted message. */
    var nextSequence: Int = startSequence
        private set

    @Synchronized
    fun encrypt(data: ByteArray, handle: Int): ByteArray {
        val size = Chunked2021.encryptedSize(data.size.toLong()).toInt()
        val withSequence = ByteWriter(data.size + 4).bytes(data).u32le(nextSequence.toLong() and 0xFFFFFFFFL).toByteArray()
        nextSequence++
        val padded = ByteWriter(size).bytes(withSequence).u32le(Crc.crc32(withSequence)).toByteArray().copyOf(size)
        return try {
            aes(Cipher.ENCRYPT_MODE, padded, handle)
        } finally {
            padded.fill(0)
            withSequence.fill(0)
        }
    }

    /** Decrypts a whole message body; its length must be a multiple of 16. */
    @Synchronized
    fun decrypt(body: ByteArray, handle: Int): ByteArray = aes(Cipher.DECRYPT_MODE, body, handle)

    @Synchronized
    fun destroy() = key.fill(0)

    private fun aes(mode: Int, data: ByteArray, handle: Int): ByteArray {
        val messageKey = ByteArray(16) { (key[it].toInt() xor handle).toByte() }
        return try {
            Cipher.getInstance("AES/ECB/NoPadding").apply { init(mode, SecretKeySpec(messageKey, "AES")) }.doFinal(data)
        } finally {
            messageKey.fill(0)
        }
    }

    override fun toString() = "SessionCipher(<redacted>)"
}

/** Reassembles incoming chunks. Not thread-safe: feed it from one coroutine. */
class Chunked2021Decoder(
    /** The session cipher once authenticated; null before. */
    private val cipher: () -> SessionCipher?,
    private val maxMessageBytes: Int = Chunked2021.MAX_MESSAGE_BYTES,
) {
    class Message(val endpoint: Int, val payload: ByteArray, val encrypted: Boolean, val trailer: Trailer) {
        override fun toString() = "Message(endpoint=0x%04x, %d bytes, encrypted=%s, trailer=%s)".format(endpoint, payload.size, encrypted, trailer)
    }

    /** Whether the sequence number and CRC after a decrypted message were as the encoder writes them. */
    enum class Trailer { NOT_ENCRYPTED, CRC_MATCHES, CRC_DIFFERS }

    sealed interface Result {
        /** The chunk was taken; the message is not complete yet. */
        data object Partial : Result
        class Complete(val message: Message) : Result
        class Dropped(val reason: String) : Result
    }

    /** [ack] is the acknowledgement to write back, when the chunk asked for one and was taken. */
    class Fed(val result: Result, val ack: ByteArray?)

    private var handle = -1
    private var endpoint = 0
    private var plainLength = 0
    private var expectedSize = 0
    private var nextCount = 0
    private var encrypted = false
    private var buffer: java.io.ByteArrayOutputStream? = null

    /** Messages abandoned because a new first chunk arrived before their last one. */
    var replacedMessages = 0
        private set

    fun feed(chunk: ByteArray): Fed {
        if (chunk.size < Chunked2021.HEADER_SIZE || chunk[0].toInt() != Chunked2021.CHUNK) {
            return Fed(Result.Dropped("not a chunk (${chunk.size} bytes)"), null)
        }
        val r = ByteReader(chunk)
        r.u8()
        val flags = r.u8()
        r.u8() // extended header byte
        val chunkHandle = r.u8()
        val count = r.u8()
        val needsAck = flags and Chunked2021.FLAG_NEEDS_ACK != 0
        val ack = if (needsAck) Chunked2021.ack(chunkHandle, count) else null

        if (flags and Chunked2021.FLAG_FIRST != 0) {
            if (chunk.size < Chunked2021.FIRST_HEADER_SIZE) return Fed(drop("first chunk too short"), null)
            val length = r.u32le()
            val ep = r.u16le()
            val isEncrypted = flags and Chunked2021.FLAG_ENCRYPTED != 0
            val size = if (isEncrypted) Chunked2021.encryptedSize(length) else length
            if (length > maxMessageBytes) return Fed(drop("declared length $length exceeds the limit"), null)
            if (buffer != null) replacedMessages++
            handle = chunkHandle
            endpoint = ep
            plainLength = length.toInt()
            expectedSize = size.toInt()
            encrypted = isEncrypted
            nextCount = 0
            buffer = java.io.ByteArrayOutputStream(minOf(expectedSize, 4096))
        } else if (buffer == null || chunkHandle != handle) {
            return Fed(Result.Dropped("chunk of handle $chunkHandle without its first chunk"), null)
        }
        val buf = buffer!!
        if (count != (nextCount and 0xFF)) return Fed(drop("chunk $count where ${nextCount and 0xFF} was expected"), null)
        nextCount++
        val data = chunk.copyOfRange(r.position, chunk.size)
        if (buf.size() + data.size > expectedSize) return Fed(drop("more data than the declared length"), null)
        buf.write(data)

        if (flags and Chunked2021.FLAG_LAST == 0) return Fed(Result.Partial, ack)
        if (buf.size() != expectedSize) return Fed(drop("message ended after ${buf.size()} of $expectedSize bytes"), null)
        val body = buf.toByteArray()
        buffer = null
        if (!encrypted) return Fed(Result.Complete(Message(endpoint, body, false, Trailer.NOT_ENCRYPTED)), ack)

        val c = cipher() ?: return Fed(Result.Dropped("encrypted message before the session was set up"), null)
        val plain = c.decrypt(body, handle)
        val payload = plain.copyOf(plainLength)
        val crc = ByteReader(plain, plainLength + 4).u32le()
        val trailer = if (crc == Crc.crc32(plain, 0, plainLength + 4)) Trailer.CRC_MATCHES else Trailer.CRC_DIFFERS
        plain.fill(0)
        return Fed(Result.Complete(Message(endpoint, payload, true, trailer)), ack)
    }

    private fun drop(reason: String): Result {
        buffer = null
        return Result.Dropped(reason)
    }
}
