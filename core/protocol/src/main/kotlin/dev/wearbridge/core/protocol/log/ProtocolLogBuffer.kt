package dev.wearbridge.core.protocol.log

import dev.wearbridge.core.model.Direction
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.ProtocolLogSink
import dev.wearbridge.core.model.Sensitivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * In-memory ring buffer behind the protocol debugging console. Never written to disk.
 *
 * Defence in depth: payloads that are not [Sensitivity.PUBLIC] are dropped at ingestion, so even a
 * buggy UI cannot display authentication material or personal data. When debugging is disabled only
 * lifecycle ([Direction.INTERNAL]) and error events are kept, without payloads.
 */
class ProtocolLogBuffer(private val capacity: Int = 2_000) : ProtocolLogSink {
    private val _events = MutableStateFlow<List<ProtocolEvent>>(emptyList())
    val events: StateFlow<List<ProtocolEvent>> = _events.asStateFlow()

    @Volatile
    var debugEnabled: Boolean = false

    override fun log(event: ProtocolEvent) {
        if (!debugEnabled && event.direction != Direction.INTERNAL && !event.isError) return
        val sanitized = when {
            !debugEnabled -> event.copy(payload = null)
            event.sensitivity != Sensitivity.PUBLIC -> event.copy(payload = null)
            else -> event
        }
        _events.update { current ->
            val next = if (current.size >= capacity) current.drop(current.size - capacity + 1) else current
            next + sanitized
        }
    }

    fun clear() {
        _events.value = emptyList()
    }
}
