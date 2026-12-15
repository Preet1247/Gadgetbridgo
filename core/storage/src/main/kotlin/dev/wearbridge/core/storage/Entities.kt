package dev.wearbridge.core.storage

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** A device the user added. Secrets (auth keys) are NOT stored here: see core:security. */
@Entity(tableName = "devices")
data class DeviceEntity(
    @PrimaryKey val address: String,
    val modelId: String,
    val alias: String,
    val addedAtEpochMs: Long,
    val lastConnectedAtEpochMs: Long? = null,
    val lastSyncAtEpochMs: Long? = null,
    val autoConnect: Boolean = true,
    val firmwareVersion: String? = null,
    val lastBatteryPercent: Int? = null,
)

/** Indexed by time: the charts and the latest reading query by time across devices. */
@Entity(tableName = "heart_rate", primaryKeys = ["address", "timestampEpochSec"], indices = [Index("timestampEpochSec")])
data class HeartRateEntity(
    val address: String,
    val timestampEpochSec: Long,
    val bpm: Int,
)

/** Highest step count the device reported for a local calendar day. */
@Entity(tableName = "daily_steps", primaryKeys = ["address", "epochDay"])
data class DailyStepsEntity(
    val address: String,
    val epochDay: Long,
    val steps: Int,
    val updatedAtEpochMs: Long,
)

@Entity(tableName = "activity_samples", primaryKeys = ["address", "timestampEpochSec"])
data class ActivitySampleEntity(
    val address: String,
    val timestampEpochSec: Long,
    val steps: Int?,
    val heartRateBpm: Int?,
    val caloriesKcal: Int?,
    val intensity: Int?,
)

@Entity(tableName = "sleep_spans", primaryKeys = ["address", "startEpochSec"], indices = [Index("endEpochSec")])
data class SleepSpanEntity(
    val address: String,
    val startEpochSec: Long,
    val endEpochSec: Long,
    /** [dev.wearbridge.core.model.SleepStage] name. */
    val stage: String,
)

/**
 * SpO2 and stress readings ([dev.wearbridge.core.model.HealthMeasurement]). Added in database
 * version 2. Indexed by kind and time: the charts query one kind over a period across devices.
 */
@Entity(
    tableName = "measurements",
    primaryKeys = ["address", "kind", "timestampEpochSec"],
    indices = [Index("kind", "timestampEpochSec")],
)
data class MeasurementEntity(
    val address: String,
    /** [dev.wearbridge.core.model.MeasurementKind] name. */
    val kind: String,
    val timestampEpochSec: Long,
    val value: Int,
    /** True when the wearable took the reading on its own, false when the user started it, null when not known. */
    val automatic: Boolean?,
)

/** Per-app notification forwarding choice (absent = default from settings). */
@Entity(tableName = "notification_apps")
data class NotificationAppEntity(
    @PrimaryKey val packageName: String,
    val enabled: Boolean,
)
