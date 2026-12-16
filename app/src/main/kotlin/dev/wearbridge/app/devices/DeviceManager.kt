package dev.wearbridge.app.devices

import dev.wearbridge.core.bluetooth.AdapterState
import dev.wearbridge.core.model.ActivitySyncFeature
import dev.wearbridge.core.model.ActivitySyncResult
import dev.wearbridge.core.model.BatteryInfo
import dev.wearbridge.core.model.Capability
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.ConnectionState
import dev.wearbridge.core.model.DeviceEvent
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.DeviceFeature
import dev.wearbridge.core.model.DeviceInfo
import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.core.model.SupportLevel
import dev.wearbridge.core.model.TimeSyncFeature
import dev.wearbridge.core.model.WearableDevice
import dev.wearbridge.core.protocol.driver.DeviceRegistry
import dev.wearbridge.core.protocol.driver.DriverDependencies
import dev.wearbridge.core.protocol.engine.ReconnectPolicy
import dev.wearbridge.core.storage.DeviceEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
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

/** What the UI shows about a device's activity sync. Counts only: health values stay in the database. */
sealed interface ActivitySyncStatus {
    /** [filesTotal] is 0 while the file list is being read. */
    data class Running(val filesDone: Int, val filesTotal: Int) : ActivitySyncStatus

    data class Done(
        val filesListed: Int,
        val filesImported: Int,
        val filesUnsupported: Int,
        val filesFailed: Int,
        /** Unsupported or failed files left on the wearable on purpose (Xiaomi: the setting; Zepp OS: always). */
        val filesKept: Int = 0,
        val samples: Int,
        val sleepSessions: Int,
        /** SpO2 and stress readings imported. */
        val readings: Int = 0,
        val atEpochMs: Long,
    ) : ActivitySyncStatus

    data class Failed(val message: String, val atEpochMs: Long) : ActivitySyncStatus
}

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
 *  - persists battery, firmware, heart rate and steps, and republishes device events,
 *  - runs activity history syncs ([syncActivity]) and stores what they import.
 */
