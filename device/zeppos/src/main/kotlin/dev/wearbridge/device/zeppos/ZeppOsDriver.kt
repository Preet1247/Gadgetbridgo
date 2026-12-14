package dev.wearbridge.device.zeppos

import dev.wearbridge.core.model.DeviceFamily
import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.core.model.WearableDevice
import dev.wearbridge.core.protocol.driver.DeviceDriver
import dev.wearbridge.core.protocol.driver.DriverDependencies
import kotlin.coroutines.CoroutineContext

/**
 * Zepp OS watches (Amazfit, Mi Band 7). Models that are [dev.wearbridge.core.model.SupportLevel.DETECTION_ONLY]
 * are named in a scan but refuse to connect ([ZeppOsDevice.connect]).
 */
class ZeppOsDriver(private val context: CoroutineContext) : DeviceDriver {
    override val family: DeviceFamily = DeviceFamily.HUAMI_ZEPP
    override val models: List<DeviceModel> = ZeppOsModels.ALL

    override fun create(address: String, model: DeviceModel, deps: DriverDependencies): WearableDevice {
        require(model in models) { "Model ${model.id} is not a Zepp OS model" }
        return ZeppOsDevice(address, model, deps, context)
    }
}
