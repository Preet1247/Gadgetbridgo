package dev.wearbridge.device.xiaomi

import dev.wearbridge.core.model.ActivityData
import dev.wearbridge.core.model.ActivitySample
import dev.wearbridge.core.model.ActivitySyncFeature
import dev.wearbridge.core.model.ActivitySyncProgress
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.ConnectionState
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.HealthMeasurement
import dev.wearbridge.core.model.MeasurementKind
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.SecretProvider
import dev.wearbridge.core.model.Sensitivity
import dev.wearbridge.core.model.SleepStage
import dev.wearbridge.core.model.SleepStageSpan
import dev.wearbridge.core.model.feature
import dev.wearbridge.core.protocol.bytes.hexToBytes
import dev.wearbridge.core.protocol.bytes.toHex
import dev.wearbridge.core.protocol.driver.DriverDependencies
import dev.wearbridge.testing.simulator.ActivityFault
import dev.wearbridge.testing.simulator.SimulatedActivityFiles
import dev.wearbridge.testing.simulator.SimulatedFileBytes
import dev.wearbridge.testing.simulator.SimulatedLinkFactory
import dev.wearbridge.testing.simulator.SimulatedXiaomiWatch
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.time.ZoneId
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Activity history sync against the simulated watch, over SPP v1 and v2. */
class XiaomiActivitySyncTest {
    private val address = "AA:BB:CC:00:00:01"
    private val key = "00112233445566778899aabbccddeeff".hexToBytes()
    private val band9 = XiaomiModels.all.first { it.id == "xiaomi_smart_band_9" }
    private val logged = mutableListOf<ProtocolEvent>()

    private val bed = 1_749_938_400L
    private val wake = bed + 27_000
    private val dayStart = bed + 32_400

    private val minutes = 90
    private val steps = List(minutes) { (it % 7) * 10 }
    private val heartRates = List(minutes) { if (it % 5 == 0) 0 else 60 + it % 30 }

    /** SpO2 every 10 minutes (0 = none), stress every 15 minutes (255 = none). */
    private val spo2 = List(minutes) { if (it % 10 == 0) 93 + it % 7 else 0 }
    private val stress = List(minutes) { if (it % 15 == 0) 20 + it else 255 }

    /** 90 records of 8 bytes, 737 bytes in all: 12 parts of up to 64 bytes, so faults can hit mid-file. */
    private val daily = SimulatedActivityFiles.dailyDetails(dayStart, version = 3, steps = steps, heartRates = heartRates, spo2 = spo2, stress = stress)

    private val expectedMeasurements = (0 until minutes).flatMap { i ->
        listOfNotNull(
            spo2[i].takeIf { it != 0 }?.let { HealthMeasurement(MeasurementKind.SPO2, dayStart + 60L * i, it) },
            stress[i].takeIf { it != 255 }?.let { HealthMeasurement(MeasurementKind.STRESS, dayStart + 60L * i, it) },
        )
    }
    private val sleep = SimulatedActivityFiles.sleepStages(
        bed, wake, totalMinutes = 420, deep = 60, light = 300, rem = 60, awake = 30,
        stages = listOf(bed to 3, bed + 3600 to 2, bed + 7200 to 4, bed + 10_800 to 3),
    )

    private val expectedSamples = List(minutes) { i ->
        ActivitySample(dayStart + 60L * i, steps[i], heartRates[i].takeIf { it != 0 })
    }
    private val expectedSpans = listOf(
        SleepStageSpan(SleepStage.LIGHT, bed, bed + 3600),
        SleepStageSpan(SleepStage.DEEP, bed + 3600, bed + 7200),
        SleepStageSpan(SleepStage.REM, bed + 7200, bed + 10_800),
        SleepStageSpan(SleepStage.LIGHT, bed + 10_800, wake),
    )

