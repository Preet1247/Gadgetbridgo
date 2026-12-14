package dev.wearbridge.core.storage

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface DeviceDao {
    @Query("SELECT * FROM devices ORDER BY addedAtEpochMs")
    fun observeAll(): Flow<List<DeviceEntity>>

    @Query("SELECT * FROM devices ORDER BY addedAtEpochMs")
    suspend fun all(): List<DeviceEntity>

    @Query("SELECT * FROM devices WHERE address = :address")
    suspend fun get(address: String): DeviceEntity?

    @Upsert
    suspend fun upsert(device: DeviceEntity)

    @Query("UPDATE devices SET lastConnectedAtEpochMs = :epochMs WHERE address = :address")
    suspend fun setLastConnected(address: String, epochMs: Long)

    @Query("UPDATE devices SET lastSyncAtEpochMs = :epochMs WHERE address = :address")
    suspend fun setLastSync(address: String, epochMs: Long)

    @Query("UPDATE devices SET firmwareVersion = :firmware WHERE address = :address")
    suspend fun setFirmware(address: String, firmware: String?)

    @Query("UPDATE devices SET lastBatteryPercent = :percent WHERE address = :address")
    suspend fun setBattery(address: String, percent: Int?)

    @Query("UPDATE devices SET autoConnect = :enabled WHERE address = :address")
    suspend fun setAutoConnect(address: String, enabled: Boolean)

    @Query("UPDATE devices SET alias = :alias WHERE address = :address")
    suspend fun setAlias(address: String, alias: String)

    @Query("DELETE FROM devices WHERE address = :address")
    suspend fun delete(address: String)
}

@Dao
abstract class HealthDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertHeartRate(samples: List<HeartRateEntity>)

    @Query("SELECT * FROM heart_rate WHERE timestampEpochSec >= :fromEpochSec ORDER BY timestampEpochSec")
    abstract fun observeHeartRateSince(fromEpochSec: Long): Flow<List<HeartRateEntity>>

    @Query("SELECT * FROM heart_rate ORDER BY timestampEpochSec DESC LIMIT 1")
    abstract fun observeLatestHeartRate(): Flow<HeartRateEntity?>

    @Query("SELECT * FROM daily_steps WHERE address = :address AND epochDay = :epochDay")
    abstract suspend fun dailySteps(address: String, epochDay: Long): DailyStepsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putDailySteps(entity: DailyStepsEntity)

    /** Keeps the highest value per day: devices report a running total that resets at midnight. */
    @Transaction
    open suspend fun recordDailySteps(address: String, epochDay: Long, steps: Int, nowEpochMs: Long) {
        val current = dailySteps(address, epochDay)
        if (current == null || steps > current.steps) {
            putDailySteps(DailyStepsEntity(address, epochDay, steps, nowEpochMs))
        }
    }

    /** Sum over all devices of each day's steps, for days >= [fromEpochDay]. */
    @Query("SELECT epochDay, SUM(steps) AS steps FROM daily_steps WHERE epochDay >= :fromEpochDay GROUP BY epochDay ORDER BY epochDay")
    abstract fun observeDailyStepTotals(fromEpochDay: Long): Flow<List<DayTotal>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertActivity(samples: List<ActivitySampleEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertSleep(spans: List<SleepSpanEntity>)

    @Query("SELECT * FROM sleep_spans WHERE endEpochSec >= :fromEpochSec ORDER BY startEpochSec")
    abstract fun observeSleepSince(fromEpochSec: Long): Flow<List<SleepSpanEntity>>

    @Query("SELECT COUNT(*) FROM heart_rate")
    abstract suspend fun heartRateCount(): Int

    @Query("SELECT COUNT(*) FROM daily_steps")
    abstract suspend fun dailyStepsCount(): Int

    @Query("SELECT COUNT(*) FROM activity_samples")
    abstract suspend fun activityCount(): Int

    @Query("SELECT COUNT(*) FROM sleep_spans")
    abstract suspend fun sleepCount(): Int

    @Query("SELECT * FROM heart_rate ORDER BY timestampEpochSec LIMIT :limit OFFSET :offset")
    abstract suspend fun heartRatePage(limit: Int, offset: Int): List<HeartRateEntity>

    @Query("SELECT * FROM daily_steps ORDER BY epochDay")
    abstract suspend fun allDailySteps(): List<DailyStepsEntity>

    @Query("SELECT * FROM activity_samples ORDER BY timestampEpochSec LIMIT :limit OFFSET :offset")
    abstract suspend fun activityPage(limit: Int, offset: Int): List<ActivitySampleEntity>

    @Query("SELECT * FROM sleep_spans ORDER BY startEpochSec")
    abstract suspend fun allSleep(): List<SleepSpanEntity>

    @Query("DELETE FROM heart_rate WHERE address = :address")
    abstract suspend fun deleteHeartRate(address: String)

    @Query("DELETE FROM daily_steps WHERE address = :address")
    abstract suspend fun deleteDailySteps(address: String)

    @Query("DELETE FROM activity_samples WHERE address = :address")
    abstract suspend fun deleteActivity(address: String)

    @Query("DELETE FROM sleep_spans WHERE address = :address")
    abstract suspend fun deleteSleep(address: String)

    @Query("DELETE FROM heart_rate WHERE timestampEpochSec < :beforeEpochSec")
    abstract suspend fun pruneHeartRate(beforeEpochSec: Long): Int

    @Query("DELETE FROM activity_samples WHERE timestampEpochSec < :beforeEpochSec")
    abstract suspend fun pruneActivity(beforeEpochSec: Long): Int

    @Query("DELETE FROM sleep_spans WHERE endEpochSec < :beforeEpochSec")
    abstract suspend fun pruneSleep(beforeEpochSec: Long): Int

    @Query("DELETE FROM daily_steps WHERE epochDay < :beforeEpochDay")
    abstract suspend fun pruneDailySteps(beforeEpochDay: Long): Int
}

data class DayTotal(val epochDay: Long, val steps: Int)

@Dao
interface NotificationAppDao {
    @Query("SELECT * FROM notification_apps")
    fun observeAll(): Flow<List<NotificationAppEntity>>

    @Query("SELECT * FROM notification_apps")
    suspend fun all(): List<NotificationAppEntity>

    @Query("SELECT enabled FROM notification_apps WHERE packageName = :packageName")
    suspend fun isEnabled(packageName: String): Boolean?

    @Upsert
    suspend fun upsert(entity: NotificationAppEntity)
}
