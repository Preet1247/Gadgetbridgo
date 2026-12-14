package dev.wearbridge.device.xiaomi.activity

import dev.wearbridge.core.protocol.bytes.ByteReader

/** One stage entry of a sleep-details file: [rawStage] from [startEpochSec] for [minutes]. */
data class SleepDetailsStage(val startEpochSec: Long, val rawStage: Int, val minutes: Int)

/** Contents of a sleep-details file that WearBridge uses. Health data: never log values. */
data class SleepDetailsFile(
    val bedTimeEpochSec: Long,
    val wakeupTimeEpochSec: Long,
    /**
     * The byte GB calls `isAwake` (GB: SleepDetailsParser.java:72). GB's own comment says it "more
     * correctly … would be !isSleepFinish"; its meaning is UNKNOWN, so WearBridge does not use it.
     */
    val awakeFlag: Int,
    val stages: List<SleepDetailsStage>,
    /**
     * A stage packet was cut short. GB then keeps the bed and wake-up times but stores none of the
     * stages (GB: :270-273 and :313); WearBridge does the same.
     */
    val stagesTruncated: Boolean,
    /** Type-1 packets (RR intervals). WearBridge does not store them. */
    val rrPackets: Int,
    /** Type-17 packets whose timestamp cannot be seconds since the epoch; their stages are dropped. */
    val packetsWithBadTime: Int,
)

/**
 * ACTIVITY / ACTIVITY_SLEEP (0x08) files, any detail type, versions up to 4.
 * GB: service/devices/xiaomi/activity/impl/SleepDetailsParser.java (CONFIRMED-SOURCE unless noted);
 * docs/research/XIAOMI_PROTOCOL.md §5.7. Implemented from those notes, not translated.
 *
 * ```
 * id (7) | pad (1) | header u8 | awake flag u8 | u32 bed time | u32 wake-up time | [u8 quality, v >= 4]
 *        | [HR block] | [SpO2 block] | [snore block, v >= 3]
 *        | stage packets ... | CRC-32 (4)
 * block:  s16 unit | s16 count | [u32 first time, v >= 2, only if count > 0] | count samples
 * packet: FB FA FC FF | u8 header length | u64 LE time | u8 parity | u8 type | u16 BE data length | data
 * ```
 *
 * The block flags are header bits 5, 4 and 3, shifted down by one from version 4 (GB: :62-79,
 * :104-155). Unit and count are read signed, and the first-sample time is there only when the
 * count is above zero (GB: :106-118). HR and SpO2 samples are 1 byte, snore samples 4 bytes.
 * Packet types 2, 3, 9, 12, 13, 14 and 15 carry no data, whatever their length field says
 * (GB: :189-193). Type 16 is a summary of at least 13 bytes (GB: :218-233). Type 17 holds
 * big-endian u16 stage entries, stage in the top 4 bits and its length in minutes in the low 12,
 * the first starting at the packet time in seconds (GB: :252-266). Unknown types are read and
 * ignored. Packets are found by scanning for the magic byte by byte (GB: :362-373).
 *
 * Deviations (INFERRED, safer than GB, same result on well-formed files): GB parses up to the end
 * of the whole file, CRC included; WearBridge stops before the CRC that the container check verified.
 * A type-17 packet whose time is negative or beyond any plausible epoch-seconds value is skipped
 * instead of producing stages at absurd times.
 */
object SleepDetailsParser {
    const val MAX_VERSION = 4

