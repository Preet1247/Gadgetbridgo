package dev.wearbridge.device.xiaomi

import dev.wearbridge.core.model.Alarm
import dev.wearbridge.core.model.AlarmFeature
import dev.wearbridge.core.model.CallFeature
import dev.wearbridge.core.model.CallState
import dev.wearbridge.core.model.ChargingState
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.ConnectionState
import dev.wearbridge.core.model.DeviceEvent
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.FindDeviceFeature
import dev.wearbridge.core.model.FindPhoneFeature
import dev.wearbridge.core.model.IncomingCall
import dev.wearbridge.core.model.MusicAction
import dev.wearbridge.core.model.MusicFeature
import dev.wearbridge.core.model.MusicState
import dev.wearbridge.core.model.NotificationFeature
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.RealtimeHeartRateFeature
import dev.wearbridge.core.model.SecretProvider
import dev.wearbridge.core.model.Sensitivity
import dev.wearbridge.core.model.SupportLevel
import dev.wearbridge.core.model.WearNotification
import dev.wearbridge.core.model.feature
import dev.wearbridge.core.protocol.bytes.hexToBytes
import dev.wearbridge.core.protocol.driver.DriverDependencies
import dev.wearbridge.testing.simulator.SimulatedLinkFactory
import dev.wearbridge.testing.simulator.SimulatedXiaomiWatch
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.time.DayOfWeek
import java.time.ZoneId
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class XiaomiEndToEndTest {
    private val address = "AA:BB:CC:00:00:01"
    private val key = "00112233445566778899aabbccddeeff".hexToBytes()
    private val band9 = XiaomiModels.all.first { it.id == "xiaomi_smart_band_9" }
    private val zone = ZoneId.of("Europe/Berlin")
    private val logged = mutableListOf<ProtocolEvent>()

    private fun TestScope.newDevice(watch: SimulatedXiaomiWatch, storedKey: ByteArray? = key): XiaomiDevice {
        val deps = DriverDependencies(
            links = SimulatedLinkFactory(mapOf(address to watch)),
            secrets = SecretProvider { _, _ -> storedKey?.copyOf() },
            log = { logged += it },
            clock = { 1_750_000_000_000L + testScheduler.currentTime },
            zone = { zone },
        )
        return XiaomiDevice(address, band9, deps, { PhoneIdentity(35, "Pixel Test", "DE") }, { true },
            StandardTestDispatcher(testScheduler), random = java.security.SecureRandom())
    }

    private fun watch(version: Int = 2, answersVersion: Boolean = true) =
        SimulatedXiaomiWatch(address, key, sppVersion = version, answersVersion = answersVersion, random = Random(3))

    @Test
    fun `connects over spp v2, authenticates and reads info`() = runTest {
        val w = watch(2)
        val d = newDevice(w)
        d.connect()
        assertEquals(ConnectionState.Ready, d.connectionState.value)
        assertTrue(w.authenticated)
        assertEquals("2.3.93-sim", d.deviceInfo.value?.firmwareVersion)
        assertEquals("SIM-0001", d.deviceInfo.value?.model)
        assertEquals(77, d.battery.value?.levelPercent)
        assertEquals(ChargingState.DISCHARGING, d.battery.value?.state)
        // AuthDeviceInfo decrypted by the watch.
        val info = w.lastAuthDeviceInfo!!
        assertEquals("Pixel Test", info.string(3))
        assertEquals("DE", info.string(5))
        assertEquals(224, info.int(4))
        // Clock set on connect with 15-minute zone blocks: Berlin is UTC+1 standard.
        val clock = assertNotNull(w.lastClock)
        val tz = clock.message(3)!!
        assertEquals(4L, tz.first(1)!!.asSint)
        assertEquals("Europe/Berlin", tz.string(3))
        d.disconnect()
        assertEquals(ConnectionState.Disconnected, d.connectionState.value)
    }

    @Test
    fun `connects over spp v1 including fallback when version is not answered`() = runTest {
        for (answers in listOf(true, false)) {
            val w = watch(1, answersVersion = answers)
            val d = newDevice(w)
            d.connect()
            assertEquals(ConnectionState.Ready, d.connectionState.value, "answersVersion=$answers")
            assertEquals(77, d.battery.value?.levelPercent)
            d.disconnect()
        }
    }

    @Test
    fun `dropped link after ready is reported as link lost and reconnect works`() = runTest {
        val w = watch(2)
        val d = newDevice(w)
        d.connect()
        assertEquals(ConnectionState.Ready, d.connectionState.value)
        w.dropConnection()
        testScheduler.advanceUntilIdle()
        val state = d.connectionState.value
        assertIs<ConnectionState.Failed>(state)
        assertIs<ConnectionError.LinkLost>(state.error)
        d.connect()
        assertEquals(ConnectionState.Ready, d.connectionState.value)
        assertTrue(w.authenticated)
        d.disconnect()
    }

    @Test
    fun `wrong key fails with a clear auth error and leaks no secret`() = runTest {
        val w = watch(2)
        val d = newDevice(w, storedKey = "ffeeddccbbaa99887766554433221100".hexToBytes())
        val e = assertFailsWith<DeviceException> { d.connect() }
        assertIs<ConnectionError.AuthFailed>(e.error)
        assertIs<ConnectionState.Failed>(d.connectionState.value)
        assertFalse(w.authenticated)
        // No auth payload may be marked displayable.
        assertTrue(logged.filter { it.channel.startsWith("cmd 1,") }.all { it.sensitivity == Sensitivity.SECRET })
    }

    @Test
    fun `missing key is reported before any connection`() = runTest {
        val w = watch(2)
        val e = assertFailsWith<DeviceException> { newDevice(w, storedKey = null).connect() }
        assertIs<ConnectionError.AuthKeyMissing>(e.error)
    }

    @Test
    fun `unresponsive device times out instead of hanging`() = runTest {
        val w = watch(2).apply { silent = true }
        val e = assertFailsWith<DeviceException> { newDevice(w).connect() }
        assertIs<ConnectionError.Timeout>(e.error)
    }

    @Test
    fun `alarms can be created, edited, listed and deleted`() = runTest {
        for (version in listOf(1, 2)) {
            val w = watch(version)
            val d = newDevice(w)
            d.connect()
            val alarms = assertNotNull(d.feature<AlarmFeature>())
            assertEquals(emptyList(), alarms.readAlarms())
            assertEquals(10, alarms.maxAlarms)

            val weekdays = Alarm.daysMask(listOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY))
            val created = alarms.saveAlarm(Alarm(null, 6, 45, enabled = true, repeatDays = weekdays))
            assertEquals(1, created.id)
            assertEquals(weekdays, created.repeatDays)

            val daily = alarms.saveAlarm(Alarm(null, 22, 0, enabled = false, repeatDays = 0x7F, smartWakeup = true))
            assertEquals(2, daily.id)
            assertTrue(daily.smartWakeup)

            val edited = alarms.saveAlarm(created.copy(hour = 7, minute = 5, enabled = false))
            assertEquals(7, edited.hour)
            assertFalse(edited.enabled)

            alarms.deleteAlarm(1)
            assertEquals(listOf(2), alarms.readAlarms().map { it.id })
            d.disconnect()
        }
    }

    @Test
    fun `notifications and calls reach the watch`() = runTest {
        val w = watch(2)
        val d = newDevice(w)
        d.connect()
        val n = assertNotNull(d.feature<NotificationFeature>())
        n.sendNotification(WearNotification(42, "org.example.chat", "Chat", "Alice", "Lunch?", 1_750_000_000_000L))
        testScheduler.advanceUntilIdle()
        val got = w.receivedNotifications.single()
        assertEquals("org.example.chat", got.string(1))
        assertEquals("Alice", got.string(3))
        assertEquals("Lunch?", got.string(5))
        assertEquals(42, got.int(7))
        assertEquals("20250615T170640", got.string(6)) // 1_750_000_000 s in Europe/Berlin (CEST)

        n.removeNotification(42)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(42), w.dismissedNotifications)

        d.feature<CallFeature>()!!.setCallState(IncomingCall("Bob", "+100"), CallState.RINGING)
        testScheduler.advanceUntilIdle()
        val call = w.receivedNotifications.last()
        assertEquals(true, call.bool(8))
        assertEquals("Bob", call.string(3))
    }

    @Test
    fun `watch initiated events are surfaced`() = runTest {
        val w = watch(2)
        val d = newDevice(w)
        d.connect()
        val events = async { d.events.take(6).toList() }
        testScheduler.advanceUntilIdle()
        w.pressFindPhone(true)
        w.pressMusicKey(4)
        w.pressMusicKey(5, volume = 100)
        w.dismissOnWatch(9)
        w.rejectCall()
        w.pushRealtime(heartRate = 72, steps = 4321)
        testScheduler.advanceUntilIdle()
        val list = events.await()
        assertEquals(
            listOf(
                DeviceEvent.FindPhone(true),
                DeviceEvent.MusicControl(MusicAction.NEXT),
                DeviceEvent.MusicVolume(100),
                DeviceEvent.NotificationDismissed(9),
                DeviceEvent.CallAction(DeviceEvent.CallAction.Action.REJECT),
                DeviceEvent.RealtimeHeartRate(72),
            ),
            list,
        )

        d.feature<FindPhoneFeature>()!!.findPhoneStopped()
        testScheduler.advanceUntilIdle()
        assertTrue(w.phoneReportedFound)
    }

    @Test
    fun `features reach the watch and battery updates are pushed`() = runTest {
        val w = watch(1)
        val d = newDevice(w)
        d.connect()
        d.feature<FindDeviceFeature>()!!.findDevice(true)
        d.feature<RealtimeHeartRateFeature>()!!.setRealtimeHeartRate(true)
        d.feature<MusicFeature>()!!.sendMusicState(MusicState(true, "Song", "Artist", null, 30_000, 180_000, 50))
        testScheduler.advanceUntilIdle()
        assertTrue(w.findWatchRinging)
        assertTrue(w.realtimeActive)
        assertEquals("Song", w.lastMusicInfo!!.string(4))
        assertEquals(180, w.lastMusicInfo!!.int(7))

        w.batteryLevel = 12; w.charging = true
        val update = launch { d.battery.first { it?.levelPercent == 12 } }
        w.pushBattery()
        testScheduler.advanceUntilIdle()
        update.join()
        assertEquals(ChargingState.CHARGING, d.battery.value?.state)
    }

    @Test
    fun `detection only models refuse to connect and expose no features`() = runTest {
        // No Xiaomi model is DETECTION_ONLY any more (the BLE-only ones became SIMULATOR_TESTED), so
        // the gate is exercised on a copy downgraded to that level.
        val band8 = XiaomiModels.all.first { it.id == "xiaomi_smart_band_8" }
            .copy(supportLevel = SupportLevel.DETECTION_ONLY, capabilities = emptySet())
        val deps = DriverDependencies(SimulatedLinkFactory(), { _, _ -> key }, { })
        val d = XiaomiDevice(address, band8, deps, { PhoneIdentity(35, "x", "EN") }, context = StandardTestDispatcher(testScheduler))
        val e = assertFailsWith<DeviceException> { d.connect() }
        assertIs<ConnectionError.Unsupported>(e.error)
        assertNull(d.feature<AlarmFeature>())
    }

    @Test
    fun `discovery matches gadgetbridge name patterns`() {
        val driver = XiaomiDriver({ PhoneIdentity(35, "x", "EN") }, { true }, StandardTestDispatcher())
        fun match(name: String) = driver.match(dev.wearbridge.core.model.ScanCandidate("00:00:00:00:00:00", name, null))?.id
        assertEquals("xiaomi_smart_band_9", match("Xiaomi Smart Band 9 1A2B"))
        assertEquals("xiaomi_smart_band_9_pro", match("Xiaomi Smart Band 9 Pro 1A2B"))
        assertEquals("xiaomi_smart_band_10", match("Xiaomi Smart Band 10 C0DE"))
        assertEquals("redmi_watch_3_active", match("Redmi Watch 3 Active ZZ99"))
        assertEquals("xiaomi_watch_s3", match("Xiaomi Watch S3 eSIM 00FF"))
        assertNull(match("Xiaomi Smart Band 9 1a2b")) // lower-case hex is not what GB matches
        assertNull(match(null.toString()))
    }
}
