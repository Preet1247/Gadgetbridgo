package dev.wearbridge.device.zeppos

import dev.wearbridge.core.model.ActivitySyncFeature
import dev.wearbridge.core.model.Alarm
import dev.wearbridge.core.model.AlarmFeature
import dev.wearbridge.core.model.CallFeature
import dev.wearbridge.core.model.CallState
import dev.wearbridge.core.model.Capability
import dev.wearbridge.core.model.ChargingState
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.ConnectionState
import dev.wearbridge.core.model.DeviceEvent
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.DeviceModel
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
import dev.wearbridge.core.model.TimeSyncFeature
import dev.wearbridge.core.model.WearNotification
import dev.wearbridge.core.protocol.bytes.toHex
import dev.wearbridge.core.protocol.driver.DriverDependencies
import dev.wearbridge.device.zeppos.auth.ZeppOsAuth
import dev.wearbridge.device.zeppos.services.ZeppOsEndpoints
import dev.wearbridge.device.zeppos.services.ZeppOsMusic
import dev.wearbridge.device.zeppos.services.ZeppOsNotifications
import dev.wearbridge.device.zeppos.services.ZeppOsTime
import dev.wearbridge.testing.simulator.SimulatedLinkFactory
import dev.wearbridge.testing.simulator.SimulatedZeppOsWatch
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ADDRESS = "AA:BB:CC:00:00:E1"
private val KEY = "00112233445566778899aabbccddeeff".hex()
private val GTR4: DeviceModel get() = ZeppOsModels.ALL.first { it.id == "zeppos_amazfit_gtr_4" }

private class Rig(val watch: SimulatedZeppOsWatch, val device: ZeppOsDevice, val logged: MutableList<ProtocolEvent>)

private fun TestScope.rig(
    model: DeviceModel = GTR4,
    key: ByteArray? = KEY,
    configure: SimulatedZeppOsWatch.() -> Unit = {},
): Rig {
    val watch = SimulatedZeppOsWatch(ADDRESS, KEY).apply(configure)
    val logged = mutableListOf<ProtocolEvent>()
    val deps = DriverDependencies(
        links = SimulatedLinkFactory(gatts = mapOf(ADDRESS to watch)),
        secrets = SecretProvider { _, name -> if (name == ZeppOsDevice.AUTH_KEY_SECRET) key?.copyOf() else null },
        log = { synchronized(logged) { logged += it } },
        clock = { 1_750_000_000_000L + testScheduler.currentTime },
        zone = { ZoneId.of("Europe/Berlin") },
    )
    return Rig(watch, ZeppOsDevice(ADDRESS, model, deps, StandardTestDispatcher(testScheduler), random = SecureRandom()), logged)
}

private suspend fun TestScope.connected(model: DeviceModel = GTR4, configure: SimulatedZeppOsWatch.() -> Unit = {}): Rig =
    rig(model, configure = configure).also {
        it.device.connect()
        runCurrent()
    }

/** Collects the device's events while [block] runs. */
private suspend fun TestScope.eventsDuring(rig: Rig, block: suspend () -> Unit): List<DeviceEvent> {
    val seen = mutableListOf<DeviceEvent>()
    val job = backgroundScope.launch(StandardTestDispatcher(testScheduler)) { rig.device.events.collect { seen += it } }
    runCurrent()
    block()
    runCurrent()
    job.cancel()
    return seen
}

