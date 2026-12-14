package dev.wearbridge.device.xiaomi

import dev.wearbridge.core.model.AlarmFeature
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.ConnectionState
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.FindDeviceFeature
import dev.wearbridge.core.model.NotificationFeature
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.WearNotification
import dev.wearbridge.core.model.feature
import dev.wearbridge.core.protocol.engine.OperationTimeoutException
import dev.wearbridge.core.protocol.transport.LinkState
import dev.wearbridge.device.xiaomi.ble.XiaomiBlePacket
import dev.wearbridge.testing.simulator.SimulatedXiaomiBleWatch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The XiaomiCharacteristic packet layer over [SimulatedXiaomiBleWatch]: chunking at different MTUs,
 * acks, NACKs, missing-chunk requests in both directions, the MTU-change restart and link loss in
 * the middle of a transfer.
 */
class XiaomiBleTransportTest {
    private val logged = mutableListOf<ProtocolEvent>()

    private fun noUnexpectedFailures() =
        assertTrue(logged.none { it.summary.startsWith("Unexpected error in device coroutine") }, "device coroutine failed")

    private fun note(body: String, id: Int = 1) = WearNotification(id, "org.example.mail", "Mail", "Subject", body, 1_750_000_000_000L)

    /** A body long enough to need several chunks at any MTU. */
    private val longBody = buildString { repeat(150) { append("line ").append(it).append(". ") } }

    private fun SimulatedXiaomiBleWatch.writesTo(c: java.util.UUID) = writes.filter { it.characteristic == c }

    @Test
    fun `long messages are chunked in both directions at small and large mtu`() = runTest {
        // The encrypted handshake needs about 90 bytes per write (see the MTU 23 test below).
        val cases = listOf(2 to 23, 2 to 64, 2 to 185, 2 to 247, 2 to 517, 1 to 100, 1 to 185, 1 to 247, 1 to 517)
        for ((set, maxMtu) in cases) {
            val tag = "set $set, max MTU $maxMtu"
            logged.clear()
            val w = Ble.watch(set, maxMtu = maxMtu) { firmware = "F".repeat(600) }
            val d = bleDevice(w, Ble.anySetModel, logged)
            d.connect()
            val mtu = minOf(512, maxMtu)
            assertEquals(mtu, w.mtu, tag)

            // Watch -> phone: a 600-character firmware string in the device info reply.
            assertEquals("F".repeat(600), d.deviceInfo.value?.firmwareVersion, tag)
            assertTrue(w.watchChunked > 0, tag)

            // Phone -> watch: a long notification, chunked with at most MTU - 3 bytes per write.
            d.feature<NotificationFeature>()!!.sendNotification(note(longBody))
            assertEquals(longBody, w.receivedNotifications.single().string(5), tag)
            assertTrue(w.phoneChunked > 0, tag)
            val maxWrite = minOf(mtu - 3, 512)
            assertTrue(w.writes.all { it.value.size <= maxWrite }, tag)
            assertTrue(w.writesTo(w.commandWrite).any { it.value.size == maxWrite }, "full-size chunks, $tag")
            assertEquals(emptyList(), w.violations, tag)
            noUnexpectedFailures()
            d.disconnect()
        }
    }

    @Test
    fun `encrypted chunked messages carry the counter in front of the ciphertext`() = runTest {
        val w = Ble.watch(1)
        val d = bleDevice(w, Ble.band8, logged)
        d.connect()
        val singlesBefore = w.phoneSingles
        d.feature<NotificationFeature>()!!.sendNotification(note(longBody))
        assertEquals(longBody, w.receivedNotifications.single().string(5))
        assertEquals(singlesBefore, w.phoneSingles)
        // The chunked start says "encrypted" (XC:461-465) and the counter keeps counting (XC:447-455).
        val start = w.writesTo(w.commandWrite).map { XiaomiBlePacket.decode(it.value) }.filterIsInstance<XiaomiBlePacket.ChunkedStart>().last()
        assertEquals(1, start.encrypted)
        assertEquals((1..w.phoneCounters.size).toList(), w.phoneCounters)
        d.disconnect()
    }

