package dev.wearbridge.device.zeppos

import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.ProtocolLogSink
import dev.wearbridge.core.model.ScanCandidate
import dev.wearbridge.core.model.SecretProvider
import dev.wearbridge.core.model.SupportLevel
import dev.wearbridge.core.model.Transport
import dev.wearbridge.core.protocol.driver.DriverDependencies
import dev.wearbridge.core.protocol.transport.GattLink
import dev.wearbridge.core.protocol.transport.LinkFactory
import dev.wearbridge.core.protocol.transport.StreamLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ZeppOsModelsTest {
    private val driver = ZeppOsDriver()
    private fun match(name: String?) = driver.match(ScanCandidate(address = "AA:BB:CC:DD:EE:FF", name = name, rssi = null))

    @Test
    fun everyModelIsDetectionOnlyBleWithAKey() {
        assertEquals(21, ZeppOsModels.ALL.size)
        assertEquals(ZeppOsModels.ALL.size, ZeppOsModels.ALL.map { it.id }.toSet().size)
        for (m in ZeppOsModels.ALL) {
            assertEquals(SupportLevel.DETECTION_ONLY, m.supportLevel, m.id)
            assertTrue(m.capabilities.isEmpty(), m.id)
            assertEquals(listOf(Transport.BLE), m.transports, m.id)
            assertTrue(m.requiresAuthKey, m.id)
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
    fun theDriverCannotCreateADevice() {
        val e = assertFailsWith<DeviceException> {
            driver.create("AA:BB:CC:DD:EE:FF", ZeppOsModels.ALL.first(), unusedDeps)
        }
        assertTrue(e.error is ConnectionError.Unsupported)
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
