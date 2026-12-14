package dev.wearbridge.device.xiaomi.activity

import dev.wearbridge.core.model.ActivityData
import dev.wearbridge.core.model.ActivitySample
import dev.wearbridge.core.model.SleepSession
import dev.wearbridge.core.model.SleepStage
import dev.wearbridge.core.model.SleepStageSpan

/** What became of one intact (CRC-valid) activity file. */
sealed interface ParsedActivityFile {
    class Imported(val data: ActivityData) : ParsedActivityFile

    /** A type or version WearBridge does not read (yet). */
    class Unsupported(val reason: String) : ParsedActivityFile
}

/**
 * Picks the parser for a file id, as GB's XiaomiActivityParser.create does
 * (GB: service/devices/xiaomi/activity/XiaomiActivityParser.java:75-131), restricted to the two
 * types WearBridge implements:
 *  - ACTIVITY / ACTIVITY_DAILY (0x00) / DETAILS, versions 1..4 -> [DailyDetailsParser];
 *  - ACTIVITY / ACTIVITY_SLEEP_STAGES (0x03) / DETAILS, version 2 -> [SleepStagesParser].
 * Everything else (daily summary, manual samples, sleep details, workouts, GPS) is [Unsupported].
 */
object XiaomiActivityParsers {
    /**
     * Throws [dev.wearbridge.core.protocol.bytes.ProtocolFormatException] when a supported file is
     * malformed.
     */
    fun parse(fileId: XiaomiActivityFileId, file: ByteArray): ParsedActivityFile {
        val activity = fileId.type == XiaomiActivityFileId.TYPE_ACTIVITY && fileId.detailType == XiaomiActivityFileId.DETAIL_DETAILS
        return when {
            activity && fileId.subtype == XiaomiActivityFileId.SUBTYPE_ACTIVITY_DAILY -> {
                val records = DailyDetailsParser.parse(fileId, file)
                    ?: return ParsedActivityFile.Unsupported("daily details version ${fileId.version}")
                ParsedActivityFile.Imported(ActivityData(samples = toSamples(records)))
            }
            activity && fileId.subtype == XiaomiActivityFileId.SUBTYPE_ACTIVITY_SLEEP_STAGES -> {
                val stages = SleepStagesParser.parse(fileId, file)
                    ?: return ParsedActivityFile.Unsupported("sleep stages version ${fileId.version}")
                ParsedActivityFile.Imported(ActivityData(sleep = listOfNotNull(toSleepSession(stages))))
            }
            else -> ParsedActivityFile.Unsupported("no parser for ${fileId.describe()}")
        }
    }

    /**
     * Heart rate values GB treats as valid readings (its chart filter, default bounds):
     * GB: activities/HeartRateUtils.java:24-25 and 66-68.
     */
    val VALID_HEART_RATE = 10..250

    /** One [ActivitySample] per minute that has at least one value. */
    fun toSamples(records: List<DailyDetailsRecord>): List<ActivitySample> = records.mapNotNull { r ->
        val hr = r.heartRateBpm?.takeIf { it in VALID_HEART_RATE }
        if (r.steps == null && hr == null) null else ActivitySample(r.timestampEpochSec, r.steps, hr)
    }

    /**
     * Stage values of the sleep stages file, as GB interprets them:
     *  - 2 = deep, 3 = light, 4 = REM: CONFIRMED-SOURCE, GB: devices/xiaomi/XiaomiSampleProvider.java:104-111.
     *  - Anything else, 5 included: not asleep. GB returns `ActivityKind.UNKNOWN` with the comment
     *    "default to awake" (:112-113), and UNKNOWN is what GB uses for "not asleep" in this provider: it
     *    marks every wake-up time with it (:172, :191). WearBridge's [SleepStage.UNKNOWN] means "asleep,
     *    stage unknown", so these values map to [SleepStage.AWAKE]. That 5 is the watch's awake value
     *    is INFERRED (GB's own sleep-details decoder writes 5 for awake into the same column,
     *    activity/impl/SleepDetailsParser.java:375-390).
     */
    fun stageOf(raw: Int): SleepStage = when (raw) {
        2 -> SleepStage.DEEP
        3 -> SleepStage.LIGHT
        4 -> SleepStage.REM
        else -> SleepStage.AWAKE
    }

    /**
     * WearBridge safety limit (not a protocol fact): stage records more than this far outside the
     * bed-time/wake-up window are ignored, so one corrupt timestamp cannot create a span of years.
     */
    const val STAGE_WINDOW_SEC = 12 * 3600L

    /**
     * WearBridge safety limit (not a protocol fact): a file whose wake-up time is more than this
     * after its bed time is treated as corrupt, so a damaged header cannot store a "night" of years
     * (found by ParserFuzzTest). GB has no such check.
     */
    const val MAX_BED_TO_WAKE_SEC = 24 * 3600L

    /**
     * Builds a session: each record starts a span that lasts until the next record; the last span
     * lasts until the wake-up time (GB overlays the wake-up time as the end of sleep,
     * XiaomiSampleProvider.java:165-193). The session spans the bed and wake-up times and any stage
     * recorded before the bed time (GB: "might be later than first phase change",
     * SleepStagesParser.java:72). Returns null for files GB ignores or an impossible time range
     * (wake-up before bed time, or more than [MAX_BED_TO_WAKE_SEC] after it).
     */
    fun toSleepSession(file: SleepStagesFile): SleepSession? {
        if (!file.hasData || file.wakeupTimeEpochSec < file.bedTimeEpochSec) return null
        if (file.wakeupTimeEpochSec - file.bedTimeEpochSec > MAX_BED_TO_WAKE_SEC) return null
        val window = (file.bedTimeEpochSec - STAGE_WINDOW_SEC)..(file.wakeupTimeEpochSec + STAGE_WINDOW_SEC)
        val records = file.stages.filter { it.timestampEpochSec in window }.sortedBy { it.timestampEpochSec }
        val spans = records.mapIndexedNotNull { i, rec ->
            val end = records.getOrNull(i + 1)?.timestampEpochSec ?: maxOf(file.wakeupTimeEpochSec, rec.timestampEpochSec)
            if (end > rec.timestampEpochSec) SleepStageSpan(stageOf(rec.rawStage), rec.timestampEpochSec, end) else null
        }
        val start = minOf(file.bedTimeEpochSec, spans.firstOrNull()?.startEpochSec ?: file.bedTimeEpochSec)
        val end = maxOf(file.wakeupTimeEpochSec, spans.lastOrNull()?.endEpochSec ?: file.wakeupTimeEpochSec)
        return SleepSession(start, end, spans)
    }
}
