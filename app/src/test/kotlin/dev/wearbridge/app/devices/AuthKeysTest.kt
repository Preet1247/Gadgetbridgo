package dev.wearbridge.app.devices

import dev.wearbridge.core.model.DeviceFamily
import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.core.model.SupportLevel
import dev.wearbridge.core.model.Transport
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AuthKeysTest {
    private fun model(family: DeviceFamily, requiresKey: Boolean) = DeviceModel(
        id = "m", displayName = "M", family = family, namePattern = Regex("M"),
        transports = listOf(Transport.CLASSIC), requiresAuthKey = requiresKey,
        supportLevel = SupportLevel.INFERRED, capabilities = emptySet(),
    )

    @Test
    fun `xiaomi keys accept 32 hex digits with optional prefix`() {
        val spec = assertNotNull(AuthKeys.specFor(model(DeviceFamily.XIAOMI, true)))
        val expected = ByteArray(16) { (it * 0x11).toByte() }
        assertContentEquals(expected, spec.parse("00112233445566778899aabbccddeeff"))
        assertContentEquals(expected, spec.parse("  0x00112233445566778899AABBCCDDEEFF "))
        assertNull(spec.parse("00112233"))
        assertNull(spec.parse("00112233445566778899aabbccddeefg"))
        assertNull(spec.parse(""))
    }

    @Test
    fun `models without a key requirement have no key spec`() {
        assertNull(AuthKeys.specFor(model(DeviceFamily.XIAOMI, false)))
        assertNotNull(AuthKeys.specFor(DemoWatch.model))
    }

    @Test
    fun `the demo key is the documented public value`() {
        // SHA-256("WearBridge demo watch"), first 16 bytes: unlocks no real device.
        val hex = DemoWatch.AUTH_KEY.joinToString("") { "%02x".format(it) }
        kotlin.test.assertEquals(32, hex.length)
        assertNotNull(AuthKeys.specFor(DemoWatch.model)!!.parse(hex))
    }
}
