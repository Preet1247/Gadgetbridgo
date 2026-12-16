package dev.wearbridge.app.devices

import dev.wearbridge.core.bluetooth.AdapterState
import dev.wearbridge.core.model.ActivityData
import dev.wearbridge.core.model.SleepStage
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.ConnectionState
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.NotificationFeature
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.SecretProvider
import dev.wearbridge.core.model.SupportLevel
import dev.wearbridge.core.model.DeviceFamily
import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.core.model.Transport
import dev.wearbridge.core.model.WearableDevice
import dev.wearbridge.core.protocol.driver.DeviceDriver
import dev.wearbridge.core.protocol.driver.DeviceRegistry
import dev.wearbridge.core.protocol.driver.DriverDependencies
import dev.wearbridge.core.protocol.engine.ReconnectPolicy
import dev.wearbridge.core.storage.DeviceEntity
import dev.wearbridge.core.protocol.bytes.toHex
import dev.wearbridge.device.xiaomi.PhoneIdentity
import dev.wearbridge.device.zeppos.ZeppOsDriver
import dev.wearbridge.device.zeppos.ZeppOsModels
import dev.wearbridge.testing.simulator.SimulatedActivityFiles
import dev.wearbridge.testing.simulator.SimulatedLinkFactory
import dev.wearbridge.testing.simulator.SimulatedXiaomiWatch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.ZoneId
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** In-memory [DeviceStore] that records what the manager persisted. */
/** A driver whose devices cannot be created, as a driver without support for a model behaves. */
private object RefusingDriver : DeviceDriver {
    override val family = DeviceFamily.HUAWEI
    override val models = listOf(
        DeviceModel(
            id = "refusing_model", displayName = "Refusing", family = DeviceFamily.HUAWEI, namePattern = Regex("^Refusing$"),
            transports = listOf(Transport.BLE), requiresAuthKey = false, supportLevel = SupportLevel.INFERRED, capabilities = emptySet(),
        ),
    )

    override fun create(address: String, model: DeviceModel, deps: DriverDependencies): WearableDevice =
        throw DeviceException(ConnectionError.Unsupported("refused (test driver)"))
}

private class FakeStore : DeviceStore {
    val devices = MutableStateFlow<List<DeviceEntity>>(emptyList())
    val heartRates = mutableListOf<Int>()
    val steps = mutableMapOf<Long, Int>()
    val activity = mutableListOf<ActivityData>()
    var failSaveActivity = false

    private fun edit(address: String, f: (DeviceEntity) -> DeviceEntity) =
        devices.update { list -> list.map { if (it.address == address) f(it) else it } }

    override fun observeDevices(): Flow<List<DeviceEntity>> = devices
    override suspend fun upsert(device: DeviceEntity) = devices.update { l -> l.filter { it.address != device.address } + device }
    override suspend fun setLastConnected(address: String, epochMs: Long) = edit(address) { it.copy(lastConnectedAtEpochMs = epochMs) }
    override suspend fun setLastSync(address: String, epochMs: Long) = edit(address) { it.copy(lastSyncAtEpochMs = epochMs) }
    override suspend fun setBattery(address: String, percent: Int) = edit(address) { it.copy(lastBatteryPercent = percent) }
    override suspend fun setFirmware(address: String, firmware: String) = edit(address) { it.copy(firmwareVersion = firmware) }
    override suspend fun setAutoConnect(address: String, enabled: Boolean) = edit(address) { it.copy(autoConnect = enabled) }
    override suspend fun setAlias(address: String, alias: String) = edit(address) { it.copy(alias = alias) }
    override suspend fun recordHeartRate(address: String, epochSec: Long, bpm: Int) { heartRates += bpm }
    override suspend fun recordDailySteps(address: String, epochDay: Long, steps: Int, nowEpochMs: Long) {
        this.steps[epochDay] = maxOf(this.steps[epochDay] ?: 0, steps)
    }
    override suspend fun saveActivity(address: String, data: ActivityData, zone: ZoneId, nowEpochMs: Long) {
        check(!failSaveActivity) { "disk full" }
        activity += data
    }
    override suspend fun forget(address: String) = devices.update { l -> l.filter { it.address != address } }
}

