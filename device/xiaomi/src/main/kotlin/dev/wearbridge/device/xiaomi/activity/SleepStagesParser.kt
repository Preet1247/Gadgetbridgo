package dev.wearbridge.device.xiaomi.activity

import dev.wearbridge.core.protocol.bytes.ByteReader

/** A stage change: from [timestampEpochSec] the wearable reports [rawStage]. */
data class SleepStageRecord(val timestampEpochSec: Long, val rawStage: Int)

/** Contents of a sleep stages file. Durations are minutes. Health data: never log values. */
data class SleepStagesFile(
    val totalSleepMinutes: Int,
    val bedTimeEpochSec: Long,
    val wakeupTimeEpochSec: Long,
    val deepMinutes: Int,
    val lightMinutes: Int,
    val remMinutes: Int,
    val awakeMinutes: Int,
    val stages: List<SleepStageRecord>,
    /** Bytes after the last complete record (before the CRC); ignored. */
    val trailingBytes: Int,
) {
    /** GB ignores a file with no bed time, wake-up time or duration. GB: SleepStagesParser.java:93-96. */
    val hasData: Boolean get() = bedTimeEpochSec != 0L && wakeupTimeEpochSec != 0L && totalSleepMinutes != 0
}

/**
 * ACTIVITY / ACTIVITY_SLEEP_STAGES / DETAILS files, version 2 only.
 * GB: service/devices/xiaomi/activity/impl/SleepStagesParser.java:48-122 (CONFIRMED-SOURCE):
 *
 * ```
 * id (7) | pad (1) | 7 unknown | s16 total sleep min | u32 bed time | u32 wake-up time | 3 unknown
 *        | s16 deep min | s16 light min | s16 REM min | s16 awake min | 1 unknown
 *        | repeated { u32 timestamp | u8 stage } | CRC-32 (4)
 * ```
 *
 * Deviation (INFERRED): GB loops over the stage records until the end of the whole file, CRC
 * included (it does not strip the CRC, unlike DailyDetailsParser.java:69). WearBridge stops before
 * the CRC that the container check verified (XiaomiActivityFileFetcher.java:105-106), and ignores
 * a trailing partial record instead of failing on it.
 */
object SleepStagesParser {
    const val SUPPORTED_VERSION = 2

    /** Returns null for versions other than 2 (GB: SleepStagesParser.java:50-53). */
    fun parse(fileId: XiaomiActivityFileId, file: ByteArray): SleepStagesFile? {
        if (fileId.version != SUPPORTED_VERSION) return null
        val r = ByteReader(file, ActivityFileContainer.BODY_OFFSET, file.size - ActivityFileContainer.CRC_SIZE)
        r.skip(7) // unknown ("always FF FF ..."). GB: :62-68.
        val totalSleep = r.s16le() // GB: :71
        val bedTime = r.u32le() // GB: :73
        val wakeupTime = r.u32le() // GB: :75
        r.skip(3) // unknown. GB: :77-80.
        val deep = r.s16le() // GB: :83
        val light = r.s16le() // GB: :85
        val rem = r.s16le() // GB: :87
        val awake = r.s16le() // GB: :89
        val summary = SleepStagesFile(totalSleep, bedTime, wakeupTime, deep, light, rem, awake, emptyList(), 0)
        if (!summary.hasData) return summary
        r.skip(1) // unknown. GB: :111.
        val stages = mutableListOf<SleepStageRecord>()
        while (r.remaining >= RECORD_SIZE) {
            stages += SleepStageRecord(r.u32le(), r.u8()) // GB: :112-122.
        }
        return summary.copy(stages = stages, trailingBytes = r.remaining)
    }

    private const val RECORD_SIZE = 5

    private fun ByteReader.s16le(): Int = u16le().toShort().toInt()
}
