package dev.wearbridge.app.devices

import dev.wearbridge.core.model.ActivitySample
import dev.wearbridge.core.model.HealthMeasurement
import dev.wearbridge.core.model.MeasurementKind
import dev.wearbridge.core.model.SleepSession
import dev.wearbridge.core.model.SleepStage
import dev.wearbridge.core.model.SleepStageSpan
import dev.wearbridge.core.storage.HeartRateEntity
import dev.wearbridge.core.storage.MeasurementEntity
import dev.wearbridge.core.storage.SleepSpanEntity
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ActivityRowsTest {
    private val address = "AA:BB:CC:00:00:42"

    @Test
    fun `step days follow the local calendar`() {
        val zone = ZoneId.of("Europe/Berlin") // UTC+2 in June
        val midnight = LocalDate.of(2025, 6, 15).atStartOfDay(zone).toEpochSecond()
        val samples = listOf(
            ActivitySample(midnight - 60, steps = 5, heartRateBpm = null),
            ActivitySample(midnight, steps = 7, heartRateBpm = 60),
            ActivitySample(midnight + 60, steps = null, heartRateBpm = 61),
            ActivitySample(midnight + 86_400 + 60, steps = null, heartRateBpm = 62), // no steps: no day
        )
        val days = ActivityRows.stepDays(samples, zone)
        assertEquals(listOf(LocalDate.of(2025, 6, 14).toEpochDay(), LocalDate.of(2025, 6, 15).toEpochDay()), days.map { it.epochDay })
        assertEquals(midnight, days[1].fromEpochSec)
        assertEquals(midnight + 86_400, days[1].toEpochSec)
        assertEquals(midnight - 86_400, days[0].fromEpochSec)
    }

    @Test
    fun `measurement rows keep kind, value and the automatic flag`() {
        val readings = listOf(
            HealthMeasurement(MeasurementKind.SPO2, 100, 97, automatic = true),
            HealthMeasurement(MeasurementKind.STRESS, 160, 42),
        )
        assertEquals(
            listOf(MeasurementEntity(address, "SPO2", 100, 97, true), MeasurementEntity(address, "STRESS", 160, 42, null)),
            ActivityRows.measurements(address, readings),
        )
    }

    @Test
    fun `heart rate rows only for minutes with a reading`() {
        val samples = listOf(ActivitySample(100, 3, null), ActivitySample(160, null, 72))
        assertEquals(listOf(HeartRateEntity(address, 160, 72)), ActivityRows.heartRates(address, samples))
        assertEquals(2, ActivityRows.samples(address, samples).size)
    }

    @Test
    fun `sleep without stages is kept as one unknown span`() {
        val staged = SleepSession(1000, 4000, listOf(SleepStageSpan(SleepStage.DEEP, 1000, 2500), SleepStageSpan(SleepStage.REM, 2500, 4000)))
        assertEquals(
            listOf(SleepSpanEntity(address, 1000, 2500, "DEEP"), SleepSpanEntity(address, 2500, 4000, "REM")),
            ActivityRows.sleepSpans(address, staged),
        )
        assertEquals(listOf(SleepSpanEntity(address, 1000, 4000, "UNKNOWN")), ActivityRows.sleepSpans(address, SleepSession(1000, 4000, emptyList())))
        assertTrue(ActivityRows.sleepSpans(address, SleepSession(1000, 1000, emptyList())).isEmpty())
    }
}
