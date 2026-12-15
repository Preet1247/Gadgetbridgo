package dev.wearbridge.device.zeppos.activity

import dev.wearbridge.core.model.ActivitySample
import dev.wearbridge.core.model.SleepSession
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import dev.wearbridge.core.protocol.bytes.toHex
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

private fun String.hex(): ByteArray = replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

private fun epoch(iso: String): Long = Instant.parse(iso).epochSecond

/**
 * The fetch messages, with bytes worked out by hand from GB's layouts (see [ZeppOsFetch] for the
 * sources). The encoder and the decoder are checked against these constants, not against each other.
 */
class ZeppOsFetchTest {
    @Test
    fun `the start command carries local time in whole minutes and the offset in quarter hours`() {
        // 10:30:45 UTC is 12:30 in Berlin in June (UTC+2 = 8 quarter hours); seconds are written as 0.
        assertEquals(
            "01 01 e9 07 06 0f 0c 1e 00 08".hex().toHex(),
            ZeppOsFetch.startDateCommand(ZeppOsFetch.TYPE_ACTIVITY, epoch("2025-06-15T10:30:45Z"), ZoneId.of("Europe/Berlin")).toHex(),
        )
        // New York in January: UTC-5 = -20 quarter hours, written as a signed byte.
        assertEquals(
            "01 01 e9 07 01 0a 0a 00 00 ec".hex().toHex(),
            ZeppOsFetch.startDateCommand(ZeppOsFetch.TYPE_ACTIVITY, epoch("2025-01-10T15:00:00Z"), ZoneId.of("America/New_York")).toHex(),
        )
        // Half-hour offsets: Kolkata is UTC+5:30 = 22 quarter hours.
        assertEquals(
            "01 01 e9 07 03 01 05 1e 00 16".hex().toHex(),
            ZeppOsFetch.startDateCommand(ZeppOsFetch.TYPE_ACTIVITY, epoch("2025-03-01T00:00:00Z"), ZoneId.of("Asia/Kolkata")).toHex(),
        )
    }

    @Test
    fun `fetch and acknowledgement commands`() {
        assertEquals("02", ZeppOsFetch.fetchDataCommand().toHex())
        assertEquals("0301", ZeppOsFetch.ackCommand(keepOnWatch = false).toHex())
        assertEquals("0309", ZeppOsFetch.ackCommand(keepOnWatch = true).toHex())
    }

    @Test
    fun `start answers of 15 bytes, or 16 ending in 0, are read`() {
        val answer = "10 01 01 50 00 00 00 e9 07 06 0f 0c 1e 00 08".hex()
        val expected = ZeppOsFetch.Control.StartDate(1, 80, epoch("2025-06-15T10:30:00Z"))
        assertEquals(expected, ZeppOsFetch.parseControl(answer))
        assertEquals(expected, ZeppOsFetch.parseControl(answer + byteArrayOf(0)))
        // A negative offset is a signed byte: 10:00 at UTC-5 is 15:00 UTC.
        assertEquals(
            ZeppOsFetch.Control.StartDate(1, 0x01020304, epoch("2025-01-10T15:00:00Z")),
            ZeppOsFetch.parseControl("10 01 01 04 03 02 01 e9 07 01 0a 0a 00 00 ec".hex()),
        )
    }

    @Test
    fun `other start answer lengths and impossible dates are rejected`() {
        val answer = "10 01 01 50 00 00 00 e9 07 06 0f 0c 1e 00 08".hex()
        for (bad in listOf(answer.copyOf(14), answer + byteArrayOf(1), answer + byteArrayOf(0, 0))) {
            assertFailsWith<ProtocolFormatException>(bad.toHex()) { ZeppOsFetch.parseControl(bad) }
        }
        assertFailsWith<ProtocolFormatException> { ZeppOsFetch.parseControl("10 01 01 50 00 00 00 e9 07 0d 01 00 00 00 08".hex()) }
        assertFailsWith<ProtocolFormatException> { ZeppOsFetch.parseControl("10 01 01 50 00 00 00 e9 07 02 1e 00 00 00 08".hex()) }
    }

