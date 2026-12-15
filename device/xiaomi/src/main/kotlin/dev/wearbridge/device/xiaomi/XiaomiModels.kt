package dev.wearbridge.device.xiaomi

import dev.wearbridge.core.model.Capability
import dev.wearbridge.core.model.Capability.ACTIVITY_SYNC
import dev.wearbridge.core.model.Capability.ALARMS
import dev.wearbridge.core.model.Capability.BATTERY
import dev.wearbridge.core.model.Capability.CALL_NOTIFICATIONS
import dev.wearbridge.core.model.Capability.DEVICE_INFO
import dev.wearbridge.core.model.Capability.FIND_DEVICE
import dev.wearbridge.core.model.Capability.FIND_PHONE
import dev.wearbridge.core.model.Capability.HEART_RATE_REALTIME
import dev.wearbridge.core.model.Capability.MUSIC_CONTROL
import dev.wearbridge.core.model.Capability.NOTIFICATIONS
import dev.wearbridge.core.model.Capability.NOTIFICATION_DISMISS
import dev.wearbridge.core.model.Capability.SLEEP
import dev.wearbridge.core.model.Capability.SPO2
import dev.wearbridge.core.model.Capability.STRESS
import dev.wearbridge.core.model.Capability.STEPS
import dev.wearbridge.core.model.Capability.TIME_SYNC
import dev.wearbridge.core.model.DeviceFamily
import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.core.model.SupportLevel
import dev.wearbridge.core.model.Transport

/**
 * Xiaomi "protobuf protocol" models. Name patterns and transports come from Gadgetbridge
 * coordinators (snapshot a0948ee, see DEVICE_COMPATIBILITY.md), except where marked INFERRED.
 *
 * Capabilities listed are those WearBridge's driver implements for the model; they are a subset of
 * what Gadgetbridge supports.
 */
object XiaomiModels {
    /** Filled while [all] is built; declared first so it is initialised before it. */
    private val bleUuidSetByModel = HashMap<String, Int>()

    /**
     * Features implemented by WearBridge's Xiaomi driver, over SPP and BLE alike (the command layer is
     * shared). ACTIVITY_SYNC imports per-minute steps and heart rate (daily details files), SPO2 and
     * STRESS the readings in daily details files of version 3 and later, and SLEEP the sleep stages
     * and sleep details files; all are tested against the simulator only. GB claims SpO2 and stress
     * for every Xiaomi model (XiaomiCoordinator.java:258-265) except the Mi Watch Lite.
     */
    private val SPP_CAPABILITIES: Set<Capability> = setOf(
        DEVICE_INFO, BATTERY, TIME_SYNC, NOTIFICATIONS, NOTIFICATION_DISMISS, CALL_NOTIFICATIONS,
        ALARMS, HEART_RATE_REALTIME, STEPS, MUSIC_CONTROL, FIND_DEVICE, FIND_PHONE, ACTIVITY_SYNC, SLEEP, SPO2, STRESS,
    )


    private fun spp(id: String, name: String, pattern: String, caps: Set<Capability> = SPP_CAPABILITIES, notes: String = "") =
        DeviceModel(id, name, DeviceFamily.XIAOMI, Regex(pattern), listOf(Transport.CLASSIC), requiresAuthKey = true,
            supportLevel = SupportLevel.SIMULATOR_TESTED, capabilities = caps, notes = notes)

    private fun both(id: String, name: String, pattern: String, caps: Set<Capability> = SPP_CAPABILITIES) =
        DeviceModel(id, name, DeviceFamily.XIAOMI, Regex(pattern), listOf(Transport.CLASSIC, Transport.BLE), requiresAuthKey = true,
            supportLevel = SupportLevel.SIMULATOR_TESTED, capabilities = caps,
            notes = "Gadgetbridge supports BLE or Classic for this model; WearBridge uses Classic (SPP).")

