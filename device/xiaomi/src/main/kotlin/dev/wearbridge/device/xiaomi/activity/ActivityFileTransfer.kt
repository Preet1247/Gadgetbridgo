package dev.wearbridge.device.xiaomi.activity

import dev.wearbridge.core.protocol.bytes.ByteReader
import dev.wearbridge.core.protocol.bytes.Crc
import java.io.ByteArrayOutputStream

/**
 * One message received on the activity channel (SPP v1 channel 3, SPP v2 channel 5):
 * `u16 LE total parts | u16 LE part number (1-based) | file bytes`.
 * GB: service/devices/xiaomi/activity/XiaomiActivityFileFetcher.java:75-88 (CONFIRMED-SOURCE).
 */
class ActivityChunk(val total: Int, val number: Int, val data: ByteArray) {
    companion object {
        const val HEADER_SIZE = 4

        /** Null for a message too short to carry the header (GB would throw on it). */
        fun parse(bytes: ByteArray): ActivityChunk? {
            if (bytes.size < HEADER_SIZE) return null
            val r = ByteReader(bytes)
            return ActivityChunk(r.u16le(), r.u16le(), r.rest())
        }
    }
}

/**
 * Reassembles one activity file from [ActivityChunk]s exactly as Gadgetbridge does
 * (GB: activity/XiaomiActivityFileFetcher.java:75-96):
 *  - part number 1 discards whatever was buffered;
 *  - every part's bytes are appended in arrival order (no reordering, no duplicate detection);
 *  - the file is complete when part number == total. Corruption from out-of-order or stray parts
 *    is caught afterwards by the CRC ([ActivityFileContainer.check]).
 *
 * WearBridge safety limits (not protocol facts): a declared total above [maxParts] or a file
 * growing past [maxBytes] makes the file [Result.Rejected]; later parts of that file are then
 * discarded without buffering until its last part arrives.
 */
class ActivityFileAssembler(
    private val maxParts: Int = MAX_PARTS,
    private val maxBytes: Int = MAX_FILE_BYTES,
) {
    sealed interface Result {
        data object Incomplete : Result
        class Complete(val bytes: ByteArray) : Result
        class Rejected(val reason: String) : Result
    }

    private var buffer = ByteArrayOutputStream()
    private var rejected = false

    /** Bytes currently buffered (for log messages). */
    val bufferedBytes: Int get() = buffer.size()

    fun add(chunk: ActivityChunk): Result {
        if (chunk.number == 1) {
            buffer = ByteArrayOutputStream()
            rejected = false
        }
        val last = chunk.number == chunk.total
        if (rejected) {
            if (!last) return Result.Incomplete
            rejected = false
            return Result.Rejected("last part of a rejected file")
        }
        val reason = when {
            chunk.total > maxParts -> "declares ${chunk.total} parts (limit $maxParts)"
            buffer.size() + chunk.data.size > maxBytes -> "exceeds $maxBytes bytes"
            else -> null
        }
        if (reason != null) {
            buffer = ByteArrayOutputStream()
            rejected = !last
            return Result.Rejected(reason)
        }
        buffer.write(chunk.data)
        if (!last) return Result.Incomplete
        val bytes = buffer.toByteArray()
        buffer = ByteArrayOutputStream()
        return Result.Complete(bytes)
    }

    /** True while the parts of a rejected file are being discarded. */
    val isDiscarding: Boolean get() = rejected

    companion object {
        /** WearBridge safety limit: far above any activity file seen in GB's parsers. */
        const val MAX_FILE_BYTES = 4 * 1024 * 1024

        /** WearBridge safety limit on the declared number of parts (the field is a u16). */
        const val MAX_PARTS = 16_384
    }
}

/**
 * Container of a complete activity file: `file id (7) | 0x00 pad (1) | header | body | CRC-32 (u32 LE)`.
 * GB: activity/XiaomiActivityFileFetcher.java:98-127 (CONFIRMED-SOURCE).
 */
object ActivityFileContainer {
    /** Shorter files are skipped (and not acknowledged). GB: XiaomiActivityFileFetcher.java:98-103. */
    const val MIN_SIZE = 13

    /** File id (7 bytes) plus the pad byte that GB expects to be 0. */
    const val BODY_OFFSET = 8

    const val CRC_SIZE = 4

    sealed interface Check {
        class Valid(val fileId: XiaomiActivityFileId, val padByte: Int) : Check
        class Invalid(val reason: String) : Check
    }

    /**
     * Standard CRC-32 over everything but the last 4 bytes, compared with the trailing u32 LE.
     * GB: XiaomiActivityFileFetcher.java:105-117; util/CheckSums.java:99-103 (java.util.zip.CRC32).
     * The id is taken from the file itself, as GB does (XiaomiActivityFileFetcher.java:126-127).
     */
    fun check(file: ByteArray): Check {
        if (file.size < MIN_SIZE) return Check.Invalid("too short (${file.size} bytes)")
        val expected = ByteReader(file, file.size - CRC_SIZE).u32le()
        val actual = Crc.crc32(file, 0, file.size - CRC_SIZE)
        if (expected != actual) return Check.Invalid("CRC-32 mismatch")
        return Check.Valid(XiaomiActivityFileId.decode(file), file[XiaomiActivityFileId.SIZE].toInt() and 0xFF)
    }
}
