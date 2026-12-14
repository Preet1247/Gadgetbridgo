package dev.wearbridge.device.xiaomi.activity

import dev.wearbridge.core.model.SleepStage
import dev.wearbridge.core.model.SleepStageSpan
import dev.wearbridge.core.protocol.bytes.ByteWriter
import dev.wearbridge.core.protocol.bytes.Crc
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sleep-details files (ACTIVITY / 0x08), hand-built from the layout in GB's SleepDetailsParser.java
 * as summarised in docs/research/XIAOMI_PROTOCOL.md §5.7. GB has no test vectors for this parser.
 */
class SleepDetailsParserTest {
    private val bed = 1_700_000_000L
    private val wake = bed + 7 * 3600

    private fun id(version: Int, detail: Int = XiaomiActivityFileId.DETAIL_DETAILS) =
        XiaomiActivityFileId(bed, 4, version, type = 0, subtype = XiaomiActivityFileId.SUBTYPE_ACTIVITY_SLEEP, detailType = detail)

    /** `id | 0x00 pad | body | CRC-32 LE`. */
    private fun file(id: XiaomiActivityFileId, body: ByteArray): ByteArray {
        val content = ByteWriter().bytes(id.encode()).u8(0).bytes(body).toByteArray()
        return ByteWriter().bytes(content).u32le(Crc.crc32(content)).toByteArray()
    }

    /** `FB FA FC FF | 17 | u64 LE time | parity | type | u16 BE length | data`. */
    private fun packet(type: Int, time: Long, data: ByteArray, declaredLength: Int = data.size): ByteArray = ByteWriter()
        .u8(0xFB).u8(0xFA).u8(0xFC).u8(0xFF)
        .u8(17)
        .u32le(time and 0xFFFF_FFFFL).u32le(time ushr 32)
        .u8(0)
        .u8(type)
        .u16be(declaredLength)
        .bytes(data)
        .toByteArray()

    /** Type 17 data: big-endian u16 per entry, stage in the top nibble, minutes in the low 12 bits. */
    private fun stages(vararg entries: Pair<Int, Int>): ByteArray {
        val w = ByteWriter()
        entries.forEach { (stage, minutes) -> w.u16be((stage shl 12) or minutes) }
        return w.toByteArray()
    }

    /** Type 16 data: 1 byte, five u16 BE durations, 2 bytes = 13 bytes. */
    private val summary = ByteWriter().u8(0x12).u16be(400).u16be(10).u16be(230).u16be(30).u16be(90).u8(0x14).u8(0).toByteArray()

    private fun parse(id: XiaomiActivityFileId, body: ByteArray) = assertNotNull(SleepDetailsParser.parse(id, file(id, body)))

    private fun session(id: XiaomiActivityFileId, body: ByteArray) =
        assertIs<ParsedActivityFile.Imported>(XiaomiActivityParsers.parse(id, file(id, body))).data.sleep.singleOrNull()

    private val expectedNight = listOf(
        SleepStageSpan(SleepStage.LIGHT, bed, bed + 3600),
        SleepStageSpan(SleepStage.DEEP, bed + 3600, bed + 9000),
        SleepStageSpan(SleepStage.REM, bed + 9000, bed + 10_800),
        SleepStageSpan(SleepStage.AWAKE, bed + 10_800, bed + 11_400),
        SleepStageSpan(SleepStage.LIGHT, bed + 11_400, wake),
    )

    @Test
    fun `version 2 with heart rate and SpO2 blocks, data-less, summary, RR and two stage packets`() {
        val body = ByteWriter()
            .u8(0x30) // header: bit 5 heart-rate block, bit 4 SpO2 block
            .u8(0) // "isAwake"
            .u32le(bed).u32le(wake)
            .u16le(60).u16le(3).u32le(bed).bytes(byteArrayOf(61, 62, 63)) // HR: unit, count, first time, 3 x u8
            .u16le(60).u16le(0) // SpO2: no samples, so no first time
            .bytes(packet(16, bed, summary))
            .bytes(packet(1, bed * 1000, byteArrayOf(80, 81, 79, 82))) // RR intervals, ignored
            // "Fall asleep": no data whatever the length says. Reading 5 bytes would eat the next magic.
            .bytes(packet(2, bed, ByteArray(0), declaredLength = 5))
            .bytes(packet(17, bed, stages(1 to 60, 2 to 90, 3 to 30)))
            .bytes(byteArrayOf(0x00, 0x11, 0x22)) // garbage before the next magic
            .bytes(packet(17, bed + 180 * 60, stages(0 to 10, 1 to 230)))
            .toByteArray()
        val parsed = parse(id(2), body)
        assertEquals(bed, parsed.bedTimeEpochSec)
        assertEquals(wake, parsed.wakeupTimeEpochSec)
        assertEquals(1, parsed.rrPackets)
        assertEquals(false, parsed.stagesTruncated)
        assertEquals(5, parsed.stages.size)
        val night = assertNotNull(session(id(2), body))
        assertEquals(bed, night.startEpochSec)
        assertEquals(wake, night.endEpochSec)
        assertEquals(expectedNight, night.stages)
        assertEquals((7 * 60 - 10) * 60L, night.totalSleepSec)
    }

