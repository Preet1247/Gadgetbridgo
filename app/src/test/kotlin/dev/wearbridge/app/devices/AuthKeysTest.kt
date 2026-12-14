package dev.wearbridge.app.devices

import dev.wearbridge.core.model.DeviceFamily
import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.core.model.SupportLevel
import dev.wearbridge.core.model.Transport
import dev.wearbridge.device.xiaomi.XiaomiDevice
import dev.wearbridge.device.xiaomi.XiaomiModels
import dev.wearbridge.device.zeppos.ZeppOsDevice
import dev.wearbridge.device.zeppos.ZeppOsModels
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuthKeysTest {
    private fun model(family: DeviceFamily, requiresKey: Boolean) = DeviceModel(
        id = "m", displayName = "M", family = family, namePattern = Regex("M"),
        transports = listOf(Transport.CLASSIC), requiresAuthKey = requiresKey,
        supportLevel = SupportLevel.INFERRED, capabilities = emptySet(),
    )

    private fun xiaomi(id: String) = XiaomiModels.all.first { it.id == id }

    private fun AuthKeySpec.single(text: String): CredentialValue? = parse(text)?.single()

    @Test
    fun `xiaomi keys accept 32 hex digits with optional prefix`() {
        val spec = assertNotNull(AuthKeys.specFor(model(DeviceFamily.XIAOMI, true)))
        val expected = ByteArray(16) { (it * 0x11).toByte() }
        val v = assertNotNull(spec.single("00112233445566778899aabbccddeeff"))
        assertEquals(XiaomiDevice.AUTH_KEY_SECRET, v.secretName)
        assertContentEquals(expected, v.value)
        assertContentEquals(expected, spec.single("  0x00112233445566778899AABBCCDDEEFF ")?.value)
        assertNull(spec.parse("00112233"))
        assertNull(spec.parse("00112233445566778899aabbccddeefg"))
        assertNull(spec.parse(""))
        assertFalse(spec.numeric)
    }

    @Test
    fun `classic and encrypted-set ble models ask for the key`() {
        assertEquals("Authentication key", AuthKeys.specFor(xiaomi("xiaomi_smart_band_9"))?.label)
        // GB names UUID set 1 (encrypted) for the Smart Band 8.
        assertEquals("Authentication key", AuthKeys.specFor(xiaomi("xiaomi_smart_band_8"))?.label)
    }

    @Test
    fun `clear-text ble models ask for a numeric user id stored as ascii digits`() {
        val spec = assertNotNull(AuthKeys.specFor(xiaomi("mi_watch_lite")))
        assertEquals("User ID", spec.label)
        assertTrue(spec.numeric)
        val v = assertNotNull(spec.single(" 1234567890 "))
        assertEquals(XiaomiDevice.USER_ID_SECRET, v.secretName)
        assertContentEquals("1234567890".toByteArray(Charsets.US_ASCII), v.value)
        assertNull(spec.parse("12ab"))
        assertNull(spec.parse("１２３")) // non-ASCII digits
        assertNull(spec.parse("1".repeat(XiaomiDevice.MAX_USER_ID_LENGTH + 1)))
        assertNull(spec.parse("00112233445566778899aabbccddeeff"))
    }

    @Test
    fun `models with an unknown uuid set accept either credential`() {
        val spec = assertNotNull(AuthKeys.specFor(xiaomi("redmi_watch_2")))
        assertEquals(XiaomiDevice.AUTH_KEY_SECRET, spec.single("00112233445566778899aabbccddeeff")?.secretName)
        assertEquals(XiaomiDevice.USER_ID_SECRET, spec.single("987654")?.secretName)
        // 32 decimal digits are valid as both; both are stored and the driver picks by UUID set.
        val both = assertNotNull(spec.parse("12345678901234567890123456789012"))
        assertEquals(setOf(XiaomiDevice.AUTH_KEY_SECRET, XiaomiDevice.USER_ID_SECRET), both.map { it.secretName }.toSet())
        assertNull(spec.parse("not a key"))
    }

    @Test
    fun `every xiaomi spec clears both credential names`() {
        for (m in XiaomiModels.all) {
            val spec = AuthKeys.specFor(m) ?: continue
            assertEquals(listOf(XiaomiDevice.AUTH_KEY_SECRET, XiaomiDevice.USER_ID_SECRET), spec.secretNames, m.id)
        }
    }

    @Test
    fun `credential values never print their bytes`() {
        val v = CredentialValue(XiaomiDevice.USER_ID_SECRET, "1234".toByteArray())
        assertFalse("1234" in v.toString())
        assertFalse("49" in v.toString())
    }

    @Test
    fun `models without a key requirement have no key spec`() {
        assertNull(AuthKeys.specFor(model(DeviceFamily.XIAOMI, false)))
        assertNotNull(AuthKeys.specFor(DemoWatch.model))
    }

    @Test
    fun `zepp os models ask for the 16-byte key and store it under their own name`() {
        for (m in ZeppOsModels.ALL) {
            val spec = assertNotNull(AuthKeys.specFor(m), m.id)
            assertEquals(listOf(ZeppOsDevice.AUTH_KEY_SECRET), spec.secretNames)
            assertFalse(spec.numeric)
        }
        val spec = AuthKeys.specFor(ZeppOsModels.ALL.first())!!
        val v = assertNotNull(spec.single("0x00112233445566778899AABBCCDDEEFF"))
        assertEquals(ZeppOsDevice.AUTH_KEY_SECRET, v.secretName)
        assertContentEquals(ByteArray(16) { (it * 0x11).toByte() }, v.value)
        // Never padded or defaulted: a short or odd entry is refused.
        assertNull(spec.parse("0123456789abcdef"))
        assertNull(spec.parse("00112233445566778899aabbccddeeff00"))
        assertNull(spec.parse(""))
    }

    @Test
    fun `the demo key is the documented public value`() {
        // SHA-256("WearBridge demo watch"), first 16 bytes: unlocks no real device.
        val hex = DemoWatch.AUTH_KEY.joinToString("") { "%02x".format(it) }
        assertEquals(32, hex.length)
        assertNotNull(AuthKeys.specFor(DemoWatch.model)!!.parse(hex))
    }
}
