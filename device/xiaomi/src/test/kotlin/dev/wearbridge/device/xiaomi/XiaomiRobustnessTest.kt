package dev.wearbridge.device.xiaomi

import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.ConnectionState
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.NotificationFeature
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.SecretProvider
import dev.wearbridge.core.model.WearNotification
import dev.wearbridge.core.model.feature
import dev.wearbridge.core.protocol.bytes.hexToBytes
import dev.wearbridge.core.protocol.driver.DriverDependencies
import dev.wearbridge.testing.simulator.SimulatedLinkFactory
import dev.wearbridge.testing.simulator.SimulatedXiaomiWatch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.time.ZoneId
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Audit H1 and M4: input from the watch must never crash the app, and commands that cannot be
 * framed must be rejected instead of corrupting the stream.
 */
class XiaomiRobustnessTest {
    private val address = "AA:BB:CC:00:00:02"
    private val key = "00112233445566778899aabbccddeeff".hexToBytes()
    private val band9 = XiaomiModels.all.first { it.id == "xiaomi_smart_band_9" }
    private val logged = mutableListOf<ProtocolEvent>()

    private fun TestScope.newDevice(watch: SimulatedXiaomiWatch): XiaomiDevice {
        val deps = DriverDependencies(
            links = SimulatedLinkFactory(mapOf(address to watch)),
            secrets = SecretProvider { _, _ -> key.copyOf() },
            log = { logged += it },
            clock = { 1_750_000_000_000L + testScheduler.currentTime },
            zone = { ZoneId.of("UTC") },
        )
        return XiaomiDevice(address, band9, deps, { PhoneIdentity(35, "Pixel Test", "DE") }, { true },
            StandardTestDispatcher(testScheduler), random = java.security.SecureRandom())
    }

    private fun watch(version: Int) = SimulatedXiaomiWatch(address, key, sppVersion = version, random = Random(11))

    private fun noUnexpectedFailures() =
        assertTrue(logged.none { it.summary.startsWith("Unexpected error in device coroutine") }, "device coroutine failed")

    private fun notification(body: String) =
        WearNotification(1, "org.example.mail", "Mail", "Hi", body, 1_750_000_000_000L)

    @Test
    fun `truncated nested message is dropped and the connection survives`() = runTest {
        for (version in listOf(1, 2)) {
            val w = watch(version)
            val d = newDevice(w)
            d.connect()
            val before = d.battery.value
            // (2,1) battery whose system section holds a truncated length-delimited field 2 (audit H1 a).
            w.sendRawCommand("0802100122021205".hexToBytes())
            // A length varint near Long.MAX_VALUE at the top level (audit H1 b / M7).
            w.sendRawCommand("0aFFFFFFFFFFFFFFFF7F00".hexToBytes())
            testScheduler.advanceUntilIdle()
            assertEquals(ConnectionState.Ready, d.connectionState.value, "v$version")
            assertEquals(before, d.battery.value)
            assertTrue(logged.any { it.isError && it.summary.startsWith("Dropped malformed command 2,1") }, "v$version")
            // Still working: a valid battery push is applied.
            w.pushBattery()
            testScheduler.advanceUntilIdle()
            assertEquals(77, d.battery.value?.levelPercent)
            noUnexpectedFailures()
            d.dispose()
        }
    }

    @Test
    fun `random command bytes never break the device`() = runTest {
        for (version in listOf(1, 2)) {
            val w = watch(version)
            val d = newDevice(w)
            d.connect()
            val rnd = Random(version * 7919)
            repeat(400) {
                val bytes = ByteArray(rnd.nextInt(0, 64)).also(rnd::nextBytes)
                // Half of the inputs start like a real command header so the nested parsers are reached.
                if (it % 2 == 0 && bytes.size >= 4) {
                    bytes[0] = 0x08; bytes[1] = (rnd.nextInt(1, 25)).toByte(); bytes[2] = 0x10; bytes[3] = rnd.nextInt(0, 60).toByte()
                }
                w.sendRawCommand(bytes)
            }
            testScheduler.advanceUntilIdle()
            assertEquals(ConnectionState.Ready, d.connectionState.value, "v$version")
            noUnexpectedFailures()
            // The request/response path still works after the fuzzing.
            w.pushBattery()
            testScheduler.advanceUntilIdle()
            assertEquals(77, d.battery.value?.levelPercent)
            d.dispose()
        }
    }

    @Test
    fun `garbage between frames is skipped`() = runTest {
        val w = watch(2)
        val d = newDevice(w)
        d.connect()
        // No 0xA5 byte, so the deframer discards it all and resynchronises on the next frame.
        w.sendRawBytes(ByteArray(300) { (it % 0xA0).toByte() })
        w.pushBattery()
        testScheduler.advanceUntilIdle()
        assertEquals(ConnectionState.Ready, d.connectionState.value)
        assertEquals(77, d.battery.value?.levelPercent)
        noUnexpectedFailures()
        d.dispose()
    }

    @Test
    fun `a failing read stream is reported as link loss, not a crash`() = runTest {
        val w = watch(2)
        val d = newDevice(w)
        d.connect()
        w.failIncoming()
        testScheduler.advanceUntilIdle()
        val state = d.connectionState.value
        assertIs<ConnectionState.Failed>(state)
        assertIs<ConnectionError.LinkLost>(state.error)
        noUnexpectedFailures()
        d.dispose()
    }

    @Test
    fun `a command too large for one frame is rejected and the session stays usable`() = runTest {
        for (version in listOf(1, 2)) {
            val w = watch(version)
            val d = newDevice(w)
            d.connect()
            val notifications = d.feature<NotificationFeature>()!!
            val e = assertFailsWith<DeviceException> { notifications.sendNotification(notification("x".repeat(70_000))) }
            assertIs<ConnectionError.ProtocolError>(e.error)
            assertTrue(e.message!!.contains("too large"))
            notifications.sendNotification(notification("short"))
            testScheduler.advanceUntilIdle()
            assertEquals(ConnectionState.Ready, d.connectionState.value, "v$version")
            assertTrue(w.receivedNotifications.any { it.string(5) == "short" }, "v$version")
            d.dispose()
        }
    }
}
