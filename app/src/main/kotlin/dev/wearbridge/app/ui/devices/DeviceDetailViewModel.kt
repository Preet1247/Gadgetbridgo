package dev.wearbridge.app.ui.devices

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.wearbridge.app.AppContainer
import dev.wearbridge.app.devices.ActivitySyncStatus
import dev.wearbridge.app.devices.AuthKeys
import dev.wearbridge.app.devices.replaceCredentials
import dev.wearbridge.app.devices.DeviceSnapshot
import dev.wearbridge.core.model.Alarm
import dev.wearbridge.core.model.AlarmFeature
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.FindDeviceFeature
import dev.wearbridge.core.model.RealtimeHeartRateFeature
import dev.wearbridge.core.protocol.engine.OperationTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AlarmsUi(
    val loading: Boolean = false,
    val alarms: List<Alarm>? = null,
    val maxAlarms: Int? = null,
    val error: String? = null,
)

class DeviceDetailViewModel(private val c: AppContainer, val address: String) : ViewModel() {
    val device: StateFlow<DeviceSnapshot?> = c.deviceManager.devices
        .map { list -> list.firstOrNull { it.address == address } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), c.deviceManager.devices.value.firstOrNull { it.address == address })

    /** Status of this device's activity sync, which runs in the app scope (it survives this screen). */
    val activitySync: StateFlow<ActivitySyncStatus?> = c.deviceManager.activitySync
        .map { it[address] }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), c.deviceManager.activitySync.value[address])

    private val _alarms = MutableStateFlow(AlarmsUi())
    val alarms: StateFlow<AlarmsUi> = _alarms.asStateFlow()

    private val _realtime = MutableStateFlow(false)
    val realtimeHeartRate: StateFlow<Boolean> = _realtime.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _forgotten = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val forgotten: SharedFlow<Unit> = _forgotten.asSharedFlow()

    private fun wearable() = c.deviceManager.device(address)

    /** Runs a device action and turns failures into a readable message instead of a crash. */
    private fun act(success: String? = null, block: suspend () -> Unit) = viewModelScope.launch {
        try {
            block()
            success?.let { _messages.tryEmit(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DeviceException) {
            _messages.tryEmit(e.error.title)
        } catch (e: OperationTimeoutException) {
            _messages.tryEmit("The device did not answer (${e.operation})")
        } catch (e: Exception) {
            _messages.tryEmit("Failed: ${e.javaClass.simpleName}")
        }
    }

    fun loadAlarms() {
        val f = wearable()?.feature(AlarmFeature::class) ?: return
        _alarms.update { it.copy(loading = true, error = null, maxAlarms = f.maxAlarms) }
        viewModelScope.launch {
            try {
                val list = f.readAlarms()
                _alarms.update { it.copy(loading = false, alarms = list.sortedWith(compareBy({ a -> a.hour }, { a -> a.minute }))) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _alarms.update { it.copy(loading = false, error = (e as? DeviceException)?.error?.title ?: "Could not read alarms") }
            }
        }
    }

    fun saveAlarm(alarm: Alarm) = act(if (alarm.id == null) "Alarm created" else "Alarm updated") {
        val f = wearable()?.feature(AlarmFeature::class) ?: error("Alarms not available")
        f.saveAlarm(alarm)
        loadAlarms()
    }

    fun deleteAlarm(id: Int) = act("Alarm deleted") {
        val f = wearable()?.feature(AlarmFeature::class) ?: error("Alarms not available")
        f.deleteAlarm(id)
        loadAlarms()
    }

    fun findDevice() = act("The wearable should ring or vibrate now") {
        wearable()?.feature(FindDeviceFeature::class)?.findDevice(true) ?: error("Not available")
    }

    fun setRealtimeHeartRate(enabled: Boolean) = act {
        wearable()?.feature(RealtimeHeartRateFeature::class)?.setRealtimeHeartRate(enabled) ?: error("Not available")
        _realtime.value = enabled
    }

    fun syncTime() = act("Time synchronised") { c.deviceManager.syncNow(address) }

    fun syncActivity() {
        if (!c.deviceManager.startActivitySync(address)) _messages.tryEmit("An activity sync is already running")
    }

    fun connect() = c.deviceManager.connect(address)

    fun disconnect() = viewModelScope.launch { c.deviceManager.disconnect(address) }

    fun setAutoConnect(enabled: Boolean) = viewModelScope.launch { c.deviceManager.setAutoConnect(address, enabled) }

    fun rename(alias: String) = viewModelScope.launch { c.deviceManager.rename(address, alias) }

    /** Replaces the stored key and reconnects. Returns an error message for invalid input. */
    fun updateAuthKey(text: String): String? {
        val model = device.value?.model ?: return "Unknown model"
        val spec = AuthKeys.specFor(model) ?: return "This device does not use a key"
        val values = spec.parse(text) ?: return "Enter ${spec.hint}."
        viewModelScope.launch {
            c.secrets.replaceCredentials(address, spec, values)
            c.deviceManager.disconnect(address)
            c.deviceManager.connect(address)
            _messages.tryEmit("${spec.label} saved, reconnecting")
        }
        return null
    }

    fun forget() = viewModelScope.launch {
        c.forgetDevice(address)
        _forgotten.tryEmit(Unit)
    }

    override fun onCleared() {
        if (_realtime.value) {
            // Do not leave the sensor running (battery) when the screen goes away.
            val f = wearable()?.feature(RealtimeHeartRateFeature::class)
            c.appScope.launch { runCatching { f?.setRealtimeHeartRate(false) } }
        }
    }
}