class DeviceManagerTest {
    /** A "real" (non-demo) address, so Bluetooth on/off handling applies. */
    private val address = "AA:BB:CC:00:00:42"
    private val key = DemoWatch.AUTH_KEY

    private class Fixture(
        val manager: DeviceManager,
        val store: FakeStore,
        val watch: SimulatedXiaomiWatch,
        val adapter: MutableStateFlow<AdapterState>,
        val autoReconnect: MutableStateFlow<Boolean>,
        val logged: List<ProtocolEvent>,
        val autoSync: MutableStateFlow<Boolean>,
    )

    private fun TestScope.fixture(storedKey: ByteArray? = key, watchKey: ByteArray = key, keepUnimported: Boolean = false, autoSync: Boolean = false): Fixture {
        val watch = SimulatedXiaomiWatch(address, watchKey, sppVersion = 2, random = Random(7))
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeStore()
        val adapter = MutableStateFlow(AdapterState.ON)
        val auto = MutableStateFlow(true)
        val logged = mutableListOf<ProtocolEvent>()
        val autoSyncFlow = MutableStateFlow(autoSync)
        val deps = DriverDependencies(
            links = SimulatedLinkFactory(mapOf(address to watch)),
            secrets = SecretProvider { _, _ -> storedKey?.copyOf() },
            log = { logged += it },
            clock = { 1_750_000_000_000L + testScheduler.currentTime },
            zone = { ZoneId.of("UTC") },
        )
        val registry = DeviceRegistry(listOf(ZeppOsDriver(dispatcher), RefusingDriver, DemoDriver({ PhoneIdentity(35, "Pixel Test", "DE") }, { true }, dispatcher)))
        val manager = DeviceManager(
            scope = backgroundScope,
            registry = registry,
            deps = deps,
            store = store,
            autoReconnect = { auto.value },
            adapterState = adapter,
            keepUnimportedActivityFiles = { keepUnimported },
            autoSyncActivity = autoSyncFlow,
            clock = { 1_750_000_000_000L + testScheduler.currentTime },
            zone = { ZoneId.of("UTC") },
            policy = ReconnectPolicy(initialDelayMs = 1_000, maxDelayMs = 8_000, jitterFraction = 0.0),
        )
        manager.start()
        return Fixture(manager, store, watch, adapter, auto, logged, autoSyncFlow)
    }

    private suspend fun Fixture.pair() {
        val states = mutableListOf<ConnectionState>()
        manager.pair(address, DemoWatch.model, "My band") { states += it }
        assertTrue(states.any { it is ConnectionState.Authenticating }, "pairing progress shows authentication: $states")
    }

    @Test
    fun `pairing stores the device only after it authenticated`() = runTest {
        val f = fixture()
        f.pair()
        runCurrent()
        val stored = f.store.devices.value.single()
        assertEquals("My band", stored.alias)
        assertEquals(77, stored.lastBatteryPercent)
        assertEquals("2.3.93-sim", stored.firmwareVersion)
        val snap = f.manager.devices.value.single()
        assertEquals(ConnectionState.Ready, snap.state)
        assertEquals(77, snap.batteryPercent)
        assertFalse(snap.isSimulated)
        assertTrue(f.manager.keepAlive.value, "a real device keeps the foreground service alive")
        assertEquals(1, f.manager.readyFeatures(NotificationFeature::class).size)
    }

    @Test
    fun `a recognised-only model is refused and leaves the saved device alone`() = runTest {
        val f = fixture()
        f.pair()
        runCurrent()
        val recognisedOnly = ZeppOsModels.ALL.first().copy(supportLevel = SupportLevel.DETECTION_ONLY)
        val e = assertFailsWith<DeviceException> { f.manager.pair(address, recognisedOnly, "Watch") { } }
        assertIs<ConnectionError.Unsupported>(e.error)
        runCurrent()
        assertEquals("My band", f.store.devices.value.single().alias)
        assertEquals(ConnectionState.Ready, f.manager.devices.value.single().state)
    }

