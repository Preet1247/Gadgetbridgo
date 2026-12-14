package dev.wearbridge.core.protocol

import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import dev.wearbridge.core.protocol.bytes.hexToBytes
import dev.wearbridge.core.protocol.bytes.toHex
import dev.wearbridge.core.protocol.proto.ProtoMessage
import dev.wearbridge.core.protocol.proto.proto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ProtoTest {
    @Test
    fun `encodes canonical protobuf examples`() {
        // From the protobuf encoding guide: field 1 = 150 -> 08 96 01
        assertEquals("089601", proto { int(1, 150) }.toHex())
        // field 2 = "testing" -> 12 07 74 65 73 74 69 6e 67
        assertEquals("120774657374696e67", proto { string(2, "testing") }.toHex())
        // negative int32 is sign-extended to 10 bytes
        assertEquals("08ffffffffffffffffff01", proto { int(1, -1) }.toHex())
        // zigzag: sint -1 -> 1
        assertEquals("0801", proto { sint(1, -1) }.toHex())
    }

    @Test
    fun `round trips nested messages and repeated fields`() {
        val bytes = proto {
            int(1, 2)
            int(2, 26)
            message(3) {
                bytes(1, "00112233".hexToBytes())
                bool(2, true)
            }
            packedInts(4, listOf(1, 300, 70000))
            int(5, 7)
            int(5, 8)
            fixed32(6, 0x12345678)
        }
        val m = ProtoMessage.parse(bytes)
        assertEquals(2, m.int(1))
        assertEquals(26, m.int(2))
        val inner = m.message(3)!!
        assertEquals("00112233", inner.bytes(1)!!.toHex())
        assertEquals(true, inner.bool(2))
        assertEquals(listOf(1L, 300L, 70000L), m.ints(4))
        assertEquals(listOf(7L, 8L), m.ints(5))
        assertEquals(0x12345678L, m.long(6))
    }

    @Test
    fun `rejects truncated input`() {
        // A length varint near Long.MAX_VALUE must not overflow the bounds check.
        assertFailsWith<ProtocolFormatException> { ProtoMessage.parse("0aFFFFFFFFFFFFFFFF7F00".hexToBytes()) }
        assertFailsWith<ProtocolFormatException> { ProtoMessage.parse("1205aabb".hexToBytes()) }
        assertFailsWith<ProtocolFormatException> { ProtoMessage.parse("0896".hexToBytes()) }
    }
}