class ZeppOsEndToEndTest {
    @Test
    fun `connects in Gadgetbridge's order and offers what the watch lists`() = runTest {
        val r = connected()
        assertEquals(ConnectionState.Ready, r.device.connectionState.value)
        assertEquals(emptyList(), r.watch.violations)
        // InitOperation2021: key exchange, proof; then time, device info, MTU, battery, services list;
        // then the notification service's capabilities request.
        val order = r.watch.trace.filter { it == "time" || it.startsWith("0x") }
        assertEquals(listOf("0x0082", "0x0082", "time", "0x0015", "0x0029", "0x0000", "0x001e"), order)
        assertTrue(r.watch.trace.indexOf("time") < r.watch.trace.indexOfFirst { it.startsWith("read") })

        val info = assertNotNull(r.device.deviceInfo.value)
        assertEquals("A2166", info.model)
        assertEquals("3.18.1.1", info.firmwareVersion)
        assertEquals(64, r.device.battery.value?.levelPercent)
        assertEquals(ChargingState.DISCHARGING, r.device.battery.value?.state)
        assertEquals(GTR4.capabilities, r.device.capabilities.value)
        assertTrue(r.watch.acksFromPhone.isNotEmpty())
        r.device.dispose()
    }

    @Test
    fun `capabilities shrink to the endpoints and characteristics the watch has`() = runTest {
        val r = connected {
            listedEndpoints = setOf(ZeppOsEndpoints.CONNECTION, ZeppOsEndpoints.BATTERY, ZeppOsEndpoints.NOTIFICATIONS, ZeppOsEndpoints.HEART_RATE)
            hasHeartRateService = false
            hasTimeCharacteristic = false
            hasFetchCharacteristics = false
        }
        val caps = r.device.capabilities.value
        assertEquals(
            setOf(Capability.DEVICE_INFO, Capability.BATTERY, Capability.NOTIFICATIONS, Capability.NOTIFICATION_DISMISS, Capability.CALL_NOTIFICATIONS),
            caps,
        )
        assertNull(r.device.feature(AlarmFeature::class))
        assertNull(r.device.feature(RealtimeHeartRateFeature::class))
        assertNull(r.device.feature(TimeSyncFeature::class))
        assertNull(r.device.feature(ActivitySyncFeature::class))
        assertNotNull(r.device.feature(NotificationFeature::class))
        assertTrue(r.watch.timeWrites.isEmpty())
        assertEquals(emptyList(), r.watch.violations)
        r.device.dispose()
    }

    @Test
    fun `endpoints are encrypted exactly as listed, and only after the list`() = runTest {
        val r = connected { rawEncryptionFlags = mapOf(ZeppOsEndpoints.FIND_DEVICE to 2) }
        r.device.feature(NotificationFeature::class)!!.sendNotification(notification())
        r.device.feature(FindDeviceFeature::class)!!.findDevice(true)
        runCurrent()
        assertTrue(r.watch.messagesFor(ZeppOsEndpoints.NOTIFICATIONS).last().encrypted)
        // A flag other than 0 or 1 counts as unencrypted (ZeppOsServicesService.java:86).
        assertFalse(r.watch.messagesFor(ZeppOsEndpoints.FIND_DEVICE).last().encrypted)
        // The capabilities request was sent after the list, so encrypted; the battery request before it, in clear.
        assertTrue(r.watch.messagesFor(ZeppOsEndpoints.NOTIFICATIONS).first().encrypted)
        assertFalse(r.watch.messagesFor(ZeppOsEndpoints.BATTERY).first().encrypted)
        assertEquals(emptyList(), r.watch.violations)
        r.device.dispose()
    }

    @Test
    fun `a rejected key fails the connection without sending anything else`() = runTest {
        val r = rig { rejectKey = true }
        val e = assertFailsWith<DeviceException> { r.device.connect() }
        assertIs<ConnectionError.AuthFailed>(e.error)
        assertIs<ConnectionState.Failed>(r.device.connectionState.value)
        assertEquals(listOf(ZeppOsAuth.ENDPOINT, ZeppOsAuth.ENDPOINT), r.watch.messages.map { it.endpoint })
        assertTrue(r.watch.timeWrites.isEmpty())
    }

