package dev.wearbridge.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlin.reflect.KClass

/**
 * A connected-or-connectable wearable. One instance per paired device, owned by the connection
 * service. Implementations live in device-specific modules (e.g. `:device:xiaomi`) and must keep all
 * protocol details private.
 *
 * Functionality beyond connection management is exposed through [DeviceFeature]s, obtained via
 * [feature]. A feature is only returned if the device supports it, so callers are forced to handle
 * the unsupported case instead of assuming every device can do everything.
 */
interface WearableDevice {
    val address: String
    val model: DeviceModel
    val connectionState: StateFlow<ConnectionState>
    val deviceInfo: StateFlow<DeviceInfo?>
    val battery: StateFlow<BatteryInfo?>

    /** Events initiated by the wearable (find phone, music buttons, call actions, ...). */
    val events: Flow<DeviceEvent>

    /** Capabilities currently known to be supported (may grow after the device reports its features). */
    val capabilities: StateFlow<Set<Capability>>

    /**
     * Connect, authenticate and initialise. Suspends until [ConnectionState.Ready] or throws
     * [DeviceException] with a user-meaningful [ConnectionError].
     */
    suspend fun connect()

    /** Disconnect and release all resources. Safe to call in any state. */
    suspend fun disconnect()

    fun <T : DeviceFeature> feature(type: KClass<T>): T?
}

inline fun <reified T : DeviceFeature> WearableDevice.feature(): T? = feature(T::class)

class DeviceException(val error: ConnectionError, cause: Throwable? = null) :
    Exception(error.title + (error.detail?.let { ": $it" } ?: ""), cause)

/** Events sent by the wearable to the phone. */
sealed interface DeviceEvent {
    data class FindPhone(val start: Boolean) : DeviceEvent
    data class MusicControl(val action: MusicAction) : DeviceEvent
    data class NotificationDismissed(val notificationId: Int) : DeviceEvent
    data class CallAction(val action: Action) : DeviceEvent {
        enum class Action { ACCEPT, REJECT, IGNORE, MUTE }
    }
    data class RealtimeHeartRate(val bpm: Int) : DeviceEvent
    data class Steps(val todaySteps: Int) : DeviceEvent
    data object SyncRequested : DeviceEvent

    /** The wearable opened its music UI and wants the current playback state. */
    data object MusicStateRequested : DeviceEvent
}

/** Marker for optional device functionality. */
sealed interface DeviceFeature

interface TimeSyncFeature : DeviceFeature {
    suspend fun syncTime(nowEpochMs: Long, zone: java.time.ZoneId)
}

interface NotificationFeature : DeviceFeature {
    suspend fun sendNotification(notification: WearNotification)
    suspend fun removeNotification(notificationId: Int)
}

interface CallFeature : DeviceFeature {
    suspend fun setCallState(call: IncomingCall?, state: CallState)
}

interface AlarmFeature : DeviceFeature {
    /** Maximum number of alarms the device can hold, or null if unknown. */
    val maxAlarms: Int?
    suspend fun readAlarms(): List<Alarm>
    /** Creates the alarm when [Alarm.id] is null, otherwise updates it. Returns the stored alarm. */
    suspend fun saveAlarm(alarm: Alarm): Alarm
    suspend fun deleteAlarm(alarmId: Int)
}

interface HealthSyncFeature : DeviceFeature {
    /** Fetch data recorded since [sinceEpochSec] (best effort; devices may return more or less). */
    suspend fun fetchHealthData(sinceEpochSec: Long, progress: (Float) -> Unit = {}): HealthSyncBatch
}

interface RealtimeHeartRateFeature : DeviceFeature {
    suspend fun setRealtimeHeartRate(enabled: Boolean)
}

interface WeatherFeature : DeviceFeature {
    suspend fun sendWeather(report: WeatherReport)
}

interface MusicFeature : DeviceFeature {
    suspend fun sendMusicState(state: MusicState)
}

interface FindDeviceFeature : DeviceFeature {
    suspend fun findDevice(start: Boolean)
}

/** The wearable asked the phone to ring ([DeviceEvent.FindPhone]); tells it the phone was found. */
interface FindPhoneFeature : DeviceFeature {
    suspend fun findPhoneStopped()
}
