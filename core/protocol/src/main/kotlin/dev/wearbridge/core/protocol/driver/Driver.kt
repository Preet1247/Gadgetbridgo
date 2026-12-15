package dev.wearbridge.core.protocol.driver

import dev.wearbridge.core.model.DeviceFamily
import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.core.model.DeviceStateStore
import dev.wearbridge.core.model.InMemoryDeviceStateStore
import dev.wearbridge.core.model.ProtocolLogSink
import dev.wearbridge.core.model.ScanCandidate
import dev.wearbridge.core.model.SecretProvider
import dev.wearbridge.core.model.WearableDevice
import dev.wearbridge.core.protocol.transport.LinkFactory

/** Creates [WearableDevice] instances for the models one device family supports. */
interface DeviceDriver {
    val family: DeviceFamily
    val models: List<DeviceModel>

    fun match(candidate: ScanCandidate): DeviceModel? = models.firstOrNull { it.matchesName(candidate.name) }

    fun create(address: String, model: DeviceModel, deps: DriverDependencies): WearableDevice
}

/** Platform services a driver may use, abstracted so drivers stay pure Kotlin and testable. */
class DriverDependencies(
    val links: LinkFactory,
    val secrets: SecretProvider,
    val log: ProtocolLogSink,
    val clock: () -> Long = System::currentTimeMillis,
    val zone: () -> java.time.ZoneId = java.time.ZoneId::systemDefault,
    val state: DeviceStateStore = InMemoryDeviceStateStore(),
)

/** Registry of all drivers compiled into the app. */
class DeviceRegistry(val drivers: List<DeviceDriver>) {
    val models: List<DeviceModel> get() = drivers.flatMap { it.models }

    fun match(candidate: ScanCandidate): Pair<DeviceDriver, DeviceModel>? {
        for (d in drivers) d.match(candidate)?.let { return d to it }
        return null
    }

    fun model(id: String): Pair<DeviceDriver, DeviceModel>? {
        for (d in drivers) d.models.firstOrNull { it.id == id }?.let { return d to it }
        return null
    }
}
