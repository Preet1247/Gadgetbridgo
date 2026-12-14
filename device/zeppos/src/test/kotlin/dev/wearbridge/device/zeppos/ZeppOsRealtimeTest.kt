package dev.wearbridge.device.zeppos

import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import dev.wearbridge.core.protocol.bytes.hexToBytes
import dev.wearbridge.core.protocol.bytes.toHex
import dev.wearbridge.device.zeppos.services.ZeppOsHeartRate
import dev.wearbridge.device.zeppos.services.ZeppOsSteps
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** Expected bytes assembled by hand from the Gadgetbridge code cited in ZeppOsRealtime.kt. */
class ZeppOsRealtimeTest {
    private fun hex(s: String) = s.replace(" ", "").hexToBytes()

    @Test
    fun heartRateControl() {
        assertEquals("0401", ZeppOsHeartRate.realtime(ZeppOsHeartRate.Mode.START).toHex())
        assertEquals("0402", ZeppOsHeartRate.realtime(ZeppOsHeartRate.Mode.CONTINUE).toHex())
        assertEquals("0400", ZeppOsHeartRate.realtime(ZeppOsHeartRate.Mode.STOP).toHex())
        assertEquals(ZeppOsHeartRate.Event.Ack(0), ZeppOsHeartRate.parse(hex("05 00")))
        assertEquals(ZeppOsHeartRate.Event.Ack(null), ZeppOsHeartRate.parse(hex("05")))
        assertEquals(ZeppOsHeartRate.Event.FellAsleep, ZeppOsHeartRate.parse(hex("06 01")))
        assertEquals(ZeppOsHeartRate.Event.WokeUp, ZeppOsHeartRate.parse(hex("06 00")))
        assertEquals(ZeppOsHeartRate.Event.Other(0x06), ZeppOsHeartRate.parse(hex("06 07")))
        assertFailsWith<ProtocolFormatException> { ZeppOsHeartRate.parse(hex("06")) }
    }

    @Test
    fun heartRateMeasurementOnlyInGadgetbridgesForm() {
        assertEquals(72, ZeppOsHeartRate.parseMeasurement(hex("00 48")))
        assertEquals(200, ZeppOsHeartRate.parseMeasurement(hex("00 c8")))
        assertEquals(0, ZeppOsHeartRate.parseMeasurement(hex("00 00")))
        assertNull(ZeppOsHeartRate.parseMeasurement(hex("01 48 00")))
        assertNull(ZeppOsHeartRate.parseMeasurement(hex("00 48 00")))
        assertNull(ZeppOsHeartRate.parseMeasurement(hex("00")))
    }

    @Test
    fun steps() {
        assertEquals("03", ZeppOsSteps.request.toHex())
        assertEquals("0501", ZeppOsSteps.realtime(true).toHex())
        assertEquals("0500", ZeppOsSteps.realtime(false).toHex())
        // Record: unknown byte, steps u16 LE (0x1234 = 4660), then 10 bytes GB does not read.
        val record = "aa 3412 " + "ff".repeat(10)
        assertEquals(ZeppOsSteps.Event.Steps(4660), ZeppOsSteps.parse(hex("04 00 $record")))
        assertEquals(ZeppOsSteps.Event.Steps(4660), ZeppOsSteps.parse(hex("07 $record")))
        assertEquals(ZeppOsSteps.Event.Steps(65535), ZeppOsSteps.parse(hex("07 00 ffff " + "00".repeat(10))))
        assertFailsWith<ProtocolFormatException> { ZeppOsSteps.parse(hex("04 00 $record 00")) }
        assertFailsWith<ProtocolFormatException> { ZeppOsSteps.parse(hex("07 aa 3412")) }
        assertEquals(ZeppOsSteps.Event.RealtimeAck(0, true), ZeppOsSteps.parse(hex("06 00 01")))
        assertFailsWith<ProtocolFormatException> { ZeppOsSteps.parse(hex("06 00")) }
        assertEquals(ZeppOsSteps.Event.Other(0x09), ZeppOsSteps.parse(hex("09")))
    }

    @Test
    fun parsersRejectGarbageOnlyWithProtocolFormatException() {
        val rnd = Random(20261214)
        repeat(20_000) {
            val input = rnd.nextBytes(rnd.nextInt(0, 20))
            if (input.isNotEmpty() && rnd.nextBoolean()) input[0] = listOf(0x04, 0x05, 0x06, 0x07).random(rnd).toByte()
            for (p in listOf<(ByteArray) -> Unit>({ ZeppOsHeartRate.parse(it) }, { ZeppOsSteps.parse(it) })) {
                try {
                    p(input)
                } catch (_: ProtocolFormatException) {
                    // expected for malformed input
                }
            }
            ZeppOsHeartRate.parseMeasurement(input)
        }
    }
}
