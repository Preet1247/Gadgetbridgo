package dev.wearbridge.app.ui.health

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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.wearbridge.app.AppContainer
import dev.wearbridge.app.ui.Format
import dev.wearbridge.app.ui.appViewModel
import dev.wearbridge.core.ui.EmptyState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate

enum class HrRange(val label: String, val seconds: Long) { HOURS_6("6 h", 6 * 3600L), DAY("24 h", 86_400L), WEEK("7 days", 7 * 86_400L) }

data class HealthUi(
    val range: HrRange = HrRange.DAY,
    val fromSec: Long = 0,
    val toSec: Long = 0,
    val heartRate: List<Pair<Long, Int>> = emptyList(),
    val steps: List<Pair<LocalDate, Int>> = emptyList(),
)

class HealthViewModel(c: AppContainer) : ViewModel() {
    private val range = MutableStateFlow(HrRange.DAY)
    private val firstDay = LocalDate.now().minusDays(6)

    private val heartRate = range.flatMapLatest { r ->
        val now = System.currentTimeMillis() / 1000
        c.database.health().observeHeartRateSince(now - r.seconds).map { list ->
            Triple(r, now - r.seconds, list.map { it.timestampEpochSec to it.bpm })
        }
    }

    private val steps = c.database.health().observeDailyStepTotals(firstDay.toEpochDay()).map { totals ->
        val byDay = totals.associate { it.epochDay to it.steps }
        (0L..6L).map { i -> firstDay.plusDays(i).let { d -> d to (byDay[d.toEpochDay()] ?: 0) } }
    }

    val ui: StateFlow<HealthUi> = combine(heartRate, steps) { (r, from, hr), st ->
        HealthUi(r, from, System.currentTimeMillis() / 1000, hr, st)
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
                subtitle = if (ui.heartRate.isEmpty()) "No readings in this period. Turn on live heart rate on a device to record readings."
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
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                EmptyState(
                    icon = Icons.Outlined.Bedtime,
                    title = "Sleep and workout history",
                    message = "Importing recorded activity, sleep and workouts from the wearable is not implemented yet. " +
                        "WearBridge shows only data it really received; see Known limitations.",
                )
            }
        }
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