class DeviceManager(
    private val scope: CoroutineScope,
    private val registry: DeviceRegistry,
    private val deps: DriverDependencies,
    private val store: DeviceStore,
    private val autoReconnect: suspend () -> Boolean,
    private val adapterState: Flow<AdapterState>,
    /** Settings: leave activity files WearBridge cannot import on the wearable. */
    private val keepUnimportedActivityFiles: suspend () -> Boolean = { false },
    /**
     * Settings: sync activity (sleep, steps, heart rate, SpO2, stress) automatically while a device is
     * connected ([AUTO_SYNC_SETTLE_MS] after it is ready, then every [AUTO_SYNC_INTERVAL_MS]). Off by
     * default (ADR-009, ADR-018).
     */
    private val autoSyncActivity: Flow<Boolean> = flowOf(false),
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val policy: ReconnectPolicy = ReconnectPolicy(),
) {
    private inner class Managed(val device: WearableDevice) {
        var loop: Job? = null
        val jobs = mutableListOf<Job>()
        val overlay = MutableStateFlow<ConnectionState?>(null)
        val realtimeHr = MutableStateFlow<Int?>(null)
        val activitySyncLock = Mutex()
        val activitySyncStarted = AtomicBoolean(false)

        /** When the last activity sync of this device succeeded in this process (manual or automatic). */
        @Volatile
        var lastActivitySyncMs: Long? = null
    }

    companion object {
        /** Wait after the device is ready before an automatic sync, so connection set-up finishes first. */
        const val AUTO_SYNC_SETTLE_MS = 10_000L

        /** At most one automatic sync per 4 hours while connected. WearBridge's choice (ADR-018). */
        const val AUTO_SYNC_INTERVAL_MS = 4 * 3_600_000L

        /** After a failed automatic sync, try again after 30 minutes. */
        const val AUTO_SYNC_RETRY_MS = 30 * 60_000L

        /** While a manual sync is running, check again after a minute. */
        const val AUTO_SYNC_BUSY_MS = 60_000L
    }

    private val structure = Mutex()
    private val managed = ConcurrentHashMap<String, Managed>()

    /** Addresses being paired: not stored yet, so a store emission must not remove them. */
    private val pairing = ConcurrentHashMap.newKeySet<String>()
    private val entities = MutableStateFlow<Map<String, DeviceEntity>>(emptyMap())
    private val live = MutableStateFlow<Map<String, LiveState>>(emptyMap())

    val devices: StateFlow<List<DeviceSnapshot>> = combine(entities, live) { e, l ->
        e.values.sortedBy { it.addedAtEpochMs }.map { entity -> snapshot(entity, l[entity.address]) }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _activitySync = MutableStateFlow<Map<String, ActivitySyncStatus>>(emptyMap())

    /** Latest activity sync status per device address (this app session only). */
    val activitySync: StateFlow<Map<String, ActivitySyncStatus>> = _activitySync.asStateFlow()

    private val _events = MutableSharedFlow<DeviceEventEnvelope>(extraBufferCapacity = 64)
    val events: SharedFlow<DeviceEventEnvelope> = _events.asSharedFlow()

    /** Addresses whose connection loop is running. */
    private val looping = MutableStateFlow<Set<String>>(emptySet())
    private val _keepAlive = MutableStateFlow(false)

    /**
     * True while a real (non-simulated) device should be kept connected: drives the foreground service.
     * Updated together with the loop set (not derived asynchronously), so it is current as soon as a
     * loop has been started.
     */
    val keepAlive: StateFlow<Boolean> = _keepAlive.asStateFlow()

    private fun updateLooping(transform: (Set<String>) -> Set<String>) {
        val set = looping.updateAndGet(transform)
        _keepAlive.value = set.any { !it.equals(DemoWatch.ADDRESS, ignoreCase = true) }
    }

    private var started = false

    /** Set by [connectSaved]; read and written under [structure]. */
    private var savedDevicesArmed = false

    /** Completed once the saved devices have been loaded for the first time. */
    private val savedDevicesLoaded = CompletableDeferred<Unit>()

    /**
     * Loads the saved devices. It does not connect them: see [connectSaved]. Any process start runs
     * this, including one the system makes on its own (for example to bind the notification listener
     * after boot), and such a start must not reconnect the wearable behind the user's back (audit M3).
     */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            store.observeDevices().collect { list ->
                entities.value = list.associateBy { it.address }
                val reconnect = autoReconnect()
                structure.withLock {
                    val present = list.map { it.address }.toSet()
                    (managed.keys - present - pairing).forEach { removeLocked(it) }
                    for (entity in list) {
                        if (managed.containsKey(entity.address)) continue
                        val m = createLocked(entity.address, entity.modelId) ?: continue
                        if (savedDevicesArmed && entity.autoConnect && reconnect) startLoop(entity.address, m)
                    }
                }
                savedDevicesLoaded.complete(Unit)
            }
        }
    }

    /**
     * Starts keeping the saved devices with auto-connect on connected. Called when the user opens the
     * app, at boot when "Reconnect after restart" is on, and when Android restarts the connection
     * service. Only the first call in a process does anything, so a device the user disconnected is
     * not reconnected by, say, the activity being recreated. The returned job completes once the
     * saved devices are loaded and their connection loops started ([keepAlive] is then up to date).
     */
    fun connectSaved(): Job =
        scope.launch {
            savedDevicesLoaded.await()
            val reconnect = autoReconnect()
            structure.withLock {
                if (savedDevicesArmed) return@withLock
                savedDevicesArmed = true
                if (!reconnect) return@withLock
                for (entity in entities.value.values) {
                    val m = managed[entity.address] ?: continue // no driver for its model
                    if (entity.autoConnect) startLoop(entity.address, m)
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
        // Checked before anything is removed, so a recognised-only model never replaces a saved device.
        if (model.supportLevel == SupportLevel.DETECTION_ONLY) {
            throw DeviceException(ConnectionError.Unsupported("${model.displayName} is recognised, but WearBridge cannot connect to it yet"))
        }
        val m = structure.withLock {
            removeLocked(address)
            pairing += address
            val created = try {
                createLocked(address, model.id)
            } catch (e: Throwable) {
                pairing -= address
                throw e
            }
            created ?: run {
                pairing -= address
                throw DeviceException(ConnectionError.Unsupported("No driver for ${model.displayName}"))
            }
        }
        try {
            val progress = scope.launch { m.device.connectionState.collect { onState(it) } }
            try {
                m.device.connect()
            } catch (e: Throwable) {
                progress.cancel()
                structure.withLock { if (managed[address] === m) removeLocked(address) }
                throw e
            }
            progress.cancel()
            val now = clock()
            // Battery and firmware arrived while connecting, before there was a row to update.
            store.upsert(
                DeviceEntity(address = address, modelId = model.id, alias = alias, addedAtEpochMs = now,
                    lastConnectedAtEpochMs = now, lastSyncAtEpochMs = now, autoConnect = true,
                    firmwareVersion = m.device.deviceInfo.value?.firmwareVersion,
                    lastBatteryPercent = m.device.battery.value?.levelPercent),
            )
            // Only the device that is still managed gets a connection loop (never a removed one).
            structure.withLock { if (managed[address] === m) startLoop(address, m) }
        } finally {
            pairing -= address
        }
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
        // The loop is changed under the lock, like connect() does, so a concurrent connect() cannot
        // install a loop that this call then misses (audit L6). The slow disconnect runs outside it.
        val m = structure.withLock {
            val m = managed[address] ?: return
            m.loop?.cancel()
            m.loop = null
            m.overlay.value = null
            m
        }
        m.device.disconnect()
    }

    /**
     * Turning auto-connect off stops a loop that is still trying to connect (audit L5). A device that
     * is connected stays connected, but is not reconnected once the link drops (see [startLoop]).
     */
    suspend fun setAutoConnect(address: String, enabled: Boolean) {
        store.setAutoConnect(address, enabled)
        entities.update { e -> e[address]?.let { e + (address to it.copy(autoConnect = enabled)) } ?: e }
        if (enabled) {
            connect(address)
        } else {
            structure.withLock {
                val m = managed[address] ?: return@withLock
                if (m.device.connectionState.value != ConnectionState.Ready) {
                    m.loop?.cancel()
                    m.loop = null
                    m.overlay.value = null
                }
            }
        }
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

    /**
     * Starts [syncActivity] in the manager's scope, so that leaving the screen does not cancel it.
     * Returns false when the device is unknown or a sync started this way is still running; the
     * outcome is published in [activitySync].
     */
    fun startActivitySync(address: String): Boolean {
        val m = managed[address] ?: return false
        if (!m.activitySyncStarted.compareAndSet(false, true)) return false
        scope.launch {
            try {
                syncActivity(address)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Published in activitySync.
            }
        }.invokeOnCompletion { m.activitySyncStarted.set(false) }
        return true
    }

    /**
     * Fetches the activity history recorded by the wearable and stores it. Every file is stored
     * before the wearable is told it may delete it, so a failure loses nothing; the device's last
     * sync time is updated when the run completes. Runs for the same device are serialised.
     *
     * @throws DeviceException when the device is unknown, cannot sync activity, or the sync fails;
     * a storage failure is rethrown as is.
     */
    suspend fun syncActivity(address: String): ActivitySyncResult {
        val m = managed[address] ?: throw DeviceException(ConnectionError.Unsupported("Unknown device"))
        return m.activitySyncLock.withLock {
            setActivityStatus(address, ActivitySyncStatus.Running(0, 0))
            try {
                val feature = m.device.feature(ActivitySyncFeature::class)
                    ?: throw DeviceException(ConnectionError.Unsupported("Activity history sync is not available for this device"))
                val result = feature.syncActivity(
                    onProgress = { setActivityStatus(address, ActivitySyncStatus.Running(it.filesDone, it.filesTotal)) },
                    onFile = { data -> store.saveActivity(address, data, zone(), clock()) },
                    keepUnimportedFiles = keepUnimportedActivityFiles(),
                )
                store.setLastSync(address, clock())
                m.lastActivitySyncMs = clock()
                setActivityStatus(
                    address,
                    ActivitySyncStatus.Done(
                        filesListed = result.filesListed,
                        filesImported = result.filesImported,
                        filesUnsupported = result.filesUnsupported,
                        filesFailed = result.filesFailed,
                        filesKept = result.filesKept,
                        samples = result.data.samples.size,
                        sleepSessions = result.data.sleep.size,
                        readings = result.data.measurements.size,
                        atEpochMs = clock(),
                    ),
                )
                result
            } catch (e: CancellationException) {
                _activitySync.update { it - address }
                throw e
            } catch (e: Exception) {
                val message = (e as? DeviceException)?.error?.title ?: "Could not store the data (${e.javaClass.simpleName})"
                setActivityStatus(address, ActivitySyncStatus.Failed(message, clock()))
                throw e
            }
        }
    }

    suspend fun disconnectAll() {
        managed.keys.toList().forEach { disconnect(it) }
    }

    // ---------------------------------------------------------------------------------------------

    /**
     * Automatic activity sync for one connected period (ADR-018). Follows the setting: turning it off
     * stops the schedule, turning it on starts it. A sync is due when none succeeded in the last
     * [AUTO_SYNC_INTERVAL_MS] (manual syncs count); a failed one is retried after
     * [AUTO_SYNC_RETRY_MS]. Never runs two syncs at once: it waits while a manual sync runs.
     */
    private suspend fun autoSyncWhileReady(address: String, m: Managed) {
        if (m.device.feature(ActivitySyncFeature::class) == null) return
        autoSyncActivity.distinctUntilChanged().collectLatest { enabled ->
            if (!enabled) return@collectLatest
            delay(AUTO_SYNC_SETTLE_MS)
            while (true) {
                val wait = m.lastActivitySyncMs?.let { it + AUTO_SYNC_INTERVAL_MS - clock() } ?: 0L
                if (wait > 0) {
                    delay(wait)
                    continue
                }
                if (!m.activitySyncStarted.compareAndSet(false, true)) {
                    delay(AUTO_SYNC_BUSY_MS)
                    continue
                }
                val ok = try {
                    syncActivity(address)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false // Published in activitySync like a manual failure.
                } finally {
                    m.activitySyncStarted.set(false)
                }
                if (!ok) delay(AUTO_SYNC_RETRY_MS)
            }
        }
    }

    private fun setActivityStatus(address: String, status: ActivitySyncStatus) {
        // A device forgotten during its sync does not come back through a late update.
        if (managed.containsKey(address)) _activitySync.update { it + (address to status) }
    }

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
        // dispose(), not disconnect(): the instance is dropped, so its own coroutines go too (audit L7).
        runCatching { m.device.dispose() }
        live.update { it - address }
        _activitySync.update { it - address }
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
                    val autoSync = launch { autoSyncWhileReady(address, m) }
                    m.device.connectionState.first { it != ConnectionState.Ready }
                    autoSync.cancel()
                    if (m.device.connectionState.value == ConnectionState.Disconnected) break
                }
                if (!autoReconnect()) break
                // Auto-connect turned off for this device: no more automatic attempts (audit L5).
                if (entities.value[address]?.autoConnect == false) break
                attempt++
                if (!policy.shouldRetry(attempt)) break
                val wait = policy.delayFor(attempt)
                m.overlay.value = ConnectionState.WaitingToReconnect(attempt, wait)
                delay(wait)
            }
            m.overlay.value = null
        }.also { job ->
            updateLooping { it + address }
            job.invokeOnCompletion {
                updateLooping { set -> if (managed[address]?.loop?.isActive == true) set else set - address }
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
