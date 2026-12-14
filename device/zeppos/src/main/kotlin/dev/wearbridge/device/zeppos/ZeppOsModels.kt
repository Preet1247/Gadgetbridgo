package dev.wearbridge.device.zeppos

import dev.wearbridge.core.model.DeviceFamily
import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.core.model.SupportLevel
import dev.wearbridge.core.model.Transport

/**
 * Zepp OS watches Gadgetbridge v0.83.0 supports, recognised by Bluetooth name. CONFIRMED-SOURCE:
 * every subclass of `J/devices/huami/zeppos/ZeppOsCoordinator.java` returns a name from
 * `J/devices/huami/HuamiConst.java:56-80` in `getDeviceBluetoothName()`, and the base class matches
 * `^<name>([- ][A-Z0-9]{4})?$` (`ZeppOsCoordinator.java:96-104`; the optional suffix is the end of
 * the MAC address, and GB notes that the "-XXXX" device may only be the watch's calling profile).
 *
 * All models need the user's auth key (`getBondingStyle` = `BONDING_STYLE_REQUIRE_KEY`,
 * `ZeppOsCoordinator.java:548-550`) and use BLE.
 *
 * Level: [SupportLevel.DETECTION_ONLY]. The protocol core and the first service codecs exist, but
 * there is no driver, so pairing is not offered and no capability is claimed.
 *
 * The Xiaomi Smart Band 7 is a Zepp OS device in Gadgetbridge (`J/devices/huami/miband7/`), while the
 * Smart Band 7 Pro uses the Xiaomi protocol (`J/devices/xiaomi/miband7pro/`). The exact pattern
 * below keeps the two apart.
 */
object ZeppOsModels {
    /** (id, Bluetooth name from HuamiConst, GB coordinator). Ids are persisted: never change them. */
    private val TABLE = listOf(
        Triple("zeppos_amazfit_active", "Amazfit Active", "amazfitactive/AmazfitActiveCoordinator"),
        Triple("zeppos_amazfit_active_edge", "Amazfit Active Edge", "amazfitactiveedge/AmazfitActiveEdgeCoordinator"),
        Triple("zeppos_amazfit_balance", "Amazfit Balance", "amazfitbalance/AmazfitBalanceCoordinator"),
        Triple("zeppos_amazfit_band_7", "Amazfit Band 7", "amazfitband7/AmazfitBand7Coordinator"),
        Triple("zeppos_amazfit_bip_5", "Amazfit Bip 5", "amazfitbip5/AmazfitBip5Coordinator"),
        Triple("zeppos_amazfit_bip_5_unity", "Amazfit Bip 5 Unity", "amazfitbip5unity/AmazfitBip5UnityCoordinator"),
        Triple("zeppos_amazfit_cheetah_pro", "Amazfit Cheetah Pro", "amazfitcheetahpro/AmazfitCheetahProCoordinator"),
        Triple("zeppos_amazfit_cheetah_round", "Amazfit Cheetah R", "amazfitcheetahround/AmazfitCheetahRoundCoordinator"),
        Triple("zeppos_amazfit_cheetah_square", "Amazfit Cheetah S", "amazfitcheetahsquare/AmazfitCheetahSquareCoordinator"),
        Triple("zeppos_amazfit_falcon", "Amazfit Falcon", "amazfitfalcon/AmazfitFalconCoordinator"),
        Triple("zeppos_amazfit_gtr_3", "Amazfit GTR 3", "amazfitgtr3/AmazfitGTR3Coordinator"),
        Triple("zeppos_amazfit_gtr_3_pro", "Amazfit GTR 3 Pro", "amazfitgtr3pro/AmazfitGTR3ProCoordinator"),
        Triple("zeppos_amazfit_gtr_4", "Amazfit GTR 4", "amazfitgtr4/AmazfitGTR4Coordinator"),
        Triple("zeppos_amazfit_gtr_mini", "Amazfit GTR Mini", "amazfitgtrmini/AmazfitGTRMiniCoordinator"),
        Triple("zeppos_amazfit_gts_3", "Amazfit GTS 3", "amazfitgts3/AmazfitGTS3Coordinator"),
        Triple("zeppos_amazfit_gts_4", "Amazfit GTS 4", "amazfitgts4/AmazfitGTS4Coordinator"),
        Triple("zeppos_amazfit_gts_4_mini", "Amazfit GTS 4 Mini", "amazfitgts4mini/AmazfitGTS4MiniCoordinator"),
        Triple("zeppos_amazfit_t_rex_2", "Amazfit T-Rex 2", "amazfittrex2/AmazfitTRex2Coordinator"),
        Triple("zeppos_amazfit_t_rex_3", "Amazfit T-Rex 3", "amazfittrex3/AmazfitTRex3Coordinator"),
        Triple("zeppos_amazfit_t_rex_ultra", "Amazfit T-Rex Ultra", "amazfittrexultra/AmazfitTRexUltraCoordinator"),
        Triple("zeppos_xiaomi_smart_band_7", "Xiaomi Smart Band 7", "miband7/MiBand7Coordinator"),
    )

    fun namePattern(bluetoothName: String): Regex =
        Regex("^" + Regex.escape(bluetoothName) + "([- ][A-Z0-9]{4})?$")

    val ALL: List<DeviceModel> = TABLE.map { (id, name, coordinator) ->
        DeviceModel(
            id = id,
            displayName = name,
            family = DeviceFamily.HUAMI_ZEPP,
            namePattern = namePattern(name),
            transports = listOf(Transport.BLE),
            requiresAuthKey = true,
            supportLevel = SupportLevel.DETECTION_ONLY,
            capabilities = emptySet(),
            notes = "Gadgetbridge: J/devices/huami/$coordinator.java. Recognised only: " +
                "WearBridge has no Zepp OS driver yet.",
        )
    }
}
