package dev.wearbridge.device.xiaomi

import dev.wearbridge.core.model.DeviceFamily
import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.core.model.WearableDevice
import dev.wearbridge.core.protocol.driver.DeviceDriver
import dev.wearbridge.core.protocol.driver.DriverDependencies
import kotlin.coroutines.CoroutineContext

class XiaomiDriver(
    private val phoneIdentity: () -> PhoneIdentity,
    private val use24HourClock: () -> Boolean,
    private val context: CoroutineContext,
) : DeviceDriver {
    override val family = DeviceFamily.XIAOMI
    override val models: List<DeviceModel> = XiaomiModels.all

    override fun create(address: String, model: DeviceModel, deps: DriverDependencies): WearableDevice {
        require(model in models) { "Model ${model.id} is not a Xiaomi model" }
        return XiaomiDevice(address, model, deps, phoneIdentity, use24HourClock, context)
    }
}
