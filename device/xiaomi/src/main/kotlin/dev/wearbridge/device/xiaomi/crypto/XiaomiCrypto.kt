package dev.wearbridge.device.xiaomi.crypto

import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Session keys derived during the Xiaomi encrypted handshake, from the phone's point of view.
 * "dec" keys decrypt watch->phone traffic, "enc" keys encrypt phone->watch traffic.
 *
 * Source: Gadgetbridge XiaomiAuthService.handleWatchNonce (snapshot a0948ee). Verified equivalent to
 * HKDF-SHA256(salt = phoneNonce || watchNonce, ikm = authKey, info = "miwear-auth", L = 64).
 */
class XiaomiSessionKeys(
    val decryptionKey: ByteArray,
    val encryptionKey: ByteArray,
    val decryptionNonce: ByteArray,
    val encryptionNonce: ByteArray,
) {
    init {
        require(decryptionKey.size == 16 && encryptionKey.size == 16)
        require(decryptionNonce.size == 4 && encryptionNonce.size == 4)
    }

    /** Wipes key material; call on disconnect. */
    fun destroy() {
        decryptionKey.fill(0); encryptionKey.fill(0); decryptionNonce.fill(0); encryptionNonce.fill(0)
    }

    override fun toString(): String = "XiaomiSessionKeys(<redacted>)"
}

object XiaomiCrypto {
    const val AUTH_KEY_LENGTH = 16
    const val NONCE_LENGTH = 16
    const val CCM_TAG_LENGTH = 4
    private val INFO = "miwear-auth".toByteArray(Charsets.US_ASCII)

    fun hmacSha256(key: ByteArray, vararg data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            data.forEach { update(it) }
            doFinal()
        }

    /** HKDF-SHA256 (RFC 5869). */
    fun hkdfSha256(salt: ByteArray, ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmacSha256(salt, ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var pos = 0
        var i = 1
        while (pos < length) {
            t = hmacSha256(prk, t, info, byteArrayOf(i.toByte()))
            val n = minOf(t.size, length - pos)
            t.copyInto(out, pos, 0, n)
            pos += n
            i++
        }
        prk.fill(0)
        return out
    }

    fun deriveSessionKeys(authKey: ByteArray, phoneNonce: ByteArray, watchNonce: ByteArray): XiaomiSessionKeys {
        require(authKey.size == AUTH_KEY_LENGTH) { "Auth key must be 16 bytes" }
        val okm = hkdfSha256(phoneNonce + watchNonce, authKey, INFO, 64)
        try {
            return XiaomiSessionKeys(
                decryptionKey = okm.copyOfRange(0, 16),
                encryptionKey = okm.copyOfRange(16, 32),
                decryptionNonce = okm.copyOfRange(32, 36),
                encryptionNonce = okm.copyOfRange(36, 40),
            )
        } finally {
            okm.fill(0)
        }
    }

    /** 12-byte CCM nonce: 4-byte session nonce || 0u32 LE || counter u32 LE. */
    fun ccmNonce(sessionNonce: ByteArray, counter: Int): ByteArray {
        val n = ByteArray(12)
        sessionNonce.copyInto(n, 0)
        for (i in 0 until 4) n[8 + i] = ((counter ushr (8 * i)) and 0xFF).toByte()
        return n
    }

    /**
     * AES-CTR with IV equal to the key, as required by SPPv2 firmware. Note: this reuses the same
     * keystream for every message of a session; that is a weakness of the device protocol which a
     * client cannot fix (documented in SECURITY_AUDIT.md).
     */
    fun aesCtrKeyAsIv(key: ByteArray, data: ByteArray): ByteArray =
        Cipher.getInstance("AES/CTR/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(key))
            doFinal(data)
        }

    /**
     * Parses a user-supplied auth key: 32 hex digits, optionally prefixed with "0x".
     * Returns null for anything else (no silent truncation/padding, unlike Gadgetbridge).
     */
    fun parseAuthKey(input: String): ByteArray? {
        val s = input.trim().removePrefix("0x").removePrefix("0X")
        if (s.length != 32 || !s.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
        return ByteArray(16) { i -> s.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
    }
}