    @Test
    fun `a refused start is read from its status alone`() {
        assertEquals(ZeppOsFetch.Control.StartDate(2, 0, 0), ZeppOsFetch.parseControl("10 01 02".hex()))
    }

    @Test
    fun `end of data with and without a CRC, and the acknowledgement answer`() {
        assertEquals(ZeppOsFetch.Control.FetchDone(1, null), ZeppOsFetch.parseControl("10 02 01".hex()))
        assertEquals(ZeppOsFetch.Control.FetchDone(1, 0x12345678), ZeppOsFetch.parseControl("10 02 01 78 56 34 12".hex()))
        assertEquals(ZeppOsFetch.Control.FetchDone(1, 0xFFFFFFFFL), ZeppOsFetch.parseControl("10 02 01 ff ff ff ff".hex()))
        assertEquals(ZeppOsFetch.Control.FetchDone(4, null), ZeppOsFetch.parseControl("10 02 04".hex()))
        assertFailsWith<ProtocolFormatException> { ZeppOsFetch.parseControl("10 02 01 00".hex()) }
        assertEquals(ZeppOsFetch.Control.AckDone, ZeppOsFetch.parseControl("10 03 01".hex()))
    }

    @Test
    fun `anything that is not a known answer is rejected`() {
        for (bad in listOf("", "10", "10 01", "11 01 01", "10 04 01", "10 00 01")) {
            assertFailsWith<ProtocolFormatException>(bad) { ZeppOsFetch.parseControl(bad.hex()) }
        }
    }

    @Test
    fun `minutes are eight bytes each, one minute apart`() {
        val start = epoch("2025-06-15T10:30:00Z")
        val bytes = "01 14 1e 48 05 00 00 00  78 00 00 ff 07 01 02 03".hex()
        assertEquals(
            listOf(
                ZeppOsMinute(start, 1, 20, 30, 72, 0, 0, 0),
                ZeppOsMinute(start + 60, 120, 0, 0, 255, 1, 2, 3),
            ),
            ZeppOsActivityParser.minutes(bytes, start),
        )
        assertEquals(emptyList(), ZeppOsActivityParser.minutes(ByteArray(0), start))
        assertNull(ZeppOsActivityParser.minutes(ByteArray(7), start))
        assertNull(ZeppOsActivityParser.minutes(ByteArray(17), start))
    }

    @Test
    fun `heart rate is kept only inside GB's valid range`() {
        val minutes = listOf(255, 9, 10, 72, 250, 251, 0).mapIndexed { i, hr -> ZeppOsMinute(60L * i, 1, 0, i, hr, 0, 0, 0) }
        assertEquals(
            listOf(null, null, 10, 72, 250, null, null),
            ZeppOsActivityParser.samples(minutes).map(ActivitySample::heartRateBpm),
        )
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6), ZeppOsActivityParser.samples(minutes).map { it.steps })
    }

    @Test
    fun `runs of sleeping minutes become sessions without stages`() {
        val kinds = listOf(1, 120, 120, 1, 120, 120, 120)
        val minutes = kinds.mapIndexed { i, k -> ZeppOsMinute(1000 + 60L * i, k, 0, 0, 255, 0, 0, 0) }
        assertEquals(
            listOf(SleepSession(1060, 1180, emptyList()), SleepSession(1240, 1420, emptyList())),
            ZeppOsActivityParser.sleep(minutes),
        )
        // A gap in time splits a run even if both sides are asleep.
        val gap = listOf(ZeppOsMinute(0, 120, 0, 0, 0, 0, 0, 0), ZeppOsMinute(120, 120, 0, 0, 0, 0, 0, 0))
        assertEquals(listOf(SleepSession(0, 60, emptyList()), SleepSession(120, 180, emptyList())), ZeppOsActivityParser.sleep(gap))
        assertEquals(emptyList(), ZeppOsActivityParser.sleep(emptyList()))
    }
}
