package dev.wearbridge.device.xiaomi.activity

import dev.wearbridge.core.protocol.bytes.ByteReader
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException

/**
 * Reads records whose layout is described by a header of nibbles, one nibble per "group", high
 * nibble first. GB: service/devices/xiaomi/activity/impl/XiaomiComplexActivityParser.java.
 *
 *  - nibble bit 3 (0x8): the group is present in the record; when clear, no bytes are consumed
 *    (:59-62);
 *  - nibble bits 2, 1, 0: validity of the group's values 0, 1, 2 (:104-110);
 *  - a group of 8 or 16 bits is read as u8 / u16 little endian (:70-81; the buffer is little
 *    endian, DailyDetailsParser.java:68);
 *  - [value] extracts a bit field counted from the group's most significant bit (:112-115);
 *  - asking for a group beyond the header consumes its bytes and reports it absent (:51-57).
 */
internal class NibbleGroupReader(private val header: ByteArray, private val reader: ByteReader) {
    private var group = -1
    private var nibble = 0
    private var bits = 0
    private var raw = 0

    fun startRecord() {
        group = -1
        nibble = 0
        bits = 0
        raw = 0
    }

    /** Moves to the next group of [nBits] (8 or 16); returns whether it is present (and read). */
    fun next(nBits: Int): Boolean {
        group++
        if (group >= header.size * 2) {
            read(nBits)
            return false
        }
        val b = header[group / 2].toInt() and 0xFF
        nibble = if (group % 2 == 0) b ushr 4 else b and 0x0F
        if (nibble and 0x8 == 0) return false
        bits = nBits
        raw = read(nBits)
        return true
    }

    /** Validity flag of value [index] (0..2) in the current group. */
    fun isValid(index: Int): Boolean {
        require(index in 0..2)
        return nibble and (1 shl (2 - index)) != 0
    }

    fun value(offset: Int, nBits: Int): Int = (raw ushr (bits - offset - nBits)) and ((1 shl nBits) - 1)

    private fun read(nBits: Int): Int = when (nBits) {
        8 -> reader.u8()
        16 -> reader.u16le()
        else -> throw IllegalArgumentException("Unsupported group width $nBits")
    }
}

/** One minute of the daily details file. Null = not recorded. Health data: never log values. */
data class DailyDetailsRecord(
    val timestampEpochSec: Long,
    val steps: Int?,
    val heartRateBpm: Int?,
    /** Raw SpO2 byte (version 3 and later). */
    val spo2: Int? = null,
    /** Raw stress byte (version 3 and later); 255, GB's "none", is already null here. */
    val stress: Int? = null,
)

/**
 * ACTIVITY / ACTIVITY_DAILY / DETAILS files: one record per minute from the file id's timestamp.
 * GB: service/devices/xiaomi/activity/impl/DailyDetailsParser.java (CONFIRMED-SOURCE).
 *
 * Steps, heart rate, SpO2 and stress are extracted. Groups GB parses but does not store
 * ("calories", "energy", light, body momentum) and groups GB marks unknown are read past and
 * ignored.
 */
object DailyDetailsParser {
    /** Header size by version 1..4. GB: DailyDetailsParser.java:50-66. */
    fun headerSize(version: Int): Int? = when (version) {
        1, 2 -> 4
        3 -> 5
        4 -> 6
        else -> null
    }

    /**
     * Parses [file] (the whole container, CRC included). Returns null for versions GB cannot parse.
     * Throws [ProtocolFormatException] when a record runs past the end of the file: GB then stores
     * nothing from the file (the exception escapes its parser before saving), and so do we.
     */
    fun parse(fileId: XiaomiActivityFileId, file: ByteArray): List<DailyDetailsRecord>? {
        val version = fileId.version
        val headerSize = headerSize(version) ?: return null
        // Body: after the id and pad byte, without the trailing CRC (GB: DailyDetailsParser.java:69-71).
        val r = ByteReader(file, ActivityFileContainer.BODY_OFFSET, file.size - ActivityFileContainer.CRC_SIZE)
        val header = r.bytes(headerSize)
        val groups = NibbleGroupReader(header, r)
        val records = mutableListOf<DailyDetailsRecord>()
        var timestamp = fileId.timestampEpochSec
        while (r.hasRemaining()) {
            val start = r.position
            groups.startRecord()
            var steps: Int? = null
            var heartRate: Int? = null
            var spo2: Int? = null
            var stress: Int? = null
            var extraEntry = false

            // Group 0, 16 bits: bit 15 unknown, bit 14 "includeExtraEntry", bits 13..0 steps. GB: :94-103.
            if (groups.next(16)) {
                if (groups.isValid(1)) extraEntry = groups.value(1, 1) == 1
                if (groups.isValid(2)) steps = groups.value(2, 14)
            }
            groups.next(8) // "calories" (low 6 bits, not stored by GB), top bits unknown. GB: :105-110.
            groups.next(8) // unknown. GB: :112-114.
            groups.next(16) // unknown ("TODO distance"). GB: :116-118.
            // Group 4, 8 bits: heart rate. GB: :120-125.
            if (groups.next(8) && groups.isValid(0)) heartRate = groups.value(0, 8)
            groups.next(8) // "energy" (not stored). GB: :127-131.
            groups.next(16) // unknown. GB: :133-135.
            if (version >= 3) {
                // SpO2, 8 bits. GB: :137-143.
                if (groups.next(8) && groups.isValid(0)) spo2 = groups.value(0, 8)
                // Stress, 8 bits; 255 is "none". GB: :144-152.
                if (groups.next(8) && groups.isValid(0)) stress = groups.value(0, 8).takeIf { it != 255 }
            }
            if (extraEntry) groups.next(8) // unknown. GB: :155-159.
            if (version >= 4) {
                groups.next(16) // "light value". GB: :161-163.
                groups.next(16) // "body momentum". GB: :165-166.
            }
            // A header without any present group would make GB loop forever on the same bytes.
            if (r.position == start) throw ProtocolFormatException("Daily details record consumes no bytes")

            records += DailyDetailsRecord(timestamp, steps, heartRate, spo2, stress)
            timestamp += 60 // GB: Calendar.add(MINUTE, 1), i.e. +60 s. DailyDetailsParser.java:171.
        }
        return records
    }
}
