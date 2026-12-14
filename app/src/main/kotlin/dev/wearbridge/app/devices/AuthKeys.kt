package dev.wearbridge.app.devices

import dev.wearbridge.core.model.DeviceFamily
import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.device.xiaomi.XiaomiDevice
import dev.wearbridge.device.xiaomi.crypto.XiaomiCrypto

/** How a device family's pairing key is named in the secret store and validated. */
data class AuthKeySpec(
    val secretName: String,
    val hint: String,
    val parse: (String) -> ByteArray?,
)

object AuthKeys {
    private val xiaomi = AuthKeySpec(
        secretName = XiaomiDevice.AUTH_KEY_SECRET,
        hint = "32 hexadecimal characters, optionally starting with 0x",
        parse = XiaomiCrypto::parseAuthKey,
    )

    fun specFor(model: DeviceModel): AuthKeySpec? = when {
        !model.requiresAuthKey -> null
        model.family == DeviceFamily.XIAOMI || model.family == DeviceFamily.SIMULATED -> xiaomi
        else -> null
    }
}