    /**
     * BLE-only models (no `getConnectionType` override, so `AbstractBLEDeviceCoordinator`'s BLE). The
     * UUID set is chosen at runtime from the GATT database, as GB does; [uuidSet] is the set GB's
     * XiaomiUuids.java comment names for the model, or null when GB names none.
     *
     * Bonded before the first connection, as GB does: `XiaomiCoordinator.getBondingStyle()` is
     * REQUIRE_KEY (XiaomiCoordinator.java:232-235), and GB's pairing then creates an OS bond and treats
     * a failed bond as a failed pairing (BondingUtil.java:181-207, 98-122). Whether the watches need
     * the bond is UNKNOWN (authentication is at the application layer); this is the flow known to work.
     */
    private fun ble(id: String, name: String, pattern: String, uuidSet: Int?, caps: Set<Capability> = SPP_CAPABILITIES, extra: String = "") =
        DeviceModel(id, name, DeviceFamily.XIAOMI, Regex(pattern), listOf(Transport.BLE), requiresAuthKey = true,
            supportLevel = SupportLevel.SIMULATOR_TESTED, capabilities = caps, bondBeforeConnect = true,
            notes = buildString {
                append("BLE (Gadgetbridge XiaomiBleSupport). ")
                append(
                    when (uuidSet) {
                        null -> "Gadgetbridge does not name this model's UUID set; WearBridge picks it at runtime as Gadgetbridge does. " +
                            "Needs the 32-hex-digit key on the encrypted set, the numeric user ID on the others."
                        1 -> "UUID set 1 (FE95, encrypted handshake, needs the 32-hex-digit key)."
                        else -> "UUID set $uuidSet (clear-text handshake, needs the numeric user ID)."
                    },
                )
                if (extra.isNotEmpty()) append(" ").append(extra)
            }).also { if (uuidSet != null) bleUuidSetByModel[id] = uuidSet }

    private fun inferred(id: String, name: String, pattern: String) =
        DeviceModel(id, name, DeviceFamily.XIAOMI, Regex(pattern), listOf(Transport.CLASSIC), requiresAuthKey = true,
            supportLevel = SupportLevel.INFERRED, capabilities = SPP_CAPABILITIES,
            notes = "Not present in the reference source. Name pattern and SPP protocol are inferred from Smart Band 9; " +
                "unverified. Please report results with the (redacted) protocol log.")

