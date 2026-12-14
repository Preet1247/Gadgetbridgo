package dev.wearbridge.device.zeppos

import dev.wearbridge.core.model.Alarm
import dev.wearbridge.core.model.CallState
import dev.wearbridge.core.model.ChargingState
import dev.wearbridge.core.model.DeviceEvent
import dev.wearbridge.core.model.IncomingCall
import dev.wearbridge.core.model.WearNotification
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import dev.wearbridge.core.protocol.bytes.hexToBytes
import dev.wearbridge.core.protocol.bytes.toHex
import dev.wearbridge.device.zeppos.services.ZeppOsAlarms
import dev.wearbridge.device.zeppos.services.ZeppOsBattery
import dev.wearbridge.device.zeppos.services.ZeppOsConnection
import dev.wearbridge.device.zeppos.services.ZeppOsFindDevice
import dev.wearbridge.device.zeppos.services.ZeppOsNotifications
import dev.wearbridge.device.zeppos.services.ZeppOsNotifications.Capabilities
import dev.wearbridge.device.zeppos.services.ZeppOsServicesList
import dev.wearbridge.device.zeppos.services.ZeppOsTime
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Expected bytes are assembled by hand from the Gadgetbridge code cited in each codec, not produced
 * by the code under test.
 */
class ZeppOsServicesTest {
    private fun hex(s: String) = s.replace(" ", "").hexToBytes()
    private fun ascii(s: String) = s.toByteArray(Charsets.UTF_8).toHex()

    @Test
    fun servicesList() {
        assertEquals("03", ZeppOsServicesList.request.toHex())
        val entries = ZeppOsServicesList.parse(hex("04 0300 0f00 00 1e00 01 2900 07 ff"))
        assertEquals(
            listOf(
                ZeppOsServicesList.Entry(0x000f, false),
                ZeppOsServicesList.Entry(0x001e, true),
                ZeppOsServicesList.Entry(0x0029, null),
            ),
            entries,
        )
        assertFailsWith<ProtocolFormatException> { ZeppOsServicesList.parse(hex("04 0200 0f00 00")) }
        assertFailsWith<ProtocolFormatException> { ZeppOsServicesList.parse(hex("05 0000")) }
    }

    @Test
    fun connection() {
        assertEquals("01", ZeppOsConnection.mtuRequest.toHex())
        assertEquals("04", ZeppOsConnection.pingReply.toHex())
        assertEquals(ZeppOsConnection.Event.Mtu(247), ZeppOsConnection.parse(hex("02 f400")))
        assertEquals(ZeppOsConnection.Event.Ping, ZeppOsConnection.parse(hex("03")))
        assertEquals(ZeppOsConnection.Event.Other(0x09), ZeppOsConnection.parse(hex("09")))
        assertFailsWith<ProtocolFormatException> { ZeppOsConnection.parse(hex("02 f4")) }
    }

    @Test
    fun battery() {
        assertEquals("03", ZeppOsBattery.request.toHex())
        // 21 bytes in total, as Gadgetbridge expects; HuamiBatteryInfo's example record "0f 30 00 …".
        val full = ZeppOsBattery.parse(hex("04 0f 30 01" + "00".repeat(17)))
        assertEquals(48, full.levelPercent)
        assertEquals(ChargingState.CHARGING, full.state)
        assertEquals(ChargingState.DISCHARGING, ZeppOsBattery.parse(hex("04 00 64 00")).state)
        assertEquals(ChargingState.UNKNOWN, ZeppOsBattery.parse(hex("04 00 64 02")).state)
        assertEquals(ChargingState.UNKNOWN, ZeppOsBattery.parse(hex("04 00 05")).state)
        assertFailsWith<ProtocolFormatException> { ZeppOsBattery.parse(hex("04 00")) }
        assertFailsWith<ProtocolFormatException> { ZeppOsBattery.parse(hex("04 00 65 00")) }
        assertFailsWith<ProtocolFormatException> { ZeppOsBattery.parse(hex("04 00 c8 00")) }
        assertFailsWith<ProtocolFormatException> { ZeppOsBattery.parse(hex("03 00 30 00")) }
    }

