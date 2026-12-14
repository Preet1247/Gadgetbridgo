package dev.wearbridge.app.ui.health

import dev.wearbridge.core.model.SleepStage
import dev.wearbridge.core.storage.SleepSpanEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SleepNightsTest {
    @Test
    fun `spans are grouped into nights per device, newest first`() {
        val a = "A"
        val b = "B"
        val spans = listOf(
            SleepSpanEntity(a, 0, 1800, "LIGHT"),
            SleepSpanEntity(a, 1800, 3600, "DEEP"),
            SleepSpanEntity(a, 3600, 3900, "AWAKE"),
            SleepSpanEntity(a, 3900, 6000, "REM"),
            SleepSpanEntity(a, 86_400, 90_000, "UNKNOWN"), // next night
            SleepSpanEntity(b, 1000, 2000, "LIGHT"),
        )
        val nights = groupSleepNights(spans)
        assertEquals(listOf(90_000L, 6000L, 2000L), nights.map { it.endEpochSec })

        val first = nights[1]
        assertEquals(0, first.startEpochSec)
        assertEquals(mapOf(SleepStage.LIGHT to 1800L, SleepStage.DEEP to 1800L, SleepStage.AWAKE to 300L, SleepStage.REM to 2100L), first.secondsByStage)
        assertEquals(5700, first.asleepSec)
        assertTrue(first.hasStages)

        assertFalse(nights[0].hasStages)
        assertEquals(3600, nights[0].asleepSec)
        assertEquals("B", nights[2].address)
    }

    @Test
    fun `an unknown stage name counts as unknown`() {
        val night = groupSleepNights(listOf(SleepSpanEntity("A", 0, 60, "NAPPING"))).single()
        assertEquals(mapOf(SleepStage.UNKNOWN to 60L), night.secondsByStage)
    }
}
