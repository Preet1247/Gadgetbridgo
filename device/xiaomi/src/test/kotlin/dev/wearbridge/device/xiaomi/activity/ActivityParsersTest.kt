package dev.wearbridge.device.xiaomi.activity

import dev.wearbridge.core.model.ActivitySample
import dev.wearbridge.core.model.HealthMeasurement
import dev.wearbridge.core.model.MeasurementKind
import dev.wearbridge.core.model.SleepStage
import dev.wearbridge.core.model.SleepStageSpan
import dev.wearbridge.core.protocol.bytes.ByteReader
import dev.wearbridge.core.protocol.bytes.ByteWriter
import dev.wearbridge.core.protocol.bytes.Crc
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import dev.wearbridge.core.protocol.bytes.hexToBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Gadgetbridge's XiaomiActivityParserTest has no vectors (it is an @Ignore'd helper that reads a
 * local file), so these buffers are hand-built from the layouts in GB's DailyDetailsParser,
 * XiaomiComplexActivityParser and SleepStagesParser; each one is explained inline.
 */
class ActivityParsersTest {
    private val start = 1_700_000_040L

    /** `id | 0x00 pad | body | CRC-32 LE`. */
    private fun file(id: XiaomiActivityFileId, body: ByteArray): ByteArray {
        val content = ByteWriter().bytes(id.encode()).u8(0).bytes(body).toByteArray()
        return ByteWriter().bytes(content).u32le(Crc.crc32(content)).toByteArray()
    }

    private fun dailyId(version: Int) = XiaomiActivityFileId(start, 4, version, type = 0, subtype = 0, detailType = 0)

    @Test
    fun `daily details v2 honours present groups, validity bits and the extra entry`() {
        // Header B0 80 C8 08, one nibble per group (high nibble first):
        //  g0=B steps group present, values 1 (extra flag) and 2 (steps) valid   -> u16
        //  g1=0 absent  g2=8 present, nothing valid -> u8  g3=0 absent
        //  g4=C heart rate present and valid -> u8      g5=8 present -> u8   g6=0 absent
        //  g7=8 the "extra entry" group, read only when bit 14 of g0 is set -> u8
        val body = (
            "b080c808" + // header
                "2540 aa 48 11 99" + // 0x4025: extra bit + 37 steps | g2 | HR 72 | g5 | extra
                "0080 00 00 00" + // 0x8000: unknown bit 15, 0 steps | g2 | HR 0 | g5 (no extra)
                "ff3f 01 fa 02" // 0x3FFF: 16383 steps | g2 | HR 250 | g5
            ).hexToBytes()
        val records = DailyDetailsParser.parse(dailyId(2), file(dailyId(2), body))!!
        assertEquals(
            listOf(
                DailyDetailsRecord(start, 37, 72),
                DailyDetailsRecord(start + 60, 0, 0),
                DailyDetailsRecord(start + 120, 16383, 250),
            ),
            records,
        )
        // Heart rate 0 is not a reading (GB chart bounds 10..250); 0 steps is a value.
        assertEquals(
            listOf(ActivitySample(start, 37, 72), ActivitySample(start + 60, 0, null), ActivitySample(start + 120, 16383, 250)),
            XiaomiActivityParsers.toSamples(records),
        )
    }

    @Test
    fun `daily details v3 and v4 read spo2 and stress and read past light and body momentum`() {
        // v3 header BC 08 C0 8C C0: g0=B steps, g1=C "calories" u8, g2=0, g3=8 u16, g4=C heart rate,
        // g5=0, g6=8 u16, g7=C SpO2 u8, g8=C stress u8, g9=0. Stress 0xFF is "none" (GB :148).
        val v3 = "bc08c08cc0" + "b004 3f 3412 55 0000 62 28" + "0100 3f 3412 56 0000 62 ff"
        assertEquals(
            listOf(DailyDetailsRecord(start, 1200, 0x55, spo2 = 98, stress = 40), DailyDetailsRecord(start + 60, 1, 0x56, spo2 = 98, stress = null)),
            DailyDetailsParser.parse(dailyId(3), file(dailyId(3), v3.hexToBytes())),
        )
        // v4 header BC 08 80 8C C8 80: as v3 but g4=8 (heart rate present, NOT valid) and, with no
        // extra entry, g9=8 "light value" u16 and g10=8 "body momentum" u16.
        val v4 = "bc08808cc880" + "b004 3f 3412 55 0000 62 28 1000 2000"
        assertEquals(
            listOf(DailyDetailsRecord(start, 1200, null, spo2 = 98, stress = 40)),
            DailyDetailsParser.parse(dailyId(4), file(dailyId(4), v4.hexToBytes())),
        )
        // v3 header with SpO2 and stress present but NOT valid (g7=8, g8=8): bytes read, values ignored.
        val notValid = "bc08c08880" + "b004 3f 3412 55 0000 62 28"
        assertEquals(
            listOf(DailyDetailsRecord(start, 1200, 0x55)),
            DailyDetailsParser.parse(dailyId(3), file(dailyId(3), notValid.hexToBytes())),
        )
        // v1 uses the v2 layout.
        assertEquals(1, DailyDetailsParser.parse(dailyId(1), file(dailyId(1), "b080c808 2500 aa 48 11".hexToBytes()))!!.size)
    }