    @Test
    fun `a driver that cannot create the device fails pairing and stores nothing`() = runTest {
        val f = fixture()
        // Not marked detection-only, so it gets past the first check and the driver itself refuses.
        val e = assertFailsWith<DeviceException> { f.manager.pair(address, RefusingDriver.models.single(), "Watch") { } }
        assertIs<ConnectionError.Unsupported>(e.error)
        runCurrent()
        assertTrue(f.store.devices.value.isEmpty())
        assertTrue(f.manager.devices.value.isEmpty())
        // The address is free again: a supported model pairs normally.
        f.pair()
        runCurrent()
        assertEquals(ConnectionState.Ready, f.manager.devices.value.single().state)
    }

    @Test
    fun `pairing keeps the paired connection and does not open a second one`() = runTest {
        val f = fixture()
        f.pair()
        advanceTimeBy(30_000)
        runCurrent()
        // Regression: a store emission during pairing used to drop the device being paired; a second
        // instance then connected to the same watch while the first kept reconnecting.
        assertEquals(1, f.logged.count { it.summary == "version request" }, "connections opened")
        assertTrue(f.logged.none { it.summary == "Link lost" })
        assertEquals(ConnectionState.Ready, f.manager.devices.value.single().state)
    }

    @Test
    fun `wrong key fails pairing with an auth error and stores nothing`() = runTest {
        val f = fixture(storedKey = ByteArray(16) { 1 })
        val e = assertFailsWith<DeviceException> { f.pair() }
        assertIs<ConnectionError.AuthFailed>(e.error)
        runCurrent()
        assertTrue(f.store.devices.value.isEmpty())
        assertTrue(f.manager.devices.value.isEmpty())
        assertFalse(f.watch.authenticated)
    }

    @Test
    fun `a dropped link is reconnected with backoff`() = runTest {
        val f = fixture()
        f.pair()
        runCurrent()
        f.watch.dropConnection()
        runCurrent()
        val waiting = f.manager.devices.value.single().state
        assertIs<ConnectionState.WaitingToReconnect>(waiting, "after a drop the manager waits before retrying")
        assertEquals(1, waiting.attempt)
        advanceTimeBy(1_001)
        runCurrent()
        f.manager.devices.first { it.single().state == ConnectionState.Ready }
        assertTrue(f.watch.authenticated)
    }

    @Test
    fun `no reconnect while auto-reconnect is off`() = runTest {
        val f = fixture()
        f.pair()
        runCurrent()
        f.autoReconnect.value = false
        f.watch.dropConnection()
        advanceTimeBy(60_000)
        runCurrent()
        assertIs<ConnectionState.Failed>(f.manager.devices.value.single().state)
        assertFalse(f.manager.keepAlive.value)
    }

    @Test
    fun `waits for bluetooth before reconnecting`() = runTest {
        val f = fixture()
        f.pair()
        runCurrent()
        f.adapter.value = AdapterState.OFF
        f.watch.dropConnection()
        advanceTimeBy(5_000)
        runCurrent()
        val state = f.manager.devices.value.single().state
        assertIs<ConnectionState.Failed>(state)
        assertIs<ConnectionError.BluetoothOff>(state.error)
        f.adapter.value = AdapterState.ON
        runCurrent()
        f.manager.devices.first { it.single().state == ConnectionState.Ready }
    }

    @Test
    fun `realtime heart rate and steps are persisted`() = runTest {
        val f = fixture()
        f.pair()
        runCurrent()
        f.watch.pushRealtime(heartRate = 71, steps = 4321)
        runCurrent()
        assertEquals(listOf(71), f.store.heartRates)
        assertEquals(4321, f.store.steps.values.single())
        assertEquals(71, f.manager.devices.value.single().realtimeHeartRate)
    }

