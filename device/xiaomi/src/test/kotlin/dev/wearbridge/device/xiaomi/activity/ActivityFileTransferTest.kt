package dev.wearbridge.device.xiaomi.activity

import dev.wearbridge.core.protocol.bytes.ByteWriter
import dev.wearbridge.core.protocol.bytes.Crc
import dev.wearbridge.core.protocol.bytes.hexToBytes
import dev.wearbridge.core.protocol.bytes.toHex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ActivityFileTransferTest {
    private fun part(total: Int, number: Int, data: String) = ActivityChunk(total, number, data.hexToBytes())

    @Test
    fun `crc-32 is the standard one`() {
        assertEquals(0xCBF43926L, Crc.crc32("123456789".toByteArray()))
        // Known answer computed independently (Python zlib.crc32) for id + pad + 0102030405.
        assertEquals(0x4CFFA2D8L, Crc.crc32("21f328650403a0000102030405".hexToBytes()))
    }

    @Test
    fun `container check verifies length and trailing crc`() {
        val file = "21f328650403a0000102030405d8a2ff4c".hexToBytes()
        val valid = assertIs<ActivityFileContainer.Check.Valid>(ActivityFileContainer.check(file))
        assertEquals("21f328650403a0", valid.fileId.encode().toHex())
        assertEquals(0, valid.padByte)

        val corrupt = file.copyOf().also { it[9] = 0x7F }
        assertIs<ActivityFileContainer.Check.Invalid>(ActivityFileContainer.check(corrupt))
        // 12 bytes, even with a matching CRC, is below GB's 13-byte minimum.
        val short = "21f328650403a000".hexToBytes().let { ByteWriter().bytes(it).u32le(Crc.crc32(it)).toByteArray() }
        assertEquals(12, short.size)
        assertIs<ActivityFileContainer.Check.Invalid>(ActivityFileContainer.check(short))
    }

    @Test
    fun `chunk header is total then number, little endian`() {
        val c = ActivityChunk.parse("0300 0100 aabb".hexToBytes())!!
        assertEquals(3, c.total)
        assertEquals(1, c.number)
        assertEquals("aabb", c.data.toHex())
        assertNull(ActivityChunk.parse("030001".hexToBytes()))
        assertEquals(0, ActivityChunk.parse("01000100".hexToBytes())!!.data.size)
    }

    @Test
    fun `parts are joined in arrival order until number equals total`() {
        val a = ActivityFileAssembler()
        assertEquals(ActivityFileAssembler.Result.Incomplete, a.add(part(3, 1, "0102")))
        assertEquals(ActivityFileAssembler.Result.Incomplete, a.add(part(3, 2, "03")))
        val done = assertIs<ActivityFileAssembler.Result.Complete>(a.add(part(3, 3, "0405")))
        assertEquals("0102030405", done.bytes.toHex())
        assertEquals(0, a.bufferedBytes)
        // A one-part file.
        assertEquals("ff", assertIs<ActivityFileAssembler.Result.Complete>(a.add(part(1, 1, "ff"))).bytes.toHex())
    }

    @Test
    fun `part one restarts the file and stray parts are appended as GB does`() {
        val a = ActivityFileAssembler()
        a.add(part(3, 2, "eeee")) // stray part before part 1: buffered
        a.add(part(3, 1, "01")) // part 1 discards it
        a.add(part(3, 2, "02"))
        a.add(part(3, 1, "11")) // restart mid-file
        a.add(part(3, 2, "22"))
        assertEquals("112233", assertIs<ActivityFileAssembler.Result.Complete>(a.add(part(3, 3, "33"))).bytes.toHex())
    }

    @Test
    fun `out of order parts complete early and are caught by the crc`() {
        val content = ByteWriter().bytes("21f328650403a000".hexToBytes()).bytes(ByteArray(24) { it.toByte() }).toByteArray()
        val file = ByteWriter().bytes(content).u32le(Crc.crc32(content)).toByteArray()
        assertIs<ActivityFileContainer.Check.Valid>(ActivityFileContainer.check(file))
        val a = ActivityFileAssembler()
        a.add(ActivityChunk(3, 1, file.copyOfRange(0, 12)))
        // Part 3 arrives before part 2: GB completes the file without part 2.
        val early = assertIs<ActivityFileAssembler.Result.Complete>(a.add(ActivityChunk(3, 3, file.copyOfRange(24, file.size))))
        assertEquals(24, early.bytes.size)
        val check = assertIs<ActivityFileContainer.Check.Invalid>(ActivityFileContainer.check(early.bytes))
        assertEquals("CRC-32 mismatch", check.reason)
        // The late part 2 is then buffered for whatever comes next, as in GB.
        assertEquals(ActivityFileAssembler.Result.Incomplete, a.add(ActivityChunk(3, 2, file.copyOfRange(12, 24))))
        assertEquals(12, a.bufferedBytes)
    }

    @Test
    fun `absurd declared size is rejected and the rest of the file discarded`() {
        val a = ActivityFileAssembler(maxParts = 10, maxBytes = 8)
        assertIs<ActivityFileAssembler.Result.Rejected>(a.add(part(11, 1, "01")))
        assertTrue(a.isDiscarding)
        assertEquals(ActivityFileAssembler.Result.Incomplete, a.add(part(11, 2, "02")))
        assertIs<ActivityFileAssembler.Result.Rejected>(a.add(part(11, 11, "03")))
        assertFalse(a.isDiscarding)

        assertEquals(ActivityFileAssembler.Result.Incomplete, a.add(part(3, 1, "0102030405")))
        assertIs<ActivityFileAssembler.Result.Rejected>(a.add(part(3, 2, "060708090a")))
        assertTrue(a.isDiscarding)
        assertEquals(0, a.bufferedBytes)
        // A new file (part 1) is accepted again.
        a.add(part(2, 1, "01"))
        assertFalse(a.isDiscarding)
        assertEquals("0102", assertIs<ActivityFileAssembler.Result.Complete>(a.add(part(2, 2, "02"))).bytes.toHex())
    }
}