    private fun TestScope.newDevice(watch: SimulatedXiaomiWatch): XiaomiDevice {
        val deps = DriverDependencies(
            links = SimulatedLinkFactory(mapOf(address to watch)),
            secrets = SecretProvider { _, _ -> key.copyOf() },
            log = { logged += it },
            clock = { 1_750_000_000_000L + testScheduler.currentTime },
            zone = { ZoneId.of("Europe/Berlin") },
        )
        return XiaomiDevice(address, band9, deps, { PhoneIdentity(35, "Pixel Test", "DE") }, { true },
            StandardTestDispatcher(testScheduler), random = java.security.SecureRandom())
    }

    private fun watch(version: Int) = SimulatedXiaomiWatch(address, key, sppVersion = version, random = Random(5))

    private fun SimulatedXiaomiWatch.activityCommands() = receivedCommands.filter { it.first == 8 }.map { "${it.first},${it.second}" }

    @Test
    fun `syncs daily details and sleep stages over spp v1 and v2`() = runTest {
        for ((version, encryptedV1) in listOf(1 to true, 1 to false, 2 to true)) {
            val tag = "v$version encryptedV1=$encryptedV1"
            logged.clear()
            val w = watch(version).apply { encryptActivityV1 = encryptedV1 }
            w.activityFiles += daily.stored(inToday = true, inPast = true) // listed twice: fetched once
            w.activityFiles += sleep.stored(inToday = false, inPast = true)
            w.extraTodayIds = ByteArray(7) // timestamp 0 and version 0: skipped
            val d = newDevice(w)
            d.connect()

            val progress = mutableListOf<ActivitySyncProgress>()
            val delivered = mutableListOf<ActivityData>()
            val result = assertNotNull(d.feature<ActivitySyncFeature>(), tag).syncActivity({ progress += it }, { delivered += it })

            assertEquals(2, result.filesListed, tag)
            assertEquals(2, result.filesImported, tag)
            assertEquals(0, result.filesUnsupported + result.filesFailed, tag)
            assertEquals(expectedSamples.filter { it.steps != null || it.heartRateBpm != null }, result.data.samples, tag)
            assertEquals(expectedMeasurements, result.data.measurements, tag)
            val night = result.data.sleep.single()
            assertEquals(bed, night.startEpochSec)
            assertEquals(wake, night.endEpochSec)
            assertEquals(expectedSpans, night.stages, tag)
            assertEquals(2, delivered.size, "one hand-off per file")
            assertEquals(result.data, delivered.reduce(ActivityData::plus))
            assertEquals(ActivitySyncProgress(0, 0), progress.first())
            assertEquals(ActivitySyncProgress(2, 2), progress.last())

            // Wire: (8,1) today with unknown1 = 0, (8,2) past, then fetch + ack per file in GB order
            // (the sleep file has the earlier timestamp).
            assertEquals(0, w.lastActivityTodayRequest?.int(1), tag)
            assertEquals(listOf("8,1", "8,2", "8,3", "8,5", "8,3", "8,5"), w.activityCommands(), tag)
            assertEquals(listOf(sleep.id.toHex(), daily.id.toHex()), w.requestedActivityIds, tag)
            assertEquals(w.requestedActivityIds, w.ackedActivityIds, tag)
            assertTrue(w.activityFiles.isEmpty(), tag)
            assertEquals(ConnectionState.Ready, d.connectionState.value, tag)

            // Health data never reaches the log: parts are logged by size, no timestamps in summaries.
            val parts = logged.filter { it.summary == "activity part" }
            assertEquals(13, parts.size, tag) // 12 daily parts + 1 sleep part
            assertTrue(parts.all { it.payload == null && it.sensitivity == Sensitivity.PERSONAL && it.sizeBytes != null }, tag)
            assertTrue(logged.none { e -> listOf(bed, wake, dayStart).any { e.summary.contains(it.toString()) } }, tag)
            d.disconnect()
        }
    }

