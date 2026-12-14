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

    /**
     * Disconnects and releases the instance for good, including any coroutines it owns. The owner
     * calls this when it drops the device (forget, re-pair); the instance is not used afterwards.
     */
    suspend fun dispose() = disconnect()

    fun <T : DeviceFeature> feature(type: KClass<T>): T?
}

inline fun <reified T : DeviceFeature> WearableDevice.feature(): T? = feature(T::class)

class DeviceException(val error: ConnectionError, cause: Throwable? = null) :
    Exception(error.title + (error.detail?.let { ": $it" } ?: ""), cause)

/** Events sent by the wearable to the phone. */
sealed interface DeviceEvent {
    data class FindPhone(val start: Boolean) : DeviceEvent
    data class MusicControl(val action: MusicAction) : DeviceEvent

    /**
     * The wearable's volume control, carrying the volume it asks for (normally 0-100, passed on
     * unchanged). The phone compares it
     * with its own media volume to decide whether to step up or down (as Gadgetbridge does).
     */
    data class MusicVolume(val requestedPercent: Int) : DeviceEvent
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

/**
 * Downloads the activity history the wearable recorded (per-minute steps and heart rate, sleep).
 * The wearable decides what it offers; drivers never touch storage.
 */
interface ActivitySyncFeature : DeviceFeature {
    /**
     * Fetches every activity record the wearable offers. One sync runs at a time per device (a second
     * call waits for the first). Cancellable. Throws [DeviceException] when the device is not ready,
     * stops answering or the link drops; files already handed to [onFile] stay imported.
     *
     * [onFile] receives each file's data as soon as it is parsed and *before* the wearable is told it
     * may delete the file: persist there. If [onFile] throws, that file is not acknowledged and the
     * sync fails with the same exception.
     *
     * [keepUnimportedFiles]: files received intact that WearBridge cannot import (unknown type or
     * version, or a parse failure) are not acknowledged, so the wearable keeps them and offers them
     * again on the next sync. Off, they are acknowledged as the reference implementation does.
     */
    suspend fun syncActivity(
        onProgress: (ActivitySyncProgress) -> Unit = {},
        onFile: suspend (ActivityData) -> Unit = {},
        keepUnimportedFiles: Boolean = false,
    ): ActivitySyncResult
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
