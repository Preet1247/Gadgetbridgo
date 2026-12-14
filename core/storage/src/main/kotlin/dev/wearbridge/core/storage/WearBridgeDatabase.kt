package dev.wearbridge.core.storage

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction

/**
 * Local-only database. Holds device metadata and health data; never secrets.
 *
 * Migration policy: every schema change bumps [version] and adds an explicit Migration (schemas are
 * exported to core/storage/schemas). Destructive fallback is deliberately NOT enabled: losing a
 * user's health history silently is unacceptable.
 *
 * Exception, until the first build: version 1 has never been built, exported or installed
 * (SECURITY_AUDIT L20), so it is still being defined and changes to it need no migration. The
 * schema the first CI build exports is version 1; from then on the policy above applies.
 */
@Database(
    entities = [
        DeviceEntity::class,
        HeartRateEntity::class,
        DailyStepsEntity::class,
        ActivitySampleEntity::class,
        SleepSpanEntity::class,
        NotificationAppEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class WearBridgeDatabase : RoomDatabase() {
    abstract fun devices(): DeviceDao
    abstract fun health(): HealthDao
    abstract fun notificationApps(): NotificationAppDao

    /** Runs [block] in one transaction, for writes that must be all or nothing. */
    suspend fun <R> inTransaction(block: suspend () -> R): R = withTransaction(block)

    /** Removes a device and all data recorded from it. */
    suspend fun forgetDevice(address: String) = withTransaction {
        health().deleteHeartRate(address)
        health().deleteDailySteps(address)
        health().deleteActivity(address)
        health().deleteSleep(address)
        devices().delete(address)
    }

    /** Applies the retention policy: drops samples older than [beforeEpochSec]. */
    suspend fun prune(beforeEpochSec: Long): Int = withTransaction {
        health().pruneHeartRate(beforeEpochSec) +
            health().pruneActivity(beforeEpochSec) +
            health().pruneSleep(beforeEpochSec) +
            health().pruneDailySteps(beforeEpochSec / 86_400)
    }

    companion object {
        const val FILE_NAME = "wearbridge.db"

        fun open(context: Context): WearBridgeDatabase =
            Room.databaseBuilder(context.applicationContext, WearBridgeDatabase::class.java, FILE_NAME).build()

        fun inMemory(context: Context): WearBridgeDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, WearBridgeDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }
}
