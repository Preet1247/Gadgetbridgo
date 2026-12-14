package dev.wearbridge.device.zeppos.services

import java.time.Instant
import java.time.ZoneId

/**
 * The value Gadgetbridge writes to the standard Current Time characteristic (`0x2A2B`) on Zepp OS
 * watches. CONFIRMED-SOURCE: `J/service/devices/huami/zeppos/ZeppOsSupport.java:770-797` and
 * `J/service/btle/BLETypeConversions.java:346-353`.
 *
 * 11 bytes: year u16 LE, month, day, hour, minute, second, day of week with **Sunday = 0**, `00`,
 * `08`, and the UTC offset in quarter hours including DST. Gadgetbridge's comment: the watch rejects
 * the 10-byte GATT form with "Out of Range". The meaning of `00` and `08` is unknown (GB:
 * "Fractions256?", "Reason for change?").
 */
object ZeppOsTime {
    const val SIZE = 11

    fun currentTime(now: Instant, zone: ZoneId): ByteArray {
        val t = now.atZone(zone)
        val offsetSeconds = t.offset.totalSeconds
        return byteArrayOf(
            (t.year and 0xFF).toByte(),
            (t.year ushr 8).toByte(),
            t.monthValue.toByte(),
            t.dayOfMonth.toByte(),
            t.hour.toByte(),
            t.minute.toByte(),
            t.second.toByte(),
            (t.dayOfWeek.value % 7).toByte(),
            0x00,
            0x08,
            // Java int division, as Gadgetbridge: truncates toward zero.
            (offsetSeconds / (15 * 60)).toByte(),
        )
    }
}
