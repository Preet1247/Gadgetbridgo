package dev.wearbridge.testing.simulator

import dev.wearbridge.core.protocol.bytes.ByteWriter
import dev.wearbridge.core.protocol.bytes.Crc

/** Fault the simulated watch injects while sending one activity file. */
enum class ActivityFault {
    NONE,

    /** The trailing CRC-32 is wrong. */
    CORRUPT_CRC,

    /** The watch stops sending after half of the parts (and stays connected). */
    STALL_MID_FILE,

    /** The link drops after half of the parts. */
    DROP_LINK_MID_FILE,
}

/**
 * An activity file stored on the simulated watch. [id] is the 7-byte file id, [content] the whole
 * file (id, pad byte, body and CRC), as built by [SimulatedActivityFiles].
 */
class SimulatedActivityFile(
    val id: ByteArray,
    val content: ByteArray,
    /** Listed in the answer to the "today" request (8,1). */
    val inToday: Boolean = true,
    /** Listed in the answer to the "past" request (8,2). */
    val inPast: Boolean = false,
    val fault: ActivityFault = ActivityFault.NONE,
)

/**
 * Builds activity files in the layout Gadgetbridge parses (see docs/research/XIAOMI_PROTOCOL.md §5).
 * Written independently of the phone-side parsers so that end-to-end tests check them.
 */
object SimulatedActivityFiles {
    /** 7-byte id: u32 LE timestamp, s8 time zone, u8 version, flags (type << 7 | subtype << 2 | detail). */
    fun fileId(epochSec: Long, timezone: Int, version: Int, type: Int, subtype: Int, detail: Int): ByteArray =
        ByteWriter(7).u32le(epochSec).u8(timezone and 0xFF).u8(version).u8((type shl 7) or (subtype shl 2) or detail).toByteArray()

    /** `id | 0x00 | body | CRC-32 LE of everything before it`. */
    fun container(id: ByteArray, body: ByteArray): ByteArray {
        val withoutCrc = ByteWriter().bytes(id).u8(0).bytes(body).toByteArray()
        return ByteWriter().bytes(withoutCrc).u32le(Crc.crc32(withoutCrc)).toByteArray()
    }

    /**
     * Daily details (activity, subtype 0, details) with one record per minute from [startEpochSec].
     * Header nibbles: steps group present (values 1 and 2 valid), a "calories" byte, an unknown u16,
     * heart rate (value 0 valid); from version 3 SpO2 and stress; from version 4 two u16 values.
     * A heart rate of 0 stands for "no reading". SpO2 and stress default to 97 and 255 ("none") for
     * every minute.
     */
    fun dailyDetails(
        startEpochSec: Long,
        version: Int,
        steps: List<Int>,
        heartRates: List<Int>,
        timezone: Int = 4,
        spo2: List<Int> = List(steps.size) { 97 },
        stress: List<Int> = List(steps.size) { 255 },
    ): SimulatedFileBytes {
        require(steps.size == heartRates.size && spo2.size == steps.size && stress.size == steps.size)
        val header = when (version) {
            1, 2 -> byteArrayOf(0xBC.toByte(), 0x08, 0xC0.toByte(), 0x00)
            3 -> byteArrayOf(0xBC.toByte(), 0x08, 0xC0.toByte(), 0x0C, 0xC0.toByte())
            4 -> byteArrayOf(0xBC.toByte(), 0x08, 0xC0.toByte(), 0x0C, 0xC8.toByte(), 0x80.toByte())
            else -> throw IllegalArgumentException("version $version")
        }
        val body = ByteWriter().bytes(header)
        steps.indices.forEach { i ->
            body.u16le(steps[i] and 0x3FFF) // bit 14 (extra entry) clear
                .u8(5) // "calories"
                .u16le(0x1234) // unknown group 3
                .u8(heartRates[i])
            if (version >= 3) body.u8(spo2[i]).u8(stress[i])
            if (version >= 4) body.u16le(100).u16le(7)
        }
        val id = fileId(startEpochSec, timezone, version, type = 0, subtype = 0x00, detail = 0)
        return SimulatedFileBytes(id, container(id, body.toByteArray()))
    }

