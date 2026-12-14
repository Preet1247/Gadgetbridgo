package dev.wearbridge.device.zeppos.services

import dev.wearbridge.core.model.CallState
import dev.wearbridge.core.model.DeviceEvent
import dev.wearbridge.core.model.IncomingCall
import dev.wearbridge.core.model.WearNotification
import dev.wearbridge.core.protocol.bytes.ByteWriter
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException

/**
 * Notifications endpoint `0x001e`. CONFIRMED-SOURCE:
 * `J/service/devices/huami/zeppos/services/ZeppOsNotificationService.java` (constants :58-79,
 * capabilities :122-141, from the watch :142-190, body limit :242-244, call :246-286, show :288-380,
 * delete :382-405).
 *
 * Message text is personal data: nothing here logs it, and [Event] carries no text.
 *
 * Differences from Gadgetbridge, all on the phone side:
 * * NUL characters are removed from every string, because NUL ends a field on the wire.
 * * The body is cut at [MAX_BODY_CHARS] without splitting a surrogate pair.
 * * Every notification is sent as type "normal" (`FA`): WearBridge does not identify SMS apps.
 * * "Has reply" and the call "reply from watch" flag are always 0: WearBridge does not send replies.
 */
object ZeppOsNotifications {
    /** Gadgetbridge's `maxLength()`, marked "TODO Check real limit". */
    const val MAX_BODY_CHARS = 512

    private const val CMD_CAPABILITIES_REQUEST = 0x01
    private const val CMD_CAPABILITIES = 0x02
    private const val CMD_SEND = 0x03
    private const val CMD_REPLY = 0x04
    private const val CMD_DISMISS = 0x05
    private const val TYPE_NORMAL = 0xFA
    private const val TYPE_CALL = 0x03
    private const val SUBCMD_SHOW = 0x00
    private const val SUBCMD_DISMISS_FROM_PHONE = 0x02
    private const val DISMISS_NOTIFICATION = 0x03
    private const val DISMISS_MUTE_CALL = 0x02
    private const val DISMISS_REJECT_CALL = 0x01
    private const val CALL_STATE_START = 0x00
    private const val CALL_STATE_END = 0x02

    /**
     * What the watch reported about its notification service. Gadgetbridge has tested versions 4
     * and 5 and warns for others; until a capabilities reply arrives it assumes version 0 and
     * no extras.
     */
    data class Capabilities(val version: Int, val supportsPictures: Boolean, val supportsKey: Boolean) {
        companion object {
            val UNKNOWN = Capabilities(0, supportsPictures = false, supportsKey = false)
        }
    }

    sealed interface Event {
        data class CapabilitiesReported(val capabilities: Capabilities) : Event
        data class FromWatch(val event: DeviceEvent) : Event

        /** A typed reply. WearBridge never offers replies, so this only says one arrived. */
        data object ReplyIgnored : Event

        /** Icon or picture requests and anything unknown. */
        data class Other(val command: Int) : Event
    }

    val capabilitiesRequest: ByteArray get() = byteArrayOf(CMD_CAPABILITIES_REQUEST.toByte())

    fun show(n: WearNotification, caps: Capabilities): ByteArray {
        val w = ByteWriter(64)
            .u8(CMD_SEND).u32le(n.id.toLong() and 0xFFFFFFFFL).u8(TYPE_NORMAL).u8(SUBCMD_SHOW)
        w.cString(n.sourcePackage)
        w.cString(n.title)
        w.cString(truncate(n.body, MAX_BODY_CHARS))
        w.cString(n.sourceAppName)
        w.u8(0) // has reply
        if (caps.version >= 5) w.u8(0) // "1 for silent"
        if (caps.supportsPictures) w.u8(0) // no picture
        if (caps.supportsKey) w.u8(0) // empty key, as Gadgetbridge sends without one
        return w.toByteArray()
    }

    /** `03 | id u32 | FA | 02 | 00 × 5` (Gadgetbridge allocates 12 bytes and writes 10). */
    fun remove(id: Int): ByteArray = ByteWriter(12)
        .u8(CMD_SEND).u32le(id.toLong() and 0xFFFFFFFFL).u8(TYPE_NORMAL).u8(SUBCMD_DISMISS_FROM_PHONE)
        .bytes(ByteArray(5))
        .toByteArray()

    /**
     * `03 | 00000000 | 03 | state | 00 | name\0 | 00 00 | number\0 | reply u8`. Gadgetbridge sends
     * state `00` for an incoming call and `02` when the call starts or ends.
     */
    fun call(call: IncomingCall?, state: CallState): ByteArray {
        val w = ByteWriter(32).u8(CMD_SEND).u32le(0).u8(TYPE_CALL)
        w.u8(if (state == CallState.RINGING) CALL_STATE_START else CALL_STATE_END)
        w.u8(0)
        w.cString(call?.callerName.orEmpty())
        w.u8(0).u8(0)
        w.cString(call?.callerNumber.orEmpty())
        w.u8(0) // reply from watch
        return w.toByteArray()
    }

    fun parse(payload: ByteArray): Event {
        if (payload.isEmpty()) throw ProtocolFormatException("empty notification message")
        return when (val cmd = payload[0].toInt() and 0xFF) {
            CMD_CAPABILITIES -> Event.CapabilitiesReported(parseCapabilities(payload))
            CMD_REPLY -> Event.ReplyIgnored
            CMD_DISMISS -> parseDismiss(payload)
            else -> Event.Other(cmd)
        }
    }

    private fun parseCapabilities(p: ByteArray): Capabilities {
        if (p.size < 2) throw ProtocolFormatException("capabilities without a version")
        val version = p[1].toInt() and 0xFF
        var at = 2
        if (version >= 4) {
            // u16 (Gadgetbridge sees 100), u8, u8, then a counted block it skips.
            if (p.size < at + 6) throw ProtocolFormatException("capabilities v$version too short")
            val skip = u16(p, at + 4)
            at += 6 + skip
            if (p.size < at) throw ProtocolFormatException("capabilities v$version too short")
        }
        var pictures = false
        var key = false
        if (version >= 5) {
            if (p.size < at + 2) throw ProtocolFormatException("capabilities v$version too short")
            pictures = p[at].toInt() != 0
            key = p[at + 1].toInt() != 0
        }
        return Capabilities(version, pictures, key)
    }

    private fun parseDismiss(p: ByteArray): Event {
        if (p.size < 2) throw ProtocolFormatException("dismiss without a kind")
        return when (p[1].toInt()) {
            DISMISS_NOTIFICATION -> {
                if (p.size < 6) throw ProtocolFormatException("dismiss without an id")
                Event.FromWatch(DeviceEvent.NotificationDismissed(u32(p, 2).toInt()))
            }
            // Gadgetbridge maps "mute call" to its IGNORE event, which silences the ringer.
            DISMISS_MUTE_CALL -> Event.FromWatch(DeviceEvent.CallAction(DeviceEvent.CallAction.Action.MUTE))
            DISMISS_REJECT_CALL -> Event.FromWatch(DeviceEvent.CallAction(DeviceEvent.CallAction.Action.REJECT))
            else -> Event.Other(CMD_DISMISS)
        }
    }

    internal fun truncate(s: String, maxChars: Int): String {
        if (s.length <= maxChars) return s
        val end = if (Character.isHighSurrogate(s[maxChars - 1])) maxChars - 1 else maxChars
        return s.substring(0, end)
    }

    private fun ByteWriter.cString(s: String) {
        bytes(s.replace("\u0000", "").toByteArray(Charsets.UTF_8))
        u8(0)
    }
}
