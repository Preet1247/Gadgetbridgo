package dev.wearbridge.device.xiaomi.activity

import dev.wearbridge.core.model.ActivityData
import dev.wearbridge.core.model.ActivitySample
import dev.wearbridge.core.model.HealthMeasurement
import dev.wearbridge.core.model.MeasurementKind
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
 * (GB: service/devices/xiaomi/activity/XiaomiActivityParser.java:75-131), restricted to the
 * types WearBridge implements:
 *  - ACTIVITY / ACTIVITY_DAILY (0x00) / DETAILS, versions 1..4 -> [DailyDetailsParser];
 *  - ACTIVITY / ACTIVITY_SLEEP_STAGES (0x03) / DETAILS, version 2 -> [SleepStagesParser];
 *  - ACTIVITY / ACTIVITY_SLEEP (0x08) / any detail type, versions up to 4 -> [SleepDetailsParser]
 *    (GB: :113-114 picks it whatever the detail type).
 * Everything else (daily summary, manual samples, workouts, GPS) is [Unsupported].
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
                ParsedActivityFile.Imported(ActivityData(samples = toSamples(records), measurements = toMeasurements(records)))
            }
            activity && fileId.subtype == XiaomiActivityFileId.SUBTYPE_ACTIVITY_SLEEP_STAGES -> {
                val stages = SleepStagesParser.parse(fileId, file)
                    ?: return ParsedActivityFile.Unsupported("sleep stages version ${fileId.version}")
                ParsedActivityFile.Imported(ActivityData(sleep = listOfNotNull(toSleepSession(stages))))
            }
            fileId.type == XiaomiActivityFileId.TYPE_ACTIVITY && fileId.subtype == XiaomiActivityFileId.SUBTYPE_ACTIVITY_SLEEP -> {
                val details = SleepDetailsParser.parse(fileId, file)
                    ?: return ParsedActivityFile.Unsupported("sleep details version ${fileId.version}")
                ParsedActivityFile.Imported(ActivityData(sleep = listOfNotNull(toSleepSession(details))))
            }
            else -> ParsedActivityFile.Unsupported("no parser for ${fileId.describe()}")
        }
    }

    /**
     * Heart rate values GB treats as valid readings (its chart filter, default bounds):
     * GB: activities/HeartRateUtils.java:24-25 and 66-68.
     */
    val VALID_HEART_RATE = 10..250

    /**
     * SpO2 and stress readings of the daily details file. GB shows neither when it is 0
     * (devices/xiaomi/XiaomiSpo2SampleProvider.java:32-34, XiaomiStressSampleProvider.java:32-34); WearBridge
     * also drops values above 100 (a WearBridge rule: percent and the 0..100 stress scale). Whether a
     * reading was automatic is not in the file (GB: type UNKNOWN).
     */
    fun toMeasurements(records: List<DailyDetailsRecord>): List<HealthMeasurement> = records.flatMap { r ->
        listOfNotNull(
            r.spo2?.takeIf { it in 1..100 }?.let { HealthMeasurement(MeasurementKind.SPO2, r.timestampEpochSec, it) },
            r.stress?.takeIf { it in 1..100 }?.let { HealthMeasurement(MeasurementKind.STRESS, r.timestampEpochSec, it) },
        )
    }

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

    /**
     * Stage values of the sleep-details file. GB decodes 0 = awake, 1 = light, 2 = deep, 3 = REM,
     * 4 = not sleeping and anything else = N/A (GB: activity/impl/SleepDetailsParser.java:375-390),
     * and its sample provider counts only deep, light and REM as sleep
     * (devices/xiaomi/XiaomiSampleProvider.java:103-113). So 0, 4 and unknown values are not sleep:
     * [SleepStage.AWAKE], as in [stageOf].
     */
    fun detailsStageOf(raw: Int): SleepStage = when (raw) {
        1 -> SleepStage.LIGHT
        2 -> SleepStage.DEEP
        3 -> SleepStage.REM
        else -> SleepStage.AWAKE
    }

    /**
     * Builds a session from a sleep-details file. Each stage entry lasts its own number of minutes,
     * cut at the next entry and at the end of the stage window (a WearBridge bound, so one corrupt
     * length cannot add days). Two entries at the same time: the later one wins, as in GB's range
     * map (XiaomiSampleProvider.java:120-200). A file with no usable stage keeps its bed and wake-up
     * time and is stored as "asleep, stage unknown"; GB shows such a night as light sleep (:185-189).
     * Returns null for an impossible time range (zero, wake-up before bed time, or more than
     * [MAX_BED_TO_WAKE_SEC] after it) and for an empty night.
     */
    fun toSleepSession(file: SleepDetailsFile): SleepSession? {
        val bed = file.bedTimeEpochSec
        val wake = file.wakeupTimeEpochSec
        if (bed == 0L || wake < bed || wake - bed > MAX_BED_TO_WAKE_SEC) return null
        val window = (bed - STAGE_WINDOW_SEC)..(wake + STAGE_WINDOW_SEC)
        val entries = file.stages
            .filter { it.startEpochSec in window }
            .sortedBy { it.startEpochSec }
            .asReversed().distinctBy { it.startEpochSec }.asReversed()
        val spans = entries.mapIndexedNotNull { i, e ->
            val end = minOf(e.startEpochSec + e.minutes * 60L, entries.getOrNull(i + 1)?.startEpochSec ?: Long.MAX_VALUE, window.last)
            if (end > e.startEpochSec) SleepStageSpan(detailsStageOf(e.rawStage), e.startEpochSec, end) else null
        }
        if (spans.isEmpty() && wake == bed) return null
        val start = minOf(bed, spans.firstOrNull()?.startEpochSec ?: bed)
        val end = maxOf(wake, spans.lastOrNull()?.endEpochSec ?: wake)
        return SleepSession(start, end, spans)
    }
}
