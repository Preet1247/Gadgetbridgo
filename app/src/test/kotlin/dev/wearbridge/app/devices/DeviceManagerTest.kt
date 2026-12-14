package dev.wearbridge.app.devices

import dev.wearbridge.core.bluetooth.AdapterState
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.ConnectionState
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.NotificationFeature
import dev.wearbridge.core.model.SecretProvider
import dev.wearbridge.core.protocol.driver.DeviceRegistry
import dev.wearbridge.core.protocol.driver.DriverDependencies
import dev.wearbridge.core.protocol.engine.ReconnectPolicy
import dev.wearbridge.core.storage.DeviceEntity
import dev.wearbridge.device.xiaomi.PhoneIdentity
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
private class FakeStore : DeviceStore {
    val devices = MutableStateFlow<List<DeviceEntity>>(emptyList())
    val heartRates = mutableListOf<Int>()
    val steps = mutableMapOf<Long, Int>()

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
    )

    private fun TestScope.fixture(storedKey: ByteArray? = key, watchKey: ByteArray = key): Fixture {
        val watch = SimulatedXiaomiWatch(address, watchKey, sppVersion = 2, random = Random(7))
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeStore()
        val adapter = MutableStateFlow(AdapterState.ON)
        val auto = MutableStateFlow(true)
        val deps = DriverDependencies(
            links = SimulatedLinkFactory(mapOf(address to watch)),
            secrets = SecretProvider { _, _ -> storedKey?.copyOf() },
            log = { },
            clock = { 1_750_000_000_000L + testScheduler.currentTime },
            zone = { ZoneId.of("UTC") },
        )
        val registry = DeviceRegistry(listOf(DemoDriver({ PhoneIdentity(35, "Pixel Test", "DE") }, { true }, dispatcher)))
        val manager = DeviceManager(
            scope = backgroundScope,
            registry = registry,
            deps = deps,
            store = store,
            autoReconnect = { auto.value },
            adapterState = adapter,
            clock = { 1_750_000_000_000L + testScheduler.currentTime },
            zone = { ZoneId.of("UTC") },
            policy = ReconnectPolicy(initialDelayMs = 1_000, maxDelayMs = 8_000, jitterFraction = 0.0),
        )
        manager.start()
        return Fixture(manager, store, watch, adapter, auto)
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

    @Test
    fun `stored devices with auto-connect are connected on start`() = runTest {
        val f = fixture()
        f.store.upsert(DeviceEntity(address, DemoWatch.model.id, "Saved", addedAtEpochMs = 1))
        runCurrent()
        f.manager.devices.first { it.singleOrNull()?.state == ConnectionState.Ready }
        assertNotNull(f.store.devices.value.single().lastConnectedAtEpochMs)
    }
}
