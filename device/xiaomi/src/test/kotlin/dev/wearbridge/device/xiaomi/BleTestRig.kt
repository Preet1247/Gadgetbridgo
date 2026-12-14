package dev.wearbridge.device.xiaomi

import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.SecretProvider
import dev.wearbridge.core.model.Sensitivity
import dev.wearbridge.core.protocol.bytes.hexToBytes
import dev.wearbridge.core.protocol.bytes.toHex
import dev.wearbridge.core.protocol.driver.DriverDependencies
import dev.wearbridge.testing.simulator.SimulatedLinkFactory
import dev.wearbridge.testing.simulator.SimulatedXiaomiBleWatch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import java.security.SecureRandom
import java.time.ZoneId
import kotlin.random.Random

/** Shared fixture for the BLE tests: a [XiaomiDevice] wired to a [SimulatedXiaomiBleWatch]. */
internal object Ble {
    const val ADDRESS = "AA:BB:CC:00:00:B1"
    val KEY: ByteArray = "00112233445566778899aabbccddeeff".hexToBytes()
    const val USER_ID = SimulatedXiaomiBleWatch.DEFAULT_USER_ID

    fun model(id: String): DeviceModel = XiaomiModels.all.first { it.id == id }

    /** A model with no UUID set named by GB, so any set is legitimate for it. */
    val anySetModel: DeviceModel get() = model("redmi_watch_2")

    val band8: DeviceModel get() = model("xiaomi_smart_band_8")
    val miWatchLite: DeviceModel get() = model("mi_watch_lite")

    fun watch(set: Int = 1, maxMtu: Int = 247, seed: Int = 21, configure: SimulatedXiaomiBleWatch.() -> Unit = {}) =
        SimulatedXiaomiBleWatch(ADDRESS, KEY, uuidSetNumber = set, maxMtu = maxMtu, random = Random(seed)).apply(configure)

    /** True when no event that may be displayed carries [secret] (as bytes, hex or text). */
    fun leaksNothing(events: List<ProtocolEvent>, secret: ByteArray): Boolean {
        val hex = secret.toHex()
        val text = String(secret, Charsets.ISO_8859_1)
        return events.none { e ->
            e.summary.contains(hex, ignoreCase = true) || (secret.size >= 6 && e.summary.contains(text)) ||
                (e.sensitivity != Sensitivity.SECRET && e.payload?.let { indexOf(it, secret) >= 0 } == true)
        }
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || needle.size > haystack.size) return -1
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}

internal fun TestScope.bleDevice(
    watch: SimulatedXiaomiBleWatch,
    model: DeviceModel,
    logged: MutableList<ProtocolEvent>,
    authKey: ByteArray? = Ble.KEY,
    userId: String? = Ble.USER_ID,
    zone: ZoneId = ZoneId.of("Europe/Berlin"),
): XiaomiDevice {
    val deps = DriverDependencies(
        links = SimulatedLinkFactory(gatts = mapOf(watch.address to watch)),
        secrets = SecretProvider { _, name ->
            when (name) {
                XiaomiDevice.AUTH_KEY_SECRET -> authKey?.copyOf()
                XiaomiDevice.USER_ID_SECRET -> userId?.toByteArray(Charsets.US_ASCII)
                else -> null
            }
        },
        log = { logged += it },
        clock = { 1_750_000_000_000L + testScheduler.currentTime },
        zone = { zone },
    )
    return XiaomiDevice(watch.address, model, deps, { PhoneIdentity(35, "Pixel Test", "DE") }, { true },
        StandardTestDispatcher(testScheduler), random = SecureRandom())
}