    @Test
    fun `a different key on the phone is rejected by the watch`() = runTest {
        val watch = SimulatedZeppOsWatch(ADDRESS, KEY)
        val deps = DriverDependencies(
            links = SimulatedLinkFactory(gatts = mapOf(ADDRESS to watch)),
            secrets = SecretProvider { _, _ -> "ffeeddccbbaa99887766554433221100".hex() },
            log = {},
            clock = { testScheduler.currentTime },
        )
        val device = ZeppOsDevice(ADDRESS, GTR4, deps, StandardTestDispatcher(testScheduler))
        assertIs<ConnectionError.AuthFailed>(assertFailsWith<DeviceException> { device.connect() }.error)
    }

    @Test
    fun `no key means no connection attempt`() = runTest {
        val r = rig(key = null)
        assertIs<ConnectionError.AuthKeyMissing>(assertFailsWith<DeviceException> { r.device.connect() }.error)
        assertEquals(0, r.watch.connectCount)
    }

    @Test
    fun `a detection-only model refuses to connect`() = runTest {
        val r = rig(model = GTR4.copy(supportLevel = SupportLevel.DETECTION_ONLY))
        assertIs<ConnectionError.Unsupported>(assertFailsWith<DeviceException> { r.device.connect() }.error)
        assertEquals(0, r.watch.connectCount)
    }

    @Test
    fun `a watch that never sends its services list times out`() = runTest {
        val r = rig { answerServicesList = false }
        val e = assertFailsWith<DeviceException> { r.device.connect() }
        assertIs<ConnectionError.Timeout>(e.error)
        assertTrue(testScheduler.currentTime >= 10_000)
        assertTrue(r.device.capabilities.value.isEmpty())
    }

    @Test
    fun `a silent watch times out during authentication`() = runTest {
        val r = rig { answerAuth = false }
        assertIs<ConnectionError.Timeout>(assertFailsWith<DeviceException> { r.device.connect() }.error)
    }

    @Test
    fun `chunks follow the announced MTU within the link's`() = runTest {
        val r = connected {
            linkMtu = 247
            announcedMtu = 100
        }
        val before = r.watch.chunkWrites.size
        r.device.feature(NotificationFeature::class)!!.sendNotification(notification(body = "x".repeat(400)))
        runCurrent()
        val sent = r.watch.chunkWrites.drop(before)
        assertTrue(sent.size > 1)
        assertTrue(sent.all { it.size <= 97 }, sent.map { it.size }.toString())
        assertEquals(97, sent.first().size)
        assertEquals(emptyList(), r.watch.violations)
        r.device.dispose()
    }

    @Test
    fun `an announced MTU above the link's is capped by the link`() = runTest {
        val r = connected {
            linkMtu = 185
            announcedMtu = 512
        }
        r.device.feature(NotificationFeature::class)!!.sendNotification(notification(body = "y".repeat(500)))
        runCurrent()
        assertTrue(r.watch.chunkWrites.all { it.size <= 182 })
        assertEquals(emptyList(), r.watch.violations)
        r.device.dispose()
    }

    @Test
    fun `an MTU announcement below 23 is ignored`() = runTest {
        val r = connected { announcedMtu = 120 }
        r.watch.announceMtu(10)
        runCurrent()
        val before = r.watch.chunkWrites.size
        r.device.feature(NotificationFeature::class)!!.sendNotification(notification(body = "z".repeat(300)))
        runCurrent()
        assertEquals(117, r.watch.chunkWrites.drop(before).maxOf { it.size })
        r.device.dispose()
    }

    @Test
    fun `the link MTU alone is used when the watch announces none`() = runTest {
        val r = connected {
            linkMtu = 23
            announcedMtu = null
        }
        assertTrue(r.watch.chunkWrites.all { it.size <= 20 })
        assertEquals(ConnectionState.Ready, r.device.connectionState.value)
        assertEquals(emptyList(), r.watch.violations)
        r.device.dispose()
    }

