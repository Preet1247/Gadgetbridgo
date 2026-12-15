package dev.wearbridge.device.zeppos

import dev.wearbridge.core.model.ActivityData
import dev.wearbridge.core.model.ActivitySyncFeature
import dev.wearbridge.core.model.ActivitySyncProgress
import dev.wearbridge.core.model.Capability
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.core.model.HealthMeasurement
import dev.wearbridge.core.model.MeasurementKind
import dev.wearbridge.core.model.Direction
import dev.wearbridge.core.model.InMemoryDeviceStateStore
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.SecretProvider
import dev.wearbridge.core.model.Sensitivity
import dev.wearbridge.core.model.SleepSession
import dev.wearbridge.core.protocol.driver.DriverDependencies
import dev.wearbridge.device.zeppos.activity.ZeppOsActivityFetcher
import dev.wearbridge.device.zeppos.activity.ZeppOsFetch
import dev.wearbridge.device.zeppos.activity.ZeppOsHistoryType
import dev.wearbridge.testing.simulator.SimulatedLinkFactory
import dev.wearbridge.testing.simulator.SimulatedZeppOsWatch
import dev.wearbridge.testing.simulator.SimulatedZeppOsWatch.Companion.minuteRecord
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.security.SecureRandom
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ADDRESS = "AA:BB:CC:00:00:E2"
private val KEY = "00112233445566778899aabbccddeeff".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
private const val NOW = 1_750_000_000L

/** Raw kind of a sleeping minute (GB: HuamiExtendedSampleProvider.java:37), written out rather than taken from the driver. */
private const val SLEEP_KIND = 120
private val GTR4: DeviceModel get() = ZeppOsModels.ALL.first { it.id == "zeppos_amazfit_gtr_4" }

private fun minuteFloor(t: Long) = t - Math.floorMod(t, 60L)

private fun walking(n: Int, steps: Int = 10, heartRate: Int = 80) = List(n) { minuteRecord(kind = 1, steps = steps, heartRate = heartRate) }

private class SyncRig(
    val watch: SimulatedZeppOsWatch,
    val device: ZeppOsDevice,
    val state: InMemoryDeviceStateStore,
    val logged: MutableList<ProtocolEvent>,
) {
    val sync: ActivitySyncFeature get() = assertNotNull(device.feature(ActivitySyncFeature::class))

    suspend fun cursor(): Long? = state.getLong(ADDRESS, ZeppOsActivityFetcher.CURSOR_KEY)

    fun summaries(): List<String> = synchronized(logged) { logged.map { it.summary } }
}

private suspend fun TestScope.syncRig(configure: SimulatedZeppOsWatch.() -> Unit = {}): SyncRig {
    val watch = SimulatedZeppOsWatch(ADDRESS, KEY).apply(configure)
    val logged = mutableListOf<ProtocolEvent>()
    val state = InMemoryDeviceStateStore()
    val deps = DriverDependencies(
        links = SimulatedLinkFactory(gatts = mapOf(ADDRESS to watch)),
        secrets = SecretProvider { _, name -> if (name == ZeppOsDevice.AUTH_KEY_SECRET) KEY.copyOf() else null },
        log = { synchronized(logged) { logged += it } },
        clock = { NOW * 1000 + testScheduler.currentTime },
        zone = { ZoneId.of("Europe/Berlin") },
        state = state,
    )
    val device = ZeppOsDevice(ADDRESS, GTR4, deps, StandardTestDispatcher(testScheduler), random = SecureRandom())
    device.connect()
    runCurrent()
    return SyncRig(watch, device, state, logged)
}

private fun TestScope.nowSec() = NOW + testScheduler.currentTime / 1000