    @Test
    fun findDevice() {
        assertEquals("03", ZeppOsFindDevice.findWatch(true).toHex())
        assertEquals("06", ZeppOsFindDevice.findWatch(false).toHex())
        assertEquals("1201", ZeppOsFindDevice.findPhoneAck.toHex())
        assertEquals("14", ZeppOsFindDevice.findPhoneStopped.toHex())
        assertEquals(ZeppOsFindDevice.Event.FindWatchAcknowledged, ZeppOsFindDevice.parse(hex("04")))
        assertEquals(ZeppOsFindDevice.Event.FindWatchStoppedOnWatch, ZeppOsFindDevice.parse(hex("07")))
        assertEquals(ZeppOsFindDevice.Event.FindPhoneStart, ZeppOsFindDevice.parse(hex("11")))
        assertEquals(ZeppOsFindDevice.Event.FindPhoneStop, ZeppOsFindDevice.parse(hex("13")))
        assertEquals(ZeppOsFindDevice.Event.FindPhoneMode(ring = true), ZeppOsFindDevice.parse(hex("15 01")))
        assertEquals(ZeppOsFindDevice.Event.FindPhoneMode(ring = false), ZeppOsFindDevice.parse(hex("15 00")))
        assertFailsWith<ProtocolFormatException> { ZeppOsFindDevice.parse(hex("15")) }
    }

