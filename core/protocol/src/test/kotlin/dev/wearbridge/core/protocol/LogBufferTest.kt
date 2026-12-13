package dev.wearbridge.core.protocol

import dev.wearbridge.core.model.Direction
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.Redaction
import dev.wearbridge.core.model.Sensitivity
import dev.wearbridge.core.protocol.log.ProtocolLogBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LogBufferTest {
    private fun ev(dir: Direction, s: Sensitivity, isError: Boolean = false) =
        ProtocolEvent(0, "AA:BB:CC:DD:EE:FF", dir, "cmd", "x", 3, s, byteArrayOf(1, 2, 3), isError = isError)

    @Test
    fun `secret and personal payloads never reach the buffer`() {
        val log = ProtocolLogBuffer().apply { debugEnabled = true }
        log.log(ev(Direction.TX, Sensitivity.SECRET))
        log.log(ev(Direction.RX, Sensitivity.PERSONAL))
        log.log(ev(Direction.RX, Sensitivity.PUBLIC))
        val e = log.events.value
        assertEquals(3, e.size)
        assertNull(e[0].payload)
        assertNull(e[1].payload)
        assertEquals(3, e[2].payload!!.size)
    }

    @Test
    fun `without debug mode only lifecycle and errors are kept, without payloads`() {
        val log = ProtocolLogBuffer()
        log.log(ev(Direction.TX, Sensitivity.PUBLIC))
        log.log(ev(Direction.INTERNAL, Sensitivity.PUBLIC))
        log.log(ev(Direction.RX, Sensitivity.PUBLIC, isError = true))
        assertEquals(2, log.events.value.size)
        log.events.value.forEach { assertNull(it.payload) }
    }

    @Test
    fun `ring buffer keeps the newest events`() {
        val log = ProtocolLogBuffer(capacity = 3)
        repeat(5) { i -> log.log(ProtocolEvent(i.toLong(), "a", Direction.INTERNAL, "c", "$i")) }
        assertEquals(listOf("2", "3", "4"), log.events.value.map { it.summary })
    }

    @Test
    fun `mac addresses are masked`() {
        assertEquals("AA:BB:CC:XX:XX:XX", Redaction.mac("AA:BB:CC:DD:EE:FF"))
        assertEquals("<redacted>", Redaction.mac("garbage"))
    }
}