class ZeppOsActivitySyncTest {
    @Test
    fun `the first sync fetches 100 days in rounds and acknowledges each one`() = runTest {
        val start = minuteFloor(NOW - 3000 * 60 - 3600)
        val r = syncRig {
            activityStartEpochSec = start
            activityRecords += walking(3000)
            maxMinutesPerRound = 1440
        }
        assertTrue(Capability.ACTIVITY_SYNC in r.device.capabilities.value)
        assertTrue(Capability.SLEEP in r.device.capabilities.value)
        val since = minuteFloor(nowSec() - 100 * 86_400L)
        val files = mutableListOf<ActivityData>()
        val progress = mutableListOf<ActivitySyncProgress>()

        val result = r.sync.syncActivity(onProgress = { progress += it }, onFile = { files += it })

        // Rounds of 1440, 1440 and 120 minutes, then an empty answer, as GB's repeating fetch does.
        assertEquals(listOf(since, start + 1440 * 60, start + 2880 * 60, start + 3000 * 60), r.watch.fetchStarts)
        assertEquals(listOf(ZeppOsFetch.ACK_DROP, ZeppOsFetch.ACK_DROP, ZeppOsFetch.ACK_DROP, ZeppOsFetch.ACK_KEEP), r.watch.fetchAcks)
        assertEquals(listOf(1440, 1440, 120), files.map { it.samples.size })
        assertEquals(3, result.filesListed)
        assertEquals(3, result.filesImported)
        assertEquals(0, result.filesUnsupported)
        assertEquals(0, result.filesFailed)
        assertEquals(0, result.filesKept)
        assertEquals(3000, result.data.samples.size)
        assertEquals(start, result.data.samples.first().timestampEpochSec)
        assertEquals(start + 2999 * 60, result.data.samples.last().timestampEpochSec)
        assertTrue(result.data.samples.all { it.steps == 10 && it.heartRateBpm == 80 })
        assertEquals(start + 3000 * 60, r.cursor())
        assertEquals(start + 2999 * 60, r.watch.droppedThrough)
        // Six rounds at most for each of the four kinds.
        assertEquals(ActivitySyncProgress(0, 24), progress.first())
        assertEquals(ActivitySyncProgress(24, 24), progress.last())
        assertEquals(emptyList(), r.watch.violations)
        // GB turns both notifications off when the fetch ends.
        assertFalse(r.watch.isNotifying(ZeppOsGatt.FETCH_CONTROL))
        assertFalse(r.watch.isNotifying(ZeppOsGatt.ACTIVITY_DATA))
        r.device.dispose()
    }

    @Test
    fun `the next sync starts after the minutes already stored`() = runTest {
        val start = minuteFloor(NOW - 200 * 60)
        val r = syncRig {
            activityStartEpochSec = start
            activityRecords += walking(100)
        }
        r.sync.syncActivity()
        assertEquals(start + 100 * 60, r.cursor())
        r.watch.resetFetchLog()
        r.watch.activityRecords += walking(30, steps = 7)

        val result = r.sync.syncActivity()

        assertEquals(listOf(start + 100 * 60, start + 130 * 60), r.watch.fetchStarts)
        assertEquals(listOf(ZeppOsFetch.ACK_DROP, ZeppOsFetch.ACK_KEEP), r.watch.fetchAcks)
        assertEquals(30, result.data.samples.size)
        assertTrue(result.data.samples.all { it.steps == 7 })
        assertEquals(start + 130 * 60, r.cursor())
        assertEquals(emptyList(), r.watch.violations)
        r.device.dispose()
    }

    @Test
    fun `a sync makes at most six rounds and the next one carries on`() = runTest {
        val start = minuteFloor(NOW - 200 * 60)
        val r = syncRig {
            activityStartEpochSec = start
            activityRecords += walking(100)
            maxMinutesPerRound = 10
        }
        val result = r.sync.syncActivity()
        assertEquals(6, r.watch.fetchStarts.size)
        assertEquals(List(6) { ZeppOsFetch.ACK_DROP }, r.watch.fetchAcks)
        assertEquals(6, result.filesImported)
        assertEquals(60, result.data.samples.size)
        assertEquals(start + 60 * 60, r.cursor())

        r.watch.resetFetchLog()
        r.sync.syncActivity()
        // The remaining 40 minutes come in four rounds, then the watch has nothing more.
        assertEquals(listOf(60, 70, 80, 90, 100).map { start + it * 60L }, r.watch.fetchStarts)
        assertEquals(start + 100 * 60, r.cursor())
        assertEquals(emptyList(), r.watch.violations)
        r.device.dispose()
    }

    @Test
    fun `a round that reaches the present is the last one`() = runTest {
        val start = minuteFloor(NOW) - 5 * 60
        val r = syncRig {
            activityStartEpochSec = start
            activityRecords += walking(10)
        }
        val result = r.sync.syncActivity()
        assertEquals(1, r.watch.fetchStarts.size)
        assertEquals(listOf(ZeppOsFetch.ACK_DROP), r.watch.fetchAcks)
        assertEquals(1, result.filesImported)
        r.device.dispose()
    }

