package dev.wearbridge.app.devices

import dev.wearbridge.core.model.DeviceFamily
import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.core.security.KeystoreSecretStore
import dev.wearbridge.device.xiaomi.XiaomiDevice
import dev.wearbridge.device.xiaomi.XiaomiModels
import dev.wearbridge.device.xiaomi.crypto.XiaomiCrypto
import dev.wearbridge.device.zeppos.ZeppOsDevice
import dev.wearbridge.device.zeppos.auth.ZeppOsAuth

/** One value to store in the secret store under [secretName]. Wiped by [replaceCredentials]. */
class CredentialValue(val secretName: String, val value: ByteArray) {
    override fun toString(): String = "CredentialValue($secretName, <redacted>)"
}

/**
 * What the user enters to pair a model, how it is validated and under which names it is stored.
 *
 * @param label field label, e.g. "Authentication key".
 * @param noun the same in running text, e.g. "authentication key".
 * @param hint what valid input looks like, completing "Enter ...".
 * @param numeric whether the input is digits only (numeric keyboard).
 * @param secretNames every name this spec may store; all are cleared before new values are stored,
 *   so a credential of the other kind never lingers.
 */
class AuthKeySpec(
    val label: String,
    val noun: String,
    val placeholder: String,
    val hint: String,
    val numeric: Boolean,
    val secretNames: List<String>,
    private val parser: (String) -> List<CredentialValue>,
) {
    /** The values to store for [text], or null if it is not valid input. */
    fun parse(text: String): List<CredentialValue>? = parser(text.trim()).takeIf { it.isNotEmpty() }
}

object AuthKeys {
    private val xiaomiNames = listOf(XiaomiDevice.AUTH_KEY_SECRET, XiaomiDevice.USER_ID_SECRET)

    private fun hexKey(text: String): CredentialValue? =
        XiaomiCrypto.parseAuthKey(text)?.let { CredentialValue(XiaomiDevice.AUTH_KEY_SECRET, it) }

    /** ASCII digits, as the clear-text handshake sends them (XiaomiDevice.USER_ID_SECRET). */
    private fun userId(text: String): CredentialValue? {
        val ascii = text.toByteArray(Charsets.US_ASCII)
        if (XiaomiDevice.isValidUserId(ascii)) return CredentialValue(XiaomiDevice.USER_ID_SECRET, ascii)
        ascii.fill(0)
        return null
    }

    private const val HEX_HINT = "32 hexadecimal characters, optionally starting with 0x"
    private val USER_ID_HINT = "the numeric user ID (digits only, at most ${XiaomiDevice.MAX_USER_ID_LENGTH})"

    private val xiaomiKey = AuthKeySpec(
        label = "Authentication key", noun = "authentication key", placeholder = "32 hex characters",
        hint = HEX_HINT, numeric = false, secretNames = xiaomiNames,
        parser = { listOfNotNull(hexKey(it)) },
    )

    private val xiaomiUserId = AuthKeySpec(
        label = "User ID", noun = "user ID", placeholder = "Digits only",
        hint = USER_ID_HINT, numeric = true, secretNames = xiaomiNames,
        parser = { listOfNotNull(userId(it)) },
    )

    /**
     * The handshake is only known after service discovery, so either is accepted. Input valid as
     * both (32 decimal digits) is stored as both; the driver uses the one the watch asks for.
     */
    private val xiaomiEither = AuthKeySpec(
        label = "Authentication key or user ID", noun = "authentication key or user ID",
        placeholder = "32 hex characters, or digits", hint = "$HEX_HINT, or $USER_ID_HINT",
        numeric = false, secretNames = xiaomiNames,
        parser = { listOfNotNull(hexKey(it), userId(it)) },
    )

    /** Zepp OS: the 16-byte auth key only; WearBridge never falls back to GB's default key. */
    private val zeppOsKey = AuthKeySpec(
        label = "Authentication key", noun = "authentication key", placeholder = "32 hex characters",
        hint = HEX_HINT, numeric = false, secretNames = listOf(ZeppOsDevice.AUTH_KEY_SECRET),
        parser = { text -> listOfNotNull(ZeppOsAuth.parseAuthKey(text)?.let { CredentialValue(ZeppOsDevice.AUTH_KEY_SECRET, it) }) },
    )

    fun specFor(model: DeviceModel): AuthKeySpec? = when {
        !model.requiresAuthKey -> null
        model.family == DeviceFamily.SIMULATED -> xiaomiKey
        model.family == DeviceFamily.XIAOMI -> when (XiaomiModels.credentialFor(model)) {
            XiaomiModels.Credential.AUTH_KEY -> xiaomiKey
            XiaomiModels.Credential.USER_ID -> xiaomiUserId
            XiaomiModels.Credential.AUTH_KEY_OR_USER_ID -> xiaomiEither
        }
        model.family == DeviceFamily.HUAMI_ZEPP -> zeppOsKey
        else -> null
    }
}

/**
 * Replaces every credential [spec] may store for [address] with [values], then wipes [values], also
 * when storing fails.
 */
suspend fun KeystoreSecretStore.replaceCredentials(address: String, spec: AuthKeySpec, values: List<CredentialValue>) {
    try {
        spec.secretNames.forEach { delete(address, it) }
        values.forEach { put(address, it.secretName, it.value) }
    } finally {
        values.forEach { it.value.fill(0) }
    }
}

/** Deletes every credential [spec] may have stored for [address]. */
suspend fun KeystoreSecretStore.deleteCredentials(address: String, spec: AuthKeySpec) {
    spec.secretNames.forEach { delete(address, it) }
}