    @Test
    fun `disconnect stops the loop and forget removes the device`() = runTest {
        val f = fixture()
        f.pair()
        runCurrent()
        f.manager.disconnect(address)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(ConnectionState.Disconnected, f.manager.devices.value.single().state)
        assertFalse(f.manager.keepAlive.value)
        f.manager.forget(address)
        runCurrent()
        assertTrue(f.manager.devices.value.isEmpty())
        assertTrue(f.store.devices.value.isEmpty())
    }

    /** Two files on the watch: 3 minutes of daily details and a night with 3 stage changes. */
    private fun Fixture.storeActivityFiles() {
        val day = SimulatedActivityFiles.dailyDetails(1_749_990_000, version = 4, steps = listOf(10, 0, 25), heartRates = listOf(70, 0, 81))
        val night = SimulatedActivityFiles.sleepStages(
            bedTimeEpochSec = 1_749_960_000, wakeupEpochSec = 1_749_960_000 + 3 * 3600, totalMinutes = 170,
            deep = 60, light = 80, rem = 30, awake = 10,
            stages = listOf(1_749_960_000L to 3, 1_749_963_600L to 2, 1_749_967_200L to 4),
        )
        watch.activityFiles += day.stored()
        watch.activityFiles += night.stored(inToday = false, inPast = true)
    }

    @Test
    fun `automatic sync is off by default`() = runTest {
        val f = fixture()
        f.pair()
        runCurrent()
        f.storeActivityFiles()

        advanceTimeBy(5 * 3_600_000L)
        runCurrent()

        assertTrue(f.store.activity.isEmpty(), "nothing synced without the setting")
        assertTrue(f.watch.ackedActivityIds.isEmpty())
    }

    @Test
    fun `automatic sync runs after connecting and then every interval`() = runTest {
        val f = fixture(autoSync = true)
        f.pair()
        runCurrent()
        f.storeActivityFiles()

        advanceTimeBy(DeviceManager.AUTO_SYNC_SETTLE_MS + 1_000)
        runCurrent()
        assertEquals(2, f.store.activity.size, "first sync shortly after the device is ready")
        assertEquals(2, f.watch.ackedActivityIds.size)

        val night = SimulatedActivityFiles.sleepStages(
            bedTimeEpochSec = 1_750_040_000, wakeupEpochSec = 1_750_040_000 + 2 * 3600, totalMinutes = 110,
            deep = 30, light = 60, rem = 15, awake = 5,
            stages = listOf(1_750_040_000L to 3, 1_750_043_600L to 2),
        )
        f.watch.activityFiles += night.stored(inToday = false, inPast = true)
        advanceTimeBy(DeviceManager.AUTO_SYNC_INTERVAL_MS - 60_000)
        runCurrent()
        assertEquals(2, f.store.activity.size, "not before the interval")

        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(3, f.store.activity.size, "the new night is imported on the next automatic sync")
        assertIs<ActivitySyncStatus.Done>(f.manager.activitySync.value[address])
    }

    @Test
    fun `turning automatic sync off stops it and a manual sync restarts the interval`() = runTest {
        val f = fixture(autoSync = true)
        f.pair()
        runCurrent()
        f.autoSync.value = false
        runCurrent()
        f.storeActivityFiles()
        advanceTimeBy(DeviceManager.AUTO_SYNC_INTERVAL_MS + 60_000)
        runCurrent()
        assertTrue(f.store.activity.isEmpty(), "switched off before the first automatic sync")

        f.manager.syncActivity(address)
        runCurrent()
        assertEquals(2, f.store.activity.size)
        val later = SimulatedActivityFiles.dailyDetails(1_750_100_000, version = 4, steps = listOf(5), heartRates = listOf(60))
        f.watch.activityFiles += later.stored()

        f.autoSync.value = true
        advanceTimeBy(DeviceManager.AUTO_SYNC_SETTLE_MS + 60_000)
        runCurrent()
        assertEquals(2, f.store.activity.size, "a recent manual sync counts: no extra automatic sync")

        advanceTimeBy(DeviceManager.AUTO_SYNC_INTERVAL_MS)
        runCurrent()
        assertEquals(3, f.store.activity.size)
    }