    @Test
    fun `sleeping minutes become sessions and heart rate is kept only where it is a reading`() = runTest {
        val start = minuteFloor(NOW - 100 * 60)
        val records = listOf(minuteRecord(kind = 1, steps = 12, heartRate = 72)) +
            List(3) { minuteRecord(kind = SLEEP_KIND, sleep = 1, deep = 200, rem = 3) } +
            listOf(minuteRecord(kind = 1, heartRate = 5)) +
            List(2) { minuteRecord(kind = SLEEP_KIND, heartRate = 60) }
        val r = syncRig {
            activityStartEpochSec = start
            activityRecords += records
        }
        val result = r.sync.syncActivity()
        assertEquals(
            listOf(SleepSession(start + 60, start + 240, emptyList()), SleepSession(start + 300, start + 420, emptyList())),
            result.data.sleep,
        )
        assertEquals(listOf(72, null, null, null, null, 60, 60), result.data.samples.map { it.heartRateBpm })
        assertEquals(listOf(12, 0, 0, 0, 0, 0, 0), result.data.samples.map { it.steps })
        r.device.dispose()
    }

    @Test
    fun `when storing fails the round stays on the watch and the cursor does not move`() = runTest {
        val start = minuteFloor(NOW - 200 * 60)
        val r = syncRig {
            activityStartEpochSec = start
            activityRecords += walking(100)
        }
        val error = assertFailsWith<IllegalStateException> {
            r.sync.syncActivity(onFile = { throw IllegalStateException("disk full") })
        }
        assertEquals("disk full", error.message)
        assertEquals(listOf(ZeppOsFetch.ACK_KEEP), r.watch.fetchAcks)
        assertNull(r.watch.droppedThrough)
        assertNull(r.cursor())
        assertFalse(r.watch.isNotifying(ZeppOsGatt.ACTIVITY_DATA))

        val result = r.sync.syncActivity()
        assertEquals(r.watch.fetchStarts[0], r.watch.fetchStarts[1])
        assertEquals(100, result.data.samples.size)
        assertEquals(emptyList(), r.watch.violations)
        r.device.dispose()
    }

    @Test
    fun `a refused start or end fails the round without an acknowledgement`() = runTest {
        for (configure in listOf<SimulatedZeppOsWatch.() -> Unit>({ fetchStartStatus = 2 }, { fetchEndStatus = 4 })) {
            val r = syncRig {
                activityStartEpochSec = minuteFloor(NOW - 200 * 60)
                activityRecords += walking(100)
                configure()
            }
            val result = r.sync.syncActivity()
            assertEquals(1, result.filesFailed)
            assertEquals(0, result.filesKept)
            assertEquals(0, result.filesImported)
            // Counted as a round, so the summary cannot read "nothing new on the wearable".
            assertEquals(1, result.filesListed)
            assertEquals(emptyList(), r.watch.fetchAcks)
            assertNull(r.cursor())
            assertTrue(r.logged.any { it.isError })
            r.device.dispose()
        }
    }

    @Test
    fun `a watch that stops answering fails the sync with a timeout`() = runTest {
        for (configure in listOf<SimulatedZeppOsWatch.() -> Unit>({ answerFetchStart = false }, { silentAfterFetchData = true })) {
            val r = syncRig {
                activityStartEpochSec = minuteFloor(NOW - 200 * 60)
                activityRecords += walking(100)
                configure()
            }
            val e = assertFailsWith<DeviceException> { r.sync.syncActivity() }
            assertIs<ConnectionError.Timeout>(e.error)
            assertEquals(emptyList(), r.watch.fetchAcks)
            assertNull(r.cursor())
            assertFalse(r.watch.isNotifying(ZeppOsGatt.ACTIVITY_DATA))
            assertFalse(r.watch.isNotifying(ZeppOsGatt.FETCH_CONTROL))
            r.device.dispose()
        }
    }

