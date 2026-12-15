package dev.wearbridge.app.devices

import dev.wearbridge.core.model.ActivitySample
import dev.wearbridge.core.model.HealthMeasurement
import dev.wearbridge.core.model.SleepSession
import dev.wearbridge.core.model.SleepStage
import dev.wearbridge.core.storage.ActivitySampleEntity
import dev.wearbridge.core.storage.HeartRateEntity
import dev.wearbridge.core.storage.MeasurementEntity
import dev.wearbridge.core.storage.SleepSpanEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * How synced activity maps onto the database tables. Pure functions, so the mapping is tested without
 * Room; [RoomDeviceStore.saveActivity] does the writing.
 */
object ActivityRows {
    /** One local calendar day, as epoch seconds [fromEpochSec, toEpochSec). */
    data class DayWindow(val epochDay: Long, val fromEpochSec: Long, val toEpochSec: Long)

    fun samples(address: String, samples: List<ActivitySample>): List<ActivitySampleEntity> =
        samples.map { ActivitySampleEntity(address, it.timestampEpochSec, it.steps, it.heartRateBpm, it.caloriesKcal, it.intensity) }

    fun measurements(address: String, readings: List<HealthMeasurement>): List<MeasurementEntity> =
        readings.map { MeasurementEntity(address, it.kind.name, it.timestampEpochSec, it.value, it.automatic) }

    /** The heart-rate readings of [samples], so that heart-rate charts include synced history. */
    fun heartRates(address: String, samples: List<ActivitySample>): List<HeartRateEntity> =
        samples.mapNotNull { s -> s.heartRateBpm?.let { HeartRateEntity(address, s.timestampEpochSec, it) } }

    /** Local days in [zone] that have step counts in [samples], oldest first. */
    fun stepDays(samples: List<ActivitySample>, zone: ZoneId): List<DayWindow> =
        samples.asSequence()
            .filter { it.steps != null }
            .map { Instant.ofEpochSecond(it.timestampEpochSec).atZone(zone).toLocalDate() }
            .distinct()
            .sorted()
            .map { day -> DayWindow(day.toEpochDay(), day.startOfDay(zone), day.plusDays(1).startOfDay(zone)) }
            .toList()

    /**
     * Sleep spans for [session]. A session without stage records is stored as one [SleepStage.UNKNOWN]
     * span, so the night is not lost; an empty session yields nothing.
     */
    fun sleepSpans(address: String, session: SleepSession): List<SleepSpanEntity> {
        val spans = session.stages.filter { it.endEpochSec > it.startEpochSec }
        return when {
            spans.isNotEmpty() -> spans.map { SleepSpanEntity(address, it.startEpochSec, it.endEpochSec, it.stage.name) }
            session.endEpochSec > session.startEpochSec ->
                listOf(SleepSpanEntity(address, session.startEpochSec, session.endEpochSec, SleepStage.UNKNOWN.name))
            else -> emptyList()
        }
    }

    private fun LocalDate.startOfDay(zone: ZoneId): Long = atStartOfDay(zone).toEpochSecond()
}
