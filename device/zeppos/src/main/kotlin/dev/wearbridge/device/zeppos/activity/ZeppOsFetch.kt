package dev.wearbridge.device.zeppos.activity

import dev.wearbridge.core.model.ActivitySample
import dev.wearbridge.core.model.SleepSession
import dev.wearbridge.core.protocol.bytes.ByteReader
import dev.wearbridge.core.protocol.bytes.ByteWriter
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The Huami activity fetch as Gadgetbridge runs it for Zepp OS watches, on the fetch control
 * (`…0004`) and activity data (`…0005`) characteristics. Sources (CONFIRMED-SOURCE):
 * GB: service/devices/huami/operations/fetch/AbstractFetchOperation.java (AFO),
 * AbstractRepeatingFetchOperation.java (ARFO), FetchActivityOperation.java (FAO),
 * devices/huami/HuamiService.java (HS), zeppos/ZeppOsSupport.java (ZS);
 * docs/research/OTHER_PROTOCOLS.md §2.8. Implemented from those notes, not translated.
 *
 * ```
 * phone -> 0004: 01 | type | u16 LE year | month | day | hour | minute | second | tz (quarter hours)
 * 0004 -> phone: 10 01 | status | u32 LE length | u16 LE year | month | day | hour | minute | second | tz [| 00]
 * phone -> 0004: 02
 * 0005 -> phone: counter | data ...    (counter starts at 0 and goes up by one per packet)
 * 0004 -> phone: 10 02 | status [| u32 LE CRC-32]
 * phone -> 0004: 03 | 01 (the watch may drop the data) or 09 (keep it)
 * 0004 -> phone: 10 03 ...
 * ```
 */
object ZeppOsFetch {
    /** HS:221. */
    const val RESPONSE = 0x10

    /** HS:223. */
    const val SUCCESS = 0x01

    /** HS:224 (COMMAND_ACTIVITY_DATA_START_DATE). */
    const val CMD_START_DATE = 0x01

    /** HS:118 (COMMAND_FETCH_DATA). */
    const val CMD_FETCH_DATA = 0x02

    /** HS:122 (COMMAND_ACK_ACTIVITY_DATA). */
    const val CMD_ACK = 0x03

    /** GB: service/devices/huami/operations/fetch/HuamiFetchDataType.java:20 (ACTIVITY). */
    const val TYPE_ACTIVITY = 0x01

    /** AFO:328-331: "0x01 to ACK, mark as saved on phone (drop from band)". */
    const val ACK_DROP = 0x01

    /** AFO:328-331: "0x09 to ACK, but keep it marked as not saved". */
    const val ACK_KEEP = 0x09

    /** Bytes per minute on Zepp OS (ZS:1258-1260; FAO:149-160). */
    const val SAMPLE_SIZE = 8

    /**
     * Start-date command. GB writes the time in minutes by default (the "truncate" preference,
     * HuamiSupport.java:4274-4279), so the seconds byte is 0 (ZS:760-769); the last byte is the UTC
     * offset of [zone] at that time, DST included, in quarter hours (BLETypeConversions.java:346-352).
     */
    fun startDateCommand(type: Int, sinceEpochSec: Long, zone: ZoneId): ByteArray {
        val instant = Instant.ofEpochSecond(sinceEpochSec)
        val offset = zone.rules.getOffset(instant)
        val t = LocalDateTime.ofInstant(instant, offset)
        return ByteWriter()
            .u8(CMD_START_DATE).u8(type)
            .u16le(t.year).u8(t.monthValue).u8(t.dayOfMonth).u8(t.hour).u8(t.minute)
            .u8(0)
            .u8((offset.totalSeconds / 900) and 0xFF)
            .toByteArray()
    }

    fun fetchDataCommand(): ByteArray = byteArrayOf(CMD_FETCH_DATA.toByte())

    fun ackCommand(keepOnWatch: Boolean): ByteArray = byteArrayOf(CMD_ACK.toByte(), (if (keepOnWatch) ACK_KEEP else ACK_DROP).toByte())

    sealed interface Control {
        /** Answer to the start-date command (AFO:238-280). [startEpochSec] is the first sample's minute. */
        data class StartDate(val status: Int, val expectedBytes: Long, val startEpochSec: Long) : Control

        /** End of the data (AFO:285-320); [crc32] only from watches that send 7 bytes. */
        data class FetchDone(val status: Int, val crc32: Long?) : Control

        /** Answer to the acknowledgement; GB ends the operation on it whatever it says (AFO:228-231). */
        data object AckDone : Control
    }

