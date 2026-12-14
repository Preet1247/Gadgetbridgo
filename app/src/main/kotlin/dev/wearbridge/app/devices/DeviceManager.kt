package dev.wearbridge.app.devices

import dev.wearbridge.core.bluetooth.AdapterState
import dev.wearbridge.core.model.BatteryInfo
import dev.wearbridge.core.model.Capability
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.ConnectionState
import dev.wearbridge.core.model.DeviceEvent
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.DeviceFeature
import dev.wearbridge.core.model.DeviceInfo
import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.core.model.TimeSyncFeature
import dev.wearbridge.core.model.WearableDevice
import dev.wearbridge.core.protocol.driver.DeviceRegistry
import dev.wearbridge.core.protocol.driver.DriverDependencies
import dev.wearbridge.core.protocol.engine.ReconnectPolicy
import dev.wearbridge.core.storage.DeviceEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass

/** Everything the UI needs to render one device. */
data class DeviceSnapshot(
    val address: String,
    val alias: String,
    val model: DeviceModel?,
    val state: ConnectionState,
    val battery: BatteryInfo?,
    val info: DeviceInfo?,
    val capabilities: Set<Capability>,
    val lastConnectedAtEpochMs: Long?,
    val lastSyncAtEpochMs: Long?,
    val autoConnect: Boolean,
    val realtimeHeartRate: Int?,
    val cachedBatteryPercent: Int?,
    val cachedFirmware: String?,
) {
    val isReady: Boolean get() = state == ConnectionState.Ready
    val isSimulated: Boolean get() = address.equals(DemoWatch.ADDRESS, ignoreCase = true)
    val batteryPercent: Int? get() = battery?.levelPercent ?: cachedBatteryPercent
    val firmware: String? get() = info?.firmwareVersion ?: cachedFirmware
}

data class DeviceEventEnvelope(val address: String, val event: DeviceEvent)

private data class LiveState(
    val state: ConnectionState,
    val battery: BatteryInfo?,
    val info: DeviceInfo?,
    val capabilities: Set<Capability>,
    val realtimeHeartRate: Int?,
)

/** Errors a retry cannot fix: the user has to act (enter a key, grant a permission...). */
fun ConnectionError.isRetryable(): Boolean = when (this) {
    is ConnectionError.AuthKeyMissing, is ConnectionError.AuthFailed, is ConnectionError.Unsupported,
    is ConnectionError.PermissionMissing -> false
    else -> true
}

/**
 * Owns one [WearableDevice] per paired device and keeps it connected:
 *  - a single connection loop per device (no competing connections to the same device),
 *  - exponential backoff with jitter ([ReconnectPolicy]), paused while Bluetooth is off,
 *  - persists battery, firmware, heart rate and steps, and republishes device events.
 */
