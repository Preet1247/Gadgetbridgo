package dev.wearbridge.device.zeppos

import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import dev.wearbridge.device.zeppos.transport.Chunked2021
import dev.wearbridge.device.zeppos.transport.Chunked2021Decoder
import dev.wearbridge.device.zeppos.transport.Chunked2021Decoder.Result
import dev.wearbridge.device.zeppos.transport.SessionCipher
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class Chunked2021Test {
    private val sessionKey get() = Vectors["auth.session_key"]
    private val sequence get() = Vectors["auth.sequence"].fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF) }
    private val plain get() = Vectors["chunk.plain.data"]

    @Test
    fun `plain chunks match the independent vectors`() {
        val chunks = Chunked2021.encode(0x0082, plain, handle = 1, mtu = 23)
        assertEquals(Vectors.names("chunk.plain.").filter { it.last().isDigit() }.map { Vectors[it].toList() }, chunks.map { it.toList() })
    }

    @Test
    fun `encrypted chunks match the independent vectors and advance the sequence`() {
        val cipher = SessionCipher(sessionKey, sequence)
        val chunks = Chunked2021.encode(0x0090, plain, handle = 0x7F, mtu = 23, cipher = cipher)
        assertEquals(Vectors.names("chunk.enc.").map { Vectors[it].toList() }, chunks.map { it.toList() })
        assertEquals(sequence + 1, cipher.nextSequence)
    }

    @Test
    fun `vectors decode back, with ack for the last chunk`() {
        val decoder = Chunked2021Decoder({ SessionCipher(sessionKey, 0) })
        val plainChunks = Vectors.names("chunk.plain.").filter { it.last().isDigit() }.map { Vectors[it] }
        val fed = plainChunks.map { decoder.feed(it) }
        fed.dropLast(1).forEach { assertIs<Result.Partial>(it.result); assertNull(it.ack) }
        val done = assertIs<Result.Complete>(fed.last().result).message
        assertEquals(0x0082, done.endpoint)
        assertContentEquals(plain, done.payload)
        assertEquals(Chunked2021Decoder.Trailer.NOT_ENCRYPTED, done.trailer)
        assertContentEquals(byteArrayOf(0x04, 0x00, 0x01, 0x01, 0x02), fed.last().ack)

        val enc = Vectors.names("chunk.enc.").map { decoder.feed(Vectors[it]) }.last()
        val message = assertIs<Result.Complete>(enc.result).message
        assertEquals(0x0090, message.endpoint)
        assertTrue(message.encrypted)
        assertContentEquals(plain, message.payload)
        assertEquals(Chunked2021Decoder.Trailer.CRC_MATCHES, message.trailer)
        assertContentEquals(byteArrayOf(0x04, 0x00, 0x7F, 0x01, 0x03), enc.ack)
    }

    @Test
    fun `a single chunk carries first, last and needs-ack flags`() {
        val chunks = Chunked2021.encode(0x0001, byteArrayOf(1, 2, 3), handle = 9, mtu = 247)
        assertEquals(1, chunks.size)
        assertContentEquals("0307000900030000000100010203".hex(), chunks[0])
        assertTrue(Chunked2021.encode(0x0001, ByteArray(0), handle = 9, mtu = 23).isEmpty())
    }

    @Test
    fun `round trips over many sizes, MTUs and handles, plain and encrypted`() {
        val rnd = Random(1)
        val tx = SessionCipher(sessionKey, -2) // wraps through 0
        val decoder = Chunked2021Decoder({ SessionCipher(sessionKey, 0) })
        for (i in 0 until 300) {
            val data = ByteArray(rnd.nextInt(1, 700)).also(rnd::nextBytes)
            val mtu = listOf(23, 24, 100, 185, 247, 517)[i % 6]
            val encrypted = i % 2 == 0
            val chunks = Chunked2021.encode(i and 0xFFFF, data, handle = i and 0xFF, mtu = mtu, cipher = if (encrypted) tx else null)
            assertTrue(chunks.all { it.size <= mtu - 3 })
            val last = chunks.map { decoder.feed(it) }.last()
            val m = assertIs<Result.Complete>(last.result).message
            assertEquals(i and 0xFFFF, m.endpoint)
            assertContentEquals(data, m.payload)
            assertEquals(encrypted, m.encrypted)
        }
    }

    @Test
    fun `a lost last chunk does not block the next message`() {
        val decoder = Chunked2021Decoder({ null })
        val first = Chunked2021.encode(0x10, ByteArray(40) { 1 }, handle = 1, mtu = 23)
        first.dropLast(1).forEach { decoder.feed(it) }
        val second = Chunked2021.encode(0x11, ByteArray(40) { 2 }, handle = 2, mtu = 23)
        val m = assertIs<Result.Complete>(second.map { decoder.feed(it) }.last().result).message
        assertEquals(0x11, m.endpoint)
        assertEquals(1, decoder.replacedMessages)
        // The stray last chunk of message 1 is dropped and not acknowledged.
        val stray = decoder.feed(first.last())
        assertIs<Result.Dropped>(stray.result)
        assertNull(stray.ack)
    }

    @Test
    fun `a lost middle chunk drops the message instead of corrupting it`() {
        val decoder = Chunked2021Decoder({ null })
        val chunks = Chunked2021.encode(0x10, ByteArray(60) { it.toByte() }, handle = 3, mtu = 23)
        decoder.feed(chunks[0])
        assertIs<Result.Dropped>(decoder.feed(chunks[2]).result)
        assertIs<Result.Dropped>(decoder.feed(chunks.last()).result) // the message is gone
    }

    @Test
    fun `length mismatches, oversize declarations and encryption without a session are dropped`() {
        val decoder = Chunked2021Decoder({ null }, maxMessageBytes = 1000)
        // Declared 30 bytes, but the last chunk arrives after 9.
        val short = Chunked2021.encode(0x10, plain, handle = 4, mtu = 23)[0].copyOf()
        short[1] = (short[1].toInt() or Chunked2021.FLAG_LAST).toByte()
        assertIs<Result.Dropped>(decoder.feed(short).result)
        // More data than declared.
        val long = "0307000500020000001000aabbcc".hex()
        assertIs<Result.Dropped>(decoder.feed(long).result)
        // Declared length over the limit.
        assertIs<Result.Dropped>(decoder.feed("030100060000100000100000".hex()).result)
        // Encrypted, but no session cipher yet.
        val enc = Chunked2021.encode(0x10, plain, handle = 7, mtu = 247, cipher = SessionCipher(sessionKey, 0))
        val r = decoder.feed(enc.single())
        assertIs<Result.Dropped>(r.result)
        assertNull(r.ack)
        // Not a chunk at all.
        assertIs<Result.Dropped>(decoder.feed("0400010102".hex().copyOf(4)).result)
    }

    @Test
    fun `a damaged trailer is reported but the message is delivered`() {
        // The watch might not fill the trailer the way GB's encoder does (UNKNOWN), so it is not enforced.
        val decoder = Chunked2021Decoder({ SessionCipher(sessionKey, 0) })
        val wrongKey = SessionCipher(sessionKey.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }, 0)
        val chunk = Chunked2021.encode(0x10, byteArrayOf(1, 2, 3), handle = 8, mtu = 247, cipher = wrongKey).single()
        val m = assertIs<Result.Complete>(decoder.feed(chunk).result).message
        assertEquals(Chunked2021Decoder.Trailer.CRC_DIFFERS, m.trailer)
    }

    @Test
    fun `random chunks never throw`() {
        val rnd = Random(20261214)
        val decoder = Chunked2021Decoder({ SessionCipher(sessionKey, 0) }, maxMessageBytes = 4096)
        repeat(20_000) {
            val chunk = ByteArray(rnd.nextInt(0, 40)).also(rnd::nextBytes)
            if (chunk.isNotEmpty() && it % 2 == 0) chunk[0] = 0x03
            if (chunk.size > 1 && it % 4 == 0) chunk[1] = (chunk[1].toInt() and 0x0F).toByte()
            try {
                decoder.feed(chunk)
            } catch (e: ProtocolFormatException) {
                fail("decoder threw for ${chunk.toList()}: $e")
            } catch (e: Exception) {
                fail("decoder threw ${e.javaClass.simpleName} for ${chunk.toList()}")
            }
        }
    }
}
