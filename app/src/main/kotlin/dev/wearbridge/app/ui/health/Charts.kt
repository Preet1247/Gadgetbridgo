package dev.wearbridge.app.ui.health

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** Heart rate over a time window. Large histories are downsampled to at most [maxPoints] points. */
@Composable
fun HeartRateChart(
    points: List<Pair<Long, Int>>,
    fromEpochSec: Long,
    toEpochSec: Long,
    modifier: Modifier = Modifier,
    maxPoints: Int = 300,
) {
    val line = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val sampled = remember(points, maxPoints) {
        if (points.size <= maxPoints) points
        else points.chunked((points.size + maxPoints - 1) / maxPoints).map { chunk -> chunk.first().first to chunk.sumOf { it.second } / chunk.size }
    }
    val min = sampled.minOfOrNull { it.second } ?: 0
    val max = sampled.maxOfOrNull { it.second } ?: 0
    val description = if (sampled.isEmpty()) "No heart rate readings" else "Heart rate chart, ${points.size} readings, from $min to $max beats per minute"
    Canvas(modifier.fillMaxWidth().height(160.dp).semantics { contentDescription = description }) {
        val lo = (min - 5).coerceAtLeast(30).toFloat()
        val hi = (max + 5).toFloat().coerceAtLeast(lo + 10f)
        for (i in 0..3) {
            val y = size.height * i / 3f
            drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
        }
        if (sampled.size < 2) return@Canvas
        val span = (toEpochSec - fromEpochSec).coerceAtLeast(1).toFloat()
        val path = Path()
        sampled.forEachIndexed { i, (t, bpm) ->
            val x = (t - fromEpochSec) / span * size.width
            val y = size.height - (bpm - lo) / (hi - lo) * size.height
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, line, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun StepsBarChart(days: List<Pair<LocalDate, Int>>, modifier: Modifier = Modifier) {
    val bar = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceContainerHigh
    val max = (days.maxOfOrNull { it.second } ?: 0).coerceAtLeast(1)
    val description = days.joinToString(", ") { (d, s) -> "${d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())} $s steps" }
    Column(modifier.semantics(mergeDescendants = true) { contentDescription = "Steps per day: $description" }) {
        Canvas(Modifier.fillMaxWidth().height(140.dp)) {
            if (days.isEmpty()) return@Canvas
            val slot = size.width / days.size
            val w = slot * 0.55f
            days.forEachIndexed { i, (_, steps) ->
                val x = i * slot + (slot - w) / 2
                drawRoundRect(track, Offset(x, 0f), Size(w, size.height), CornerRadius(w / 2))
                val h = size.height * steps / max
                if (h > 0) drawRoundRect(bar, Offset(x, size.height - h), Size(w, h), CornerRadius(w / 2))
            }
        }
        Row(Modifier.fillMaxWidth()) {
            days.forEach { (d, _) ->
                Text(
                    d.dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.getDefault()),
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}
