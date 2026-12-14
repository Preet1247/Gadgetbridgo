package dev.wearbridge.device.xiaomi.ble

import dev.wearbridge.core.protocol.transport.CharacteristicRef
import dev.wearbridge.core.protocol.transport.GattCharacteristicInfo
import dev.wearbridge.core.protocol.transport.GattServiceInfo
import java.util.UUID

/**
 * The BLE UUID sets of Xiaomi "protobuf" wearables, copied from Gadgetbridge
 * (GB: app/src/main/java/nodomain/freeyourgadget/gadgetbridge/service/devices/xiaomi/XiaomiUuids.java:27-79,
 * snapshot a0948ee). CONFIRMED-SOURCE. Constructor order there: encrypted, command read, command
 * write, activity data, data upload.
 *
 * Sets 2 and 3 use the base `-0000-1000-8000-00807f9b34fb` (`807f`, not the Bluetooth SIG `805f`).
 * That is verbatim in GB; whether devices really advertise it is UNKNOWN.
 */
object XiaomiBleUuids {
    /** One entry of GB's `BLE_UUIDS` map. [number] is the 1-based position in GB's insertion order. */
    class UuidSet(
        val number: Int,
        val service: UUID,
        val encrypted: Boolean,
        val commandRead: UUID,
        val commandWrite: UUID,
        val activityData: UUID,
        /** Null for set 5 (GB passes `null`, XiaomiUuids.java:77). */
        val dataUpload: UUID?,
        /** Models GB names for this set in its source comment. */
        val gbComment: String,
    ) {
        override fun toString() = "UuidSet($number, $service, encrypted=$encrypted)"
    }

    private fun u(s: String): UUID = UUID.fromString(s)

    /** GB's insertion order (a `LinkedHashMap`), which is also the order GB tries them in. */
    val SETS: List<UuidSet> = listOf(
        // XiaomiUuids.java:28-40, comment "all encrypted devices seem to share the same characteristics".
        UuidSet(
            1, u("0000fe95-0000-1000-8000-00805f9b34fb"), encrypted = true,
            commandRead = u("00000051-0000-1000-8000-00805f9b34fb"),
            commandWrite = u("00000052-0000-1000-8000-00805f9b34fb"),
            activityData = u("00000053-0000-1000-8000-00805f9b34fb"),
            dataUpload = u("00000055-0000-1000-8000-00805f9b34fb"),
            gbComment = "Mi Band 8, Redmi Watch 3 Active, Xiaomi Watch S1 (Active), Redmi Smart Band 2, Redmi Watch 2 Lite",
        ),
        // XiaomiUuids.java:42-50.
        UuidSet(
            2, u("16186f00-0000-1000-8000-00807f9b34fb"), encrypted = false,
            commandRead = u("16186f01-0000-1000-8000-00807f9b34fb"),
            commandWrite = u("16186f02-0000-1000-8000-00807f9b34fb"),
            activityData = u("16186f03-0000-1000-8000-00807f9b34fb"),
            dataUpload = u("16186f04-0000-1000-8000-00807f9b34fb"),
            gbComment = "Mi Watch Lite, Redmi Watch",
        ),
        // XiaomiUuids.java:52-60. Read and write are swapped compared with set 2. GB marks the
        // encrypted flag "FIXME check".
        UuidSet(
            3, u("16187f00-0000-1000-8000-00807f9b34fb"), encrypted = false,
            commandRead = u("16187f02-0000-1000-8000-00807f9b34fb"),
            commandWrite = u("16187f01-0000-1000-8000-00807f9b34fb"),
            activityData = u("16187f03-0000-1000-8000-00807f9b34fb"),
            dataUpload = u("16187f04-0000-1000-8000-00807f9b34fb"),
            gbComment = "Mi Smart Watch 4C, Redmi Band",
        ),
        // XiaomiUuids.java:62-69.
        UuidSet(
            4, u("1314f000-1000-9000-7000-301291e21220"), encrypted = false,
            commandRead = u("1314f005-1000-9000-7000-301291e21220"),
            commandWrite = u("1314f001-1000-9000-7000-301291e21220"),
            activityData = u("1314f002-1000-9000-7000-301291e21220"),
            dataUpload = u("1314f007-1000-9000-7000-301291e21220"),
            gbComment = "Mi Watch (Color (Sport))",
        ),
        // XiaomiUuids.java:71-78. Encrypted flag "FIXME check"; no data-upload characteristic.
        UuidSet(
            5, u("7495fe00-a7f3-424b-92dd-4a006a3aef56"), encrypted = false,
            commandRead = u("74950002-a7f3-424b-92dd-4a006a3aef56"),
            commandWrite = u("74950001-a7f3-424b-92dd-4a006a3aef56"),
            activityData = u("74950003-a7f3-424b-92dd-4a006a3aef56"),
            dataUpload = null,
            gbComment = "Mi Watch CN",
        ),
    )

    /** Service UUIDs GB treats as "supported" (`getSupportedServices`, XiaomiBleSupport.java:60-63). */
    val SERVICES: Set<UUID> = SETS.map { it.service }.toSet()

    /** A characteristic found during discovery, with the service it was found in. */
    class Found(val ref: CharacteristicRef, val info: GattCharacteristicInfo)

    class Selection(
        val set: UuidSet,
        val commandRead: Found,
        val commandWrite: Found,
        val activityData: Found,
        /** Optional in GB ("may not be supported by all models", XiaomiBleSupport.java:98-102). */
        val dataUpload: Found?,
    )

    /**
     * Picks the UUID set the way GB does (XiaomiBleSupport.java:78-108 with
     * AbstractBTLEDeviceSupport.java:292-334):
     *  1. collect the characteristics of every discovered service whose UUID is one of the five
     *     service keys (other services are ignored); a later service overrides an earlier one for the
     *     same characteristic UUID, as GB's `HashMap.putAll` does;
     *  2. try the sets in order; the first whose command-read, command-write and activity-data
     *     characteristics are all present wins. Data upload is optional.
     *
     * The characteristics of a set are looked up among all supported services, not only the set's
     * own service: GB's lookup is by characteristic UUID alone.
     */
    fun select(services: List<GattServiceInfo>): Selection? {
        val available = HashMap<UUID, Found>()
        for (service in services) {
            if (service.uuid !in SERVICES) continue
            for (c in service.characteristics) available[c.uuid] = Found(CharacteristicRef(service.uuid, c.uuid), c)
        }
        for (set in SETS) {
            val read = available[set.commandRead] ?: continue
            val write = available[set.commandWrite] ?: continue
            val activity = available[set.activityData] ?: continue
            return Selection(set, read, write, activity, set.dataUpload?.let { available[it] })
        }
        return null
    }
}
