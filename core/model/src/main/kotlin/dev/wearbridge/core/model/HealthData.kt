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

data class Workout(
    val startEpochSec: Long,
    val endEpochSec: Long,
    val type: String,
    val steps: Int?,
    val distanceMeters: Int?,
    val caloriesKcal: Int?,
    val avgHeartRateBpm: Int?,
)

/** Result of one synchronisation run. */
data class HealthSyncBatch(
    val samples: List<ActivitySample> = emptyList(),
    val sleep: List<SleepSession> = emptyList(),
    val heartRate: List<HeartRateSample> = emptyList(),
    val workouts: List<Workout> = emptyList(),
    /** Raw files that were fetched but could not be parsed (kept for later re-parsing). */
    val unparsedFiles: Int = 0,
)
