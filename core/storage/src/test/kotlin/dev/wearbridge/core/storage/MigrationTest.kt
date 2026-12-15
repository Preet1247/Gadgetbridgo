package dev.wearbridge.core.storage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Database upgrades, from a version 1 database built from the committed schema
 * (core/storage/schemas/.../1.json) exactly as an installed version 1 would have created it.
 * Room checks every migrated table against the entities when it opens the database and throws if
 * any differs, so opening is the test.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "migration-test.db"

    @After
    fun cleanup() {
        context.deleteDatabase(name)
    }

    private fun schema(version: Int): JSONObject {
        val relative = "schemas/dev.wearbridge.core.storage.WearBridgeDatabase/$version.json"
        // Unit tests run in the module directory; fall back to the repository root.
        val file = listOf(File(relative), File("core/storage/$relative")).first { it.isFile }
        return JSONObject(file.readText()).getJSONObject("database")
    }

    private fun createVersion1(rows: SQLiteDatabase.() -> Unit) {
        val database = schema(1)
        val file = context.getDatabasePath(name).also { it.parentFile?.mkdirs(); it.delete() }
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            val entities = database.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = entity.optJSONArray("indices") ?: continue
                for (j in 0 until indices.length()) {
                    db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = database.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.rows()
            db.version = 1
        } finally {
            db.close()
        }
    }

    @Test
    fun version1MigratesTo2AndKeepsItsData() = runTest {
        assertEquals(1, schema(1).getInt("version"))
        createVersion1 {
            execSQL("INSERT INTO devices (address, modelId, alias, addedAtEpochMs, autoConnect) VALUES ('AA:BB', 'zeppos_amazfit_gtr_4', 'GTR', 1, 1)")
            execSQL("INSERT INTO heart_rate (address, timestampEpochSec, bpm) VALUES ('AA:BB', 100, 61)")
            execSQL("INSERT INTO sleep_spans (address, startEpochSec, endEpochSec, stage) VALUES ('AA:BB', 1000, 2000, 'DEEP')")
        }
        val db = Room.databaseBuilder(context, WearBridgeDatabase::class.java, name)
            .addMigrations(*WearBridgeDatabase.MIGRATIONS)
            .build()
        try {
            assertEquals("GTR", db.devices().get("AA:BB")?.alias)
            assertEquals(1, db.health().heartRateCount())
            assertEquals(1, db.health().sleepCount())
            // The new table works, and forgetting the device clears it too.
            db.health().insertMeasurements(listOf(MeasurementEntity("AA:BB", "SPO2", 100, 97, null)))
            assertEquals(1, db.health().measurementCount())
            db.forgetDevice("AA:BB")
            assertEquals(0, db.health().measurementCount())
        } finally {
            db.close()
        }
    }

    @Test
    fun withoutTheMigrationAVersion1DatabaseDoesNotOpen() = runTest {
        // Shows the database built above really is version 1, and that nothing falls back to deleting it.
        createVersion1 { execSQL("INSERT INTO heart_rate (address, timestampEpochSec, bpm) VALUES ('AA:BB', 100, 61)") }
        val db = Room.databaseBuilder(context, WearBridgeDatabase::class.java, name).build()
        try {
            assertFailsWith<IllegalStateException> { db.health().heartRateCount() }
        } finally {
            db.close()
        }
    }
}