    @Test
    fun `notifications, removals and calls use the reported notification capabilities`() = runTest {
        val r = connected()
        val n = notification()
        r.device.feature(NotificationFeature::class)!!.sendNotification(n)
        r.device.feature(NotificationFeature::class)!!.removeNotification(n.id)
        r.device.feature(CallFeature::class)!!.setCallState(IncomingCall("Alice", "+491234"), CallState.RINGING)
        runCurrent()
        val sent = r.watch.messagesFor(ZeppOsEndpoints.NOTIFICATIONS).drop(1) // after the capabilities request
        val caps = ZeppOsNotifications.Capabilities(5, supportsPictures = false, supportsKey = false)
        assertContentEquals(ZeppOsNotifications.show(n, caps), sent[0].payload)
        assertContentEquals(ZeppOsNotifications.remove(n.id), sent[1].payload)
        assertContentEquals(ZeppOsNotifications.call(IncomingCall("Alice", "+491234"), CallState.RINGING), sent[2].payload)
        assertEquals(emptyList(), r.watch.violations)
        r.device.dispose()
    }

    @Test
    fun `a notification dismissed on the watch reaches the phone`() = runTest {
        val r = connected()
        val events = eventsDuring(r) { r.watch.dismissNotification(4242) }
        assertEquals(listOf<DeviceEvent>(DeviceEvent.NotificationDismissed(4242)), events)
        r.device.dispose()
    }

    @Test
    fun `alarms take free slots, can be edited and deleted`() = runTest {
        val r = connected()
        val alarms = r.device.feature(AlarmFeature::class)!!
        assertEquals(10, alarms.maxAlarms)
        assertEquals(emptyList(), alarms.readAlarms())

        val first = alarms.saveAlarm(Alarm(null, 7, 30, enabled = true, repeatDays = 0x1F))
        val second = alarms.saveAlarm(Alarm(null, 9, 0, enabled = false, smartWakeup = true))
        assertEquals(0, first.id)
        assertEquals(1, second.id)
        runCurrent()
        assertEquals(listOf(first.copy(label = ""), second), alarms.readAlarms())

        alarms.saveAlarm(first.copy(hour = 6))
        alarms.deleteAlarm(1)
        runCurrent()
        assertEquals(listOf(first.copy(hour = 6)), alarms.readAlarms())

        // A deleted slot is reused.
        assertEquals(1, alarms.saveAlarm(Alarm(null, 10, 0, enabled = true)).id)
        assertEquals(emptyList(), r.watch.violations)
        r.device.dispose()
    }

    @Test
    fun `saving an alarm when every slot is used fails without writing`() = runTest {
        val r = connected()
        val alarms = r.device.feature(AlarmFeature::class)!!
        repeat(10) { alarms.saveAlarm(Alarm(null, 6, it, enabled = true)) }
        runCurrent()
        val before = r.watch.messagesFor(ZeppOsEndpoints.ALARMS).count { it.payload[0].toInt() == 0x03 }
        assertFailsWith<DeviceException> { alarms.saveAlarm(Alarm(null, 23, 0, enabled = true)) }
        assertEquals(before, r.watch.messagesFor(ZeppOsEndpoints.ALARMS).count { it.payload[0].toInt() == 0x03 })
        r.device.dispose()
    }

    @Test
    fun `live heart rate is kept alive every second and stopped with live steps`() = runTest {
        val r = connected()
        val live = r.device.feature(RealtimeHeartRateFeature::class)!!
        val events = eventsDuring(r) {
            live.setRealtimeHeartRate(true)
            runCurrent()
            assertTrue(r.watch.heartRateOn)
            assertTrue(r.watch.stepsRealtimeOn)
            r.watch.heartRate(72)
            r.watch.heartRate(0) // no reading
            r.watch.steps(4321)
            advanceTimeBy(3_500)
            assertEquals(3, r.watch.heartRateContinues)
            live.setRealtimeHeartRate(false)
            runCurrent()
            advanceTimeBy(5_000)
        }
        assertEquals(3, r.watch.heartRateContinues)
        assertFalse(r.watch.heartRateOn)
        assertFalse(r.watch.stepsRealtimeOn)
        assertEquals(listOf(DeviceEvent.RealtimeHeartRate(72), DeviceEvent.Steps(4321)), events)
        assertEquals(emptyList(), r.watch.violations)
        r.device.dispose()
    }

