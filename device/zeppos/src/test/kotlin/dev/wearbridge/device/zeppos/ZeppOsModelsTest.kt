package dev.wearbridge.device.zeppos

import dev.wearbridge.core.model.Capability
import dev.wearbridge.core.model.ConnectionState
import dev.wearbridge.core.model.ProtocolLogSink
import dev.wearbridge.core.model.ScanCandidate
import dev.wearbridge.core.model.SecretProvider
import dev.wearbridge.core.model.SupportLevel
import dev.wearbridge.core.model.Transport
import dev.wearbridge.core.protocol.driver.DriverDependencies
import dev.wearbridge.core.protocol.transport.GattLink
import dev.wearbridge.core.protocol.transport.LinkFactory
import dev.wearbridge.core.protocol.transport.StreamLink
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ZeppOsModelsTest {
    private val driver = ZeppOsDriver(Dispatchers.Unconfined)
    private fun match(name: String?) = driver.match(ScanCandidate(address = "AA:BB:CC:DD:EE:FF", name = name, rssi = null))

    @Test
    fun everyModelIsSimulatorTestedBleWithAKeyAndBonding() {
        assertEquals(21, ZeppOsModels.ALL.size)
        assertEquals(ZeppOsModels.ALL.size, ZeppOsModels.ALL.map { it.id }.toSet().size)
        for (m in ZeppOsModels.ALL) {
            assertEquals(SupportLevel.SIMULATOR_TESTED, m.supportLevel, m.id)
            assertEquals(ZeppOsModels.CAPABILITIES, m.capabilities, m.id)
            assertEquals(listOf(Transport.BLE), m.transports, m.id)
            assertTrue(m.requiresAuthKey, m.id)
            assertTrue(m.bondBeforeConnect, m.id)
        }
        // Activity history (minutes with steps and heart rate, sleep without stages) is fetched.
        assertTrue(Capability.ACTIVITY_SYNC in ZeppOsModels.CAPABILITIES)
        assertTrue(Capability.SLEEP in ZeppOsModels.CAPABILITIES)
        // Nothing the driver does not implement is claimed.
        for (c in listOf(Capability.WORKOUTS, Capability.WEATHER, Capability.HEART_RATE, Capability.DEVICE_SETTINGS)) {
            assertFalse(c in ZeppOsModels.CAPABILITIES, c.name)
        }
    }

    @Test
    fun namesMatchExactlyOrWithAMacSuffix() {
        assertEquals("zeppos_amazfit_balance", match("Amazfit Balance")?.id)
        assertEquals("zeppos_xiaomi_smart_band_7", match("Xiaomi Smart Band 7 A1B2")?.id)
        assertEquals("zeppos_amazfit_gtr_4", match("Amazfit GTR 4-0F3C")?.id)
        assertEquals("zeppos_amazfit_t_rex_2", match("Amazfit T-Rex 2")?.id)
        assertNull(match("Amazfit Balance a1b2"))
        assertNull(match("Amazfit Balance A1B2C"))
        assertNull(match("Amazfit Balance_A1B2"))
        assertNull(match("amazfit balance"))
        assertNull(match(null))
    }

    @Test
    fun longerNamesAreNotTakenForTheirShorterSiblings() {
        // Each model only matches its own name, whatever order the table is in.
        for (m in ZeppOsModels.ALL) {
            val matching = ZeppOsModels.ALL.filter { it.matchesName(m.displayName) }
            assertEquals(listOf(m.id), matching.map { it.id }, m.displayName)
        }
        // The Smart Band 7 Pro uses the Xiaomi protocol in Gadgetbridge, not Zepp OS.
        assertNull(match("Xiaomi Smart Band 7 Pro"))
        assertNull(match("Xiaomi Smart Band 8"))
        assertNull(match("Amazfit GTS 4 Mini Pro"))
    }

    @Test
    fun creatingADeviceOpensNothing() {
        val device = driver.create("AA:BB:CC:DD:EE:FF", ZeppOsModels.ALL.first(), unusedDeps)
        assertTrue(device is ZeppOsDevice)
        assertEquals(ConnectionState.Disconnected, device.connectionState.value)
    }

    /** Fails the test if the driver opens a link or asks for a key. */
    private val unusedDeps = DriverDependencies(
        links = object : LinkFactory {
            override fun gatt(address: String): GattLink = throw AssertionError("no link expected")
            override fun stream(address: String): StreamLink = throw AssertionError("no link expected")
        },
        secrets = SecretProvider { _, _ -> throw AssertionError("no key expected") },
        log = ProtocolLogSink.NONE,
    )
}
