package dev.wearbridge.device.zeppos.activity

import dev.wearbridge.core.model.HealthMeasurement
import dev.wearbridge.core.model.MeasurementKind
import dev.wearbridge.core.protocol.bytes.ByteWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ZeppOsHistoryParserTest {
    private val start = 1_750_000_020L

    private fun spo2Record(time: Long, raw: Int) = ByteWriter().u32le(time).u8(raw).toByteArray() + ByteArray(60)

    @Test
    fun `type codes and order follow GB`() {
        // HuamiFetchDataType.java:20, 27, 26, 28; queued in HuamiSupport.java:1691, 1703, 1704, 1712.
        assertEquals(listOf(0x01, 0x13, 0x12, 0x25), ZeppOsHistoryType.entries.map { it.code })
        // GB checks the CRC for every kind but activity (FetchActivityOperation.java:133-138).
        assertFalse(ZeppOsHistoryType.ACTIVITY.checksCrc)
        assertTrue(ZeppOsHistoryType.entries.drop(1).all { it.checksCrc })
        assertEquals(ZeppOsHistoryType.entries.size, ZeppOsHistoryType.entries.map { it.cursorKey }.toSet().size)
        // The activity cursor key is unchanged, so cursors stored before this change still count.
        assertEquals("zeppos_activity_cursor", ZeppOsHistoryType.ACTIVITY.cursorKey)
    }

    @Test
    fun `automatic stress is one byte per minute and 0xFF is no reading`() {
        val bytes = byteArrayOf(10, 0xFF.toByte(), 101, 0, 100)
        val round = ZeppOsHistoryParser.parse(ZeppOsHistoryType.STRESS_AUTOMATIC, bytes, start)!!
        assertEquals(
            listOf(
                HealthMeasurement(MeasurementKind.STRESS, start, 10, automatic = true),
                HealthMeasurement(MeasurementKind.STRESS, start + 180, 0, automatic = true),
                HealthMeasurement(MeasurementKind.STRESS, start + 240, 100, automatic = true),
            ),
            round.data.measurements,
        )
        // GB's timestamp ends on the last byte's minute, whatever it held (FetchStressAutoOperation.java:82-85).
        assertEquals(start + 240, round.lastEpochSec)
        assertEquals(5, round.records)
        assertTrue(round.data.samples.isEmpty() && round.data.sleep.isEmpty())
        // A round of "no reading" bytes still moves past its minutes.
        val none = ZeppOsHistoryParser.parse(ZeppOsHistoryType.STRESS_AUTOMATIC, ByteArray(3) { 0xFF.toByte() }, start)!!
        assertEquals(emptyList(), none.data.measurements)
        assertEquals(start + 120, none.lastEpochSec)
    }

    @Test
    fun `manual stress is time and value records and the last record sets the cursor`() {
        val bytes = ByteWriter().u32le(start + 600).u8(55).u32le(start + 300).u8(200).toByteArray()
        val round = ZeppOsHistoryParser.parse(ZeppOsHistoryType.STRESS_MANUAL, bytes, start)!!
        assertEquals(listOf(HealthMeasurement(MeasurementKind.STRESS, start + 600, 55, automatic = false)), round.data.measurements)
        // GB moves its timestamp to every record in turn (FetchStressManualOperation.java:80): the last one wins.
        assertEquals(start + 300, round.lastEpochSec)
        assertEquals(2, round.records)
        // Not a multiple of 5 bytes: the round fails (:62-65).
        assertNull(ZeppOsHistoryParser.parse(ZeppOsHistoryType.STRESS_MANUAL, bytes.copyOf(7), start))
        // Times are unsigned (BLETypeConversions.toUnsigned, :73).
        val late = ZeppOsHistoryParser.parse(ZeppOsHistoryType.STRESS_MANUAL, ByteWriter().u32le(0xF000_0000L).u8(5).toByteArray(), start)!!
        assertEquals(0xF000_0000L, late.data.measurements.single().timestampEpochSec)
    }

    @Test
    fun `spo2 is a version byte and 65-byte records with the automatic flag in the top bit`() {
        val bytes = byteArrayOf(2) +
            spo2Record(start + 60, 0x80 or 97) +
            spo2Record(start + 120, 95) +
            spo2Record(start + 180, 0) + // 0: no reading
            spo2Record(start + 240, 0x80 or 101) // above 100: dropped
        val round = ZeppOsHistoryParser.parse(ZeppOsHistoryType.SPO2, bytes, start)!!
        assertEquals(
            listOf(
                HealthMeasurement(MeasurementKind.SPO2, start + 60, 97, automatic = true),
                HealthMeasurement(MeasurementKind.SPO2, start + 120, 95, automatic = false),
            ),
            round.data.measurements,
        )
        assertEquals(start + 240, round.lastEpochSec)
        assertEquals(4, round.records)
    }

    @Test
    fun `spo2 rounds with another version or size fail, and one without records keeps the start`() {
        val record = spo2Record(start + 60, 97)
        assertNull(ZeppOsHistoryParser.parse(ZeppOsHistoryType.SPO2, byteArrayOf(3) + record, start)) // FetchSpo2NormalOperation.java:68-72
        assertNull(ZeppOsHistoryParser.parse(ZeppOsHistoryType.SPO2, byteArrayOf(2) + record.copyOf(64), start)) // :61-64
        assertNull(ZeppOsHistoryParser.parse(ZeppOsHistoryType.SPO2, record, start)) // no version byte: 65 bytes
        assertNull(ZeppOsHistoryParser.parse(ZeppOsHistoryType.SPO2, ByteArray(0), start))
        // Only the version byte: GB stores nothing and its timestamp stays at the start.
        val empty = assertNotNull(ZeppOsHistoryParser.parse(ZeppOsHistoryType.SPO2, byteArrayOf(2), start))
        assertEquals(emptyList(), empty.data.measurements)
        assertEquals(start, empty.lastEpochSec)
        assertEquals(0, empty.records)
    }

    @Test
    fun `activity rounds still parse whole minutes only`() {
        val minute = byteArrayOf(1, 0, 12, 70, 0, 0, 0, 0)
        val round = ZeppOsHistoryParser.parse(ZeppOsHistoryType.ACTIVITY, minute + minute, start)!!
        assertEquals(2, round.data.samples.size)
        assertEquals(start + 60, round.lastEpochSec)
        assertEquals(emptyList(), round.data.measurements)
        assertNull(ZeppOsHistoryParser.parse(ZeppOsHistoryType.ACTIVITY, minute.copyOf(7), start))
    }

    @Test
    fun `measurements outside their scale cannot be built`() {
        for ((kind, bad) in listOf(MeasurementKind.SPO2 to 0, MeasurementKind.SPO2 to 101, MeasurementKind.STRESS to -1, MeasurementKind.STRESS to 101)) {
            assertTrue(runCatching { HealthMeasurement(kind, start, bad) }.isFailure, "$kind $bad")
        }
    }
}