    @Test
    fun `spo2 and stress readings keep 1 to 100 and carry no automatic flag`() {
        val records = listOf(
            DailyDetailsRecord(start, 10, null, spo2 = 98, stress = 40),
            DailyDetailsRecord(start + 60, 10, null, spo2 = 0, stress = 0), // 0: GB shows neither
            DailyDetailsRecord(start + 120, 10, null, spo2 = 101, stress = 101), // above the scale
            DailyDetailsRecord(start + 180, 10, null, spo2 = 100, stress = 1),
            DailyDetailsRecord(start + 240, 10, null),
        )
        assertEquals(
            listOf(
                HealthMeasurement(MeasurementKind.SPO2, start, 98),
                HealthMeasurement(MeasurementKind.STRESS, start, 40),
                HealthMeasurement(MeasurementKind.SPO2, start + 180, 100),
                HealthMeasurement(MeasurementKind.STRESS, start + 180, 1),
            ),
            XiaomiActivityParsers.toMeasurements(records),
        )
        // The file parser hands them over with the samples.
        val v3 = "bc08c08cc0" + "b004 3f 3412 55 0000 62 28"
        val parsed = XiaomiActivityParsers.parse(dailyId(3), file(dailyId(3), v3.hexToBytes())) as ParsedActivityFile.Imported
        assertEquals(
            listOf(HealthMeasurement(MeasurementKind.SPO2, start, 98), HealthMeasurement(MeasurementKind.STRESS, start, 40)),
            parsed.data.measurements,
        )
    }

    @Test
    fun `daily details rejects truncated records, empty headers and unknown versions`() {
        // Second record cut after 3 bytes: GB throws (BufferUnderflowException) and stores nothing.
        val truncated = "b080c808 2540 aa 48 11 99 0080 00".hexToBytes()
        assertFailsWith<ProtocolFormatException> { DailyDetailsParser.parse(dailyId(2), file(dailyId(2), truncated)) }
        // No group present: every record would consume nothing (GB would loop forever).
        assertFailsWith<ProtocolFormatException> { DailyDetailsParser.parse(dailyId(2), file(dailyId(2), "00000000 01".hexToBytes())) }
        assertNull(DailyDetailsParser.parse(dailyId(5), file(dailyId(5), "b080c808".hexToBytes())))
        assertEquals(emptyList(), DailyDetailsParser.parse(dailyId(2), file(dailyId(2), "b080c808".hexToBytes())))
    }

    @Test
    fun `groups beyond the header are consumed and reported absent`() {
        // GB XiaomiComplexActivityParser.java:51-57. Header 8C: g0 present; g1 present, value 0 valid.
        val r = ByteReader("01 0203 04".hexToBytes())
        val g = NibbleGroupReader(byteArrayOf(0x8C.toByte()), r)
        g.startRecord()
        assertTrue(g.next(8))
        assertFalse(g.isValid(0))
        assertTrue(g.next(16))
        assertTrue(g.isValid(0)) // C = 0b1100: present, value 0 valid
        assertFalse(g.isValid(1))
        assertFalse(g.isValid(2))
        assertEquals(0x0302, g.value(0, 16))
        assertEquals(0x03, g.value(0, 8)) // bit fields count from the group's most significant bit
        assertFalse(g.next(8)) // beyond the header
        assertEquals(0, r.remaining)
    }

    private val bed = 1_700_000_000L
    private val wake = bed + 25_200

    private fun sleepFile(version: Int = 2, bedTime: Long = bed, wakeTime: Long = wake, stages: List<Pair<Long, Int>>, trailing: ByteArray = ByteArray(0)): Pair<XiaomiActivityFileId, ByteArray> {
        val id = XiaomiActivityFileId(bedTime, 4, version, type = 0, subtype = 3, detailType = 0)
        val body = ByteWriter()
            .bytes("ffff0000000000".hexToBytes()) // 7 unknown bytes ("always FF FF ...")
            .u16le(420) // total sleep minutes (s16)
            .u32le(bedTime) // bed time
            .u32le(wakeTime) // wake-up time
            .bytes("000000".hexToBytes()) // 3 unknown bytes
            .u16le(90).u16le(250).u16le(60).u16le(20) // deep, light, REM, awake minutes (s16 each)
            .u8(0) // 1 unknown byte
        stages.forEach { (t, s) -> body.u32le(t).u8(s) } // records: u32 timestamp | u8 stage
        body.bytes(trailing)
        return id to file(id, body.toByteArray())
    }

