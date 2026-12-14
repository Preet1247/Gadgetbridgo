package dev.wearbridge.device.zeppos.auth

import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import dev.wearbridge.device.zeppos.crypto.B163
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Messages of the Huami 2021 authentication, sent unencrypted on endpoint [ENDPOINT] over the chunked
 * transport. CONFIRMED-SOURCE (GB snapshot a0948ee, service/devices/huami/operations/init/
 * InitOperation2021.java) unless marked:
 *
 *  1. Phone: `04 02 00 02 || phone public key (48)` (:97-104).
 *  2. Watch: `10 04 01 || random (16) || watch public key (48)` (:148-153).
 *  3. Both: shared = ECDH(B-163); session key = shared[8..24) XOR auth key (16); first outgoing
 *     sequence number = shared[0..4) as a little-endian u32 (:154-160).
 *  4. Phone: `05 || AES-ECB(random, auth key) || AES-ECB(random, session key)` (:166-177).
 *  5. Watch: `10 05 01` = authenticated (:181); `10 05 25` = wrong auth key (:198-204).
 * `10` and `01` are GB's RESPONSE and SUCCESS (devices/huami/HuamiService.java:221, 223).
 *
 * Every value derived here is a secret: none of it may be logged.
 */
object ZeppOsAuth {
    /** CHUNKED2021_ENDPOINT_AUTH, devices/huami/Huami2021Service.java:33. */
    const val ENDPOINT = 0x0082
    const val AUTH_KEY_BYTES = 16
    const val RANDOM_BYTES = 16

    private const val RESPONSE = 0x10
    private const val SUCCESS = 0x01
    private const val WRONG_KEY = 0x25
    private const val STEP_KEY_EXCHANGE = 0x04
    private const val STEP_PROOF = 0x05

    fun publicKeyCommand(phonePublicKey: ByteArray): ByteArray {
        require(phonePublicKey.size == B163.PUBLIC_KEY_BYTES)
        return byteArrayOf(STEP_KEY_EXCHANGE.toByte(), 0x02, 0x00, 0x02) + phonePublicKey
    }

    sealed interface Reply {
        class WatchKey(val random: ByteArray, val publicKey: ByteArray) : Reply {
            override fun toString() = "WatchKey"
        }
        data object Authenticated : Reply
        data object WrongKey : Reply

        /** Anything else; only the first three bytes are kept, for the log. */
        class Other(val head: String) : Reply
    }

    fun parseReply(payload: ByteArray): Reply {
        if (payload.size < 3 || payload[0].toInt() != RESPONSE) return Reply.Other(head(payload))
        val step = payload[1].toInt() and 0xFF
        val status = payload[2].toInt() and 0xFF
        return when {
            step == STEP_KEY_EXCHANGE && status == SUCCESS -> {
                val end = 3 + RANDOM_BYTES + B163.PUBLIC_KEY_BYTES
                if (payload.size < end) throw ProtocolFormatException("watch key reply too short (${payload.size} bytes)")
                Reply.WatchKey(payload.copyOfRange(3, 3 + RANDOM_BYTES), payload.copyOfRange(3 + RANDOM_BYTES, end))
            }
            step == STEP_PROOF && status == SUCCESS -> Reply.Authenticated
            step == STEP_PROOF && status == WRONG_KEY -> Reply.WrongKey
            else -> Reply.Other(head(payload))
        }
    }

    /** Session key and first outgoing sequence number. Holds a secret; [destroy] after use. */
    class Session(val key: ByteArray, val firstSequence: Int) {
        fun destroy() = key.fill(0)
        override fun toString() = "Session(<redacted>)"
    }

    fun deriveSession(sharedSecret: ByteArray, authKey: ByteArray): Session {
        require(sharedSecret.size == B163.PUBLIC_KEY_BYTES)
        require(authKey.size == AUTH_KEY_BYTES)
        val key = ByteArray(16) { (sharedSecret[8 + it].toInt() xor authKey[it].toInt()).toByte() }
        val sequence = (sharedSecret[0].toInt() and 0xFF) or ((sharedSecret[1].toInt() and 0xFF) shl 8) or
            ((sharedSecret[2].toInt() and 0xFF) shl 16) or ((sharedSecret[3].toInt() and 0xFF) shl 24)
        return Session(key, sequence)
    }

    fun proofCommand(watchRandom: ByteArray, authKey: ByteArray, sessionKey: ByteArray): ByteArray {
        require(watchRandom.size == RANDOM_BYTES)
        return byteArrayOf(STEP_PROOF.toByte()) + aesEcb(watchRandom, authKey) + aesEcb(watchRandom, sessionKey)
    }

    /**
     * The 16-byte auth key from what the user typed: 32 hex digits, optionally after `0x`. GB also
     * accepts other strings and falls back to a built-in default key (InitOperation.java:92-107);
     * WearBridge accepts only a complete key.
     */
    fun parseAuthKey(text: String): ByteArray? {
        val hex = text.trim().removePrefix("0x").removePrefix("0X")
        if (hex.length != 2 * AUTH_KEY_BYTES || !hex.all { Character.digit(it, 16) >= 0 }) return null
        return ByteArray(AUTH_KEY_BYTES) { ((Character.digit(hex[2 * it], 16) shl 4) or Character.digit(hex[2 * it + 1], 16)).toByte() }
    }

    private fun aesEcb(block: ByteArray, key: ByteArray): ByteArray =
        Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES")) }.doFinal(block)

    private fun head(payload: ByteArray) = payload.take(3).joinToString("") { "%02x".format(it) }
}
