package dev.wearbridge.app.ui.health

/**
 * Texts for the SpO2 and stress cards. Pure functions, tested without Compose. Readings are
 * (epoch seconds, value) pairs, oldest first.
 */
object MeasurementTexts {
    /**
     * The bands GB's stress readers name in their comments: 0-39 relaxed, 40-59 mild, 60-79 moderate,
     * 80-100 high (GB: service/devices/huami/operations/fetch/FetchStressAutoOperation.java:68-71).
     * The wearable's vendor defines the score; WearBridge only labels it.
     */
    fun stressLevel(value: Int): String = when {
        value < 40 -> "relaxed"
        value < 60 -> "mild"
        value < 80 -> "moderate"
        else -> "high"
    }

    fun spo2Subtitle(readings: List<Pair<Long, Int>>): String =
        if (readings.isEmpty()) {
            "No readings in the last 7 days. SpO2 arrives with \"Sync activity\" on a device that records it."
        } else {
            "${count(readings.size)} · latest ${readings.last().second} % · " +
                "${readings.minOf { it.second }}–${readings.maxOf { it.second }} %"
        }

    fun stressSubtitle(readings: List<Pair<Long, Int>>): String =
        if (readings.isEmpty()) {
            "No readings in the last 7 days. Stress arrives with \"Sync activity\" on a device that records it."
        } else {
            val latest = readings.last().second
            "${count(readings.size)} · latest $latest (${stressLevel(latest)}) · average ${readings.sumOf { it.second } / readings.size}"
        }

    /** Shown under both cards: the values are the wearable's estimates. */
    const val NOT_MEDICAL = "Wearable estimates, not medical measurements."

    private fun count(n: Int) = if (n == 1) "1 reading" else "$n readings"
}