    @Test
    fun `the encrypted set cannot authenticate when the mtu stays at 23`() = runTest {
        // GB-literal (XC:283-296): on the encrypted set a chunked start must say "encrypted", but
        // before authentication nothing is encrypted, so a chunked auth reply is dropped. At ATT MTU
        // 23 the watch's nonce reply does not fit one packet. INFERRED: the simulated watch chunks
        // like GB's phone; real firmware behaviour at this MTU is UNKNOWN.
        val w = Ble.watch(1, maxMtu = 23)
        val e = assertFailsWith<DeviceException> { bleDevice(w, Ble.band8, logged).connect() }
        assertIs<ConnectionError.Timeout>(e.error)
        assertTrue(logged.any { it.summary.contains("chunked start with encrypted=0, expected 1; dropped") })
        assertEquals(LinkState.DISCONNECTED, w.state.value)
    }

    @Test
    fun `a failed mtu exchange falls back to 20-byte writes`() = runTest {
        val w = Ble.watch(2) { failMtuRequest = true }
        val d = bleDevice(w, Ble.miWatchLite, logged)
        d.connect()
        assertEquals(ConnectionState.Ready, d.connectionState.value)
        assertEquals(23, w.mtu)
        assertTrue(logged.any { it.summary.startsWith("MTU request failed") })
        d.feature<NotificationFeature>()!!.sendNotification(note(longBody))
        assertEquals(longBody, w.receivedNotifications.single().string(5))
        assertTrue(w.writes.all { it.value.size <= 20 })
        d.disconnect()
    }

    @Test
    fun `a nack fails the send and the session stays usable`() = runTest {
        for (set in listOf(1, 2)) {
            val tag = "set $set"
            val w = Ble.watch(set)
            val d = bleDevice(w, Ble.anySetModel, logged)
            d.connect()
            val find = d.feature<FindDeviceFeature>()!!
            // Single (set 1) or chunked (set 2) NACK: `00 00 03 01` / `00 00 01 02` (XC:395-416, XC:333-341).
            w.nackNext = 1
            val e = assertFailsWith<DeviceException> { find.findDevice(true) }
            assertIs<ConnectionError.ProtocolError>(e.error, tag)
            assertIs<XiaomiNackException>(e.cause, tag)
            assertEquals(false, w.findWatchRinging, tag)
            // Chunked NACK of a long message.
            w.nackNext = 1
            assertFailsWith<DeviceException> { d.feature<NotificationFeature>()!!.sendNotification(note(longBody)) }
            assertTrue(w.receivedNotifications.isEmpty(), tag)
            // Next messages go through.
            find.findDevice(true)
            assertEquals(true, w.findWatchRinging, tag)
            assertEquals(ConnectionState.Ready, d.connectionState.value, tag)
            d.disconnect()
        }
    }

    @Test
    fun `a nacked clock update does not fail the connection`() = runTest {
        // GB sends the clock without a NACK callback; WearBridge logs and continues. Message 3 on the
        // encrypted set is the clock (after auth steps 1 and 3), message 2 on a plaintext set.
        for ((set, n) in listOf(1 to 3, 2 to 2)) {
            logged.clear()
            val w = Ble.watch(set) { nackMessages = setOf(n) }
            val d = bleDevice(w, Ble.anySetModel, logged)
            d.connect()
            assertEquals(ConnectionState.Ready, d.connectionState.value, "set $set")
            assertEquals(null, w.lastClock, "set $set")
            assertTrue(logged.any { it.summary == "Watch rejected the clock update" }, "set $set")
            assertEquals(77, d.battery.value?.levelPercent)
            d.disconnect()
        }
    }

