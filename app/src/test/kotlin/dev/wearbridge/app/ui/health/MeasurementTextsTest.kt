package dev.wearbridge.app.ui.health

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MeasurementTextsTest {
    @Test
    fun `stress bands follow the documented boundaries`() {
        val labels = listOf(0, 39, 40, 59, 60, 79, 80, 100).map { MeasurementTexts.stressLevel(it) }
        assertEquals(listOf("relaxed", "relaxed", "mild", "mild", "moderate", "moderate", "high", "high"), labels)
    }

    @Test
    fun `subtitles summarise the readings, latest last`() {
        val spo2 = listOf(100L to 95, 200L to 99, 300L to 97)
        assertEquals("3 readings · latest 97 % · 95–99 %", MeasurementTexts.spo2Subtitle(spo2))
        val stress = listOf(100L to 30, 200L to 61)
        assertEquals("2 readings · latest 61 (moderate) · average 45", MeasurementTexts.stressSubtitle(stress))
        assertEquals("1 reading · latest 20 (relaxed) · average 20", MeasurementTexts.stressSubtitle(listOf(1L to 20)))
    }

    @Test
    fun `empty lists explain where readings come from`() {
        assertTrue(MeasurementTexts.spo2Subtitle(emptyList()).startsWith("No readings in the last 7 days."))
        assertTrue(MeasurementTexts.stressSubtitle(emptyList()).contains("Sync activity"))
    }
}
