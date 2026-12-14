package dev.wearbridge.device.xiaomi

import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.ConnectionState
import dev.wearbridge.core.model.FindDeviceFeature
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.feature
import dev.wearbridge.core.protocol.bytes.hexToBytes
import dev.wearbridge.testing.simulator.SimulatedXiaomiBleWatch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Malformed, random and out-of-order notifications must never break the BLE transport (audit H1):
 * each notification is handled in isolation and the session keeps working.
 */
class XiaomiBleRobustnessTest {
    private val logged = mutableListOf<ProtocolEvent>()

    private fun noUnexpectedFailures() =
        assertTrue(logged.none { it.summary.startsWith("Unexpected error in device coroutine") }, "device coroutine failed")

    /** The session still works both ways: a watch push and a phone request. */
    private suspend fun TestScope.assertStillWorks(w: SimulatedXiaomiBleWatch, d: XiaomiDevice, tag: String) {
        assertEquals(ConnectionState.Ready, d.connectionState.value, tag)
        w.batteryLevel = 31
        w.pushBattery()
        testScheduler.advanceUntilIdle()
        assertEquals(31, d.battery.value?.levelPercent, tag)
        d.feature<FindDeviceFeature>()!!.findDevice(true)
        assertTrue(w.findWatchRinging, tag)
        noUnexpectedFailures()
    }

    private fun SimulatedXiaomiBleWatch.characteristics() = listOfNotNull(commandRead, commandWrite, activityData, dataUpload)

    @Test
    fun `random notifications on every characteristic never break the device`() = runTest {
        for (set in listOf(1, 2)) {
            val tag = "set $set"
            logged.clear()
            val w = Ble.watch(set)
            val d = bleDevice(w, Ble.anySetModel, logged)
            d.connect()
            val rnd = Random(set * 104_729)
            for (c in w.characteristics()) {
                repeat(400) {
                    val bytes = ByteArray(rnd.nextInt(0, 40)).also(rnd::nextBytes)
                    // Most inputs look like control packets (index 0, a known type) so the state
                    // machines are reached; the rest are chunks with arbitrary indexes.
                    if (it % 4 != 0 && bytes.size >= 3) {
                        bytes[0] = 0; bytes[1] = 0; bytes[2] = rnd.nextInt(0, 5).toByte()
                    }
                    w.sendRawNotification(c, bytes)
                }
            }
            testScheduler.advanceUntilIdle()
            assertTrue(logged.any { it.isError && it.summary.startsWith("Dropped malformed notification") }, tag)
            assertStillWorks(w, d, tag)
            d.dispose()
        }
    }

    @Test
    fun `hand-made malformed packets are dropped`() = runTest {
        for (set in listOf(1, 2)) {
            val tag = "set $set"
            logged.clear()
            val w = Ble.watch(set)
            val d = bleDevice(w, Ble.anySetModel, logged)
            d.connect()
            val enc = if (set == 1) "01" else "00"
            val read = w.commandRead
            for (hex in listOf(
                "", "00", "0000", "000000", "0000000001", "000001", "000002", "000003", // truncated
                "000009ff", // unknown type
                "0000000${if (set == 1) "0" else "1"}0300", // chunked start with the wrong encrypted flag (GB drops it)
                "000000${enc}ffff", // chunked start announcing 65535 chunks...
                "ffff41", // ...a chunk GB would read as index -1
                "0080aa", // index 0x8000 (negative as a Java short)
                "0500bb", // chunk 5 of 65535: stored, the message never completes
                "000000${enc}0200", "0300cc", // chunk beyond the announced count
                "000000${enc}0000", "0100dd", // zero chunks: every chunk is out of range
                "00000201", // encrypted single without ciphertext
                "00000201deadbeefdeadbeef", // encrypted single that does not decrypt
                "0000020208", // plaintext single with a truncated command
                "00000300", "00000301", "00000100", "00000102", "0000010501000200", // acks while nothing is sent
            )) {
                w.sendRawNotification(read, hex.hexToBytes())
                w.sendRawNotification(w.commandWrite, hex.hexToBytes())
                w.sendRawNotification(w.activityData, hex.hexToBytes())
            }
            testScheduler.advanceUntilIdle() // includes the 5 s missing-chunk timers
            assertTrue(logged.any { it.summary.contains("chunked start with encrypted=") }, tag)
            assertTrue(logged.any { it.summary.contains("while nothing is being sent; ignored") }, tag)
            assertTrue(logged.any { it.summary.contains("ignoring chunk") }, tag)
            assertStillWorks(w, d, tag)
            d.dispose()
        }
    }

    @Test
    fun `an oversized chunked message is discarded without exhausting memory`() = runTest {
        val w = Ble.watch(2)
        val d = bleDevice(w, Ble.miWatchLite, logged)
        d.connect()
        // 65535 chunks announced; 4500 chunks of 240 bytes exceed the 1 MiB reassembly bound.
        w.sendRawNotification(w.commandRead, "00000000ffff".hexToBytes())
        val data = ByteArray(240) { 0x41 }
        for (i in 1..4500) w.sendRawNotification(w.commandRead, byteArrayOf((i and 0xFF).toByte(), (i shr 8).toByte()) + data)
        testScheduler.advanceUntilIdle()
        assertTrue(logged.any { it.isError && it.summary.contains("chunked message over ${XiaomiBleChannel.MAX_MESSAGE_BYTES} bytes; dropped") })
        assertStillWorks(w, d, "oversized")
        d.dispose()
    }

    @Test
    fun `garbage commands inside valid packets are dropped`() = runTest {
        for (set in listOf(1, 3)) {
            val tag = "set $set"
            logged.clear()
            val w = Ble.watch(set)
            val d = bleDevice(w, Ble.anySetModel, logged)
            d.connect()
            val rnd = Random(set * 7919)
            repeat(300) {
                val bytes = ByteArray(rnd.nextInt(0, 64)).also(rnd::nextBytes)
                if (it % 2 == 0 && bytes.size >= 4) {
                    bytes[0] = 0x08; bytes[1] = rnd.nextInt(1, 25).toByte(); bytes[2] = 0x10; bytes[3] = rnd.nextInt(0, 60).toByte()
                }
                // Correctly framed (and encrypted on set 1), so the command parsers are reached.
                w.sendRawCommand(bytes)
            }
            testScheduler.advanceUntilIdle()
            assertStillWorks(w, d, tag)
            d.dispose()
        }
    }

    @Test
    fun `a failing notification stream is reported as link loss, not a crash`() = runTest {
        val w = Ble.watch(1)
        val d = bleDevice(w, Ble.band8, logged)
        d.connect()
        w.failNotifications()
        testScheduler.advanceUntilIdle()
        assertIs<ConnectionError.LinkLost>(assertIs<ConnectionState.Failed>(d.connectionState.value).error)
        assertTrue(logged.any { it.summary.startsWith("BLE reader stopped") })
        noUnexpectedFailures()
        d.connect()
        assertEquals(ConnectionState.Ready, d.connectionState.value)
        d.dispose()
    }

    @Test
    fun `notifications from an unrelated characteristic are ignored`() = runTest {
        val w = Ble.watch(1)
        val d = bleDevice(w, Ble.band8, logged)
        d.connect()
        // The data-upload characteristic has no handler in GB (XC:271-272, XC:389-392).
        w.sendRawNotification(w.dataUpload!!, "00000202080110".hexToBytes())
        testScheduler.advanceUntilIdle()
        assertTrue(logged.any { it.summary.startsWith("upload: ") && it.summary.contains("no handler") })
        assertStillWorks(w, d, "upload")
        d.dispose()
    }
}