    @Test
    fun `a nacked handshake fails the connection cleanly`() = runTest {
        val w = Ble.watch(1) { nackNext = 100 }
        val e = assertFailsWith<DeviceException> { bleDevice(w, Ble.band8, logged).connect() }
        assertIs<ConnectionError.ProtocolError>(e.error)
        assertEquals(LinkState.DISCONNECTED, w.state.value)
    }

    @Test
    fun `a lost ack times out and the next message goes through`() = runTest {
        for (set in listOf(1, 2)) {
            val tag = "set $set"
            val w = Ble.watch(set)
            val d = bleDevice(w, Ble.anySetModel, logged)
            d.connect()
            val find = d.feature<FindDeviceFeature>()!!
            w.loseAcks = 1
            val start = testScheduler.currentTime
            assertFailsWith<OperationTimeoutException> { find.findDevice(true) }
            val waited = testScheduler.currentTime - start
            assertTrue(waited >= XiaomiBleChannel.ACK_TIMEOUT_MS && waited < 2 * XiaomiBleChannel.ACK_TIMEOUT_MS, "$tag: waited $waited ms")
            assertEquals(true, w.findWatchRinging, tag) // the watch did act on it
            find.findDevice(false)
            assertEquals(false, w.findWatchRinging, tag)
            assertEquals(ConnectionState.Ready, d.connectionState.value, tag)
            d.disconnect()
        }
    }

    @Test
    fun `chunks the watch asks for again are resent`() = runTest {
        for (set in listOf(1, 2)) {
            val tag = "set $set"
            val w = Ble.watch(set, maxMtu = 100)
            val d = bleDevice(w, Ble.anySetModel, logged)
            d.connect()
            // The watch "loses" chunks 2 and 4 and lists them in `00 00 01 05 ...` (XC:342-356).
            w.dropIncomingChunks = setOf(2, 4)
            d.feature<NotificationFeature>()!!.sendNotification(note(longBody))
            assertEquals(longBody, w.receivedNotifications.single().string(5), tag)
            assertEquals(listOf(listOf(2, 4)), w.watchResendRequests, tag)
            assertTrue(logged.any { it.summary.contains("watch asked for 2 chunk(s)") }, tag)
            assertEquals(emptyList(), w.violations, tag)
            d.disconnect()
        }
    }

    @Test
    fun `the phone asks for chunks missing after five seconds`() = runTest {
        // XC:172-213: 5 s after the last chunk, ask for the missing ones with `00 00 01 05 ...`.
        val w = Ble.watch(1) {
            firmware = "F".repeat(600) // device info reply needs 3 chunks at MTU 247
            omitOutgoingChunk = 2
        }
        val d = bleDevice(w, Ble.band8, logged)
        d.connect()
        assertEquals("F".repeat(600), d.deviceInfo.value?.firmwareVersion)
        assertEquals(listOf(listOf(2)), w.phoneResendRequests)
        assertTrue(logged.any { it.summary.contains("no chunk for 5000 ms; asking for 1 missing chunk(s)") })
        d.disconnect()
    }

    @Test
    fun `an undecodable chunk is dropped and requested again`() = runTest {
        val w = Ble.watch(2, maxMtu = 23)
        val d = bleDevice(w, Ble.miWatchLite, logged)
        d.connect()
        val alarms = d.feature<AlarmFeature>()!!
        repeat(6) { alarms.saveAlarm(dev.wearbridge.core.model.Alarm(null, 6, it, enabled = true, repeatDays = 0x7F)) }
        w.truncateOutgoingChunk = 3
        val list = alarms.readAlarms()
        assertEquals((1..6).toList(), list.map { it.id })
        assertEquals(listOf(listOf(3)), w.phoneResendRequests)
        assertTrue(logged.any { it.isError && it.summary.startsWith("Dropped malformed notification (1 bytes") })
        noUnexpectedFailures()
        d.disconnect()
    }

