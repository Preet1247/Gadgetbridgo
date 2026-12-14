package dev.wearbridge.app.devices

import dev.wearbridge.core.model.DeviceFamily
import dev.wearbridge.core.model.ScanCandidate
import dev.wearbridge.core.protocol.driver.DeviceRegistry
import dev.wearbridge.device.xiaomi.PhoneIdentity
import dev.wearbridge.device.xiaomi.XiaomiDriver
import dev.wearbridge.device.xiaomi.XiaomiModels
import dev.wearbridge.device.zeppos.ZeppOsDriver
import dev.wearbridge.device.zeppos.ZeppOsModels
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** The registry as AppContainer builds it: each family's names must reach that family only. */
class RegistryTest {
    private val registry = DeviceRegistry(
        listOf(
            XiaomiDriver({ PhoneIdentity(35, "Pixel Test", "DE") }, { true }, Dispatchers.Unconfined),
            ZeppOsDriver(Dispatchers.Unconfined),
            DemoDriver({ PhoneIdentity(35, "Pixel Test", "DE") }, { true }, Dispatchers.Unconfined),
        ),
    )

    private fun family(name: String) =
        registry.match(ScanCandidate(address = "AA:BB:CC:DD:EE:FF", name = name, rssi = null))?.second?.family

    @Test
    fun zeppOsNamesAreNotClaimedByTheXiaomiDriver() {
        for (m in ZeppOsModels.ALL) {
            assertEquals(DeviceFamily.HUAMI_ZEPP, family(m.displayName), m.displayName)
            assertEquals(DeviceFamily.HUAMI_ZEPP, family(m.displayName + " A1B2"), m.displayName)
        }
    }

    @Test
    fun xiaomiNamesAreNotClaimedByTheZeppOsDriver() {
        for (name in listOf("Xiaomi Smart Band 7 Pro A1B2", "Xiaomi Smart Band 8 A1B2", "Xiaomi Smart Band 9 Pro 0F3C", "Redmi Watch 4 1234")) {
            assertEquals(DeviceFamily.XIAOMI, family(name), name)
        }
        // Every Xiaomi model's display name with a typical suffix stays Xiaomi or unmatched, never Zepp OS.
        for (m in XiaomiModels.all) {
            assertNotEquals(DeviceFamily.HUAMI_ZEPP, family(m.displayName + " A1B2"), m.displayName)
        }
    }
}