    @Test
    fun `rounds that cannot be read are kept on the watch`() = runTest {
        // At ATT MTU 244 a packet holds 240 bytes, 30 whole minutes: a round that dropped the packets
        // after a bad counter would still parse, so only the counter check can refuse it.
        // Or: three bytes too many, which only the size check can refuse.
        for (configure in listOf<SimulatedZeppOsWatch.() -> Unit>({ linkMtu = 244; badCounterAtPacket = 1 }, { extraFetchBytes = 3 })) {
            val r = syncRig {
                activityStartEpochSec = minuteFloor(NOW - 200 * 60)
                activityRecords += walking(100)
                configure()
            }
            var files = 0
            val result = r.sync.syncActivity(onFile = { files++ })
            assertEquals(0, files)
            assertEquals(1, result.filesFailed)
            assertEquals(1, result.filesKept)
            assertEquals(0, result.filesUnsupported)
            assertEquals(0, result.filesImported)
            assertEquals(listOf(ZeppOsFetch.ACK_KEEP), r.watch.fetchAcks)
            assertNull(r.cursor())
            assertEquals(emptyList(), r.watch.violations)
            r.device.dispose()
        }
    }

    @Test
    fun `data announced but not sent is kept and counted as failed`() = runTest {
        val r = syncRig {
            activityStartEpochSec = minuteFloor(NOW - 200 * 60)
            activityRecords += walking(100)
            announceWithoutData = true
        }
        val result = r.sync.syncActivity()
        assertEquals(1, result.filesFailed)
        assertEquals(1, result.filesKept)
        assertEquals(0, result.filesImported)
        assertEquals(listOf(ZeppOsFetch.ACK_KEEP), r.watch.fetchAcks)
        assertNull(r.cursor())
        r.device.dispose()
    }

    @Test
    fun `the CRC is checked for the log only, as GB does not check it`() = runTest {
        val cases = listOf<Pair<SimulatedZeppOsWatch.() -> Unit, String?>>(
            Pair({}, "CRC-32 matches"),
            Pair({ wrongFetchCrc = true }, "CRC-32 does not match"),
            Pair({ sendFetchCrc = false }, null),
        )
        for ((configure, expected) in cases) {
            val r = syncRig {
                activityStartEpochSec = minuteFloor(NOW - 200 * 60)
                activityRecords += walking(100)
                configure()
            }
            val result = r.sync.syncActivity()
            assertEquals(1, result.filesImported)
            assertEquals(listOf(ZeppOsFetch.ACK_DROP, ZeppOsFetch.ACK_KEEP), r.watch.fetchAcks)
            val crcLines = r.summaries().filter { "CRC" in it }
            if (expected == null) assertEquals(emptyList(), crcLines) else assertTrue(crcLines.single().contains(expected), crcLines.toString())
            r.device.dispose()
        }
    }

    @Test
    fun `the 16-byte start answer of the Mi Band 7 is accepted`() = runTest {
        val r = syncRig {
            activityStartEpochSec = minuteFloor(NOW - 200 * 60)
            activityRecords += walking(100)
            startAnswerWithTrailingZero = true
        }
        assertEquals(100, r.sync.syncActivity().data.samples.size)
        r.device.dispose()
    }

    @Test
    fun `nothing on the watch is acknowledged with keep and imports nothing`() = runTest {
        val r = syncRig()
        val result = r.sync.syncActivity()
        assertEquals(0, result.filesListed)
        assertEquals(0, result.filesFailed)
        assertEquals(listOf(ZeppOsFetch.ACK_KEEP), r.watch.fetchAcks)
        assertNull(r.cursor())
        r.device.dispose()
    }

    @Test
    fun `fetch traffic is logged as personal and health values stay out of the log`() = runTest {
        val r = syncRig {
            activityStartEpochSec = minuteFloor(NOW - 200 * 60)
            activityRecords += walking(100, steps = 123, heartRate = 77)
            stressAutoStartEpochSec = minuteFloor(NOW - 200 * 60)
            stressAutoRecords += List(10) { 61 }
            stressManualRecords += (NOW - 5000) to 62
            spo2Records += (NOW - 4000) to (0x80 or 93)
        }
        val result = r.sync.syncActivity()
        assertEquals(12, result.data.measurements.size)
        val events = synchronized(r.logged) { r.logged.toList() }
        val labels = ZeppOsHistoryType.entries.map { it.label }
        val fetch = events.filter { it.channel == "fetch" || (it.channel == "gatt" && labels.any { l -> it.summary.startsWith(l) }) }
        assertTrue(fetch.any { it.direction == Direction.TX } && fetch.any { it.direction == Direction.RX })
        for (type in ZeppOsHistoryType.entries) assertTrue(fetch.any { it.summary == "${type.label} fetch start" }, type.label)
        assertTrue(fetch.all { it.sensitivity != Sensitivity.PUBLIC }, fetch.filter { it.sensitivity == Sensitivity.PUBLIC }.toString())
        // Data packets are logged by size only.
        assertTrue(events.filter { it.summary == "activity data" }.all { it.payload == null })
        assertTrue(events.none { e -> listOf("123", "77", "61", "62", "93").any { it in e.summary } }, events.map { it.summary }.toString())
        r.device.dispose()
    }