    @Test
    fun `from version 4 the block bits move down by one and a quality byte follows the times`() {
        val body = ByteWriter()
            .u8(0x20 or 0x10 or 0x04) // bit 5: not a block flag in v4; bit 4 heart rate; bit 2 snore
            .u8(1)
            .u32le(bed).u32le(wake)
            .u8(77) // sleep quality
            .u16le(60).u16le(2).u32le(bed).bytes(byteArrayOf(55, 56)) // HR
            .u16le(60).u16le(2).u32le(bed).bytes(ByteArray(8) { 1 }) // snore: 2 x float32
            .bytes(packet(17, bed, stages(1 to 60, 2 to 90, 3 to 30, 0 to 10, 1 to 230)))
            .toByteArray()
        // GB picks SleepDetailsParser for any detail type; version 4 files were seen as SUMMARY.
        val night = assertNotNull(session(id(4, XiaomiActivityFileId.DETAIL_SUMMARY), body))
        assertEquals(expectedNight, night.stages)

        // Bit 3 is SpO2 (1-byte samples) in version 4 but snore (4-byte samples) in version 3: reading
        // 20 SpO2 samples as snore would skip 80 bytes and lose the stage packet.
        val spo2Only = ByteWriter()
            .u8(0x08).u8(0).u32le(bed).u32le(wake).u8(77)
            .u16le(60).u16le(20).u32le(bed).bytes(ByteArray(20) { 95 })
            .bytes(packet(17, bed, stages(1 to 60, 2 to 90, 3 to 30, 0 to 10, 1 to 230)))
            .toByteArray()
        assertEquals(expectedNight, assertNotNull(session(id(4), spo2Only)).stages)
    }

    @Test
    fun `before version 2 blocks have no first-sample time, and version 3 adds the snore block on bit 3`() {
        val v1 = ByteWriter()
            .u8(0x20).u8(0).u32le(bed).u32le(wake)
            .u16le(60).u16le(2).bytes(byteArrayOf(60, 61)) // HR without first time
            .bytes(packet(17, bed, stages(1 to 60)))
            .toByteArray()
        assertEquals(listOf(SleepStageSpan(SleepStage.LIGHT, bed, bed + 3600)), assertNotNull(session(id(1), v1)).stages)

        val v3 = ByteWriter()
            .u8(0x08).u8(0).u32le(bed).u32le(wake)
            .u16le(60).u16le(1).u32le(bed).bytes(ByteArray(4)) // snore, one float
            .bytes(packet(17, bed, stages(2 to 30)))
            .toByteArray()
        assertEquals(listOf(SleepStageSpan(SleepStage.DEEP, bed, bed + 1800)), assertNotNull(session(id(3), v3)).stages)

        // Version 2 ignores the snore bit.
        val v2 = ByteWriter().u8(0x08).u8(0).u32le(bed).u32le(wake).bytes(packet(17, bed, stages(3 to 15))).toByteArray()
        assertEquals(listOf(SleepStageSpan(SleepStage.REM, bed, bed + 900)), assertNotNull(session(id(2), v2)).stages)
    }

    @Test
    fun `a negative block count skips nothing, as with GB's signed read`() {
        val body = ByteWriter()
            .u8(0x20).u8(0).u32le(bed).u32le(wake)
            .u16le(60).u16le(0xFFFF) // count -1
            .bytes(packet(17, bed, stages(1 to 60)))
            .toByteArray()
        assertEquals(1, parse(id(2), body).stages.size)
    }

    @Test
    fun `a cut-short stage packet keeps bed and wake-up time but drops every stage, as GB does`() {
        val body = ByteWriter()
            .u8(0).u8(0).u32le(bed).u32le(wake)
            .bytes(packet(17, bed, stages(1 to 60)))
            .bytes(packet(17, bed + 3600, stages(2 to 30), declaredLength = 40))
            .toByteArray()
        val parsed = parse(id(2), body)
        assertTrue(parsed.stagesTruncated)
        assertTrue(parsed.stages.isEmpty())
        val night = assertNotNull(session(id(2), body))
        assertEquals(bed to wake, night.startEpochSec to night.endEpochSec)
        assertTrue(night.stages.isEmpty(), "stored as one 'stage unknown' span by the app")
    }

    @Test
    fun `a summary shorter than 13 bytes counts as cut short`() {
        val body = ByteWriter()
            .u8(0).u8(0).u32le(bed).u32le(wake)
            .bytes(packet(17, bed, stages(1 to 60)))
            .bytes(packet(16, bed, ByteArray(5)))
            .toByteArray()
        assertTrue(parse(id(2), body).stagesTruncated)
        assertTrue(parse(id(2), body).stages.isEmpty())
    }

