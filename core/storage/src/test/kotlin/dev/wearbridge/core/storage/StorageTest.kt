package dev.wearbridge.core.storage

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class StorageTest {
    private val db = WearBridgeDatabase.inMemory(ApplicationProvider.getApplicationContext())
    private val a = "AA:BB:CC:00:00:01"
    private val b = "AA:BB:CC:00:00:02"

    @After
    fun close() = db.close()

    @Test
    fun dailyStepsKeepTheHighestValuePerDay() = runTest {
        db.health().recordDailySteps(a, 20_000, 500, 1)
        db.health().recordDailySteps(a, 20_000, 300, 2)
        db.health().recordDailySteps(a, 20_000, 800, 3)
        db.health().recordDailySteps(b, 20_000, 100, 4)
        assertEquals(800, db.health().dailySteps(a, 20_000)?.steps)
        // Two devices on one day: the highest count, not the sum.
        assertEquals(listOf(DayTotal(20_000, 800)), db.health().observeDailyStepTotals(0, "").first())
        // Simulated rows count only on days without real data.
        val demo = "02:00:57:42:00:01"
        db.health().recordDailySteps(demo, 20_000, 5_000, 5)
        db.health().recordDailySteps(demo, 20_001, 4_000, 6)
        assertEquals(listOf(DayTotal(20_000, 800), DayTotal(20_001, 4_000)), db.health().observeDailyStepTotals(0, demo).first())
    }

    @Test
    fun forgettingADeviceRemovesItsData() = runTest {
        db.devices().upsert(DeviceEntity(a, "m", "A", 1))
        db.devices().upsert(DeviceEntity(b, "m", "B", 2))
        db.health().insertHeartRate(listOf(HeartRateEntity(a, 10, 60), HeartRateEntity(b, 10, 70)))
        db.forgetDevice(a)
        assertNull(db.devices().get(a))
        assertEquals(1, db.health().heartRateCount())
        assertEquals(70, db.health().observeLatestHeartRate("").first()?.bpm)
    }

    @Test
    fun demoRowsAreHiddenWhereRealDataExists() = runTest {
        val demo = "02:00:57:42:00:01"
        db.health().insertHeartRate(listOf(HeartRateEntity(demo, 100, 90), HeartRateEntity(demo, 300, 95)))
        db.health().insertSleep(listOf(SleepSpanEntity(demo, 1000, 2000, "DEEP")))
        // Only demo data: it is shown.
        assertEquals(95, db.health().observeLatestHeartRate(demo).first()?.bpm)
        assertEquals(2, db.health().observeHeartRateSince(0, demo).first().size)
        assertEquals(1, db.health().observeSleepSince(0, demo).first().size)
        // Real data in the period: demo rows disappear, even newer ones.
        db.health().insertHeartRate(listOf(HeartRateEntity(a, 200, 60)))
        db.health().insertSleep(listOf(SleepSpanEntity(a, 1500, 2500, "LIGHT")))
        assertEquals(60, db.health().observeLatestHeartRate(demo).first()?.bpm)
        assertEquals(listOf(60), db.health().observeHeartRateSince(0, demo).first().map { it.bpm })
        assertEquals(listOf(a), db.health().observeSleepSince(0, demo).first().map { it.address })
        // A period without real data still shows the demo rows.
        assertEquals(listOf(95), db.health().observeHeartRateSince(250, demo).first().map { it.bpm })
    }

    @Test
    fun exportThenImportRestoresEverything() = runTest {
        db.devices().upsert(DeviceEntity(a, "xiaomi_smart_band_9", "Band", 1, lastSyncAtEpochMs = 5, lastBatteryPercent = 80))
        db.health().insertHeartRate((0 until 2500).map { HeartRateEntity(a, it.toLong(), 60 + it % 40) })
        db.health().recordDailySteps(a, 20_000, 1234, 9)
        db.health().insertActivity(listOf(ActivitySampleEntity(a, 100, 10, null, 3, null)))
        db.health().insertSleep(listOf(SleepSpanEntity(a, 1000, 2000, "DEEP")))
        db.notificationApps().upsert(NotificationAppEntity("org.example.chat", true))

        val out = ByteArrayOutputStream()
        val exported = DataExporter(db).export(out, nowEpochMs = 42)
        assertEquals(ExportSummary(1, 2500, 1, 1, 1), exported)
        val json = out.toString(Charsets.UTF_8.name())
        assertTrue(json.contains("wearbridge-export"))
        assertFalse(json.contains("authkey", ignoreCase = true))

        val restoredDb = WearBridgeDatabase.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val imported = DataExporter(restoredDb).import(ByteArrayInputStream(out.toByteArray()))
            assertEquals(exported, imported)
            assertEquals(db.devices().all(), restoredDb.devices().all())
            assertEquals(2500, restoredDb.health().heartRateCount())
            assertEquals(1234, restoredDb.health().dailySteps(a, 20_000)?.steps)
            assertEquals(db.health().allSleep(), restoredDb.health().allSleep())
            assertEquals(true, restoredDb.notificationApps().isEnabled("org.example.chat"))
        } finally {
            restoredDb.close()
        }
    }

    @Test
    fun pruneAppliesRetention() = runTest {
        db.health().insertHeartRate(listOf(HeartRateEntity(a, 10, 60), HeartRateEntity(a, 1_000_000, 61)))
        db.health().recordDailySteps(a, 0, 10, 1)
        db.health().recordDailySteps(a, 20, 10, 1)
        val removed = db.prune(beforeEpochSec = 500_000)
        assertEquals(2, removed)
        assertEquals(1, db.health().heartRateCount())
        assertEquals(1, db.health().dailyStepsCount())
    }
}