    @Test
    fun `two syncs at once run one after the other`() = runTest {
        val r = syncRig {
            activityStartEpochSec = minuteFloor(NOW - 200 * 60)
            activityRecords += walking(100)
        }
        val a = async { r.sync.syncActivity() }
        val b = async { r.sync.syncActivity() }
        assertEquals(100, a.await().data.samples.size + b.await().data.samples.size)
        assertEquals(emptyList(), r.watch.violations)
        r.device.dispose()
    }

    @Test
    fun `a sync needs a connected watch`() = runTest {
        val r = syncRig()
        val sync = r.sync
        r.device.disconnect()
        assertFailsWith<DeviceException> { sync.syncActivity() }
        r.device.dispose()
    }
}

/** SpO2 and stress history, fetched after activity in the same sync (ZeppOsHistoryType). */
class ZeppOsHealthHistorySyncTest {
    private val stressAuto = ZeppOsHistoryType.STRESS_AUTOMATIC
    private val stressManual = ZeppOsHistoryType.STRESS_MANUAL
    private val spo2 = ZeppOsHistoryType.SPO2

    private suspend fun SyncRig.cursorOf(type: ZeppOsHistoryType): Long? = state.getLong(ADDRESS, type.cursorKey)

    /** 100 activity minutes, 30 automatic stress minutes, 2 manual stress readings and 3 SpO2 readings, all in the last hours. */
    private suspend fun TestScope.fullRig(configure: SimulatedZeppOsWatch.() -> Unit = {}) = syncRig {
        val start = minuteFloor(NOW - 200 * 60)
        activityStartEpochSec = start
        activityRecords += walking(100)
        stressAutoStartEpochSec = start
        stressAutoRecords += List(30) { if (it % 3 == 0) 0xFF else 20 + it }
        stressManualRecords += listOf((start + 600) to 45, (start + 1800) to 70)
        spo2Records += listOf((start + 300) to (0x80 or 96), (start + 900) to 94, (start + 1500) to (0x80 or 98))
        configure()
    }

    @Test
    fun `stress and SpO2 follow activity, each with its own cursor`() = runTest {
        val r = fullRig()
        assertTrue(Capability.SPO2 in r.device.capabilities.value && Capability.STRESS in r.device.capabilities.value)
        val delivered = mutableListOf<ActivityData>()
        val result = r.sync.syncActivity(onFile = { delivered += it })
        val start = r.watch.activityStartEpochSec

        // GB's order: activity, automatic stress, manual stress, SpO2 (HuamiSupport.java:1691-1712).
        assertEquals(listOf(0x01, 0x13, 0x12, 0x25), r.watch.fetchLog.map { it.first }.distinct())
        assertEquals(4, result.filesListed)
        assertEquals(4, result.filesImported)
        assertEquals(0, result.filesFailed)

        val stress = result.data.measurements.filter { it.kind == MeasurementKind.STRESS }
        assertEquals(22, stress.size) // 20 automatic minutes with a reading + 2 manual readings
        assertEquals(20, stress.count { it.automatic == true })
        assertEquals(HealthMeasurement(MeasurementKind.STRESS, start + 60, 21, automatic = true), stress.first())
        assertEquals(listOf(45, 70), stress.filter { it.automatic == false }.map { it.value })
        assertEquals(
            listOf(
                HealthMeasurement(MeasurementKind.SPO2, start + 300, 96, automatic = true),
                HealthMeasurement(MeasurementKind.SPO2, start + 900, 94, automatic = false),
                HealthMeasurement(MeasurementKind.SPO2, start + 1500, 98, automatic = true),
            ),
            result.data.measurements.filter { it.kind == MeasurementKind.SPO2 },
        )
        assertEquals(result.data, delivered.reduce(ActivityData::plus))

        // Each cursor is the minute after the kind's last record; every round was acknowledged "drop".
        assertEquals(start + 100 * 60, r.cursor())
        assertEquals(start + 30 * 60, r.cursorOf(stressAuto))
        assertEquals(start + 1800 + 60, r.cursorOf(stressManual))
        assertEquals(start + 1500 + 60, r.cursorOf(spo2))
        for (t in ZeppOsHistoryType.entries) assertEquals(listOf(ZeppOsFetch.ACK_DROP, ZeppOsFetch.ACK_KEEP), r.watch.acksOf(t.code), t.label)
        assertEquals(start + 1500, r.watch.droppedThroughByType[spo2.code])
        assertEquals(emptyList(), r.watch.violations)

        // The next sync asks from each cursor and finds nothing new.
        r.watch.resetFetchLog()
        val again = r.sync.syncActivity()
        assertTrue(again.data.isEmpty)
        assertEquals(0, again.filesListed)
        assertEquals(start + 1800 + 60, r.watch.startsOf(stressManual.code).single())
        assertEquals(start + 1500 + 60, r.watch.startsOf(spo2.code).single())
        r.device.dispose()
    }

