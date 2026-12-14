package dev.wearbridge.device.xiaomi.ble

import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import dev.wearbridge.core.protocol.bytes.hexToBytes
import dev.wearbridge.core.protocol.bytes.toHex
import kotlin.math.ceil
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Known-answer tests for the BLE packet layer. Every expected value is derived by hand from
 * Gadgetbridge's XiaomiCharacteristic.java ("XC", snapshot a0948ee); the line is cited per case.
 */
class XiaomiBlePacketTest {
    private companion object {
        /** Integers up to 2^24 are exact in a float. */
        const val FLOAT_EXACT = 1 shl 24
    }

    @Test
    fun `control packets match the constants in gadgetbridge`() {
        // PAYLOAD_ACK = {0, 0, 3, 0} (XC:51).
        assertEquals("00000300", XiaomiBlePacket.ACK.toHex())
        // sendChunkStartAck: {0x00, 0x00, 0x01, 0x01} (XC:517-521).
        assertEquals("00000101", XiaomiBlePacket.START_ACK.toHex())
        // sendChunkEndAck: {0x00, 0x00, 0x01, 0x00} (XC:523-527).
        assertEquals("00000100", XiaomiBlePacket.END_ACK.toHex())
    }

    @Test
    fun `single packets are built as in sendNext`() {
        // XC:476-489: u16 0, type 2, then 2 + plaintext, or 1 + counter u16 LE + ciphertext.
        assertEquals("00000202" + "0801101a", XiaomiBlePacket.single(false, 7, "0801101a".hexToBytes()).toHex())
        assertEquals("00000201" + "3412" + "aabbccdd", XiaomiBlePacket.single(true, 0x1234, "aabbccdd".hexToBytes()).toHex())
        assertEquals("00000201" + "0100", XiaomiBlePacket.single(true, 1, ByteArray(0)).toHex())
    }

    @Test
    fun `chunked start, chunks and resend requests`() {
        // XC:461-465: u16 0, type 0, encrypted flag, u16 LE chunk count.
        assertEquals("000000010300", XiaomiBlePacket.chunkedStart(true, 3).toHex())
        assertEquals("000000000201", XiaomiBlePacket.chunkedStart(false, 0x0102).toHex())
        // XC:157-166: chunk i (0-based in GB) is written with index i + 1 and bytes [i*size, (i+1)*size).
        val payload = "00112233445566778899".hexToBytes()
        assertEquals("0100" + "001122", XiaomiBlePacket.chunk(payload, 1, 3).toHex())
        assertEquals("0200" + "334455", XiaomiBlePacket.chunk(payload, 2, 3).toHex())
        assertEquals("0400" + "99", XiaomiBlePacket.chunk(payload, 4, 3).toHex())
        assertFailsWith<IllegalArgumentException> { XiaomiBlePacket.chunk(payload, 5, 3) }
        assertFailsWith<IllegalArgumentException> { XiaomiBlePacket.chunk(payload, 0, 3) }
        // XC:194-200: 00 00 01 05 then the u16 LE indexes.
        assertEquals("00000105" + "0100" + "0302", XiaomiBlePacket.resendRequest(listOf(1, 0x0203)).toHex())
        assertEquals("00000105", XiaomiBlePacket.resendRequest(emptyList()).toHex())
        // XC:187: (maxWriteSize - 4) / 2 indexes fit in one request.
        assertEquals(120, XiaomiBlePacket.maxResendEntries(244))
        assertEquals(8, XiaomiBlePacket.maxResendEntries(20))
    }