    /** Returns null for versions above 4 (GB: :54-57). Throws ProtocolFormatException on a truncated header or block. */
    fun parse(fileId: XiaomiActivityFileId, file: ByteArray): SleepDetailsFile? {
        if (fileId.version > MAX_VERSION) return null
        val r = ByteReader(file, ActivityFileContainer.BODY_OFFSET, file.size - ActivityFileContainer.CRC_SIZE)
        val header = r.u8()
        val awakeFlag = r.u8()
        val bedTime = r.u32le()
        val wakeupTime = r.u32le()
        var shift = 0
        if (fileId.version >= 4) {
            shift = 1
            r.skip(1) // sleep quality (GB: :76-79); not used
        }
        if (header.bit(5 - shift)) r.skipSampleBlock(fileId.version, sampleSize = 1) // heart rate
        if (header.bit(4 - shift)) r.skipSampleBlock(fileId.version, sampleSize = 1) // SpO2
        if (fileId.version >= 3 && header.bit(3 - shift)) r.skipSampleBlock(fileId.version, sampleSize = 4) // snore

        val stages = mutableListOf<SleepDetailsStage>()
        var truncated = false
        var rr = 0
        var badTime = 0
        val body = r.rest()
        var next = 0
        while (true) {
            val at = findMagic(body, next) ?: break
            val pr = ByteReader(body, at + MAGIC.size)
            pr.skip(1) // header length, "always 17"
            val time = pr.s64le()
            pr.skip(1) // parity
            val type = pr.u8()
            val dataLength = pr.u16be()
            next = pr.position
            if (type in NO_DATA_TYPES) continue
            if (dataLength > pr.remaining) { truncated = true; break }
            val data = ByteReader(pr.bytes(dataLength))
            next = pr.position
            when (type) {
                TYPE_RR_INTERVALS -> rr++
                TYPE_SUMMARY -> if (dataLength < SUMMARY_SIZE) { truncated = true; break }
                TYPE_STAGES -> {
                    if (time !in 0..MAX_PLAUSIBLE_EPOCH_SEC) { badTime++; continue }
                    var start = time
                    repeat(dataLength / 2) {
                        val v = data.u16be()
                        val minutes = v and 0x0FFF
                        stages += SleepDetailsStage(start, v ushr 12, minutes)
                        start += minutes * 60L
                    }
                }
            }
        }
        return SleepDetailsFile(bedTime, wakeupTime, awakeFlag, if (truncated) emptyList() else stages, truncated, rr, badTime)
    }

    /** Bytes from the magic to the data length, inclusive. GB loops while at least this much is left. */
    private const val PACKET_HEADER_SIZE = 17
    /** GB compares a little-endian u32 with 0xfffcfafb (:362-373), i.e. these bytes on the wire. */
    private val MAGIC = byteArrayOf(0xFB.toByte(), 0xFA.toByte(), 0xFC.toByte(), 0xFF.toByte())
    private const val TYPE_RR_INTERVALS = 1
    private const val TYPE_SUMMARY = 16
    private const val TYPE_STAGES = 17
    private const val SUMMARY_SIZE = 13
    private val NO_DATA_TYPES = setOf(2, 3, 9, 12, 13, 14, 15)

    /** WearBridge bound (not a protocol fact): a u32 time, as used for bed and wake-up time. */
    private const val MAX_PLAUSIBLE_EPOCH_SEC = 0xFFFF_FFFFL

    private fun Int.bit(n: Int): Boolean = (this ushr n) and 1 == 1

    private fun ByteReader.skipSampleBlock(version: Int, sampleSize: Int) {
        r16() // unit (sample interval); not used
        val count = r16()
        if (count > 0) {
            if (version >= 2) skip(4) // time of the first sample; before version 2 it is the bed time
            skip(count * sampleSize)
        }
    }

    /** GB reads unit and count with getShort(), i.e. signed; a "negative" count skips nothing. */
    private fun ByteReader.r16(): Int = u16le().toShort().toInt()

    private fun ByteReader.s64le(): Long {
        val lo = u32le()
        val hi = u32le()
        return (hi shl 32) or lo
    }

    /** Index of the next magic at or after [from] with a whole packet header after it, as GB scans. */
    private fun findMagic(b: ByteArray, from: Int): Int? {
        var i = from
        while (b.size - i >= PACKET_HEADER_SIZE) {
            if (b[i] == MAGIC[0] && b[i + 1] == MAGIC[1] && b[i + 2] == MAGIC[2] && b[i + 3] == MAGIC[3]) return i
            i++
        }
        return null
    }
}