    val all: List<DeviceModel> = listOf(
        // --- Inferred (newer than the reference snapshot) ---
        inferred("xiaomi_smart_band_11_pro", "Xiaomi Smart Band 11 Pro", "^Xiaomi Smart Band 11 Pro [0-9A-F]{4}$"),
        inferred("xiaomi_smart_band_11", "Xiaomi Smart Band 11", "^Xiaomi Smart Band 11 [0-9A-F]{4}$"),
        inferred("xiaomi_smart_band_10", "Xiaomi Smart Band 10", "^Xiaomi Smart Band 10 [0-9A-F]{4}$"),
        // --- Bluetooth Classic (SPP) ---
        spp("xiaomi_smart_band_9_pro", "Xiaomi Smart Band 9 Pro", "^Xiaomi Smart Band 9 Pro [0-9A-F]{4}$"),
        spp("xiaomi_smart_band_9", "Xiaomi Smart Band 9", "^Xiaomi Smart Band 9 [0-9A-F]{4}$"),
        spp("xiaomi_smart_band_8_pro", "Xiaomi Smart Band 8 Pro", "^Xiaomi Smart Band 8 Pro [0-9A-F]{4}$"),
        spp("redmi_watch_4", "Redmi Watch 4", "^Redmi Watch 4 [0-9A-F]{4}$"),
        spp("redmi_watch_5_active", "Redmi Watch 5 Active", "^Redmi Watch 5 Active [0-9A-F]{4}$"),
        spp("redmi_watch_5_lite", "Redmi Watch 5 Lite", "^Redmi Watch 5 Lite [0-9A-F]{4}$"),
        spp("xiaomi_watch_s1_pro", "Xiaomi Watch S1 Pro", "^(Xiaomi Watch S1 Pro [0-9A-F]{4}|[Ll]61.*[0-9A-F]{4})$",
            caps = SPP_CAPABILITIES - FIND_DEVICE),
        spp("xiaomi_watch_s3", "Xiaomi Watch S3", "^Xiaomi Watch S3( eSIM)? [0-9A-F]{4}$"),
        both("redmi_watch_3_active", "Redmi Watch 3 Active", "^Redmi Watch 3 Active [A-Z0-9]{4}$"),
        both("redmi_watch_3", "Redmi Watch 3", "^Redmi Watch 3 [A-Z0-9]{4}$"),
        both("xiaomi_watch_s1_active", "Xiaomi Watch S1 Active", "^XiaomiWatchS1Active [0-9A-Z]{4}$", caps = SPP_CAPABILITIES - FIND_DEVICE),
        both("xiaomi_watch_s1", "Xiaomi Watch S1", "^Xiaomi Watch S1 [0-9A-F]{4}$", caps = SPP_CAPABILITIES - FIND_DEVICE),
        // --- BLE only (GB coordinators without a connection-type override) ---
        ble("xiaomi_smart_band_8_active", "Xiaomi Smart Band 8 Active", "^Xiaomi( Smart)? Band 8 Active [A-Z0-9]{4}$", uuidSet = null),
        ble("xiaomi_smart_band_8", "Xiaomi Smart Band 8", "^Xiaomi Smart Band 8 [A-Z0-9]{4}$", uuidSet = 1),
        ble("xiaomi_smart_band_7_pro", "Xiaomi Smart Band 7 Pro", "Xiaomi Smart Band 7 Pro.*", uuidSet = null),
        ble("redmi_smart_band_2", "Redmi Smart Band 2", "^Redmi Smart Band 2 [A-Z0-9]{4}$", uuidSet = 1),
        // RedmiSmartBandProCoordinator: supportsAlarms() = false, "Crashes when requesting alarms"
        // (:63-67); checkDecryptionMac() = false (:56-61, see skipMacCheck).
        ble("redmi_smart_band_pro", "Redmi Smart Band Pro", "^Redmi Band Pro [A-Z0-9]{4}$", uuidSet = null,
            caps = SPP_CAPABILITIES - ALARMS,
            extra = "No alarms: Gadgetbridge reports the band crashes when alarms are requested. CCM tags are not checked (firmware sends invalid ones)."),
        ble("redmi_watch_2_lite", "Redmi Watch 2 Lite", "^Redmi Watch 2 Lite [A-Z0-9]{4}$", uuidSet = 1),
        ble("redmi_watch_2", "Redmi Watch 2", "^Redmi Watch 2 [A-Z0-9]{4}$", uuidSet = null),
        // MiWatchLiteCoordinator: supportsRealtimeData() = false (:66-69). Realtime stats carry both
        // heart rate and steps, so both live capabilities are withheld. No SpO2 or stress (:56-64).
        ble("mi_watch_lite", "Mi Watch Lite", "^Mi Watch Lite_[A-Z0-9]{4}$", uuidSet = 2,
            caps = SPP_CAPABILITIES - HEART_RATE_REALTIME - STEPS - SPO2 - STRESS,
            extra = "No live heart rate or steps (Gadgetbridge: no realtime data)."),
        ble("mi_watch_color_sport", "Mi Watch Color Sport", "^Mi ColorS [0-9A-Z]{4}$", uuidSet = 4),
    )

    /** Which credential the user must supply for a model. */
    enum class Credential {
        /** 16-byte key, entered as 32 hex digits ([XiaomiDevice.AUTH_KEY_SECRET]). */
        AUTH_KEY,

        /** Numeric user id ([XiaomiDevice.USER_ID_SECRET]). */
        USER_ID,

        /** Either: the handshake is only known after service discovery. */
        AUTH_KEY_OR_USER_ID,
    }

    fun credentialFor(model: DeviceModel): Credential = when {
        !XiaomiDevice.usesBle(model) -> Credential.AUTH_KEY
        bleUuidSetByModel[model.id] == 1 -> Credential.AUTH_KEY
        bleUuidSetByModel[model.id] != null -> Credential.USER_ID
        else -> Credential.AUTH_KEY_OR_USER_ID
    }

    /** The BLE UUID set Gadgetbridge's XiaomiUuids.java comments name for a model, if any. */
    fun bleUuidSet(modelId: String): Int? = bleUuidSetByModel[modelId]

    /** Models whose firmware sends invalid CCM tags (GB RedmiSmartBandProCoordinator.checkDecryptionMac). */
    val skipMacCheck: Set<String> = setOf("redmi_smart_band_pro")
}
