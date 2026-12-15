package dev.wearbridge.core.storage

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Local-only database. Holds device metadata and health data; never secrets.
 *
 * Migration policy: every schema change bumps [version] and adds an explicit Migration (schemas are
 * exported to core/storage/schemas and CI fails when they differ from the committed files).
 * Destructive fallback is deliberately NOT enabled: losing a user's health history silently is
 * unacceptable.
 *
 * Versions: 1, the first exported schema (2026-12-14). 2 adds `measurements` (SpO2 and stress,
 * [MIGRATION_1_2]).
 */
@Database(
    entities = [
        DeviceEntity::class,
        HeartRateEntity::class,
        DailyStepsEntity::class,
        ActivitySampleEntity::class,
        SleepSpanEntity::class,
        NotificationAppEntity::class,
        MeasurementEntity::class,
    ],
    version = 2,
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
        health().deleteMeasurements(address)
        devices().delete(address)
    }

    /** Applies the retention policy: drops samples older than [beforeEpochSec]. */
    suspend fun prune(beforeEpochSec: Long): Int = withTransaction {
        health().pruneHeartRate(beforeEpochSec) +
            health().pruneActivity(beforeEpochSec) +
            health().pruneSleep(beforeEpochSec) +
            health().pruneMeasurements(beforeEpochSec) +
            health().pruneDailySteps(beforeEpochSec / 86_400)
    }

    companion object {
        const val FILE_NAME = "wearbridge.db"

        /**
         * Version 2: the `measurements` table. The SQL is what Room generates for [MeasurementEntity];
         * Room checks the migrated table against the entity when the database opens, and
         * `MigrationTest` migrates a version 1 database built from the committed 1.json.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `measurements` (`address` TEXT NOT NULL, `kind` TEXT NOT NULL, " +
                        "`timestampEpochSec` INTEGER NOT NULL, `value` INTEGER NOT NULL, `automatic` INTEGER, " +
                        "PRIMARY KEY(`address`, `kind`, `timestampEpochSec`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_measurements_kind_timestampEpochSec` ON `measurements` (`kind`, `timestampEpochSec`)",
                )
            }
        }

        val MIGRATIONS = arrayOf(MIGRATION_1_2)

        fun open(context: Context): WearBridgeDatabase =
            Room.databaseBuilder(context.applicationContext, WearBridgeDatabase::class.java, FILE_NAME)
                .addMigrations(*MIGRATIONS)
                .build()

        fun inMemory(context: Context): WearBridgeDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, WearBridgeDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }
}