    @Test
    fun `a wrong CRC keeps stress and SpO2 on the watch but is only logged for activity`() = runTest {
        val r = fullRig {
            wrongFetchCrc = true
            faultTypes = setOf(0x01, 0x25)
        }
        val result = r.sync.syncActivity()
        // Activity: CRC not checked (as GB), imported. SpO2: checked (AFO:298-304), kept, nothing stored.
        assertEquals(100, result.data.samples.size)
        assertEquals(listOf(ZeppOsFetch.ACK_KEEP), r.watch.acksOf(spo2.code))
        assertNull(r.cursorOf(spo2))
        assertTrue(result.data.measurements.none { it.kind == MeasurementKind.SPO2 })
        assertEquals(1, result.filesFailed)
        assertEquals(1, result.filesKept)
        assertEquals(3, result.filesImported)
        assertTrue(r.summaries().any { it == "SpO2 round 1: CRC-32 does not match; kept on the watch" })
        r.device.dispose()
    }

    @Test
    fun `SpO2 data of another version is kept on the watch`() = runTest {
        val r = fullRig { spo2Version = 3 }
        val result = r.sync.syncActivity()
        assertEquals(listOf(ZeppOsFetch.ACK_KEEP), r.watch.acksOf(spo2.code))
        assertNull(r.cursorOf(spo2))
        assertEquals(1, result.filesFailed)
        assertEquals(1, result.filesKept)
        assertEquals(22, result.data.measurements.size) // stress only
        r.device.dispose()
    }

    @Test
    fun `a refused kind does not stop the others`() = runTest {
        val r = fullRig { supportedFetchTypes = setOf(0x01, 0x12, 0x25) } // automatic stress refused
        val result = r.sync.syncActivity()
        assertEquals(emptyList(), r.watch.acksOf(stressAuto.code))
        assertNull(r.cursorOf(stressAuto))
        assertEquals(1, result.filesFailed)
        assertEquals(0, result.filesKept)
        assertEquals(3, result.filesImported)
        assertEquals(4, result.filesListed)
        assertEquals(2 + 3, result.data.measurements.size) // manual stress and SpO2
        assertTrue(r.summaries().any { it == "Stress (automatic) fetch refused by the watch (status 2)" })
        r.device.dispose()
    }

    @Test
    fun `a watch that stops answering during SpO2 fails the sync but keeps what was stored`() = runTest {
        val r = fullRig {
            silentAfterFetchData = true
            faultTypes = setOf(0x25)
        }
        val delivered = mutableListOf<ActivityData>()
        val e = assertFailsWith<DeviceException> { r.sync.syncActivity(onFile = { delivered += it }) }
        assertIs<ConnectionError.Timeout>(e.error)
        assertEquals(3, delivered.size) // activity, automatic and manual stress were handed over
        assertNotNull(r.cursorOf(stressManual))
        assertNull(r.cursorOf(spo2))
        assertFalse(r.watch.isNotifying(ZeppOsGatt.ACTIVITY_DATA))
        r.device.dispose()
    }

    @Test
    fun `without the fetch characteristics there is no SpO2 or stress`() = runTest {
        val r = syncRig { hasFetchCharacteristics = false }
        val caps = r.device.capabilities.value
        assertFalse(Capability.SPO2 in caps || Capability.STRESS in caps || Capability.ACTIVITY_SYNC in caps)
        r.device.dispose()
    }
}