    @Test
    fun `find the watch, and the watch finds the phone`() = runTest {
        val r = connected()
        r.device.feature(FindDeviceFeature::class)!!.findDevice(true)
        runCurrent()
        assertTrue(r.watch.findWatchActive)
        r.device.feature(FindDeviceFeature::class)!!.findDevice(false)
        runCurrent()
        assertFalse(r.watch.findWatchActive)

        val events = eventsDuring(r) {
            r.watch.startFindPhone()
            runCurrent()
            r.watch.stopFindPhone()
        }
        assertEquals(listOf<DeviceEvent>(DeviceEvent.FindPhone(true), DeviceEvent.FindPhone(false)), events)
        r.device.feature(FindPhoneFeature::class)!!.findPhoneStopped()
        runCurrent()
        val cmds = r.watch.messagesFor(ZeppOsEndpoints.FIND_DEVICE).map { it.payload.toHex() }
        assertEquals(listOf("03", "06", "1201", "14"), cmds)
        assertEquals(emptyList(), r.watch.violations)
        r.device.dispose()
    }

    @Test
    fun `music state goes out and buttons come back`() = runTest {
        val r = connected()
        val state = MusicState(playing = true, title = "Song", artist = "Band", album = null, positionMs = 1_000, durationMs = 180_000, volumePercent = 40)
        r.device.feature(MusicFeature::class)!!.sendMusicState(state)
        runCurrent()
        val sent = r.watch.messagesFor(ZeppOsEndpoints.MUSIC)
        assertContentEquals(ZeppOsMusic.state(state), sent[0].payload)
        assertContentEquals(ZeppOsMusic.volume(40), sent[1].payload)
        assertTrue(sent.all { it.encrypted })

        val events = eventsDuring(r) {
            r.watch.send(ZeppOsEndpoints.MUSIC, "0401".hex())
            r.watch.send(ZeppOsEndpoints.MUSIC, "0500".hex())
        }
        assertEquals(DeviceEvent.MusicStateRequested, events[0])
        assertIs<DeviceEvent.MusicControl>(events[1])
        assertEquals(MusicAction.PLAY, (events[1] as DeviceEvent.MusicControl).action)
        r.device.dispose()
    }

    @Test
    fun `time sync writes the current time characteristic of GB's services`() = runTest {
        val r = connected()
        val at = Instant.parse("2026-03-01T08:15:30Z")
        r.device.feature(TimeSyncFeature::class)!!.syncTime(at.toEpochMilli(), ZoneId.of("Europe/Berlin"))
        assertContentEquals(ZeppOsTime.currentTime(at, ZoneId.of("Europe/Berlin")), r.watch.timeWrites.last())
        assertEquals(2, r.watch.timeWrites.size)
        assertEquals(emptyList(), r.watch.violations) // none went to the 0x1805 decoy
        r.device.dispose()
    }

    @Test
    fun `the watch's ping is answered`() = runTest {
        val r = connected()
        r.watch.ping()
        runCurrent()
        assertEquals("04", r.watch.messagesFor(ZeppOsEndpoints.CONNECTION).last().payload.toHex())
        r.device.dispose()
    }