    @Test
    fun `a file with a bad crc is not acknowledged and the others still sync`() = runTest {
        val w = watch(2)
        w.activityFiles += sleep.stored(fault = ActivityFault.CORRUPT_CRC)
        w.activityFiles += daily.stored()
        val d = newDevice(w)
        d.connect()
        val result = d.feature<ActivitySyncFeature>()!!.syncActivity()
        assertEquals(1, result.filesImported)
        assertEquals(1, result.filesFailed)
        assertEquals(expectedSamples.size, result.data.samples.size)
        assertEquals(listOf(sleep.id.toHex(), daily.id.toHex()), w.requestedActivityIds)
        assertEquals(listOf(daily.id.toHex()), w.ackedActivityIds)
        assertEquals(listOf(sleep.id.toHex()), w.activityFiles.map { it.id.toHex() }, "the corrupt file stays on the watch")
    }

    @Test
    fun `a watch that stops mid-file times out that file only`() = runTest {
        for (version in listOf(1, 2)) {
            val w = watch(version).apply { activityPartSize = 16 } // the 61-byte sleep file in 4 parts
            w.activityFiles += sleep.stored(fault = ActivityFault.STALL_MID_FILE)
            w.activityFiles += daily.stored()
            val d = newDevice(w)
            d.connect()
            val before = testScheduler.currentTime
            val result = d.feature<ActivitySyncFeature>()!!.syncActivity()
            assertTrue(testScheduler.currentTime - before >= 5_000, "the 5 s per-file timeout elapsed")
            assertEquals(1, result.filesFailed)
            assertEquals(1, result.filesImported)
            assertEquals(listOf(daily.id.toHex()), w.ackedActivityIds)
            assertEquals(ConnectionState.Ready, d.connectionState.value)
            d.disconnect()
        }
    }

    @Test
    fun `a link drop during sync fails cleanly and the device can reconnect and sync`() = runTest {
        val w = watch(2)
        w.activityFiles += daily.stored(fault = ActivityFault.DROP_LINK_MID_FILE)
        w.activityFiles += SimulatedActivityFiles.sleepStages(
            dayStart + 86_400, dayStart + 100_000, 200, 50, 100, 30, 20, listOf(dayStart + 86_400 to 3),
        ).stored()
        val d = newDevice(w)
        d.connect()
        val imported = mutableListOf<ActivityData>()
        val e = assertFailsWith<DeviceException> { d.feature<ActivitySyncFeature>()!!.syncActivity(onFile = { imported += it }) }
        assertIs<ConnectionError.LinkLost>(e.error)
        assertTrue(imported.isEmpty())
        assertTrue(w.ackedActivityIds.isEmpty())
        testScheduler.advanceUntilIdle()
        val state = d.connectionState.value
        assertIs<ConnectionState.Failed>(state)
        assertIs<ConnectionError.LinkLost>(state.error)

        // The state machine is consistent: reconnect and sync again (this time without the fault).
        w.activityFiles[0] = daily.stored()
        d.connect()
        assertEquals(ConnectionState.Ready, d.connectionState.value)
        val result = d.feature<ActivitySyncFeature>()!!.syncActivity()
        assertEquals(2, result.filesImported)
        assertEquals(2, w.ackedActivityIds.size)
        d.disconnect()
    }

    @Test
    fun `files without a parser are acknowledged as GB does`() = runTest {
        val w = watch(1)
        val workout = SimulatedActivityFiles.workoutSummary(dayStart + 3600)
        w.activityFiles += workout.stored()
        w.activityFiles += daily.stored()
        val d = newDevice(w)
        d.connect()
        val result = d.feature<ActivitySyncFeature>()!!.syncActivity()
        assertEquals(1, result.filesUnsupported)
        assertEquals(1, result.filesImported)
        assertEquals(listOf(daily.id.toHex(), workout.id.toHex()), w.ackedActivityIds)
    }

