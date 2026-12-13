package dev.wearbridge.core.model

data class DeviceInfo(
    val model: String? = null,
    val serialNumber: String? = null,
    val firmwareVersion: String? = null,
    val hardwareVersion: String? = null,
)

data class BatteryInfo(
    val levelPercent: Int,
    val state: ChargingState = ChargingState.UNKNOWN,
) {
    init {
        require(levelPercent in 0..100) { "Battery level out of range: $levelPercent" }
    }
}

enum class ChargingState { UNKNOWN, DISCHARGING, CHARGING, FULL }

/**
 * Alarm stored on the wearable.
 *
 * @param id device-side identifier when known (null for a new alarm that has not been written yet).
 * @param repeatDays bitmask: bit 0 = Monday ... bit 6 = Sunday. 0 = once.
 */
data class Alarm(
    val id: Int?,
    val hour: Int,
    val minute: Int,
    val enabled: Boolean,
    val repeatDays: Int = 0,
    val smartWakeup: Boolean = false,
    val label: String = "",
) {
    init {
        require(hour in 0..23) { "hour out of range: $hour" }
        require(minute in 0..59) { "minute out of range: $minute" }
        require(repeatDays in 0..0x7F) { "repeatDays out of range: $repeatDays" }
    }

    fun repeatsOn(day: java.time.DayOfWeek): Boolean = repeatDays and (1 shl (day.value - 1)) != 0

    companion object {
        fun daysMask(days: Collection<java.time.DayOfWeek>): Int = days.fold(0) { acc, d -> acc or (1 shl (d.value - 1)) }
    }
}

/** A phone notification prepared for forwarding. Content is personal data: never log it. */
data class WearNotification(
    val id: Int,
    val sourcePackage: String,
    val sourceAppName: String,
    val title: String,
    val body: String,
    val postedAtEpochMs: Long,
    val category: NotificationCategory = NotificationCategory.GENERIC,
)

enum class NotificationCategory { GENERIC, MESSAGE, EMAIL, SOCIAL, CALENDAR, MISSED_CALL }

data class IncomingCall(
    val callerName: String?,
    val callerNumber: String?,
)

enum class CallState { RINGING, ANSWERED, ENDED }

data class WeatherReport(
    val location: String,
    val observedAtEpochMs: Long,
    val temperatureCelsius: Int,
    val minCelsius: Int,
    val maxCelsius: Int,
    val humidityPercent: Int?,
    val condition: WeatherCondition,
)

enum class WeatherCondition { CLEAR, PARTLY_CLOUDY, CLOUDY, FOG, DRIZZLE, RAIN, HEAVY_RAIN, SNOW, SLEET, THUNDERSTORM, WINDY, UNKNOWN }

data class MusicState(
    val playing: Boolean,
    val title: String?,
    val artist: String?,
    val album: String?,
    val positionMs: Long?,
    val durationMs: Long?,
    val volumePercent: Int?,
)

enum class MusicAction { PLAY, PAUSE, PLAY_PAUSE, NEXT, PREVIOUS, VOLUME_UP, VOLUME_DOWN }