    @Test
    fun alarmCommands() {
        val days = Alarm.daysMask(listOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY))
        assertEquals(0x11, days)
        val alarm = Alarm(id = 2, hour = 7, minute = 30, enabled = true, repeatDays = days, smartWakeup = true)
        assertEquals(hex("03 01 05 02 07 1e 11 0000000000").toHex(), ZeppOsAlarms.set(alarm).toHex())
        assertEquals(
            hex("03 01 00 09 00 00 00 0000000000").toHex(),
            ZeppOsAlarms.set(Alarm(id = 9, hour = 0, minute = 0, enabled = false)).toHex(),
        )
        assertEquals("050102", ZeppOsAlarms.delete(2).toHex())
        assertEquals("09", ZeppOsAlarms.request.toHex())
        assertFailsWith<IllegalArgumentException> { ZeppOsAlarms.set(alarm.copy(id = 10)) }
        assertFailsWith<IllegalArgumentException> { ZeppOsAlarms.set(alarm.copy(id = null)) }
        assertFailsWith<IllegalArgumentException> { ZeppOsAlarms.delete(-1) }
    }

    @Test
    fun alarmReplies() {
        // Record layout from ZeppOsAlarmsService.parseAlarm; the last five bytes are not read.
        val list = ZeppOsAlarms.parse(hex("0a 02" + "05 02 07 1e 11 00 00 00 01 00" + "00 09 17 3b 00 aa bb cc dd ee"))
        assertEquals(
            ZeppOsAlarms.Event.Alarms(
                listOf(
                    Alarm(id = 2, hour = 7, minute = 30, enabled = true, repeatDays = 0x11, smartWakeup = true),
                    Alarm(id = 9, hour = 23, minute = 59, enabled = false),
                ),
            ),
            list,
        )
        assertEquals(ZeppOsAlarms.Event.Alarms(emptyList()), ZeppOsAlarms.parse(hex("0a 00")))
        assertFailsWith<ProtocolFormatException> { ZeppOsAlarms.parse(hex("0a 01 0502071e11000000")) }
        assertFailsWith<ProtocolFormatException> { ZeppOsAlarms.parse(hex("0a 01 05 02 18 00 00 0000000000")) }
        assertFailsWith<ProtocolFormatException> { ZeppOsAlarms.parse(hex("0a 01 05 0a 07 00 00 0000000000")) }
        assertFailsWith<ProtocolFormatException> { ZeppOsAlarms.parse(hex("0a 01 05 02 07 00 80 0000000000")) }
        assertEquals(ZeppOsAlarms.Event.Ack(0x04, 0x01), ZeppOsAlarms.parse(hex("04 01")))
        assertEquals(ZeppOsAlarms.Event.Ack(0x06, null), ZeppOsAlarms.parse(hex("06")))
        assertEquals(ZeppOsAlarms.Event.ChangedOnWatch, ZeppOsAlarms.parse(hex("0f")))
    }

    private val note = WearNotification(
        id = 0x01020304,
        sourcePackage = "org.example.chat",
        sourceAppName = "Chat",
        title = "Ann",
        body = "Hi",
        postedAtEpochMs = 0,
    )

    @Test
    fun showNotification() {
        val base = "03 04030201 fa 00" + ascii("org.example.chat") + "00" + ascii("Ann") + "00" +
            ascii("Hi") + "00" + ascii("Chat") + "00" + "00"
        assertEquals(hex(base).toHex(), ZeppOsNotifications.show(note, Capabilities.UNKNOWN).toHex())
        assertEquals(hex(base).toHex(), ZeppOsNotifications.show(note, Capabilities(4, false, false)).toHex())
        // Version 5: silent byte; picture flag and key only when the watch supports them.
        assertEquals(hex(base + "00").toHex(), ZeppOsNotifications.show(note, Capabilities(5, false, false)).toHex())
        assertEquals(hex(base + "00 00 00").toHex(), ZeppOsNotifications.show(note, Capabilities(5, true, true)).toHex())
        // Ids are unsigned on the wire.
        assertTrue(ZeppOsNotifications.show(note.copy(id = -1), Capabilities.UNKNOWN).toHex().startsWith("03ffffffff"))
    }

    @Test
    fun notificationTextIsSanitised() {
        val withNul = ZeppOsNotifications.show(note.copy(title = "A\u0000nn"), Capabilities.UNKNOWN)
        assertEquals(ZeppOsNotifications.show(note, Capabilities.UNKNOWN).toHex(), withNul.toHex())

        val long = "x".repeat(600)
        val bytes = ZeppOsNotifications.show(note.copy(body = long), Capabilities.UNKNOWN)
        assertTrue(bytes.toHex().contains(ascii("x".repeat(512)) + "00"))
        assertTrue(!bytes.toHex().contains(ascii("x".repeat(513))))

        // A surrogate pair straddling the limit is dropped whole, never split.
        val emoji = "😀"
        val cut = ZeppOsNotifications.truncate("x".repeat(511) + emoji, 512)
        assertEquals("x".repeat(511), cut)
        assertEquals("x".repeat(510) + emoji, ZeppOsNotifications.truncate("x".repeat(510) + emoji + "y", 512))
    }

    @Test
    fun removeAndCall() {
        assertEquals("0304030201fa020000000000", ZeppOsNotifications.remove(0x01020304).toHex())
        assertEquals(12, ZeppOsNotifications.remove(1).size)

        val ringing = ZeppOsNotifications.call(IncomingCall("Ann", "123"), CallState.RINGING)
        assertEquals(hex("03 00000000 03 00 00" + ascii("Ann") + "00 0000" + ascii("123") + "00 00").toHex(), ringing.toHex())
        val ended = ZeppOsNotifications.call(null, CallState.ENDED)
        assertEquals("030000000003020000" + "0000" + "00" + "00", ended.toHex())
        assertEquals(0x02, ZeppOsNotifications.call(null, CallState.ANSWERED)[6].toInt())
    }

    @Test
    fun notificationRepliesFromWatch() {
        assertEquals(
            ZeppOsNotifications.Event.CapabilitiesReported(Capabilities(5, supportsPictures = true, supportsKey = false)),
            ZeppOsNotifications.parse(hex("02 05 6400 01 01 0200 aabb 01 00")),
        )
        assertEquals(
            ZeppOsNotifications.Event.CapabilitiesReported(Capabilities(4, false, false)),
            ZeppOsNotifications.parse(hex("02 04 6400 01 01 0000")),
        )
        assertEquals(
            ZeppOsNotifications.Event.CapabilitiesReported(Capabilities(3, false, false)),
            ZeppOsNotifications.parse(hex("02 03")),
        )
        assertFailsWith<ProtocolFormatException> { ZeppOsNotifications.parse(hex("02 05 6400 01 01 0300 aabb")) }
        assertFailsWith<ProtocolFormatException> { ZeppOsNotifications.parse(hex("02 05 6400 01 01 0000 01")) }

        assertEquals(
            ZeppOsNotifications.Event.FromWatch(DeviceEvent.NotificationDismissed(0x01020304)),
            ZeppOsNotifications.parse(hex("05 03 04030201")),
        )
        assertEquals(
            ZeppOsNotifications.Event.FromWatch(DeviceEvent.CallAction(DeviceEvent.CallAction.Action.MUTE)),
            ZeppOsNotifications.parse(hex("05 02")),
        )
        assertEquals(
            ZeppOsNotifications.Event.FromWatch(DeviceEvent.CallAction(DeviceEvent.CallAction.Action.REJECT)),
            ZeppOsNotifications.parse(hex("05 01")),
        )
        assertFailsWith<ProtocolFormatException> { ZeppOsNotifications.parse(hex("05 03 0403")) }
        assertEquals(ZeppOsNotifications.Event.ReplyIgnored, ZeppOsNotifications.parse(hex("04 04030201") + ascii("ok").hexToBytes()))
        assertEquals(ZeppOsNotifications.Event.Other(0x10), ZeppOsNotifications.parse(hex("10")))
    }

    @Test
    fun currentTime() {
        // Monday 14 December 2026, 11:15:30 in Berlin (UTC+1): 4 quarter hours.
        val winter = ZeppOsTime.currentTime(Instant.parse("2026-12-14T10:15:30Z"), ZoneId.of("Europe/Berlin"))
        assertEquals("ea070c0e0b0f1e" + "01" + "0008" + "04", winter.toHex())
        assertEquals(ZeppOsTime.SIZE, winter.size)
        // Sunday 5 July 2026 in Berlin (UTC+2 with DST): day 0, 8 quarter hours.
        val summer = ZeppOsTime.currentTime(Instant.parse("2026-07-05T08:00:00Z"), ZoneId.of("Europe/Berlin"))
        assertEquals("ea0707050a0000" + "00" + "0008" + "08", summer.toHex())
        // Negative and half-hour offsets: St John's is UTC-3:30 in winter (-14), Kolkata UTC+5:30 (22).
        assertEquals(0xF2.toByte(), ZeppOsTime.currentTime(Instant.parse("2026-12-14T10:00:00Z"), ZoneId.of("America/St_Johns"))[10])
        assertEquals(22.toByte(), ZeppOsTime.currentTime(Instant.parse("2026-12-14T10:00:00Z"), ZoneId.of("Asia/Kolkata"))[10])
    }

    @Test
    fun parsersRejectGarbageOnlyWithProtocolFormatException() {
        val rnd = Random(20261214)
        val parsers: List<(ByteArray) -> Unit> = listOf(
            { ZeppOsServicesList.parse(it) },
            { ZeppOsConnection.parse(it) },
            { ZeppOsBattery.parse(it) },
            { ZeppOsFindDevice.parse(it) },
            { ZeppOsAlarms.parse(it) },
            { ZeppOsNotifications.parse(it) },
        )
        repeat(20_000) {
            val size = rnd.nextInt(0, 40)
            val input = rnd.nextBytes(size)
            // Bias the first byte towards real command values so deeper branches run.
            if (size > 0 && rnd.nextBoolean()) input[0] = listOf(0x02, 0x03, 0x04, 0x05, 0x0a, 0x15).random(rnd).toByte()
            for (p in parsers) {
                try {
                    p(input)
                } catch (_: ProtocolFormatException) {
                    // expected for malformed input
                }
            }
        }
    }
}
