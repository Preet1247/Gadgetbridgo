package dev.wearbridge.device.xiaomi.crypto

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * AES-CCM (RFC 3610) without associated data, built on the platform's AES block primitive.
 * Neither the JDK nor Android's Conscrypt provide CCM, and pulling in BouncyCastle for ~60 lines is
 * not worth the dependency. Verified against Python `cryptography` AESCCM known-answer vectors
 * (see AesCcmTest).
 */
class AesCcm(key: ByteArray, private val tagLength: Int) {
    private val cipher: Cipher = Cipher.getInstance("AES/ECB/NoPadding").apply {
        init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.copyOf(), "AES"))
    }

    init {
        require(key.size == 16 || key.size == 24 || key.size == 32) { "Invalid AES key size" }
        require(tagLength in 4..16 && tagLength % 2 == 0) { "Invalid CCM tag length $tagLength" }
    }

    fun encrypt(nonce: ByteArray, plaintext: ByteArray): ByteArray {
        val tag = cbcMac(nonce, plaintext)
        val out = ByteArray(plaintext.size + tagLength)
        ctr(nonce, plaintext, out)
        val s0 = block(counterBlock(nonce, 0))
        for (i in 0 until tagLength) out[plaintext.size + i] = (tag[i].toInt() xor s0[i].toInt()).toByte()
        return out
    }

    /**
     * @param verifyTag when false the tag is stripped but not checked. Only for devices whose firmware
     *  is known to send invalid tags (mirrors Gadgetbridge's per-model `checkDecryptionMac`).
     * @throws javax.crypto.AEADBadTagException when the tag does not match.
     */
    fun decrypt(nonce: ByteArray, ciphertext: ByteArray, verifyTag: Boolean = true): ByteArray {
        if (ciphertext.size < tagLength) throw javax.crypto.AEADBadTagException("Ciphertext shorter than tag")
        val bodyLen = ciphertext.size - tagLength
        val plaintext = ByteArray(bodyLen)
        ctr(nonce, ciphertext.copyOfRange(0, bodyLen), plaintext)
        if (verifyTag) {
            val s0 = block(counterBlock(nonce, 0))
            val expected = cbcMac(nonce, plaintext)
            val received = ByteArray(tagLength) { i -> (ciphertext[bodyLen + i].toInt() xor s0[i].toInt()).toByte() }
            if (!MessageDigest.isEqual(expected.copyOf(tagLength), received)) {
                throw javax.crypto.AEADBadTagException("CCM tag mismatch")
            }
        }
        return plaintext
    }

    private fun lengthFieldSize(nonce: ByteArray): Int {
        require(nonce.size in 7..13) { "CCM nonce must be 7..13 bytes" }
        return 15 - nonce.size
    }

    private fun cbcMac(nonce: ByteArray, message: ByteArray): ByteArray {
        val l = lengthFieldSize(nonce)
        require(l >= 4 || message.size < (1L shl (8 * l))) { "Message too long for nonce size" }
        val b0 = ByteArray(16)
        b0[0] = ((((tagLength - 2) / 2) shl 3) or (l - 1)).toByte()
        nonce.copyInto(b0, 1)
        var len = message.size.toLong()
        for (i in 15 downTo 16 - l) { b0[i] = (len and 0xFF).toByte(); len = len ushr 8 }
        var x = block(b0)
        var off = 0
        while (off < message.size) {
            val blk = ByteArray(16)
            val n = minOf(16, message.size - off)
            message.copyInto(blk, 0, off, off + n)
            for (i in 0 until 16) blk[i] = (blk[i].toInt() xor x[i].toInt()).toByte()
            x = block(blk)
            off += 16
        }
        return x
    }

    private fun counterBlock(nonce: ByteArray, counter: Int): ByteArray {
        val l = lengthFieldSize(nonce)
        val a = ByteArray(16)
        a[0] = (l - 1).toByte()
        nonce.copyInto(a, 1)
        var c = counter.toLong()
        for (i in 15 downTo 16 - l) { a[i] = (c and 0xFF).toByte(); c = c ushr 8 }
        return a
    }

    private fun ctr(nonce: ByteArray, input: ByteArray, output: ByteArray) {
        var off = 0
        var counter = 1
        while (off < input.size) {
            val s = block(counterBlock(nonce, counter++))
            val n = minOf(16, input.size - off)
            for (i in 0 until n) output[off + i] = (input[off + i].toInt() xor s[i].toInt()).toByte()
            off += 16
        }
    }

    private fun block(input: ByteArray): ByteArray = synchronized(cipher) { cipher.doFinal(input) }
}
