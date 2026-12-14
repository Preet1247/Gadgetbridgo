package dev.wearbridge.core.model

enum class DeviceFamily(val displayName: String) {
    XIAOMI("Xiaomi"),
    HUAMI_ZEPP("Amazfit / Zepp OS"),
    HUAWEI("Huawei / Honor"),
    GARMIN("Garmin"),
    SIMULATED("Simulated"),
}

enum class Transport {
    /** Bluetooth Low Energy GATT. */
    BLE,

    /** Bluetooth Classic RFCOMM (SPP). */
    CLASSIC,
}

/**
 * Static description of a supported (or detected) wearable model.
 *
 * @param id stable identifier used in persistence; never change once released.
 * @param namePattern regex matched against the advertised Bluetooth name during discovery.
 * @param transports transports this model can use; the first is preferred.
 * @param requiresAuthKey whether the model needs a per-device secret supplied by the user.
 * @param bondBeforeConnect whether pairing creates an Android (OS-level) bond before the first
 *   connection. Defaults to true for Bluetooth Classic, which needs one for RFCOMM; BLE models set it
 *   when the reference implementation bonds them (Gadgetbridge `getBondingStyle`).
 */
data class DeviceModel(
    val id: String,
    val displayName: String,
    val family: DeviceFamily,
    val namePattern: Regex,
    val transports: List<Transport>,
    val requiresAuthKey: Boolean,
    val supportLevel: SupportLevel,
    val capabilities: Set<Capability>,
    val notes: String = "",
    val bondBeforeConnect: Boolean = Transport.CLASSIC in transports,
) {
    init {
        require(transports.isNotEmpty()) { "A model needs at least one transport" }
    }

    fun matchesName(name: String?): Boolean = name != null && namePattern.matches(name)
}

/** A device seen during a scan (BLE advertisement or Classic inquiry/bonded list). */
data class ScanCandidate(
    val address: String,
    val name: String?,
    val rssi: Int?,
    val serviceUuids: List<String> = emptyList(),
    val bonded: Boolean = false,
)

/** A device the user has added to WearBridge. */
data class PairedDevice(
    val address: String,
    val modelId: String,
    val alias: String,
    val addedAtEpochMs: Long,
    val lastConnectedAtEpochMs: Long? = null,
    val lastSyncAtEpochMs: Long? = null,
)
