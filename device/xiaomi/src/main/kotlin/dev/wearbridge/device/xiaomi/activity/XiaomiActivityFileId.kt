package dev.wearbridge.device.xiaomi.activity

import dev.wearbridge.core.protocol.bytes.ByteReader
import dev.wearbridge.core.protocol.bytes.ByteWriter
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException

/**
 * Identifier of one activity file stored on a Xiaomi wearable: 7 bytes, little endian.
 *
 * ```
 * u32 start timestamp (Unix s) | s8 time zone (15-minute blocks) | u8 version | u8 flags
 * flags: bit 7 = type, bits 6..2 = subtype, bits 1..0 = detail type
 * ```
 * GB: service/devices/xiaomi/activity/XiaomiActivityFileId.java:89-121 (CONFIRMED-SOURCE).
 * Paths in this package are relative to GB's `app/src/main/java/nodomain/freeyourgadget/gadgetbridge/`.
 *
 * The same 7 bytes are sent back to the wearable to request and acknowledge a file, so [encode]
 * must round-trip exactly what [decode] read.
 */
data class XiaomiActivityFileId(
    val timestampEpochSec: Long,
    /** Offset from UTC in 15-minute blocks, as the wearable reported it. */
    val timezone: Int,
    val version: Int,
    /** 0 = activity, 1 = sports. GB: XiaomiActivityFileId.java:166-170. */
    val type: Int,
    /** 5-bit subtype; meaning depends on [type]. GB: XiaomiActivityFileId.java:192-211. */
    val subtype: Int,
    /** 0 = details, 1 = summary, 2 = GPS track. GB: XiaomiActivityFileId.java:235-240. */
    val detailType: Int,
) : Comparable<XiaomiActivityFileId> {
    init {
        require(timestampEpochSec in 0..0xFFFF_FFFFL) { "Timestamp out of u32 range" }
        require(timezone in -128..127) { "Time zone out of s8 range" }
        require(version in 0..255) { "Version out of u8 range" }
        require(type in 0..1) { "Type is one bit" }
        require(subtype in 0..0x1F) { "Subtype is five bits" }
        require(detailType in 0..3) { "Detail type is two bits" }
    }

    /**
     * GB skips ids whose timestamp and version are both 0.
     * GB: service/devices/xiaomi/services/XiaomiHealthService.java:852-855.
     */
    val isValid: Boolean get() = !(timestampEpochSec == 0L && version == 0)

    fun encode(): ByteArray = ByteWriter(SIZE)
        .u32le(timestampEpochSec)
        .u8(timezone and 0xFF)
        .u8(version)
        .u8((type shl 7) or (subtype shl 2) or detailType)
        .toByteArray()

    /**
     * Fetch order of GB's priority queue: timestamp, time zone, type, subtype, then detail type with
     * summaries first ("so we have the summary data for workouts before parsing the gps track"), then
     * version. GB: XiaomiActivityFileId.java:140-150 and 252-265.
     */
    override fun compareTo(other: XiaomiActivityFileId): Int = ORDER.compare(this, other)

    /** Log-safe description: no timestamp, which would reveal when the user slept or exercised. */
    fun describe(): String = "type=$type subtype=0x%02X detail=$detailType v$version".format(subtype)

    override fun toString(): String = "XiaomiActivityFileId(${describe()})"

    companion object {
        const val SIZE = 7

        const val TYPE_ACTIVITY = 0
        const val TYPE_SPORTS = 1

        /** GB: XiaomiActivityFileId.java:194 (ACTIVITY_DAILY). */
        const val SUBTYPE_ACTIVITY_DAILY = 0x00

        /** GB: XiaomiActivityFileId.java:195 (ACTIVITY_SLEEP_STAGES). */
        const val SUBTYPE_ACTIVITY_SLEEP_STAGES = 0x03

        /** GB: XiaomiActivityFileId.java:197 (ACTIVITY_SLEEP), read by SleepDetailsParser. */
        const val SUBTYPE_ACTIVITY_SLEEP = 0x08

        const val DETAIL_DETAILS = 0
        const val DETAIL_SUMMARY = 1
        const val DETAIL_GPS_TRACK = 2

        /** GB: XiaomiActivityFileId.java:252-265 (unknown detail types sort last). */
        private fun fetchOrder(detailType: Int): Int = when (detailType) {
            DETAIL_SUMMARY -> 0
            DETAIL_DETAILS -> 1
            DETAIL_GPS_TRACK -> 2
            else -> 3
        }

        private val ORDER: Comparator<XiaomiActivityFileId> = compareBy<XiaomiActivityFileId>(
            { it.timestampEpochSec }, { it.timezone }, { it.type }, { it.subtype }, { fetchOrder(it.detailType) }, { it.version },
        )

        fun decode(bytes: ByteArray, offset: Int = 0): XiaomiActivityFileId {
            if (bytes.size - offset < SIZE) throw ProtocolFormatException("Activity file id needs $SIZE bytes")
            val r = ByteReader(bytes, offset, offset + SIZE)
            val timestamp = r.u32le()
            val timezone = r.u8().toByte().toInt()
            val version = r.u8()
            val flags = r.u8()
            return XiaomiActivityFileId(
                timestampEpochSec = timestamp,
                timezone = timezone,
                version = version,
                type = (flags ushr 7) and 0x01,
                subtype = (flags and 0x7F) ushr 2,
                detailType = flags and 0x03,
            )
        }

        /**
         * Parses a concatenation of ids, as found in `Health.activityRequestFileIds`. Returns null when
         * the length is not a multiple of 7 (GB logs and drops such a list:
         * services/XiaomiHealthService.java:838-842).
         */
        fun decodeList(bytes: ByteArray): List<XiaomiActivityFileId>? {
            if (bytes.size % SIZE != 0) return null
            return (0 until bytes.size / SIZE).map { decode(bytes, it * SIZE) }
        }
    }
}
