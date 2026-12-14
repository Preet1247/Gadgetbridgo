package dev.wearbridge.device.zeppos

import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import dev.wearbridge.device.zeppos.auth.ZeppOsAuth
import dev.wearbridge.device.zeppos.auth.ZeppOsAuth.Reply
import dev.wearbridge.device.zeppos.crypto.B163
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

class ZeppOsAuthTest {
    @Test
    fun `the whole exchange matches the independent vectors`() {
        val authKey = Vectors["auth.key"]
        val phonePrivate = Vectors["gbdevice.phone"]
        val phonePublic = B163.publicKey(phonePrivate)
        assertContentEquals(Vectors["auth.phone_pubkey_command"], ZeppOsAuth.publicKeyCommand(phonePublic))

        val reply = assertIs<Reply.WatchKey>(ZeppOsAuth.parseReply(Vectors["auth.device_response"]))
        assertContentEquals(ByteArray(16) { (0x40 + it).toByte() }, reply.random)
        assertContentEquals(Vectors["gbdevice.pub"], reply.publicKey)

        val session = ZeppOsAuth.deriveSession(B163.sharedSecret(phonePrivate, reply.publicKey), authKey)
        assertContentEquals(Vectors["auth.session_key"], session.key)
        assertEquals(Vectors["auth.sequence"].fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF) }, session.firstSequence)
        assertContentEquals(Vectors["auth.proof"], ZeppOsAuth.proofCommand(reply.random, authKey, session.key))
        assertEquals("Session(<redacted>)", session.toString())
        session.destroy()
        assertContentEquals(ByteArray(16), session.key)
    }

    @Test
    fun `replies`() {
        assertEquals(Reply.Authenticated, ZeppOsAuth.parseReply("100501".hex()))
        assertEquals(Reply.WrongKey, ZeppOsAuth.parseReply("100525".hex()))
        assertEquals("100502", assertIs<Reply.Other>(ZeppOsAuth.parseReply("100502".hex())).head)
        assertEquals("1004", assertIs<Reply.Other>(ZeppOsAuth.parseReply("1004".hex())).head)
        assertEquals("200401", assertIs<Reply.Other>(ZeppOsAuth.parseReply("200401ff".hex())).head)
        assertFailsWith<ProtocolFormatException> { ZeppOsAuth.parseReply("100401".hex() + ByteArray(60)) }
    }

    @Test
    fun `auth keys must be complete`() {
        val key = "00112233445566778899aabbccddeeff"
        assertContentEquals(Vectors["auth.key"], ZeppOsAuth.parseAuthKey(key))
        assertContentEquals(Vectors["auth.key"], ZeppOsAuth.parseAuthKey(" 0x$key\n"))
        assertContentEquals(Vectors["auth.key"], ZeppOsAuth.parseAuthKey(key.uppercase()))
        assertNull(ZeppOsAuth.parseAuthKey(key.drop(2)))
        assertNull(ZeppOsAuth.parseAuthKey(key + "00"))
        assertNull(ZeppOsAuth.parseAuthKey(key.replace('a', 'g')))
        assertNull(ZeppOsAuth.parseAuthKey("0123456789abcdef")) // GB would pad a short string; WearBridge refuses it
    }
}
