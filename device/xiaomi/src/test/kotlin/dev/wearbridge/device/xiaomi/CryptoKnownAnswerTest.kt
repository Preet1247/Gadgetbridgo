package dev.wearbridge.device.xiaomi

import dev.wearbridge.core.protocol.bytes.hexToBytes
import dev.wearbridge.core.protocol.bytes.toHex
import dev.wearbridge.device.xiaomi.crypto.AesCcm
import dev.wearbridge.device.xiaomi.crypto.XiaomiCrypto
import javax.crypto.AEADBadTagException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * Known-answer vectors generated independently with Python `cryptography` 50.0.1 (HKDF, AESCCM,
 * AES-CTR) and a literal Python port of Gadgetbridge's derivation loop, which was asserted equal to
 * standard HKDF. Script: docs/research/vectors/gen.py.
 */
class CryptoKnownAnswerTest {
    private val authKey = "0123456789abcdef0123456789abcdef".hexToBytes()
    private val phoneNonce = ByteArray(16) { (0x10 + it).toByte() }
    private val watchNonce = ByteArray(16) { (0xA0 + it).toByte() }
    private val derived = "39b470d156bad57d67ca8eee2b66ec150f805ee9e9fa1e68cca1149e4a867740550874d2f8bfad3127be1a72acd69da8c2a0a832edb69b8ffc59365b05966a90"

    @Test
    fun `session keys match the HKDF vector`() {
        assertEquals(derived, XiaomiCrypto.hkdfSha256(phoneNonce + watchNonce, authKey, "miwear-auth".toByteArray(), 64).toHex())
        val k = XiaomiCrypto.deriveSessionKeys(authKey, phoneNonce, watchNonce)
        assertEquals(derived.substring(0, 32), k.decryptionKey.toHex())
        assertEquals(derived.substring(32, 64), k.encryptionKey.toHex())
        assertEquals(derived.substring(64, 72), k.decryptionNonce.toHex())
        assertEquals(derived.substring(72, 80), k.encryptionNonce.toHex())
        assertEquals("XiaomiSessionKeys(<redacted>)", k.toString())
    }

    @Test
    fun `handshake hmacs match`() {
        val k = XiaomiCrypto.deriveSessionKeys(authKey, phoneNonce, watchNonce)
        assertEquals("fed80861b1fe29ca742d85dbddc1b3e3c6b99636a4000f670f83fa39bf90852e",
            XiaomiCrypto.hmacSha256(k.decryptionKey, watchNonce, phoneNonce).toHex())
        assertEquals("cf50b3f1adfe12937420c17582cfb218f69113f1e22dc2b348e704412b1ce5de",
            XiaomiCrypto.hmacSha256(k.encryptionKey, phoneNonce, watchNonce).toHex())
    }

    @Test
    fun `aes ccm matches the cryptography library`() {
        val k = XiaomiCrypto.deriveSessionKeys(authKey, phoneNonce, watchNonce)
        val nonce = XiaomiCrypto.ccmNonce(k.encryptionNonce, 7)
        assertEquals("f8bfad310000000007000000", nonce.toHex())
        val ccm = AesCcm(k.encryptionKey, 4)
        val pt = "WearBridge CCM test payload ".toByteArray() + byteArrayOf(0, 1, 2)
        val ct = ccm.encrypt(nonce, pt)
        assertEquals("e5cdfe759c93ecb0fc9d54c90a8e5abfd9bbaf9e2cb4e42583d56174b449f2e6a62ada", ct.toHex())
        assertContentEquals(pt, ccm.decrypt(nonce, ct))
        assertEquals("32d2ff6d", ccm.encrypt(nonce, ByteArray(0)).toHex())
        val long = ByteArray(100) { (it * 7).toByte() }
        assertEquals(
            "b2af9112c2c2afe5a3c732c71d9818a2ccbfa53bd04607e8441bb3e9708322b6699d4ec2bc7a018fcc296da2a8a41f8be8cba07f9b4f5f0b83d84af59b6d911b7eb7a4b22102f97b71d2a086cfafb8da6276a7038e3ce74e695d870a31498c1f042c8b6407680093",
            ccm.encrypt(nonce, long).toHex(),
        )
    }

    @Test
    fun `tampered ccm is rejected unless verification is disabled`() {
        val k = XiaomiCrypto.deriveSessionKeys(authKey, phoneNonce, watchNonce)
        val nonce = XiaomiCrypto.ccmNonce(k.encryptionNonce, 1)
        val ccm = AesCcm(k.encryptionKey, 4)
        val ct = ccm.encrypt(nonce, "hello".toByteArray())
        val tamperedTag = ct.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertFailsWith<AEADBadTagException> { ccm.decrypt(nonce, tamperedTag) }
        assertEquals("hello", String(ccm.decrypt(nonce, tamperedTag, verifyTag = false)))
        assertFailsWith<AEADBadTagException> { ccm.decrypt(nonce, byteArrayOf(1, 2)) }
    }

    @Test
    fun `aes ctr with key as iv matches`() {
        val k = XiaomiCrypto.deriveSessionKeys(authKey, phoneNonce, watchNonce)
        val pt = "WearBridge CCM test payload ".toByteArray() + byteArrayOf(0, 1, 2)
        val ct = XiaomiCrypto.aesCtrKeyAsIv(k.encryptionKey, pt)
        assertEquals("becee3c56ab2bbe235faaecc830e5c715091146b3d669c7d6785200de56c46", ct.toHex())
        assertContentEquals(pt, XiaomiCrypto.aesCtrKeyAsIv(k.encryptionKey, ct))
    }

    @Test
    fun `auth key parsing is strict`() {
        assertEquals("0123456789abcdef0123456789abcdef", XiaomiCrypto.parseAuthKey(" 0x0123456789ABCDEF0123456789abcdef ")!!.toHex())
        assertNull(XiaomiCrypto.parseAuthKey("0123"))
        assertNull(XiaomiCrypto.parseAuthKey("0123456789abcdef0123456789abcdeg"))
        assertNull(XiaomiCrypto.parseAuthKey("0123456789abcdef0123456789abcdef00"))
    }
}