    @Test
    fun `sleep stages v2 summary and records`() {
        val records = listOf(bed - 300 to 3, bed + 1800 to 2, bed + 7200 to 4, bed + 9000 to 5, bed + 10_800 to 3, 0L to 2, wake to 5)
        val (id, bytes) = sleepFile(stages = records, trailing = "abcd".hexToBytes())
        val parsed = SleepStagesParser.parse(id, bytes)!!
        assertEquals(420, parsed.totalSleepMinutes)
        assertEquals(bed, parsed.bedTimeEpochSec)
        assertEquals(wake, parsed.wakeupTimeEpochSec)
        assertEquals(listOf(90, 250, 60, 20), listOf(parsed.deepMinutes, parsed.lightMinutes, parsed.remMinutes, parsed.awakeMinutes))
        assertEquals(records.map { SleepStageRecord(it.first, it.second) }, parsed.stages)
        assertEquals(2, parsed.trailingBytes) // the CRC is not read as a record

        val session = XiaomiActivityParsers.toSleepSession(parsed)!!
        assertEquals(bed - 300, session.startEpochSec) // a stage before the bed time widens the session
        assertEquals(wake, session.endEpochSec)
        assertEquals(
            listOf(
                SleepStageSpan(SleepStage.LIGHT, bed - 300, bed + 1800),
                SleepStageSpan(SleepStage.DEEP, bed + 1800, bed + 7200),
                SleepStageSpan(SleepStage.REM, bed + 7200, bed + 9000),
                SleepStageSpan(SleepStage.AWAKE, bed + 9000, bed + 10_800),
                SleepStageSpan(SleepStage.LIGHT, bed + 10_800, wake),
                // timestamp 0 is outside the plausibility window; the record at wake-up has no length
            ),
            session.stages,
        )
    }

    @Test
    fun `sleep stages without data, other versions and the stage mapping`() {
        val (noBedId, noBed) = sleepFile(bedTime = 0, stages = listOf(bed to 3))
        val empty = SleepStagesParser.parse(noBedId, noBed)!!
        assertFalse(empty.hasData)
        assertEquals(emptyList(), empty.stages)
        assertNull(XiaomiActivityParsers.toSleepSession(empty))

        val (v3Id, v3) = sleepFile(version = 3, stages = emptyList())
        assertNull(SleepStagesParser.parse(v3Id, v3))
        assertIs<ParsedActivityFile.Unsupported>(XiaomiActivityParsers.parse(v3Id, v3))

        // Without stage records the session is the bed-time/wake-up window.
        val (id, bytes) = sleepFile(stages = emptyList())
        val session = XiaomiActivityParsers.toSleepSession(SleepStagesParser.parse(id, bytes)!!)!!
        assertEquals(bed, session.startEpochSec)
        assertEquals(wake, session.endEpochSec)
        assertEquals(emptyList(), session.stages)

        // WearBridge limit: a corrupt header cannot make a night longer than a day (ParserFuzzTest).
        val (dayId, day) = sleepFile(wakeTime = bed + XiaomiActivityParsers.MAX_BED_TO_WAKE_SEC, stages = emptyList())
        assertEquals(bed + 86_400, XiaomiActivityParsers.toSleepSession(SleepStagesParser.parse(dayId, day)!!)!!.endEpochSec)
        val (longId, long) = sleepFile(wakeTime = bed + XiaomiActivityParsers.MAX_BED_TO_WAKE_SEC + 1, stages = emptyList())
        assertNull(XiaomiActivityParsers.toSleepSession(SleepStagesParser.parse(longId, long)!!))
        val (hugeId, huge) = sleepFile(bedTime = 16, wakeTime = 0xFFFF_FFFFL, stages = listOf(bed to 3))
        assertNull(XiaomiActivityParsers.toSleepSession(SleepStagesParser.parse(hugeId, huge)!!))

        assertEquals(
            listOf(SleepStage.AWAKE, SleepStage.AWAKE, SleepStage.DEEP, SleepStage.LIGHT, SleepStage.REM, SleepStage.AWAKE, SleepStage.AWAKE),
            listOf(0, 1, 2, 3, 4, 5, 255).map(XiaomiActivityParsers::stageOf),
        )
    }

    @Test
    fun `only daily details, sleep stages and sleep details are parsed`() {
        val unsupported = listOf(
            XiaomiActivityFileId(start, 4, 5, type = 0, subtype = 0, detailType = 1), // daily summary
            XiaomiActivityFileId(start, 4, 2, type = 0, subtype = 6, detailType = 0), // manual samples
            XiaomiActivityFileId(start, 4, 5, type = 0, subtype = 8, detailType = 0), // sleep details v5
            XiaomiActivityFileId(start, 4, 5, type = 1, subtype = 8, detailType = 1), // workout summary
            XiaomiActivityFileId(start, 4, 2, type = 1, subtype = 8, detailType = 2), // GPS track
            XiaomiActivityFileId(start, 4, 5, type = 0, subtype = 0, detailType = 0), // daily details v5
        )
        unsupported.forEach { id ->
            assertIs<ParsedActivityFile.Unsupported>(XiaomiActivityParsers.parse(id, file(id, ByteArray(16))), id.describe())
        }
        val daily = XiaomiActivityParsers.parse(dailyId(2), file(dailyId(2), "b080c808 2500 aa 48 11".hexToBytes()))
        assertEquals(listOf(ActivitySample(start, 37, 72)), assertIs<ParsedActivityFile.Imported>(daily).data.samples)
    }
}
