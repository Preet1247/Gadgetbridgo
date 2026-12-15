package dev.wearbridge.app.ui.health

import dev.wearbridge.app.devices.DemoWatch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.FitnessCenter
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.wearbridge.app.AppContainer
import dev.wearbridge.app.ui.Format
import dev.wearbridge.app.ui.appViewModel
import dev.wearbridge.core.model.MeasurementKind
import dev.wearbridge.core.model.SleepStage
import dev.wearbridge.core.ui.EmptyState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

enum class HrRange(val label: String, val seconds: Long) { HOURS_6("6 h", 6 * 3600L), DAY("24 h", 86_400L), WEEK("7 days", 7 * 86_400L) }

data class HealthUi(
    val range: HrRange = HrRange.DAY,
    val fromSec: Long = 0,
    val toSec: Long = 0,
    val heartRate: List<Pair<Long, Int>> = emptyList(),
    val steps: List<Pair<LocalDate, Int>> = emptyList(),
    /** Sleep periods of the last 7 days, newest first. */
    val sleep: List<SleepNight> = emptyList(),
    /** Start of the 7-day window of the SpO2 and stress charts. */
    val weekFromSec: Long = 0,
    val spo2: List<Pair<Long, Int>> = emptyList(),
    val stress: List<Pair<Long, Int>> = emptyList(),
)

class HealthViewModel(c: AppContainer) : ViewModel() {
    private val range = MutableStateFlow(HrRange.DAY)
    private val firstDay = LocalDate.now().minusDays(6)

    private val heartRate = range.flatMapLatest { r ->
        val now = System.currentTimeMillis() / 1000
        c.database.health().observeHeartRateSince(now - r.seconds, DemoWatch.ADDRESS).map { list ->
            Triple(r, now - r.seconds, list.map { it.timestampEpochSec to it.bpm })
        }
    }

    private val steps = c.database.health().observeDailyStepTotals(firstDay.toEpochDay(), DemoWatch.ADDRESS).map { totals ->
        val byDay = totals.associate { it.epochDay to it.steps }
        (0L..6L).map { i -> firstDay.plusDays(i).let { d -> d to (byDay[d.toEpochDay()] ?: 0) } }
    }

    private val weekFrom = System.currentTimeMillis() / 1000 - 7 * 86_400L

    private val sleep = c.database.health().observeSleepSince(weekFrom, DemoWatch.ADDRESS)
        .map { groupSleepNights(it) }

    private val readings = MeasurementKind.entries.associateWith { kind ->
        c.database.health().observeMeasurementsSince(kind.name, weekFrom, DemoWatch.ADDRESS)
            .map { rows -> rows.map { it.timestampEpochSec to it.value } }
    }

    val ui: StateFlow<HealthUi> = combine(heartRate, steps, sleep, readings.getValue(MeasurementKind.SPO2), readings.getValue(MeasurementKind.STRESS)) { (r, from, hr), st, sl, o2, stress ->
        HealthUi(r, from, System.currentTimeMillis() / 1000, hr, st, sl, weekFrom, o2, stress)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HealthUi())

    fun setRange(r: HrRange) {
        range.value = r
    }
}

@Composable
fun HealthScreen(padding: PaddingValues) {
    val vm = appViewModel { HealthViewModel(it) }
    val ui by vm.ui.collectAsStateWithLifecycle()

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            ChartCard("Steps, last 7 days", subtitle = "Total today: ${Format.steps(ui.steps.lastOrNull()?.second ?: 0)}") {
                StepsBarChart(ui.steps)
            }
        }
        item {
            ChartCard(
                "Heart rate",
                subtitle = if (ui.heartRate.isEmpty()) "No readings in this period. Turn on live heart rate or sync activity on a device to record readings."
                else "${ui.heartRate.size} readings · ${ui.heartRate.minOf { it.second }}–${ui.heartRate.maxOf { it.second }} bpm",
            ) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    HrRange.entries.forEachIndexed { i, r ->
                        SegmentedButton(
                            selected = ui.range == r,
                            onClick = { vm.setRange(r) },
                            shape = SegmentedButtonDefaults.itemShape(i, HrRange.entries.size),
                        ) { Text(r.label) }
                    }
                }
                Spacer(Modifier.height(12.dp))
                HeartRateChart(ui.heartRate, ui.fromSec, ui.toSec)
            }
        }
        item {
            if (ui.sleep.isEmpty()) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    EmptyState(
                        icon = Icons.Outlined.Bedtime,
                        title = "Sleep",
                        message = "No sleep recorded in the last 7 days. Use \"Sync activity\" on a device that supports it " +
                            "to import sleep from the wearable.",
                    )
                }
            } else {
                val last = ui.sleep.first()
                ChartCard("Sleep, last 7 days", subtitle = "Latest: ${Format.duration(last.asleepSec)} ${last.durationLabel}") {
                    ui.sleep.forEach { SleepRow(it) }
                }
            }
        }
        item {
            ChartCard("Blood oxygen (SpO2), last 7 days", subtitle = MeasurementTexts.spo2Subtitle(ui.spo2)) {
                if (ui.spo2.isNotEmpty()) {
                    TimeSeriesChart(ui.spo2, ui.weekFromSec, ui.toSec, floor = 50) { n, min, max -> "SpO2 chart, $n readings, from $min to $max percent" }
                    Spacer(Modifier.height(8.dp))
                }
                Text(MeasurementTexts.NOT_MEDICAL, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            ChartCard("Stress, last 7 days", subtitle = MeasurementTexts.stressSubtitle(ui.stress)) {
                if (ui.stress.isNotEmpty()) {
                    TimeSeriesChart(ui.stress, ui.weekFromSec, ui.toSec, floor = 0) { n, min, max -> "Stress chart, $n readings, from $min to $max" }
                    Spacer(Modifier.height(8.dp))
                }
                Text(
                    "0–39 relaxed · 40–59 mild · 60–79 moderate · 80–100 high. ${MeasurementTexts.NOT_MEDICAL}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                EmptyState(
                    icon = Icons.Outlined.FitnessCenter,
                    title = "Workout history",
                    message = "Importing workouts from the wearable is not implemented yet. " +
                        "WearBridge shows only data it really received; see Known limitations.",
                )
            }
        }
    }
}

/** Without stages the wearable reported only the time in bed. */
private val SleepNight.durationLabel: String get() = if (hasStages) "asleep" else "in bed"

@Composable
private fun SleepRow(night: SleepNight) {
    val zone = ZoneId.systemDefault()
    val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(Instant.ofEpochSecond(night.endEpochSec).atZone(zone))
    val stages = if (night.hasStages) {
        listOf(SleepStage.DEEP to "Deep", SleepStage.LIGHT to "Light", SleepStage.REM to "REM", SleepStage.AWAKE to "Awake")
            .mapNotNull { (stage, label) -> night.secondsByStage[stage]?.let { "$label ${Format.duration(it)}" } }
            .joinToString(" · ")
    } else {
        "No stages recorded"
    }
    Column(Modifier.padding(vertical = 6.dp)) {
        Text("$date · ${Format.duration(night.asleepSec)} ${night.durationLabel}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Text(stages, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ChartCard(title: String, subtitle: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}
