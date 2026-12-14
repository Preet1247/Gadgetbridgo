package dev.wearbridge.device.xiaomi.ble

import dev.wearbridge.core.protocol.transport.CharacteristicRef
import dev.wearbridge.core.protocol.transport.GattCharacteristicInfo
import dev.wearbridge.core.protocol.transport.GattServiceInfo
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The UUID table against the literal strings of GB's XiaomiUuids.java:27-79, and the set selection
 * against XiaomiBleSupport.java:78-115 / AbstractBTLEDeviceSupport.java:292-334.
 */
class XiaomiBleUuidsTest {
    private val props = GattCharacteristicInfo.PROPERTY_NOTIFY or GattCharacteristicInfo.PROPERTY_WRITE

    private fun service(uuid: UUID, vararg chars: UUID?) =
        GattServiceInfo(uuid, chars.filterNotNull().map { GattCharacteristicInfo(it, props) })

    private fun full(set: XiaomiBleUuids.UuidSet) =
        service(set.service, set.commandRead, set.commandWrite, set.activityData, set.dataUpload)

    private val set1 get() = XiaomiBleUuids.SETS[0]
    private val set2 get() = XiaomiBleUuids.SETS[1]
    private val set3 get() = XiaomiBleUuids.SETS[2]
    private val set4 get() = XiaomiBleUuids.SETS[3]
    private val set5 get() = XiaomiBleUuids.SETS[4]

    @Test
    fun `table matches gadgetbridge verbatim and in order`() {
        // service, encrypted, read, write, activity, upload: copied from XiaomiUuids.java:34-77.
        val expected = listOf(
            listOf("0000fe95-0000-1000-8000-00805f9b34fb", "true", "00000051-0000-1000-8000-00805f9b34fb",
                "00000052-0000-1000-8000-00805f9b34fb", "00000053-0000-1000-8000-00805f9b34fb", "00000055-0000-1000-8000-00805f9b34fb"),
            listOf("16186f00-0000-1000-8000-00807f9b34fb", "false", "16186f01-0000-1000-8000-00807f9b34fb",
                "16186f02-0000-1000-8000-00807f9b34fb", "16186f03-0000-1000-8000-00807f9b34fb", "16186f04-0000-1000-8000-00807f9b34fb"),
            listOf("16187f00-0000-1000-8000-00807f9b34fb", "false", "16187f02-0000-1000-8000-00807f9b34fb",
                "16187f01-0000-1000-8000-00807f9b34fb", "16187f03-0000-1000-8000-00807f9b34fb", "16187f04-0000-1000-8000-00807f9b34fb"),
            listOf("1314f000-1000-9000-7000-301291e21220", "false", "1314f005-1000-9000-7000-301291e21220",
                "1314f001-1000-9000-7000-301291e21220", "1314f002-1000-9000-7000-301291e21220", "1314f007-1000-9000-7000-301291e21220"),
            listOf("7495fe00-a7f3-424b-92dd-4a006a3aef56", "false", "74950002-a7f3-424b-92dd-4a006a3aef56",
                "74950001-a7f3-424b-92dd-4a006a3aef56", "74950003-a7f3-424b-92dd-4a006a3aef56", "null"),
        )
        val actual = XiaomiBleUuids.SETS.map {
            listOf(it.service.toString(), it.encrypted.toString(), it.commandRead.toString(), it.commandWrite.toString(),
                it.activityData.toString(), it.dataUpload.toString())
        }
        assertEquals(expected, actual)
        assertEquals(listOf(1, 2, 3, 4, 5), XiaomiBleUuids.SETS.map { it.number })
    }

    @Test
    fun `each set is found on its own service`() {
        for (set in XiaomiBleUuids.SETS) {
            val sel = assertNotNull(XiaomiBleUuids.select(listOf(full(set))), "set ${set.number}")
            assertEquals(set.number, sel.set.number)
            assertEquals(CharacteristicRef(set.service, set.commandRead), sel.commandRead.ref)
            assertEquals(CharacteristicRef(set.service, set.commandWrite), sel.commandWrite.ref)
            assertEquals(CharacteristicRef(set.service, set.activityData), sel.activityData.ref)
            assertEquals(set.dataUpload?.let { CharacteristicRef(set.service, it) }, sel.dataUpload?.ref)
        }
    }

    @Test
    fun `characteristics in services gadgetbridge does not support are ignored`() {
        // getSupportedServices() = BLE_UUIDS.keySet() (XiaomiBleSupport.java:60-63); only those
        // services' characteristics are looked up (AbstractBTLEDeviceSupport.java:292-334).
        val other = UUID.fromString("00000000-0000-0000-0000-00000000dec0")
        assertNull(XiaomiBleUuids.select(listOf(service(other, set1.commandRead, set1.commandWrite, set1.activityData))))
        // A decoy holding set 1's characteristics does not hide set 4 on its own service.
        val sel = assertNotNull(XiaomiBleUuids.select(listOf(
            service(other, set1.commandRead, set1.commandWrite, set1.activityData), full(set4))))
        assertEquals(4, sel.set.number)
    }

    @Test
    fun `the first complete set in gadgetbridge's order wins and upload is optional`() {
        // Two complete sets: insertion order decides (XiaomiBleSupport.java:80-108).
        assertEquals(1, XiaomiBleUuids.select(listOf(full(set2), full(set1)))?.set?.number)
        // Set 1 without its activity characteristic is skipped.
        val partial1 = service(set1.service, set1.commandRead, set1.commandWrite, set1.dataUpload)
        assertEquals(2, XiaomiBleUuids.select(listOf(partial1, full(set2)))?.set?.number)
        // Missing upload is accepted (XiaomiBleSupport.java:98-102); set 5 has none at all.
        val noUpload = assertNotNull(XiaomiBleUuids.select(listOf(service(set4.service, set4.commandRead, set4.commandWrite, set4.activityData))))
        assertEquals(4, noUpload.set.number)
        assertNull(noUpload.dataUpload)
        assertNull(assertNotNull(XiaomiBleUuids.select(listOf(full(set5)))).dataUpload)
        // Nothing usable: GB shows "Failed to find known Xiaomi service" (XiaomiBleSupport.java:110-115).
        assertNull(XiaomiBleUuids.select(emptyList()))
        assertNull(XiaomiBleUuids.select(listOf(service(set3.service, set3.commandRead, set3.commandWrite))))
    }

    @Test
    fun `characteristics are looked up by uuid across all supported services`() {
        // GB merges the characteristics of every supported service into one map keyed by
        // characteristic UUID (AbstractBTLEDeviceSupport.java:292-334), so set 3's characteristics
        // are found even inside set 4's service.
        val sel = assertNotNull(XiaomiBleUuids.select(listOf(service(set4.service, set3.commandRead, set3.commandWrite, set3.activityData))))
        assertEquals(3, sel.set.number)
        assertEquals(CharacteristicRef(set4.service, set3.commandRead), sel.commandRead.ref)
    }
}