    /**
     * Decodes a fetch-control notification. Throws [ProtocolFormatException] where GB gives up on
     * the operation: shorter than 3 bytes, not a response, an unknown command (AFO:208-236), a
     * start-date answer that is not 15 bytes or 16 ending in 0 (AFO:246), a fetch answer that is
     * not 3 or 7 bytes (AFO:292), or an impossible date.
     *
     * Deviation (INFERRED): GB's start-date length check `len != 15 && (len != 16 && v[15] != 0)`
     * reads past the end of anything shorter than 16 bytes other than 15, and accepts any length
     * of 17 or more whose byte 15 is 0. WearBridge accepts exactly what the comment there
     * describes: 15 bytes, or 16 with a trailing 0 ("it's 16 on the MB7, with a 0 at the end").
     * GB's calendar is lenient (month 13 rolls over); WearBridge rejects impossible dates.
     */
    fun parseControl(value: ByteArray): Control {
        if (value.size < 3) throw ProtocolFormatException("fetch control: ${value.size} bytes")
        if (value[0].toInt() and 0xFF != RESPONSE) throw ProtocolFormatException("fetch control: not a response")
        val status = value[2].toInt() and 0xFF
        return when (value[1].toInt() and 0xFF) {
            CMD_START_DATE -> {
                if (status != SUCCESS) return Control.StartDate(status, 0, 0)
                if (!(value.size == 15 || (value.size == 16 && value[15].toInt() == 0))) {
                    throw ProtocolFormatException("fetch start answer: ${value.size} bytes")
                }
                val r = ByteReader(value, 3)
                val length = r.u32le()
                Control.StartDate(status, length, readTime(r))
            }
            CMD_FETCH_DATA -> when (value.size) {
                3 -> Control.FetchDone(status, null)
                7 -> Control.FetchDone(status, ByteReader(value, 3).u32le())
                else -> throw ProtocolFormatException("fetch end: ${value.size} bytes")
            }
            CMD_ACK -> Control.AckDone
            else -> throw ProtocolFormatException("fetch control: unknown command")
        }
    }

    /** `u16 LE year | month | day | hour | minute | second | s8 offset in quarter hours` (BLETypeConversions.java:159-178; the offset is read as a signed byte, :175). */
    private fun readTime(r: ByteReader): Long {
        val year = r.u16le()
        val month = r.u8()
        val day = r.u8()
        val hour = r.u8()
        val minute = r.u8()
        val second = r.u8()
        val quarterHours = r.u8().toByte().toInt()
        return try {
            LocalDateTime.of(year, month, day, hour, minute, second).toEpochSecond(ZoneOffset.ofTotalSeconds(quarterHours * 900))
        } catch (e: DateTimeException) {
            throw ProtocolFormatException("fetch start answer: impossible date")
        }
    }
}

/** One minute of Zepp OS activity, as in FAO:149-160 (byte 4, "unknown1", is not kept). Health data: never log values. */
data class ZeppOsMinute(
    val epochSec: Long,
    val rawKind: Int,
    val rawIntensity: Int,
    val steps: Int,
    val heartRate: Int,
    val sleep: Int,
    val deepSleep: Int,
    val remSleep: Int,
)

object ZeppOsActivityParser {
    /**
     * Raw kind of a sleeping minute (GB: devices/huami/HuamiExtendedSampleProvider.java:37, TYPE_SLEEP).
     * GB notes the band "reports type sleep regardless of sleep type" (:91) and guesses deep and REM
     * from two more bytes with thresholds it calls "arbitrary" (:92-106). WearBridge does not guess:
     * these minutes are asleep, stage unknown.
     */
    const val KIND_SLEEP = 120

    /** Heart-rate values GB treats as readings (GB: activities/HeartRateUtils.java:24-25, 66-68). */
    val VALID_HEART_RATE = 10..250

    /**
     * Splits the buffer of one fetch into minutes from [startEpochSec], one per minute (FAO:69-90, 111-117).
     * Returns null when the size is not a multiple of 8, which GB treats as a failed fetch.
     */
    fun minutes(bytes: ByteArray, startEpochSec: Long): List<ZeppOsMinute>? {
        if (bytes.size % ZeppOsFetch.SAMPLE_SIZE != 0) return null
        return (0 until bytes.size / ZeppOsFetch.SAMPLE_SIZE).map { i ->
            val o = i * ZeppOsFetch.SAMPLE_SIZE
            fun b(k: Int) = bytes[o + k].toInt() and 0xFF
            ZeppOsMinute(startEpochSec + 60L * i, b(0), b(1), b(2), b(3), b(5), b(6), b(7))
        }
    }

    /** Steps for every minute; heart rate only where it is a reading. */
    fun samples(minutes: List<ZeppOsMinute>): List<ActivitySample> = minutes.map { m ->
        ActivitySample(m.epochSec, m.steps, m.heartRate.takeIf { it in VALID_HEART_RATE })
    }

    /** Each run of consecutive sleeping minutes becomes one session without stages ("stage unknown"). */
    fun sleep(minutes: List<ZeppOsMinute>): List<SleepSession> {
        val sessions = mutableListOf<SleepSession>()
        var runStart = -1L
        var runEnd = -1L
        for (m in minutes) {
            if (m.rawKind == KIND_SLEEP && m.epochSec == runEnd) {
                runEnd += 60
            } else {
                if (runStart >= 0) sessions += SleepSession(runStart, runEnd, emptyList())
                runStart = if (m.rawKind == KIND_SLEEP) m.epochSec else -1
                runEnd = if (m.rawKind == KIND_SLEEP) m.epochSec + 60 else -1
            }
        }
        if (runStart >= 0) sessions += SleepSession(runStart, runEnd, emptyList())
        return sessions
    }
}
