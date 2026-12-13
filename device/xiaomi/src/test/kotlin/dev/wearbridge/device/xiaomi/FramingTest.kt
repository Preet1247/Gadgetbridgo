package dev.wearbridge.device.xiaomi

import dev.wearbridge.core.protocol.bytes.Crc
import dev.wearbridge.core.protocol.bytes.hexToBytes
import dev.wearbridge.core.protocol.bytes.toHex
import dev.wearbridge.device.xiaomi.spp.ParseResult
import dev.wearbridge.device.xiaomi.spp.SppV1
import dev.wearbridge.device.xiaomi.spp.SppV2
import dev.wearbridge.device.xiaomi.spp.StreamDeframer
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class FramingTest {
    @Test
    fun `v1 version request matches the documented layout`() {
        // BA DC FE | ch 0 | flags 0xC0 (flag + needsResponse) | len 3 | opcode 0 | serial 0 | type 0 | EF
        assertEquals("badcfe00c003000000 00ef".replace(" ", ""), SppV1.versionRequest().toHex())
    }

    @Test
    fun `v1 round trip`() {
        val p = SppV1.Packet(SppV1.CHANNEL_PROTO_TX, true, false, SppV1.OPCODE_SEND, 42, SppV1.DATA_TYPE_ENCRYPTED, "0102030405".hexToBytes())
        val enc = SppV1.encode(p)
        assertEquals(SppV1.OVERHEAD + 5, enc.size)
        val r = SppV1.parse(enc)
        assertIs<ParseResult.Complete<SppV1.Packet>>(r)
        assertEquals(p, r.value)
        assertEquals(enc.size, r.size)
        assertEquals(ParseResult.Incomplete, SppV1.parse(enc.copyOf(enc.size - 1)))
        assertEquals(ParseResult.Invalid, SppV1.parse(enc.copyOf().also { it[enc.size - 1] = 0 }))
    }

    @Test
    fun `v2 checksum is crc16 arc and matches the python port of gadgetbridge`() {
        val pt = "WearBridge CCM test payload ".toByteArray() + byteArrayOf(0, 1, 2)
        assertEquals(0x6FB2, Crc.crc16Arc(pt))
        val enc = SppV2.encode(SppV2.Packet(SppV2.TYPE_DATA, 5, pt))
        assertEquals("a5a50305", enc.copyOfRange(0, 4).toHex())
        assertEquals("1f00b26f", enc.copyOfRange(4, 8).toHex()) // len 31 LE, crc LE
    }

    @Test
    fun `v2 corrupt packets are skipped without losing alignment`() {
        val good = SppV2.encode(SppV2.Packet(SppV2.TYPE_DATA, 1, "aabbcc".hexToBytes()))
        val bad = good.copyOf().also { it[9] = 0 }
        val d = StreamDeframer(SppV2::parse, SppV2.PREAMBLE[0])
        val out = d.feed(bad + good)
        assertEquals(1, out.size)
        assertEquals(1, d.corruptPackets)
    }

    @Test
    fun `gadgetbridge session config bytes are reproduced exactly`() {
        assertEquals("0101030001000002020000fc0302002000040210 27".replace(" ", ""),
            SppV2.SessionConfig.GADGETBRIDGE_START_REQUEST.toHex())
    }

    @Test
    fun `deframer reassembles arbitrary splits and skips garbage`() {
        val packets = (0 until 20).map { i ->
            SppV1.Packet(SppV1.CHANNEL_PROTO_RX, true, false, SppV1.OPCODE_SEND, i, SppV1.DATA_TYPE_PLAIN, ByteArray(i * 13) { (it + i).toByte() })
        }
        val stream = byteArrayOf(0x00, 0x13, 0xBA.toByte()) + packets.fold(ByteArray(0)) { acc, p -> acc + SppV1.encode(p) }
        val rnd = Random(7)
        repeat(20) {
            val d = StreamDeframer(SppV1::parse, SppV1.PREAMBLE[0])
            val got = mutableListOf<SppV1.Packet>()
            var pos = 0
            while (pos < stream.size) {
                val n = minOf(stream.size - pos, 1 + rnd.nextInt(40))
                got += d.feed(stream.copyOfRange(pos, pos + n))
                pos += n
            }
            assertEquals(packets, got)
        }
    }

    @Test
    fun `session config decode tolerates the quirky payload`() {
        val cfg = SppV2.SessionConfig.decode(SppV2.SessionConfig.GADGETBRIDGE_START_REQUEST)!!
        assertEquals(SppV2.SESSION_START_REQUEST, cfg.opCode)
        assertTrue(cfg.values.containsKey(SppV2.KEY_VERSION))
    }
}