    @Test
    fun `the keep-unreadable-files setting reaches the driver and the sync status`() = runTest {
        val f = fixture(keepUnimported = true)
        f.pair()
        runCurrent()
        f.storeActivityFiles()
        val workout = SimulatedActivityFiles.workoutSummary(1_749_995_000)
        f.watch.activityFiles += workout.stored()

        val result = f.manager.syncActivity(address)
        runCurrent()

        assertEquals(2, result.filesImported)
        assertEquals(1, result.filesKept)
        assertEquals(2, f.watch.ackedActivityIds.size, "the workout file is not acknowledged")
        assertTrue(workout.id.toHex() !in f.watch.ackedActivityIds)
        val status = assertIs<ActivitySyncStatus.Done>(f.manager.activitySync.value[address])
        assertEquals(1, status.filesUnsupported)
        assertEquals(1, status.filesKept)
    }

    @Test
    fun `activity sync stores every file before acknowledging it and records the sync time`() = runTest {
        val f = fixture()
        f.pair()
        runCurrent()
        f.storeActivityFiles()
        advanceTimeBy(60_000)
        val pairedSync = f.store.devices.value.single().lastSyncAtEpochMs!!

        val result = f.manager.syncActivity(address)
        runCurrent()

        assertEquals(2, result.filesImported)
        assertEquals(2, f.store.activity.size, "one save per file")
        val samples = f.store.activity.flatMap { it.samples }
        assertEquals(listOf(1_749_990_000L, 1_749_990_060L, 1_749_990_120L), samples.map { it.timestampEpochSec })
        assertEquals(listOf(10, 0, 25), samples.map { it.steps })
        assertEquals(listOf(70, null, 81), samples.map { it.heartRateBpm })
        val night = f.store.activity.flatMap { it.sleep }.single()
        assertEquals(listOf(SleepStage.LIGHT, SleepStage.DEEP, SleepStage.REM), night.stages.map { it.stage })
        assertEquals(1_749_960_000L + 3 * 3600, night.endEpochSec)
        assertEquals(2, f.watch.ackedActivityIds.size)
        assertTrue(f.store.devices.value.single().lastSyncAtEpochMs!! > pairedSync)
        val status = assertIs<ActivitySyncStatus.Done>(f.manager.activitySync.value[address])
        assertEquals(2, status.filesListed)
        assertEquals(3, status.samples)
        assertEquals(1, status.sleepSessions)
    }

    @Test
    fun `a storage failure fails the sync and leaves the file on the watch`() = runTest {
        val f = fixture()
        f.pair()
        runCurrent()
        f.storeActivityFiles()
        f.store.failSaveActivity = true
        val lastSync = f.store.devices.value.single().lastSyncAtEpochMs

        assertFailsWith<IllegalStateException> { f.manager.syncActivity(address) }
        runCurrent()

        assertTrue(f.watch.ackedActivityIds.isEmpty(), "nothing acknowledged: ${f.watch.ackedActivityIds}")
        assertEquals(2, f.watch.activityFiles.size)
        assertEquals(lastSync, f.store.devices.value.single().lastSyncAtEpochMs)
        assertIs<ActivitySyncStatus.Failed>(f.manager.activitySync.value[address])
        assertEquals(ConnectionState.Ready, f.manager.devices.value.single().state, "the connection survives")
    }

    @Test
    fun `a started activity sync runs once at a time and publishes its progress`() = runTest {
        val f = fixture()
        f.pair()
        runCurrent()
        f.storeActivityFiles()

        assertTrue(f.manager.startActivitySync(address))
        assertFalse(f.manager.startActivitySync(address), "a second start while running is refused")
        runCurrent()
        f.manager.activitySync.first { it[address] is ActivitySyncStatus.Done }
        assertEquals(2, f.watch.ackedActivityIds.size)
        assertEquals(2, f.store.activity.size)
        assertTrue(f.manager.startActivitySync(address), "can start again once finished")
        f.manager.activitySync.first { (it[address] as? ActivitySyncStatus.Done)?.filesListed == 0 }
    }

