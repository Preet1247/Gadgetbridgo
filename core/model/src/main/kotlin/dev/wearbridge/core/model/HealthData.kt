package dev.wearbridge.core.model

/**
 * One activity sample, typically one minute. Health data: never log values.
 * Absent measurements are null rather than 0 so that charts can show gaps honestly.
 */
data class ActivitySample(
    val timestampEpochSec: Long,
    val steps: Int?,
    val heartRateBpm: Int?,
    val caloriesKcal: Int? = null,
    val intensity: Int? = null,
)

enum class SleepStage { AWAKE, LIGHT, DEEP, REM, UNKNOWN }

data class SleepStageSpan(
    val stage: SleepStage,
    val startEpochSec: Long,
    val endEpochSec: Long,
) {
    init {
        require(endEpochSec >= startEpochSec) { "Sleep span ends before it starts" }
    }

    val durationSec: Long get() = endEpochSec - startEpochSec
}

data class SleepSession(
    val startEpochSec: Long,
    val endEpochSec: Long,
    val stages: List<SleepStageSpan>,
) {
    val totalSleepSec: Long get() = stages.filter { it.stage != SleepStage.AWAKE }.sumOf { it.durationSec }
}

data class HeartRateSample(val timestampEpochSec: Long, val bpm: Int)

/** What a [HealthMeasurement] measures. */
enum class MeasurementKind {
    /** Blood oxygen saturation, percent (1..100). */
    SPO2,

    /** The wearable's stress score, 0..100 (0-39 relaxed, 40-59 mild, 60-79 moderate, 80-100 high, as GB labels it). */
    STRESS,
}

/**
 * A single reading that is not part of the per-minute activity sample, such as SpO2 or stress.
 * [automatic] is true for readings the wearable took on its own, false for ones the user started,
 * and null when the wearable does not say. Health data: never log values.
 */
data class HealthMeasurement(
    val kind: MeasurementKind,
    val timestampEpochSec: Long,
    val value: Int,
    val automatic: Boolean? = null,
) {
    init {
        require(value in rangeOf(kind)) { "Measurement out of range" }
    }

    companion object {
        /**
         * The values WearBridge stores (a WearBridge rule, not a protocol fact: percent and the 0..100
         * stress scale; drivers drop readings outside it).
         */
        fun rangeOf(kind: MeasurementKind): IntRange = when (kind) {
            MeasurementKind.SPO2 -> 1..100
            MeasurementKind.STRESS -> 0..100
        }
    }
}

data class Workout(
    val startEpochSec: Long,
    val endEpochSec: Long,
    val type: String,
    val steps: Int?,
    val distanceMeters: Int?,
    val caloriesKcal: Int?,
    val avgHeartRateBpm: Int?,
)

/**
 * Health data parsed from what a wearable recorded (one file, or a whole sync). Health data: never
 * log values, only counts.
 */
data class ActivityData(
    val samples: List<ActivitySample> = emptyList(),
    val sleep: List<SleepSession> = emptyList(),
    val measurements: List<HealthMeasurement> = emptyList(),
) {
    val isEmpty: Boolean get() = samples.isEmpty() && sleep.isEmpty() && measurements.isEmpty()

    operator fun plus(other: ActivityData) =
        ActivityData(samples + other.samples, sleep + other.sleep, measurements + other.measurements)
}

/** Progress of an [ActivitySyncFeature.syncActivity] run; [filesTotal] is 0 until the list is known. */
data class ActivitySyncProgress(val filesDone: Int, val filesTotal: Int)

/** Outcome of one [ActivitySyncFeature.syncActivity] run. */
data class ActivitySyncResult(
    /** Everything imported during this run (also delivered file by file to the caller). */
    val data: ActivityData,
    /** Distinct files the wearable offered. */
    val filesListed: Int,
    /** Files received intact and imported into [data]. */
    val filesImported: Int,
    /**
     * Files received intact whose type or version WearBridge cannot read yet. Acknowledged (the
     * wearable may delete them), as the reference implementation does, unless the sync kept them
     * ([filesKept]).
     */
    val filesUnsupported: Int,
    /**
     * Files that timed out or failed the checksum or a size limit (never acknowledged: they stay on
     * the wearable), plus files received intact that could not be parsed (acknowledged unless kept).
     */
    val filesFailed: Int,
    /** Of [filesUnsupported] and [filesFailed], those left unacknowledged on the wearable on purpose. */
    val filesKept: Int = 0,
)
