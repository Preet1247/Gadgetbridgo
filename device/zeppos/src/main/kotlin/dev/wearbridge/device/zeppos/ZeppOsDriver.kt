package dev.wearbridge.device.zeppos

import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.DeviceFamily
import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.core.model.WearableDevice
import dev.wearbridge.core.protocol.driver.DeviceDriver
import dev.wearbridge.core.protocol.driver.DriverDependencies

/**
 * Recognises Zepp OS watches during a scan so the app can name them and say they are not supported
 * yet. It cannot create a device: every model is [dev.wearbridge.core.model.SupportLevel.DETECTION_ONLY],
 * and the app does not offer pairing for those.
 */
class ZeppOsDriver : DeviceDriver {
    override val family: DeviceFamily = DeviceFamily.HUAMI_ZEPP
    override val models: List<DeviceModel> = ZeppOsModels.ALL

    override fun create(address: String, model: DeviceModel, deps: DriverDependencies): WearableDevice =
        throw DeviceException(ConnectionError.Unsupported("${model.displayName}: WearBridge has no Zepp OS driver yet"))
}