    @Test
    fun `a message is sent again from scratch when the mtu changes mid-message`() = runTest {
        for (set in listOf(1, 2)) {
            val tag = "set $set"
            logged.clear()
            val w = Ble.watch(set)
            val d = bleDevice(w, Ble.anySetModel, logged)
            d.connect()
            val countersBefore = w.phoneCounters.toList()
            // XC:357-368: an empty resend request after the MTU changed means "send it all again".
            w.restartNextChunked = 120
            val writesBefore = w.writes.size
            d.feature<NotificationFeature>()!!.sendNotification(note(longBody))
            assertEquals(longBody, w.receivedNotifications.single().string(5), tag)
            assertTrue(logged.any { it.summary.contains("MTU changed while sending") }, tag)
            // The second attempt uses the new size...
            val after = w.writes.drop(writesBefore)
            val restartAt = after.indexOfLast { XiaomiBlePacket.decode(it.value) is XiaomiBlePacket.ChunkedStart }
            assertTrue(after.drop(restartAt).all { it.value.size <= 117 }, tag)
            // ...and, on the encrypted set, a fresh counter: no nonce is used twice.
            if (set == 1) {
                val new = w.phoneCounters.drop(countersBefore.size)
                assertEquals(new.distinct(), new, tag)
                assertTrue(new.all { it > countersBefore.last() }, tag)
            }
            assertEquals(emptyList(), w.violations, tag)
            d.disconnect()
        }
    }

    @Test
    fun `a link drop mid-transfer fails the send and the device reconnects`() = runTest {
        for (set in listOf(1, 2)) {
            val tag = "set $set"
            val w = Ble.watch(set)
            val d = bleDevice(w, Ble.anySetModel, logged)
            d.connect()
            w.dropOnIncomingChunk = 2
            val start = testScheduler.currentTime
            val e = assertFailsWith<DeviceException> { d.feature<NotificationFeature>()!!.sendNotification(note(longBody)) }
            assertTrue(e.error is ConnectionError.LinkLost || e.error is ConnectionError.GattError, "$tag: ${e.error}")
            assertTrue(testScheduler.currentTime - start < XiaomiBleChannel.ACK_TIMEOUT_MS, "fails promptly, $tag")
            testScheduler.advanceUntilIdle()
            assertIs<ConnectionError.LinkLost>(assertIs<ConnectionState.Failed>(d.connectionState.value).error, tag)
            d.connect()
            d.feature<NotificationFeature>()!!.sendNotification(note("after reconnect", id = 2))
            assertEquals("after reconnect", w.receivedNotifications.last().string(5), tag)
            noUnexpectedFailures()
            d.disconnect()
        }
    }

    @Test
    fun `a very long command is carried in hundreds of chunks`() = runTest {
        val w = Ble.watch(2)
        val d = bleDevice(w, Ble.miWatchLite, logged)
        d.connect()
        val body = "x".repeat(70_000)
        d.feature<NotificationFeature>()!!.sendNotification(note(body))
        assertEquals(body, w.receivedNotifications.single().string(5))
        val chunkWrites = w.writesTo(w.commandWrite).count { XiaomiBlePacket.decode(it.value) is XiaomiBlePacket.Chunk }
        assertTrue(chunkWrites > 280, "$chunkWrites chunks")
        d.disconnect()
    }

    @Test
    fun `received chunked messages are acknowledged with start and end acks`() = runTest {
        val w = Ble.watch(2)
        val d = bleDevice(w, Ble.miWatchLite, logged)
        d.connect()
        testScheduler.advanceUntilIdle()
        // Every watch message on a plaintext set is chunked; the phone answers each with
        // `00 00 01 01` then `00 00 01 00` on the same characteristic (XC:517-527).
        val acks = w.writesTo(w.commandRead).map { it.value.toList() }
        assertEquals(w.watchChunked * 2, acks.size)
        assertEquals(List(w.watchChunked) { listOf(XiaomiBlePacket.START_ACK.toList(), XiaomiBlePacket.END_ACK.toList()) }.flatten(), acks)
        d.disconnect()
    }
}
