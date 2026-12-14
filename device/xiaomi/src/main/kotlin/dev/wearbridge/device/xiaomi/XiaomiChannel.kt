package dev.wearbridge.device.xiaomi

import dev.wearbridge.core.protocol.transport.LinkState
import dev.wearbridge.device.xiaomi.crypto.XiaomiSessionKeys
import dev.wearbridge.device.xiaomi.proto.XiaomiCommand
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** Decoded inbound traffic. */
sealed interface XiaomiInbound {
    class Command(val command: XiaomiCommand) : XiaomiInbound
    class Activity(val bytes: ByteArray) : XiaomiInbound
}

/**
 * Handshake a transport requires. Gadgetbridge runs the encrypted handshake on SPP and on the
 * encrypted BLE UUID set, and the clear-text user-id handshake on the other BLE sets
 * (XiaomiBleSupport.java:162-178, XiaomiSppSupport.java:291-293).
 */
enum class XiaomiAuthMode { ENCRYPTED, PLAINTEXT }

/**
 * A Xiaomi protobuf transport (SPP or BLE) as seen by [XiaomiDevice], which owns authentication,
 * dispatch, features and activity sync. Implementation detail of this module; apps use
 * [XiaomiDevice].
 *
 * Lifecycle: [open], then the handshake given by [authMode] (commands of type 1 are sent in
 * plaintext), then [onAuthenticated]; from then on [send] protects commands as the transport
 * requires. [close] destroys session keys.
 */
interface XiaomiChannel {
    val inbound: SharedFlow<XiaomiInbound>

    /** State of the underlying link, used by the device to detect a dropped connection. */
    val linkState: StateFlow<LinkState>

    /** Valid after [open]. */
    val authMode: XiaomiAuthMode

    suspend fun open()

    /** Installs keys derived during the encrypted handshake (used for the auth step-3 payload). */
    fun setSessionKeys(sessionKeys: XiaomiSessionKeys)

    /** CCM-encrypts with the phone's encryption key, as used for the AuthDeviceInfo in step 3. */
    fun encryptCcm(plaintext: ByteArray, counter: Int): ByteArray

    /** Called once the watch confirmed authentication. */
    suspend fun onAuthenticated()

    suspend fun send(command: XiaomiCommand, description: String)

    /** Safe to call from a cancelled coroutine. */
    suspend fun close()
}