    @Test
    fun `a packet header needs 17 bytes before the CRC`() {
        val stagePacket = packet(17, bed, stages(1 to 60))
        val body = ByteWriter()
            .u8(0).u8(0).u32le(bed).u32le(wake)
            .bytes(stagePacket)
            .bytes(byteArrayOf(0xFB.toByte(), 0xFA.toByte(), 0xFC.toByte(), 0xFF.toByte(), 17, 1, 2)) // magic, then 3 bytes
            .toByteArray()
        assertEquals(1, parse(id(2), body).stages.size)
        assertEquals(false, parse(id(2), body).stagesTruncated)
    }

    @Test
    fun `versions above 4 are unsupported and a truncated header is a format error`() {
        assertNull(SleepDetailsParser.parse(id(5), file(id(5), ByteArray(20))))
        assertIs<ParsedActivityFile.Unsupported>(XiaomiActivityParsers.parse(id(5), file(id(5), ByteArray(20))))
        assertFailsWith<ProtocolFormatException> { SleepDetailsParser.parse(id(2), file(id(2), ByteArray(6))) }
        // HR block announced but missing.
        val noBlock = ByteWriter().u8(0x20).u8(0).u32le(bed).u32le(wake).u16le(60).toByteArray()
        assertFailsWith<ProtocolFormatException> { SleepDetailsParser.parse(id(2), file(id(2), noBlock)) }
        // Version 0 is accepted, as by GB (it only rejects versions above 4).
        assertNotNull(SleepDetailsParser.parse(id(0), file(id(0), ByteWriter().u8(0).u8(0).u32le(bed).u32le(wake).toByteArray())))
    }

    @Test
    fun `impossible time ranges give no night`() {
        fun nightFor(b: Long, w: Long, vararg packets: ByteArray): Any? {
            val body = ByteWriter().u8(0).u8(0).u32le(b).u32le(w)
            packets.forEach { body.bytes(it) }
            return session(id(2), body.toByteArray())
        }
        assertNull(nightFor(bed, bed - 60), "wake-up before bed time")
        assertNull(nightFor(bed, bed + 25 * 3600), "more than 24 h")
        assertNull(nightFor(0, wake), "no bed time")
        assertNull(nightFor(bed, bed), "empty night")
        assertNotNull(nightFor(bed, bed, packet(17, bed, stages(1 to 30))), "stages make a night even without a wake-up time")
    }

    @Test
    fun `stages outside the night or at impossible times are ignored`() {
        val body = ByteWriter()
            .u8(0).u8(0).u32le(bed).u32le(wake)
            .bytes(packet(17, 1L shl 40, stages(1 to 60))) // not seconds since the epoch
            .bytes(packet(17, -5, stages(1 to 60)))
            .bytes(packet(17, bed - 2 * 24 * 3600, stages(2 to 60))) // two days early
            .bytes(packet(17, bed, stages(3 to 60)))
            .toByteArray()
        val parsed = parse(id(2), body)
        assertEquals(2, parsed.packetsWithBadTime)
        val night = assertNotNull(session(id(2), body))
        assertEquals(listOf(SleepStageSpan(SleepStage.REM, bed, bed + 3600)), night.stages)
        assertEquals(bed to wake, night.startEpochSec to night.endEpochSec)
    }

    @Test
    fun `overlapping entries are cut at the next one, the later of two at one time wins, and length is bounded`() {
        val sleepDetails = SleepDetailsFile(
            bedTimeEpochSec = bed, wakeupTimeEpochSec = wake, awakeFlag = 0,
            stages = listOf(
                SleepDetailsStage(bed, 1, 90), // runs into the next entry: cut at bed + 3600
                SleepDetailsStage(bed + 3600, 2, 30),
                SleepDetailsStage(bed + 3600, 3, 30), // same time: this one wins
                SleepDetailsStage(bed + 5400, 1, 0), // zero length: dropped
                SleepDetailsStage(wake, 0, 0xFFF), // 68 h awake: cut at the stage window (12 h after wake-up)
            ),
            stagesTruncated = false, rrPackets = 0, packetsWithBadTime = 0,
        )
        val night = assertNotNull(XiaomiActivityParsers.toSleepSession(sleepDetails))
        assertEquals(
            listOf(
                SleepStageSpan(SleepStage.LIGHT, bed, bed + 3600),
                SleepStageSpan(SleepStage.REM, bed + 3600, bed + 5400),
                SleepStageSpan(SleepStage.AWAKE, wake, wake + XiaomiActivityParsers.STAGE_WINDOW_SEC),
            ),
            night.stages,
        )
        assertEquals(wake + XiaomiActivityParsers.STAGE_WINDOW_SEC, night.endEpochSec)
    }

    @Test
    fun `stage values map as GB decodes them, and not sleeping and unknown values are not sleep`() {
        assertEquals(
            listOf(SleepStage.AWAKE, SleepStage.LIGHT, SleepStage.DEEP, SleepStage.REM, SleepStage.AWAKE, SleepStage.AWAKE, SleepStage.AWAKE),
            listOf(0, 1, 2, 3, 4, 5, 15).map(XiaomiActivityParsers::detailsStageOf),
        )
    }
}