    @Test
    fun `activity sync on a disconnected device fails without storing anything`() = runTest {
        val f = fixture()
        f.pair()
        runCurrent()
        f.manager.disconnect(address)
        runCurrent()
        f.storeActivityFiles()

        assertFailsWith<DeviceException> { f.manager.syncActivity(address) }
        assertTrue(f.store.activity.isEmpty())
        assertIs<ActivitySyncStatus.Failed>(f.manager.activitySync.value[address])
    }

    @Test
    fun `the demo watch history is readable by the driver`() = runTest {
        val f = fixture()
        f.pair()
        runCurrent()
        f.watch.activityFiles += DemoActivity.files(1_750_000_000, ZoneId.of("Europe/Berlin"), Random(3))

        val result = f.manager.syncActivity(address)

        assertEquals(2, result.filesListed)
        assertEquals(2, result.filesImported, "unsupported ${result.filesUnsupported}, failed ${result.filesFailed}")
        assertEquals(120, result.data.samples.size)
        val night = result.data.sleep.single()
        assertEquals(7 * 3600L + 20 * 60, night.endEpochSec - night.startEpochSec)
        assertTrue(night.stages.any { it.stage == SleepStage.AWAKE } && night.stages.any { it.stage == SleepStage.REM })
    }

    @Test
    fun `saved devices are connected only once connectSaved is called`() = runTest {
        val f = fixture()
        f.store.upsert(DeviceEntity(address, DemoWatch.model.id, "Saved", addedAtEpochMs = 1))
        advanceTimeBy(30_000)
        runCurrent()
        // A process start alone (e.g. the system binding the notification listener) connects nothing.
        assertEquals(ConnectionState.Disconnected, f.manager.devices.value.single().state)
        assertFalse(f.watch.authenticated)
        assertFalse(f.manager.keepAlive.value)

        f.manager.connectSaved()
        f.manager.devices.first { it.singleOrNull()?.state == ConnectionState.Ready }
        assertNotNull(f.store.devices.value.single().lastConnectedAtEpochMs)
    }

    @Test
    fun `connectSaved does not reconnect a device the user disconnected`() = runTest {
        val f = fixture()
        f.store.upsert(DeviceEntity(address, DemoWatch.model.id, "Saved", addedAtEpochMs = 1))
        runCurrent()
        f.manager.connectSaved()
        f.manager.devices.first { it.singleOrNull()?.state == ConnectionState.Ready }
        f.manager.disconnect(address)
        runCurrent()
        f.manager.connectSaved() // e.g. the activity is recreated
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(ConnectionState.Disconnected, f.manager.devices.value.single().state)
    }

    @Test
    fun `turning auto-connect off stops the retries`() = runTest {
        val f = fixture()
        f.pair()
        runCurrent()
        f.watch.dropConnection()
        runCurrent()
        assertIs<ConnectionState.WaitingToReconnect>(f.manager.devices.value.single().state)
        f.manager.setAutoConnect(address, false)
        advanceTimeBy(60_000)
        runCurrent()
        assertIs<ConnectionState.Failed>(f.manager.devices.value.single().state)
        assertFalse(f.watch.authenticated)
        assertFalse(f.manager.keepAlive.value)
    }

    @Test
    fun `with auto-connect off a connected device stays connected but is not reconnected`() = runTest {
        val f = fixture()
        f.pair()
        runCurrent()
        f.manager.setAutoConnect(address, false)
        runCurrent()
        assertEquals(ConnectionState.Ready, f.manager.devices.value.single().state)
        f.watch.dropConnection()
        advanceTimeBy(60_000)
        runCurrent()
        assertIs<ConnectionState.Failed>(f.manager.devices.value.single().state)
        assertFalse(f.watch.authenticated)
    }
}
