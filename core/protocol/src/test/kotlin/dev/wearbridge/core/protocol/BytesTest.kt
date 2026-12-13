package dev.wearbridge.core.protocol

import dev.wearbridge.core.protocol.bytes.ByteReader
import dev.wearbridge.core.protocol.bytes.ByteWriter
import dev.wearbridge.core.protocol.bytes.Crc
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import dev.wearbridge.core.protocol.bytes.hexToBytes
import dev.wearbridge.core.protocol.bytes.toHex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BytesTest {
    private val check = "123456789".toByteArray()

    @Test
    fun `crc check values match the catalogue`() {
        assertEquals(0xCBF43926L, Crc.crc32(check))
        assertEquals(0xBB3D, Crc.crc16Arc(check))
        assertEquals(0x29B1, Crc.crc16CcittFalse(check))
    }

    @Test
    fun `reader and writer agree on endianness`() {
        val w = ByteWriter().u8(0xA5).u16le(0x1234).u16be(0x1234).u32le(0xDEADBEEF).u32be(0x01020304)
        assertEquals("a53412123 4efbeadde01020304".replace(" ", ""), w.toByteArray().toHex())
        val r = ByteReader(w.toByteArray())
        assertEquals(0xA5, r.u8())
        assertEquals(0x1234, r.u16le())
        assertEquals(0x1234, r.u16be())
        assertEquals(0xDEADBEEF, r.u32le())
        assertEquals(0x01020304L, r.u32be())
        assertEquals(0, r.remaining)
        assertFailsWith<ProtocolFormatException> { r.u8() }
    }

    @Test
    fun `hex parsing tolerates separators`() {
        assertEquals("0a0bff", "0A:0b-FF".hexToBytes().toHex())
        assertEquals("00ff", "0x00ff".hexToBytes().toHex())
        assertFailsWith<IllegalArgumentException> { "abc".hexToBytes() }
        assertFailsWith<IllegalArgumentException> { "zz".hexToBytes() }
    }
}
