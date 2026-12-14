package dev.wearbridge.app.devices

import dev.wearbridge.core.model.Capability
import dev.wearbridge.core.model.DeviceFamily
import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.core.model.SupportLevel
import dev.wearbridge.core.model.Transport
import dev.wearbridge.core.model.WearableDevice
import dev.wearbridge.core.protocol.driver.DeviceDriver
import dev.wearbridge.core.protocol.driver.DriverDependencies
import dev.wearbridge.core.protocol.transport.GattLink
import dev.wearbridge.core.protocol.transport.LinkFactory
import dev.wearbridge.core.protocol.transport.LinkState
import dev.wearbridge.core.protocol.transport.StreamLink
import dev.wearbridge.device.xiaomi.PhoneIdentity
import dev.wearbridge.device.xiaomi.XiaomiDevice
import dev.wearbridge.testing.simulator.SimulatedActivityFile
import dev.wearbridge.testing.simulator.SimulatedActivityFiles
import dev.wearbridge.testing.simulator.SimulatedXiaomiWatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random

/**
 * The in-app demo watch: a [SimulatedXiaomiWatch] reached through a fake link, driven by the real
 * Xiaomi protocol stack ([XiaomiDevice]). Lets people try WearBridge without hardware, and is
 * always labelled as simulated in the UI. It never touches the Bluetooth radio.
 */
object DemoWatch {
    /** Locally administered MAC address that no real device uses. */
    const val ADDRESS = "02:00:57:42:00:01"
    const val NAME = "WearBridge Demo Watch"

    /** Publicly known key for a device that does not exist: it unlocks nothing real. */
    val AUTH_KEY: ByteArray = MessageDigest.getInstance("SHA-256")
        .digest("WearBridge demo watch".toByteArray()).copyOf(16)

    val model = DeviceModel(
        id = "wearbridge_demo_watch",
        displayName = "Demo watch (simulated)",
        family = DeviceFamily.SIMULATED,
        namePattern = Regex("^" + Regex.escape(NAME) + "$"),
        transports = listOf(Transport.CLASSIC),
        requiresAuthKey = true,
        supportLevel = SupportLevel.SIMULATED,
        capabilities = setOf(
            Capability.DEVICE_INFO, Capability.BATTERY, Capability.TIME_SYNC, Capability.NOTIFICATIONS,
            Capability.NOTIFICATION_DISMISS, Capability.CALL_NOTIFICATIONS, Capability.ALARMS,
            Capability.HEART_RATE_REALTIME, Capability.STEPS, Capability.MUSIC_CONTROL,
            Capability.FIND_DEVICE, Capability.FIND_PHONE, Capability.ACTIVITY_SYNC, Capability.SLEEP,
        ),
        notes = "Runs inside the app. Uses the Xiaomi SPP v2 protocol implementation end to end.",
    )
}

/**
 * Made-up activity history for the demo watch, in the file formats the Xiaomi driver reads: two hours
 * of per-minute steps and heart rate, and last night's sleep with stages. Every value is invented.
 */
object DemoActivity {
    /** Raw stage values of the Xiaomi sleep stages file (see the driver's XiaomiActivityParsers). */
    private const val DEEP = 2
    private const val LIGHT = 3
    private const val REM = 4
    private const val AWAKE = 5

    fun files(nowEpochSec: Long, zone: ZoneId, random: Random): List<SimulatedActivityFile> {
        val now = Instant.ofEpochSecond(nowEpochSec).atZone(zone)
        val timezone = now.offset.totalSeconds / 900

        val start = nowEpochSec - nowEpochSec % 3600 - 2 * 3600
        val steps = List(120) { minute -> if (minute % 40 < 25) random.nextInt(40, 115) else random.nextInt(0, 6) }
        val heartRates = List(120) { minute -> if (minute % 17 == 16) 0 else random.nextInt(64, 96) }
        val activity = SimulatedActivityFiles.dailyDetails(start, version = 3, steps, heartRates, timezone).stored()

        var wake = now.toLocalDate().atTime(7, 0).atZone(zone)
        if (wake.toEpochSecond() > nowEpochSec) wake = wake.minusDays(1)
        val wakeSec = wake.toEpochSecond()
        val bedSec = wakeSec - (7 * 60 + 20) * 60
        val pattern = listOf(LIGHT to 25, DEEP to 45, LIGHT to 20, REM to 15, AWAKE to 5, LIGHT to 30, DEEP to 30, REM to 25)
        val stages = mutableListOf<Pair<Long, Int>>()
        val minutes = IntArray(6)
        var t = bedSec
        var i = 0
        while (t < wakeSec) {
            val (stage, length) = pattern[i++ % pattern.size]
            val end = minOf(t + length * 60L, wakeSec)
            stages += t to stage
            minutes[stage] += ((end - t) / 60).toInt()
            t = end
        }
        val sleep = SimulatedActivityFiles.sleepStages(
            bedTimeEpochSec = bedSec,
            wakeupEpochSec = wakeSec,
            totalMinutes = minutes[DEEP] + minutes[LIGHT] + minutes[REM],
            deep = minutes[DEEP],
            light = minutes[LIGHT],
            rem = minutes[REM],
            awake = minutes[AWAKE],
            stages = stages,
        ).stored(inToday = false, inPast = true)
        return listOf(activity, sleep)
    }
}

/** Owns the simulated watch and animates it (heart rate, steps, battery) while it is connected. */
class DemoWatchHost(
    private val scope: CoroutineScope,
    private val random: Random = Random.Default,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val watch = SimulatedXiaomiWatch(DemoWatch.ADDRESS, DemoWatch.AUTH_KEY, sppVersion = 2)
    private var steps = 3_200 + random.nextInt(2_000)
    private var heartRate = 68

    fun start() {
        // Recorded history to sync once per app run (the watch deletes files the phone acknowledges).
        watch.activityFiles += DemoActivity.files(clock() / 1000, ZoneId.systemDefault(), random)
        scope.launch {
            var tick = 0
            while (isActive) {
                delay(2_000)
                if (watch.state.value != LinkState.CONNECTED || !watch.authenticated) continue
                tick++
                steps += random.nextInt(0, 9)
                heartRate = (heartRate + random.nextInt(-3, 4)).coerceIn(58, 110)
                if (watch.realtimeActive || tick % 15 == 0) runCatching { watch.pushRealtime(heartRate, steps) }
                if (tick % 90 == 0 && watch.batteryLevel > 5) {
                    watch.batteryLevel -= 1
                    runCatching { watch.pushBattery() }
                }
            }
        }
    }

    suspend fun pressFindPhone() = watch.pressFindPhone(true)
}

class DemoDriver(
    private val phoneIdentity: () -> PhoneIdentity,
    private val use24HourClock: () -> Boolean,
    private val context: CoroutineContext,
) : DeviceDriver {
    override val family = DeviceFamily.SIMULATED
    override val models: List<DeviceModel> = listOf(DemoWatch.model)

    override fun create(address: String, model: DeviceModel, deps: DriverDependencies): WearableDevice =
        XiaomiDevice(address, model, deps, phoneIdentity, use24HourClock, context)
}

/** Sends the demo address to the simulator and everything else to the real Bluetooth stack. */
class RoutingLinkFactory(private val real: LinkFactory, private val demo: DemoWatchHost) : LinkFactory {
    override fun gatt(address: String): GattLink = real.gatt(address)

    override fun stream(address: String): StreamLink =
        if (address.equals(DemoWatch.ADDRESS, ignoreCase = true)) demo.watch else real.stream(address)
}
