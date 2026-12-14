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
    /**
     * Features implemented by WearBridge's Xiaomi SPP driver. ACTIVITY_SYNC imports per-minute steps
     * and heart rate (daily details files) and SLEEP the sleep stages files; both are tested against
     * the simulator only.
     */
    private val SPP_CAPABILITIES: Set<Capability> = setOf(
        DEVICE_INFO, BATTERY, TIME_SYNC, NOTIFICATIONS, NOTIFICATION_DISMISS, CALL_NOTIFICATIONS,
        ALARMS, HEART_RATE_REALTIME, STEPS, MUSIC_CONTROL, FIND_DEVICE, FIND_PHONE, ACTIVITY_SYNC, SLEEP,
    )

    private const val BLE_NOTE = "BLE transport not implemented yet in WearBridge (Gadgetbridge: XiaomiBleSupport)."

    private fun spp(id: String, name: String, pattern: String, caps: Set<Capability> = SPP_CAPABILITIES, notes: String = "") =
        DeviceModel(id, name, DeviceFamily.XIAOMI, Regex(pattern), listOf(Transport.CLASSIC), requiresAuthKey = true,
            supportLevel = SupportLevel.SIMULATOR_TESTED, capabilities = caps, notes = notes)

    private fun both(id: String, name: String, pattern: String, caps: Set<Capability> = SPP_CAPABILITIES) =
        DeviceModel(id, name, DeviceFamily.XIAOMI, Regex(pattern), listOf(Transport.CLASSIC, Transport.BLE), requiresAuthKey = true,
            supportLevel = SupportLevel.SIMULATOR_TESTED, capabilities = caps,
            notes = "Gadgetbridge supports BLE or Classic for this model; WearBridge uses Classic (SPP).")

    private fun ble(id: String, name: String, pattern: String) =
        DeviceModel(id, name, DeviceFamily.XIAOMI, Regex(pattern), listOf(Transport.BLE), requiresAuthKey = true,
            supportLevel = SupportLevel.DETECTION_ONLY, capabilities = emptySet(), notes = BLE_NOTE)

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
        // --- BLE only (detection only for now) ---
        ble("xiaomi_smart_band_8_active", "Xiaomi Smart Band 8 Active", "^Xiaomi( Smart)? Band 8 Active [A-Z0-9]{4}$"),
        ble("xiaomi_smart_band_8", "Xiaomi Smart Band 8", "^Xiaomi Smart Band 8 [A-Z0-9]{4}$"),
        ble("xiaomi_smart_band_7_pro", "Xiaomi Smart Band 7 Pro", "Xiaomi Smart Band 7 Pro.*"),
        ble("redmi_smart_band_2", "Redmi Smart Band 2", "^Redmi Smart Band 2 [A-Z0-9]{4}$"),
        ble("redmi_smart_band_pro", "Redmi Smart Band Pro", "^Redmi Band Pro [A-Z0-9]{4}$"),
        ble("redmi_watch_2_lite", "Redmi Watch 2 Lite", "^Redmi Watch 2 Lite [A-Z0-9]{4}$"),
        ble("redmi_watch_2", "Redmi Watch 2", "^Redmi Watch 2 [A-Z0-9]{4}$"),
        ble("mi_watch_lite", "Mi Watch Lite", "^Mi Watch Lite_[A-Z0-9]{4}$"),
        ble("mi_watch_color_sport", "Mi Watch Color Sport", "^Mi ColorS [0-9A-Z]{4}$"),
    )

    /** Models whose firmware sends invalid CCM tags (GB RedmiSmartBandProCoordinator.checkDecryptionMac). */
    val skipMacCheck: Set<String> = setOf("redmi_smart_band_pro")
}
