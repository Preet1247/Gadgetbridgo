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
     * A heart rate of 0 stands for "no reading".
     */
    fun dailyDetails(startEpochSec: Long, version: Int, steps: List<Int>, heartRates: List<Int>, timezone: Int = 4): SimulatedFileBytes {
        require(steps.size == heartRates.size)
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
            if (version >= 3) body.u8(97).u8(255) // SpO2, stress "invalid"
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
