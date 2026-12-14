package dev.wearbridge.app.ui.settings

import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.wearbridge.app.AppContainer
import dev.wearbridge.app.ui.appViewModel
import dev.wearbridge.core.model.Direction
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.Redaction
import dev.wearbridge.core.protocol.bytes.toHex
import dev.wearbridge.core.storage.AppSettings
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class ProtocolLogViewModel(private val c: AppContainer) : ViewModel() {
    val events: StateFlow<List<ProtocolEvent>> = c.protocolLog.events
    val settings: StateFlow<AppSettings> = c.settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())
    fun setDebug(enabled: Boolean) = viewModelScope.launch { c.settings.setProtocolDebug(enabled) }
    fun clear() = c.protocolLog.clear()
}

private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault())

/** One line per event; MAC addresses partially redacted so logs can be shared in bug reports. */
fun ProtocolEvent.render(): String = buildString {
    append(timeFormat.format(Instant.ofEpochMilli(timestampMs)))
    append(' ').append(Redaction.mac(deviceAddress))
    append(' ').append(when (direction) { Direction.TX -> "→"; Direction.RX -> "←"; Direction.INTERNAL -> "•" })
    append(' ').append(channel).append(": ").append(summary)
    sizeBytes?.let { append(" [").append(it).append(" B]") }
    durationMs?.let { append(" (").append(it).append(" ms)") }
    displayablePayload?.let { append("\n    ").append(it.toHex()) }
}

@Composable
fun ProtocolLogScreen(padding: PaddingValues) {
    val vm = appViewModel { ProtocolLogViewModel(it) }
    val events by vm.events.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var errorsOnly by remember { mutableStateOf(false) }
    val shown = if (errorsOnly) events.filter { it.isError } else events

    LazyColumn(
        contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp),
        reverseLayout = false,
    ) {
        item {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Record protocol traffic", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Kept in memory only, cleared when the app closes. Keys, notification text and health values are never recorded.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(checked = settings.protocolDebug, onCheckedChange = vm::setDebug)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(selected = errorsOnly, onClick = { errorsOnly = !errorsOnly }, label = { Text("Errors only") })
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = vm::clear) { Text("Clear") }
                    TextButton(onClick = {
                        val text = shown.joinToString("\n") { it.render() }
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                        runCatching { context.startActivity(Intent.createChooser(send, "Share redacted log")) }
                    }, enabled = shown.isNotEmpty()) { Text("Share") }
                }
                Text("${shown.size} events", style = MaterialTheme.typography.labelSmall)
            }
            HorizontalDivider()
        }
        items(shown.asReversed()) { e ->
            Text(
                e.render(),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                color = if (e.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
    }
}