    /** Sleep stages (activity, subtype 3, details, version 2). Durations are minutes. */
    fun sleepStages(
        bedTimeEpochSec: Long,
        wakeupEpochSec: Long,
        totalMinutes: Int,
        deep: Int,
        light: Int,
        rem: Int,
        awake: Int,
        stages: List<Pair<Long, Int>>,
        idEpochSec: Long = bedTimeEpochSec,
    ): SimulatedFileBytes {
        val body = ByteWriter()
            .bytes(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0x10, 0x00, 0x02, 0x03, 0x00)) // 7 unknown
            .u16le(totalMinutes)
            .u32le(bedTimeEpochSec)
            .u32le(wakeupEpochSec)
            .bytes(byteArrayOf(0x21, 0x05, 0x00)) // 3 unknown
            .u16le(deep).u16le(light).u16le(rem).u16le(awake)
            .u8(0x07) // 1 unknown
        stages.forEach { (t, stage) -> body.u32le(t).u8(stage) }
        val id = fileId(idEpochSec, 4, version = 2, type = 0, subtype = 0x03, detail = 0)
        return SimulatedFileBytes(id, container(id, body.toByteArray()))
    }

    /**
     * A stage packet of a sleep-details file (docs/research/XIAOMI_PROTOCOL.md §5.7):
     * `FB FA FC FF | 17 | u64 LE time | parity | type | u16 BE length | data`. [declaredLength]
     * overrides the length field, to build packets that lie about their size.
     */
    class SleepPacket(val type: Int, val time: Long, val data: ByteArray, val declaredLength: Int = data.size) {
        fun encode(): ByteArray = ByteWriter()
            .bytes(byteArrayOf(0xFB.toByte(), 0xFA.toByte(), 0xFC.toByte(), 0xFF.toByte()))
            .u8(17)
            .u32le(time and 0xFFFF_FFFFL).u32le(time ushr 32)
            .u8(1) // parity, not checked by GB
            .u8(type)
            .u16be(declaredLength)
            .bytes(data)
            .toByteArray()
    }

    /** Type 17: big-endian u16 entries, stage in the top 4 bits, minutes in the low 12. */
    fun sleepStagePacket(startEpochSec: Long, stages: List<Pair<Int, Int>>): SleepPacket {
        val w = ByteWriter()
        stages.forEach { (stage, minutes) -> w.u16be((stage shl 12) or minutes) }
        return SleepPacket(17, startEpochSec, w.toByteArray())
    }

    /** Type 16: index/wake-count byte, five u16 BE durations (sleep, wake, light, REM, deep), two bytes. */
    fun sleepSummaryPacket(time: Long, sleep: Int, wake: Int, light: Int, rem: Int, deep: Int): SleepPacket =
        SleepPacket(16, time, ByteWriter().u8(0x21).u16be(sleep).u16be(wake).u16be(light).u16be(rem).u16be(deep).u8(0x11).u8(3).toByteArray())

    /**
     * Sleep details (activity, subtype 8). [hrSamples], [spo2Samples] and [snoreSamples] add the
     * optional blocks (null: block absent, header bit clear). The header bits are 5, 4 and 3, one lower
     * from version 4, which also adds a sleep-quality byte. Blocks have a first-sample time from
     * version 2; snore samples are 4 bytes. [between] is put between packets (garbage the scan skips).
     */
    fun sleepDetails(
        bedTimeEpochSec: Long,
        wakeupEpochSec: Long,
        version: Int,
        packets: List<SleepPacket>,
        detail: Int = 0,
        hrSamples: Int? = null,
        spo2Samples: Int? = null,
        snoreSamples: Int? = null,
        between: ByteArray = ByteArray(0),
        awakeFlag: Int = 0,
        idEpochSec: Long = bedTimeEpochSec,
    ): SimulatedFileBytes {
        val shift = if (version >= 4) 1 else 0
        var header = 0x01 // an unrelated bit, ignored by the parser
        if (hrSamples != null) header = header or (1 shl (5 - shift))
        if (spo2Samples != null) header = header or (1 shl (4 - shift))
        if (snoreSamples != null) {
            require(version >= 3) { "snore block needs version 3" }
            header = header or (1 shl (3 - shift))
        }
        val body = ByteWriter().u8(header).u8(awakeFlag).u32le(bedTimeEpochSec).u32le(wakeupEpochSec)
        if (version >= 4) body.u8(82) // sleep quality
        fun block(count: Int, sampleSize: Int) {
            body.u16le(60).u16le(count)
            if (count > 0) {
                if (version >= 2) body.u32le(bedTimeEpochSec)
                body.bytes(ByteArray(count * sampleSize) { (60 + it % 30).toByte() })
            }
        }
        hrSamples?.let { block(it, 1) }
        spo2Samples?.let { block(it, 1) }
        snoreSamples?.let { block(it, 4) }
        packets.forEach { body.bytes(between).bytes(it.encode()) }
        val id = fileId(idEpochSec, 4, version = version, type = 0, subtype = 0x08, detail = detail)
        return SimulatedFileBytes(id, container(id, body.toByteArray()))
    }

    /** A file type WearBridge does not parse: a sports (freestyle, 0x08) summary. */
    fun workoutSummary(startEpochSec: Long): SimulatedFileBytes {
        val id = fileId(startEpochSec, 4, version = 5, type = 1, subtype = 0x08, detail = 1)
        return SimulatedFileBytes(id, container(id, ByteArray(40) { it.toByte() }))
    }
}

class SimulatedFileBytes(val id: ByteArray, val content: ByteArray) {
    fun stored(inToday: Boolean = true, inPast: Boolean = false, fault: ActivityFault = ActivityFault.NONE) =
        SimulatedActivityFile(id, content, inToday, inPast, fault)
}