    @Test
    fun `syncs a sleep details file with heart-rate and SpO2 blocks over both protocol versions`() = runTest {
        for (version in 1..2) {
            val w = watch(version)
            val details = SimulatedActivityFiles.sleepDetails(
                bedTimeEpochSec = bed, wakeupEpochSec = wake, version = 2,
                packets = listOf(
                    SimulatedActivityFiles.sleepSummaryPacket(bed, sleep = 160, wake = 10, light = 80, rem = 30, deep = 60),
                    SimulatedActivityFiles.sleepStagePacket(bed, listOf(1 to 60, 2 to 60, 3 to 60)),
                ),
                hrSamples = 10, spo2Samples = 4, between = byteArrayOf(1, 2, 3),
            )
            w.activityFiles += details.stored(inToday = false, inPast = true)
            val d = newDevice(w)
            d.connect()
            val delivered = mutableListOf<ActivityData>()
            val result = d.feature<ActivitySyncFeature>()!!.syncActivity(onFile = { delivered += it })
            assertEquals(1, result.filesImported, "v$version")
            val night = delivered.single().sleep.single()
            assertEquals(bed, night.startEpochSec)
            assertEquals(wake, night.endEpochSec)
            assertEquals(expectedSpans.take(3), night.stages.take(3), "v$version")
            assertEquals(listOf(details.id.toHex()), w.ackedActivityIds)
            assertTrue(logged.none { e -> e.summary.contains(bed.toString()) || e.summary.contains(wake.toString()) })
            d.disconnect()
        }
    }

    @Test
    fun `with keepUnimportedFiles, unreadable files stay on the watch and are listed again`() = runTest {
        val w = watch(1)
        val workout = SimulatedActivityFiles.workoutSummary(dayStart + 3600)
        // An intact container (good CRC) whose daily-details body is too short to parse.
        val brokenDailyId = SimulatedActivityFiles.fileId(dayStart + 7200, 4, version = 2, type = 0, subtype = 0, detail = 0)
        val brokenDaily = SimulatedFileBytes(brokenDailyId, SimulatedActivityFiles.container(brokenDailyId, ByteArray(3)))
        w.activityFiles += workout.stored()
        w.activityFiles += daily.stored()
        w.activityFiles += brokenDaily.stored()
        val d = newDevice(w)
        d.connect()
        val f = d.feature<ActivitySyncFeature>()!!
        val stored = mutableListOf<String>()

        val first = f.syncActivity(onFile = { stored += it.toString() }, keepUnimportedFiles = true)
        assertEquals(1, first.filesImported)
        assertEquals(2, first.filesKept)
        assertEquals(1, stored.size, "only the imported file reaches the caller")
        assertEquals(listOf(daily.id.toHex()), w.ackedActivityIds)

        val second = f.syncActivity(keepUnimportedFiles = true)
        assertEquals(2, second.filesListed, "kept files are offered again at the next sync")
        assertEquals(0, second.filesImported)
        assertEquals(2, second.filesKept)
        assertEquals(listOf(daily.id.toHex()), w.ackedActivityIds)

        val third = f.syncActivity()
        assertEquals(0, third.filesKept)
        assertEquals(setOf(daily.id.toHex(), workout.id.toHex(), brokenDailyId.toHex()), w.ackedActivityIds.toSet())
    }

    @Test
    fun `a file the caller fails to store is not acknowledged`() = runTest {
        val w = watch(2)
        w.activityFiles += daily.stored()
        val d = newDevice(w)
        d.connect()
        val e = assertFailsWith<IllegalStateException> {
            d.feature<ActivitySyncFeature>()!!.syncActivity(onFile = { error("disk full") })
        }
        assertEquals("disk full", e.message)
        assertTrue(w.ackedActivityIds.isEmpty())
        assertEquals(ConnectionState.Ready, d.connectionState.value)
    }

    @Test
    fun `concurrent syncs run one after the other`() = runTest {
        val w = watch(2)
        w.activityFiles += daily.stored()
        val d = newDevice(w)
        d.connect()
        val f = d.feature<ActivitySyncFeature>()!!
        val first = async { f.syncActivity() }
        val second = async { f.syncActivity() }
        assertEquals(1, first.await().filesImported)
        assertEquals(0, second.await().filesListed)
        assertEquals(listOf("8,1", "8,2", "8,3", "8,5", "8,1", "8,2"), w.activityCommands())
    }

    @Test
    fun `sync needs a ready device`() = runTest {
        val d = newDevice(watch(2))
        val e = assertFailsWith<DeviceException> { d.feature<ActivitySyncFeature>()!!.syncActivity() }
        assertIs<ConnectionError.GattError>(e.error)
    }
}
