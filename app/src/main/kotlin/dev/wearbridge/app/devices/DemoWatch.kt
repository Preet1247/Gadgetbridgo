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
import dev.wearbridge.testing.simulator.SimulatedXiaomiWatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.security.MessageDigest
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
            Capability.FIND_DEVICE, Capability.FIND_PHONE,
        ),
        notes = "Runs inside the app. Uses the Xiaomi SPP v2 protocol implementation end to end.",
    )
}

/** Owns the simulated watch and animates it (heart rate, steps, battery) while it is connected. */
class DemoWatchHost(private val scope: CoroutineScope, private val random: Random = Random.Default) {
    val watch = SimulatedXiaomiWatch(DemoWatch.ADDRESS, DemoWatch.AUTH_KEY, sppVersion = 2)
    private var steps = 3_200 + random.nextInt(2_000)
    private var heartRate = 68

    fun start() {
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