    @Test
    fun `chunk count equals gadgetbridge's float ceiling for messages below 16 MiB`() {
        // XC:465: (short) Math.ceil(length / (float) (maxWriteSize - 2)). The integer form agrees for
        // every size a float holds exactly (< 2^24 bytes); sizes just below, at and above each boundary.
        for (maxWrite in listOf(20, 97, 182, 244, 509)) {
            val per = maxWrite - 2
            for (k in 1..0xFFFF) {
                for (size in intArrayOf(k * per - 1, k * per, k * per + 1)) {
                    if (size <= 0 || size >= FLOAT_EXACT) continue
                    val gb = ceil((size.toFloat() / per.toFloat()).toDouble()).toInt()
                    assertEquals(gb, XiaomiBlePacket.numChunks(size, maxWrite), "size $size, maxWrite $maxWrite")
                }
            }
        }
        // Above 2^24 bytes GB's float can announce one chunk fewer than its loop sends (XC:325);
        // WearBridge announces the exact count. Deliberate deviation, documented in the BLE report.
        val size = 16_777_645
        assertEquals(33_092, ceil((size.toFloat() / 507f).toDouble()).toInt())
        assertEquals(33_093, XiaomiBlePacket.numChunks(size, 509))
        // And GB's send loop (XC:325-327) writes exactly that many chunks.
        val payload = ByteArray(1000)
        val per = 242
        var sent = 0
        var i = 0
        while (i * per < payload.size) { sent++; i++ }
        assertEquals(sent, XiaomiBlePacket.numChunks(payload.size, 244))
    }

    @Test
    fun `chunking rule follows shouldWriteChunked`() {
        // XC:501-509: plaintext sets always chunk; encrypted sets when payload + 6 > maxWriteSize.
        assertTrue(XiaomiBlePacket.shouldChunk(encryptedSet = false, payloadSize = 1, maxWriteSize = 244))
        assertFalse(XiaomiBlePacket.shouldChunk(encryptedSet = true, payloadSize = 238, maxWriteSize = 244))
        assertTrue(XiaomiBlePacket.shouldChunk(encryptedSet = true, payloadSize = 239, maxWriteSize = 244))
        // Auth step 1 (27 bytes) on the encrypted set at the default ATT MTU of 23 must be chunked.
        assertTrue(XiaomiBlePacket.shouldChunk(encryptedSet = true, payloadSize = 27, maxWriteSize = 20))
    }

    @Test
    fun `decoder recognises every packet type`() {
        val chunk = assertIs<XiaomiBlePacket.Chunk>(XiaomiBlePacket.decode("0200aabb".hexToBytes()))
        assertEquals(2, chunk.index)
        assertContentEquals("aabb".hexToBytes(), chunk.data)
        // Index read as unsigned: GB would read 0xFFFF as -1 (XC:238).
        assertEquals(0xFFFF, assertIs<XiaomiBlePacket.Chunk>(XiaomiBlePacket.decode("ffff".hexToBytes())).index)
        assertEquals(XiaomiBlePacket.ChunkedStart(1, 0x0102), XiaomiBlePacket.decode("000000010201".hexToBytes()))
        val resend = assertIs<XiaomiBlePacket.ChunkedAck>(XiaomiBlePacket.decode("000001050100020003".hexToBytes()))
        assertEquals(5, resend.subtype)
        assertEquals(listOf(1, 2), resend.requestedChunks) // trailing odd byte ignored (XC:343-348)
        val single = assertIs<XiaomiBlePacket.Single>(XiaomiBlePacket.decode("00000201cafe".hexToBytes()))
        assertEquals(1, single.encryption)
        assertContentEquals("cafe".hexToBytes(), single.body)
        assertEquals(XiaomiBlePacket.Ack(0), XiaomiBlePacket.decode(XiaomiBlePacket.ACK))
        assertEquals(XiaomiBlePacket.Unknown(9), XiaomiBlePacket.decode("000009".hexToBytes()))
    }

    @Test
    fun `truncated packets are format errors`() {
        for (hex in listOf("", "00", "0000", "000000", "0000000001", "000001", "000002", "000003")) {
            assertFailsWith<ProtocolFormatException>(hex) { XiaomiBlePacket.decode(hex.hexToBytes()) }
        }
    }

    @Test
    fun `decoder throws nothing but format errors on random input`() {
        val rnd = Random(4242)
        repeat(20_000) {
            val bytes = ByteArray(rnd.nextInt(0, 12)).also(rnd::nextBytes)
            if (it % 2 == 0 && bytes.size >= 2) { bytes[0] = 0; bytes[1] = 0 }
            try {
                XiaomiBlePacket.decode(bytes)
            } catch (e: ProtocolFormatException) {
                // expected for short packets
            }
        }
    }
}