class DeviceManager(
    private val scope: CoroutineScope,
    private val registry: DeviceRegistry,
    private val deps: DriverDependencies,
    private val store: DeviceStore,
    private val autoReconnect: suspend () -> Boolean,
    private val adapterState: Flow<AdapterState>,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val policy: ReconnectPolicy = ReconnectPolicy(),
) {
    private inner class Managed(val device: WearableDevice) {
        var loop: Job? = null
        val jobs = mutableListOf<Job>()
        val overlay = MutableStateFlow<ConnectionState?>(null)
        val realtimeHr = MutableStateFlow<Int?>(null)
    }

    private val structure = Mutex()
    private val managed = ConcurrentHashMap<String, Managed>()
    private val entities = MutableStateFlow<Map<String, DeviceEntity>>(emptyMap())
    private val live = MutableStateFlow<Map<String, LiveState>>(emptyMap())

    val devices: StateFlow<List<DeviceSnapshot>> = combine(entities, live) { e, l ->
        e.values.sortedBy { it.addedAtEpochMs }.map { entity -> snapshot(entity, l[entity.address]) }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _events = MutableSharedFlow<DeviceEventEnvelope>(extraBufferCapacity = 64)
    val events: SharedFlow<DeviceEventEnvelope> = _events.asSharedFlow()

    /** Addresses whose connection loop is running. */
    private val looping = MutableStateFlow<Set<String>>(emptySet())

    /** True while a real (non-simulated) device should be kept connected: drives the foreground service. */
    val keepAlive: StateFlow<Boolean> = looping.map { set ->
        set.any { !it.equals(DemoWatch.ADDRESS, ignoreCase = true) }
    }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, false)

    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            store.observeDevices().collect { list ->
                entities.value = list.associateBy { it.address }
                val reconnect = autoReconnect()
                structure.withLock {
                    val present = list.map { it.address }.toSet()
                    (managed.keys - present).forEach { removeLocked(it) }
                    for (entity in list) {
                        if (managed.containsKey(entity.address)) continue
                        val m = createLocked(entity.address, entity.modelId) ?: continue
                        if (entity.autoConnect && reconnect) startLoop(entity.address, m)
                    }
                }
            }
        }
    }

    fun device(address: String): WearableDevice? = managed[address]?.device

    /** Features of [type] on every device that is currently ready. */
    fun <T : DeviceFeature> readyFeatures(type: KClass<T>): List<Pair<String, T>> =
        managed.values.mapNotNull { m ->
            if (m.device.connectionState.value != ConnectionState.Ready) null
            else m.device.feature(type)?.let { m.device.address to it }
        }

    /**
     * First-time pairing: connects once (no retry loop) so the user sees the real error, and only
     * stores the device after it connected and authenticated successfully.
     */
    suspend fun pair(address: String, model: DeviceModel, alias: String, onState: (ConnectionState) -> Unit) {
        val m = structure.withLock {
            removeLocked(address)
            createLocked(address, model.id) ?: throw DeviceException(ConnectionError.Unsupported("No driver for ${model.displayName}"))
        }
        val progress = scope.launch { m.device.connectionState.collect { onState(it) } }
        try {
            m.device.connect()
        } catch (e: Throwable) {
            progress.cancel()
            structure.withLock { removeLocked(address) }
            throw e
        }
        progress.cancel()
        val now = clock()
        store.upsert(
            DeviceEntity(address = address, modelId = model.id, alias = alias, addedAtEpochMs = now,
                lastConnectedAtEpochMs = now, lastSyncAtEpochMs = now, autoConnect = true),
        )
        structure.withLock { startLoop(address, m) }
    }

    /** Connect (or reconnect now) and keep connected. */
    fun connect(address: String) {
        scope.launch {
            structure.withLock {
                val m = managed[address] ?: return@withLock
                m.loop?.cancel()
                m.loop = null
                startLoop(address, m)
            }
        }
    }

    /** Disconnect until the user connects again (or the app restarts with auto-connect on). */
    suspend fun disconnect(address: String) {
        val m = managed[address] ?: return
        m.loop?.cancel()
        m.loop = null
        m.overlay.value = null
        m.device.disconnect()
    }

    suspend fun setAutoConnect(address: String, enabled: Boolean) {
        store.setAutoConnect(address, enabled)
        if (enabled) connect(address)
    }

    suspend fun rename(address: String, alias: String) = store.setAlias(address, alias.trim().ifEmpty { "Wearable" })

    /** Removes the device, its data and its secrets are handled by the caller (secret store). */
    suspend fun forget(address: String) {
        structure.withLock { removeLocked(address) }
        store.forget(address)
    }

    /** Pushes phone time to the device. */
    suspend fun syncNow(address: String) {
        val m = managed[address] ?: return
        m.device.feature(TimeSyncFeature::class)?.syncTime(clock(), zone())
        store.setLastSync(address, clock())
    }

    suspend fun disconnectAll() {
        managed.keys.toList().forEach { disconnect(it) }
    }

    // ---------------------------------------------------------------------------------------------

    private fun createLocked(address: String, modelId: String): Managed? {
        val (driver, model) = registry.model(modelId) ?: return null
        val device = driver.create(address, model, deps)
        val m = Managed(device)
        managed[address] = m
        m.jobs += scope.launch {
            combine(
                combine(device.connectionState, m.overlay) { s, o -> o ?: s },
                device.battery,
                device.deviceInfo,
                device.capabilities,
                m.realtimeHr,
            ) { state, battery, info, caps, hr -> LiveState(state, battery, info, caps, hr) }
                .collect { ls -> live.update { it + (address to ls) } }
        }
        m.jobs += scope.launch {
            device.battery.filterNotNull().map { it.levelPercent }.distinctUntilChanged().collect {
                store.setBattery(address, it)
            }
        }
        m.jobs += scope.launch {
            device.deviceInfo.filterNotNull().map { it.firmwareVersion }.distinctUntilChanged().collect {
                if (it != null) store.setFirmware(address, it)
            }
        }
        m.jobs += scope.launch {
            device.events.collect { event ->
                record(address, m, event)
                _events.emit(DeviceEventEnvelope(address, event))
            }
        }
        return m
    }

    private suspend fun removeLocked(address: String) {
        val m = managed.remove(address) ?: return
        m.loop?.cancel()
        m.jobs.forEach { it.cancel() }
        runCatching { m.device.disconnect() }
        live.update { it - address }
    }

    private suspend fun record(address: String, m: Managed, event: DeviceEvent) {
        when (event) {
            is DeviceEvent.RealtimeHeartRate -> {
                m.realtimeHr.value = event.bpm
                store.recordHeartRate(address, clock() / 1000, event.bpm)
            }
            is DeviceEvent.Steps -> {
                val day = Instant.ofEpochMilli(clock()).atZone(zone()).toLocalDate().toEpochDay()
                store.recordDailySteps(address, day, event.todaySteps, clock())
            }
            else -> Unit
        }
    }

    private fun startLoop(address: String, m: Managed) {
        if (m.loop?.isActive == true) return
        m.loop = scope.launch {
            var attempt = 0
            while (isActive) {
                if (m.device.connectionState.value != ConnectionState.Ready) {
                    if (!address.equals(DemoWatch.ADDRESS, ignoreCase = true) && adapterState.first() != AdapterState.ON) {
                        m.overlay.value = ConnectionState.Failed(ConnectionError.BluetoothOff())
                        adapterState.first { it == AdapterState.ON }
                    }
                    m.overlay.value = null
                    try {
                        m.device.connect()
                    } catch (e: DeviceException) {
                        if (!e.error.isRetryable()) break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // The device reports the failure through its connection state.
                    }
                }
                if (m.device.connectionState.value == ConnectionState.Ready) {
                    attempt = 0
                    store.setLastConnected(address, clock())
                    m.device.connectionState.first { it != ConnectionState.Ready }
                    if (m.device.connectionState.value == ConnectionState.Disconnected) break
                }
                if (!autoReconnect()) break
                attempt++
                if (!policy.shouldRetry(attempt)) break
                val wait = policy.delayFor(attempt)
                m.overlay.value = ConnectionState.WaitingToReconnect(attempt, wait)
                delay(wait)
            }
            m.overlay.value = null
        }.also { job ->
            looping.update { it + address }
            job.invokeOnCompletion {
                looping.update { set -> if (managed[address]?.loop?.isActive == true) set else set - address }
            }
        }
    }

    private fun snapshot(entity: DeviceEntity, ls: LiveState?): DeviceSnapshot {
        val model = registry.model(entity.modelId)?.second
        return DeviceSnapshot(
            address = entity.address,
            alias = entity.alias,
            model = model,
            state = ls?.state ?: ConnectionState.Disconnected,
            battery = ls?.battery,
            info = ls?.info,
            capabilities = ls?.capabilities ?: model?.capabilities.orEmpty(),
            lastConnectedAtEpochMs = entity.lastConnectedAtEpochMs,
            lastSyncAtEpochMs = entity.lastSyncAtEpochMs,
            autoConnect = entity.autoConnect,
            realtimeHeartRate = ls?.realtimeHeartRate,
            cachedBatteryPercent = entity.lastBatteryPercent,
            cachedFirmware = entity.firmwareVersion,
        )
    }
}
