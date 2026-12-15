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

    /**
     * Heart rate since [fromEpochSec]. Rows of [simulatedAddress] (the demo watch) are left out when
     * any real device has a reading in the same period, so made-up values never appear next to real
     * ones (KNOWN_LIMITATIONS F10).
     */
    @Query(
        "SELECT * FROM heart_rate WHERE timestampEpochSec >= :fromEpochSec " +
            "AND (address != :simulatedAddress COLLATE NOCASE OR NOT EXISTS (SELECT 1 FROM heart_rate AS r " +
            "WHERE r.timestampEpochSec >= :fromEpochSec AND r.address != :simulatedAddress COLLATE NOCASE)) " +
            "ORDER BY timestampEpochSec",
    )
    abstract fun observeHeartRateSince(fromEpochSec: Long, simulatedAddress: String): Flow<List<HeartRateEntity>>

    /** The latest real reading; the demo watch's latest only when no real device has a reading. */
    @Query(
        "SELECT * FROM heart_rate WHERE address != :simulatedAddress COLLATE NOCASE " +
            "OR NOT EXISTS (SELECT 1 FROM heart_rate AS r WHERE r.address != :simulatedAddress COLLATE NOCASE) " +
            "ORDER BY timestampEpochSec DESC LIMIT 1",
    )
    abstract fun observeLatestHeartRate(simulatedAddress: String): Flow<HeartRateEntity?>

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

    /**
     * Each day's steps, for days >= [fromEpochDay]. Every device reports its own count of the same
     * person's steps, so the highest one is taken, not the sum (two bands worn on one day are not
     * double-counted). Rows of [simulatedAddress] (the demo watch) count only on days without real
     * data, so made-up steps never inflate a real total.
     */
    @Query(
        "SELECT epochDay, MAX(steps) AS steps FROM daily_steps AS d WHERE epochDay >= :fromEpochDay " +
            "AND (address != :simulatedAddress COLLATE NOCASE OR NOT EXISTS (SELECT 1 FROM daily_steps AS r " +
            "WHERE r.epochDay = d.epochDay AND r.address != :simulatedAddress COLLATE NOCASE)) " +
            "GROUP BY epochDay ORDER BY epochDay",
    )
    abstract fun observeDailyStepTotals(fromEpochDay: Long, simulatedAddress: String): Flow<List<DayTotal>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertActivity(samples: List<ActivitySampleEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertSleep(spans: List<SleepSpanEntity>)

    /** Sleep spans ending at or after [fromEpochSec]; demo rows only when no real device has any (F10). */
    @Query(
        "SELECT * FROM sleep_spans WHERE endEpochSec >= :fromEpochSec " +
            "AND (address != :simulatedAddress COLLATE NOCASE OR NOT EXISTS (SELECT 1 FROM sleep_spans AS r " +
            "WHERE r.endEpochSec >= :fromEpochSec AND r.address != :simulatedAddress COLLATE NOCASE)) " +
            "ORDER BY startEpochSec",
    )
    abstract fun observeSleepSince(fromEpochSec: Long, simulatedAddress: String): Flow<List<SleepSpanEntity>>

    /** Sum of the per-minute steps of one device in [fromEpochSec, toEpochSec); 0 when there are none. */
    @Query(
        "SELECT COALESCE(SUM(steps), 0) FROM activity_samples " +
            "WHERE address = :address AND timestampEpochSec >= :fromEpochSec AND timestampEpochSec < :toEpochSec",
    )
    abstract suspend fun activityStepsBetween(address: String, fromEpochSec: Long, toEpochSec: Long): Int

    /** Latest end of the sleep spans of one device that start in [fromEpochSec, toEpochSec). */
    @Query(
        "SELECT MAX(endEpochSec) FROM sleep_spans " +
            "WHERE address = :address AND startEpochSec >= :fromEpochSec AND startEpochSec < :toEpochSec",
    )
    abstract suspend fun latestSleepEndBetween(address: String, fromEpochSec: Long, toEpochSec: Long): Long?

    @Query("DELETE FROM sleep_spans WHERE address = :address AND startEpochSec >= :fromEpochSec AND startEpochSec < :toEpochSec")
    abstract suspend fun deleteSleepBetween(address: String, fromEpochSec: Long, toEpochSec: Long): Int

    /**
     * Stores one sleep session ([fromEpochSec] to [toEpochSec]) as [spans], replacing the spans stored
     * for that period. A wearable can report the same night several times while it is still going on;
     * when what is stored already runs past [toEpochSec], it is the more complete report and is kept
     * (same rule as GB: service/devices/xiaomi/activity/impl/SleepStagesParser.java:134-144, which keys
     * a night by its bedtime). Returns false when nothing was written.
     */
    @Transaction
    open suspend fun replaceSleepSession(address: String, fromEpochSec: Long, toEpochSec: Long, spans: List<SleepSpanEntity>): Boolean {
        val storedEnd = latestSleepEndBetween(address, fromEpochSec, toEpochSec)
        if (storedEnd != null && storedEnd > toEpochSec) return false
        deleteSleepBetween(address, fromEpochSec, toEpochSec)
        insertSleep(spans)
        return true
    }

    @Query("SELECT COUNT(*) FROM heart_rate")
    abstract suspend fun heartRateCount(): Int

    @Query("SELECT COUNT(*) FROM daily_steps")
    abstract suspend fun dailyStepsCount(): Int

    @Query("SELECT COUNT(*) FROM activity_samples")
    abstract suspend fun activityCount(): Int

    @Query("SELECT COUNT(*) FROM sleep_spans")
    abstract suspend fun sleepCount(): Int

    /**
     * Export paging by primary key (keyset, not OFFSET): rows inserted or deleted while an export runs
     * cannot shift later pages, so no row is written twice or skipped (audit L19). Start with
     * address "" and [Long.MIN_VALUE]; continue from the last row of the previous page.
     */
    @Query(
        "SELECT * FROM heart_rate WHERE address > :afterAddress OR (address = :afterAddress AND timestampEpochSec > :afterEpochSec) " +
            "ORDER BY address, timestampEpochSec LIMIT :limit",
    )
    abstract suspend fun heartRatePage(afterAddress: String, afterEpochSec: Long, limit: Int): List<HeartRateEntity>

    @Query("SELECT * FROM daily_steps ORDER BY epochDay")
    abstract suspend fun allDailySteps(): List<DailyStepsEntity>

    /** Same keyset paging as [heartRatePage]. */
    @Query(
        "SELECT * FROM activity_samples WHERE address > :afterAddress OR (address = :afterAddress AND timestampEpochSec > :afterEpochSec) " +
            "ORDER BY address, timestampEpochSec LIMIT :limit",
    )
    abstract suspend fun activityPage(afterAddress: String, afterEpochSec: Long, limit: Int): List<ActivitySampleEntity>

    @Query("SELECT * FROM sleep_spans ORDER BY startEpochSec")
    abstract suspend fun allSleep(): List<SleepSpanEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertMeasurements(rows: List<MeasurementEntity>)

    /** Readings of [kind] since [fromEpochSec], with the demo watch's rows left out as in [observeHeartRateSince]. */
    @Query(
        "SELECT * FROM measurements WHERE kind = :kind AND timestampEpochSec >= :fromEpochSec " +
            "AND (address != :simulatedAddress COLLATE NOCASE OR NOT EXISTS (SELECT 1 FROM measurements AS m " +
            "WHERE m.kind = :kind AND m.timestampEpochSec >= :fromEpochSec AND m.address != :simulatedAddress COLLATE NOCASE)) " +
            "ORDER BY timestampEpochSec",
    )
    abstract fun observeMeasurementsSince(kind: String, fromEpochSec: Long, simulatedAddress: String): Flow<List<MeasurementEntity>>

    @Query("SELECT COUNT(*) FROM measurements")
    abstract suspend fun measurementCount(): Int

    /** Keyset paging as [heartRatePage], over the primary key (address, kind, time). */
    @Query(
        "SELECT * FROM measurements WHERE address > :afterAddress OR (address = :afterAddress AND (kind > :afterKind " +
            "OR (kind = :afterKind AND timestampEpochSec > :afterEpochSec))) " +
            "ORDER BY address, kind, timestampEpochSec LIMIT :limit",
    )
    abstract suspend fun measurementPage(afterAddress: String, afterKind: String, afterEpochSec: Long, limit: Int): List<MeasurementEntity>

    @Query("DELETE FROM measurements WHERE address = :address")
    abstract suspend fun deleteMeasurements(address: String)

    @Query("DELETE FROM measurements WHERE timestampEpochSec < :beforeEpochSec")
    abstract suspend fun pruneMeasurements(beforeEpochSec: Long): Int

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
