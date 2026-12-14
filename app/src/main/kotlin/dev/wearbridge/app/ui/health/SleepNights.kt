package dev.wearbridge.app.ui.health

import dev.wearbridge.core.model.SleepStage
import dev.wearbridge.core.storage.SleepSpanEntity

/** One sleep period of one device, assembled from stored spans for display. */
data class SleepNight(
    val address: String,
    val startEpochSec: Long,
    val endEpochSec: Long,
    val secondsByStage: Map<SleepStage, Long>,
) {
    /** Time in any stage but [SleepStage.AWAKE]. */
    val asleepSec: Long get() = secondsByStage.filterKeys { it != SleepStage.AWAKE }.values.sum()

    /** True when the wearable reported stages (not only the time in bed). */
    val hasStages: Boolean get() = secondsByStage.keys.any { it != SleepStage.UNKNOWN }
}

/**
 * Groups [spans] into sleep periods, newest first: spans of the same device that follow each other
 * with less than [maxGapSec] in between belong to the same period. A display heuristic, not data
 * from the wearable.
 */
fun groupSleepNights(spans: List<SleepSpanEntity>, maxGapSec: Long = 3600): List<SleepNight> {
    val nights = mutableListOf<SleepNight>()
    for ((address, ofDevice) in spans.groupBy { it.address }) {
        var current = mutableListOf<SleepSpanEntity>()
        var end = Long.MIN_VALUE
        for (span in ofDevice.sortedBy { it.startEpochSec }) {
            if (current.isNotEmpty() && span.startEpochSec - end >= maxGapSec) {
                nights += night(address, current)
                current = mutableListOf()
            }
            current += span
            end = if (current.size == 1) span.endEpochSec else maxOf(end, span.endEpochSec)
        }
        if (current.isNotEmpty()) nights += night(address, current)
    }
    return nights.sortedByDescending { it.endEpochSec }
}

private fun night(address: String, spans: List<SleepSpanEntity>): SleepNight {
    val byStage = spans.groupBy { span -> SleepStage.entries.firstOrNull { it.name == span.stage } ?: SleepStage.UNKNOWN }
        .mapValues { (_, list) -> list.sumOf { it.endEpochSec - it.startEpochSec } }
    return SleepNight(address, spans.minOf { it.startEpochSec }, spans.maxOf { it.endEpochSec }, byStage)
}