    @Test
    fun `malformed traffic is dropped and the connection carries on`() = runTest {
        val r = connected()
        r.watch.sendRawChunk(byteArrayOf(0x03, 0x02, 0x00, 0x55, 0x01, 0x01)) // continuation without a start
        r.watch.sendRawChunk(byteArrayOf(0x7F))
        r.watch.send(ZeppOsEndpoints.BATTERY, "04".hex()) // battery reply too short
        r.watch.send(0x7777, "01".hex()) // unknown endpoint
        runCurrent()
        assertEquals(ConnectionState.Ready, r.device.connectionState.value)
        val events = eventsDuring(r) { r.watch.dismissNotification(1) }
        assertEquals(listOf<DeviceEvent>(DeviceEvent.NotificationDismissed(1)), events)
        assertTrue(r.logged.any { it.isError })
        r.device.dispose()
    }

    @Test
    fun `a lost link fails the device, and reconnecting starts a new session`() = runTest {
        val r = connected()
        r.watch.dropConnection()
        runCurrent()
        assertIs<ConnectionError.LinkLost>(assertIs<ConnectionState.Failed>(r.device.connectionState.value).error)
        assertTrue(r.device.capabilities.value.isEmpty())
        assertNull(r.device.feature(NotificationFeature::class))

        r.device.connect()
        runCurrent()
        assertEquals(ConnectionState.Ready, r.device.connectionState.value)
        assertEquals(2, r.watch.connectCount)
        r.device.feature(NotificationFeature::class)!!.sendNotification(notification())
        runCurrent()
        assertEquals(emptyList(), r.watch.violations)
        r.device.dispose()
    }

    @Test
    fun `features refuse to work after disconnecting`() = runTest {
        val r = connected()
        val notifications = r.device.feature(NotificationFeature::class)!!
        r.device.disconnect()
        assertEquals(ConnectionState.Disconnected, r.device.connectionState.value)
        assertFailsWith<DeviceException> { notifications.sendNotification(notification()) }
        r.device.dispose()
    }

    @Test
    fun `nothing logged reveals the key, and auth traffic is secret`() = runTest {
        val r = connected()
        r.device.feature(NotificationFeature::class)!!.sendNotification(notification())
        runCurrent()
        val hex = KEY.toHex()
        assertTrue(r.logged.none { it.summary.contains(hex, ignoreCase = true) })
        assertTrue(r.logged.none { e -> e.sensitivity != Sensitivity.SECRET && e.payload?.toHex()?.contains(hex) == true })
        val auth = r.logged.filter { it.channel == ZeppOsChannel.channelName(ZeppOsAuth.ENDPOINT) }
        assertTrue(auth.isNotEmpty())
        assertTrue(auth.all { it.sensitivity == Sensitivity.SECRET })
        val personal = r.logged.filter { it.channel == ZeppOsChannel.channelName(ZeppOsEndpoints.NOTIFICATIONS) }
        assertTrue(personal.all { it.sensitivity == Sensitivity.PERSONAL })
        r.device.dispose()
    }

    @Test
    fun `the driver creates devices only for its own models`() {
        val driver = ZeppOsDriver(kotlinx.coroutines.Dispatchers.Unconfined)
        assertFailsWith<IllegalArgumentException> {
            driver.create(ADDRESS, GTR4.copy(id = "other"), DriverDependencies(SimulatedLinkFactory(), { _, _ -> null }, {}))
        }
    }

    @Test
    fun `events are not lost while nobody collects`() = runTest {
        val r = connected()
        val collected = mutableListOf<DeviceEvent>()
        val job = backgroundScope.launch(StandardTestDispatcher(testScheduler)) { r.device.events.toList(collected) }
        runCurrent()
        r.watch.startFindPhone()
        runCurrent()
        job.cancel()
        assertEquals(listOf<DeviceEvent>(DeviceEvent.FindPhone(true)), collected)
        r.device.dispose()
    }

    private fun notification(body: String = "See you at eight") = WearNotification(
        id = 77, sourcePackage = "org.example.chat", sourceAppName = "Chat", title = "Sam", body = body,
        postedAtEpochMs = 1_750_000_000_000L,
    )
}
