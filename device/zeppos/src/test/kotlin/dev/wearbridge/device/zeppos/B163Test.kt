package dev.wearbridge.device.zeppos

import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import dev.wearbridge.device.zeppos.crypto.B163
import dev.wearbridge.device.zeppos.crypto.Gf163
import java.security.SecureRandom
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Known answers from OpenSSL's sect163r2 (docs/research/vectors/zeppos_gen.py). */
class B163Test {
    private fun x(point: ByteArray) = point.copyOf(B163.ELEMENT_BYTES)

    @Test
    fun `public keys and shared secrets match OpenSSL`() {
        for (i in 0 until 4) {
            val a = Vectors["ecdh$i.a"]
            val b = Vectors["ecdh$i.b"]
            assertContentEquals(Vectors["ecdh$i.a_pub"], B163.publicKey(a), "public key a, vector $i")
            assertContentEquals(Vectors["ecdh$i.b_pub"], B163.publicKey(b), "public key b, vector $i")
            val ab = B163.sharedSecret(a, Vectors["ecdh$i.b_pub"])
            val ba = B163.sharedSecret(b, Vectors["ecdh$i.a_pub"])
            assertContentEquals(Vectors["ecdh$i.shared_x"], x(ab), "shared x, vector $i")
            assertContentEquals(ab, ba, "both sides agree on the whole point, vector $i")
            assertTrue(B163.isValidPublicKey(ab), "the shared point is a valid point")
        }
    }

    @Test
    fun `the device key from GB's test routine is a valid point`() {
        val device = Vectors["gbdevice.pub"]
        assertTrue(B163.isValidPublicKey(device))
        assertContentEquals(Vectors["gbdevice.phone_pub"], B163.publicKey(Vectors["gbdevice.phone"]))
        assertContentEquals(Vectors["gbdevice.shared_x"], x(B163.sharedSecret(Vectors["gbdevice.phone"], device)))
    }

    @Test
    fun `invalid peer keys are refused`() {
        val good = Vectors["gbdevice.pub"]
        val phone = Vectors["gbdevice.phone"]
        val offCurve = good.copyOf().also { it[30] = (it[30].toInt() xor 1).toByte() }
        val tooWide = good.copyOf().also { it[20] = (it[20].toInt() or 0x08).toByte() } // bit 163 of x
        val zero = ByteArray(B163.PUBLIC_KEY_BYTES)
        for (bad in listOf(offCurve, tooWide, zero, good.copyOf(47), good + 0)) {
            assertFalse(B163.isValidPublicKey(bad))
            assertFailsWith<ProtocolFormatException> { B163.sharedSecret(phone, bad) }
        }
        // (0, sqrt(b)) is on the curve but has order 2. In GF(2^163), sqrt(b) = b^(2^162).
        var sqrtB = B163.Curve.B
        repeat(162) { sqrtB = Gf163.square(sqrtB) }
        assertContentEquals(B163.Curve.B, Gf163.square(sqrtB))
        val orderTwo = Gf163.encode(Gf163.zero()) + Gf163.encode(sqrtB)
        assertTrue(B163.Curve.isOnCurve(Gf163.zero(), sqrtB))
        assertFalse(B163.isValidPublicKey(orderTwo))
        assertFailsWith<ProtocolFormatException> { B163.sharedSecret(phone, orderTwo) }
    }

    @Test
    fun `generated key pairs agree and stay below the group order`() {
        val random = SecureRandom.getInstance("SHA1PRNG").apply { setSeed(20261214L) }
        repeat(5) {
            val a = B163.generateKeyPair(random)
            val b = B163.generateKeyPair(random)
            assertTrue(B163.isValidPublicKey(a.publicKey))
            assertContentEquals(a.sharedSecret(b.publicKey), b.sharedSecret(a.publicKey))
        }
    }

    @Test
    fun `private keys outside the range are refused`() {
        assertFailsWith<IllegalArgumentException> { B163.publicKey(ByteArray(24)) }
        assertFailsWith<IllegalArgumentException> { B163.publicKey(ByteArray(24) { 0xFF.toByte() }) }
        assertFailsWith<IllegalArgumentException> { B163.publicKey(ByteArray(21)) }
        // The group order itself.
        assertFailsWith<IllegalArgumentException> {
            B163.publicKey("334c23a4120ce777fe920200000000000000000004000000".hex())
        }
    }

    @Test
    fun `field inversion and the base point`() {
        val g = Gf163.fromHex("3f0eba16286a2d57ea0991168d4994637e8343e36")
        assertContentEquals(Gf163.one(), Gf163.mul(g, Gf163.invert(g)))
        assertTrue(B163.Curve.isOnCurve(B163.Curve.GX, B163.Curve.GY))
    }

    @Test
    fun `key pairs hide the private key and can be destroyed`() {
        val pair = B163.generateKeyPair()
        assertEquals("B163.KeyPair(public=48 bytes)", pair.toString())
        pair.destroy()
        assertFailsWith<IllegalArgumentException> { pair.sharedSecret(Vectors["gbdevice.pub"]) } // zeroed key
    }
}
