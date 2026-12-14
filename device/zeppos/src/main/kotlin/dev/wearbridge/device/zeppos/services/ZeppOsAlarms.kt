package dev.wearbridge.device.zeppos.services

import dev.wearbridge.core.model.Alarm
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException

/**
 * Alarms endpoint `0x000f`. CONFIRMED-SOURCE: `J/service/devices/huami/zeppos/services/ZeppOsAlarmsService.java`
 * (constants :43-65, create/delete :117-155, list :157-219). The watch addresses alarms by slot
 * position; Gadgetbridge gives Zepp OS watches 10 slots (`J/devices/huami/HuamiCoordinator.java:109-111`).
 * WearBridge stores the slot in [Alarm.id].
 *
 * The repeat byte uses Gadgetbridge's alarm bits, Monday = 0x01 … Sunday = 0x40
 * (`J/model/Alarm.java:28-37`), which is the layout of [Alarm.repeatDays].
 */
object ZeppOsAlarms {
    const val SLOT_COUNT = 10

    private const val CMD_CREATE = 0x03
    private const val CMD_CREATE_ACK = 0x04
    private const val CMD_DELETE = 0x05
    private const val CMD_DELETE_ACK = 0x06
    private const val CMD_UPDATE_ACK = 0x08
    private const val CMD_REQUEST = 0x09
    private const val CMD_LIST = 0x0a
    private const val CMD_CHANGED_ON_WATCH = 0x0f

    private const val FLAG_SMART = 0x01
    private const val FLAG_ENABLED = 0x04
    private const val RECORD_BYTES = 10

    sealed interface Event {
        data class Alarms(val alarms: List<Alarm>) : Event

        /** Create, delete or update acknowledged; [status] is passed on unread (Gadgetbridge only logs it). */
        data class Ack(val command: Int, val status: Int?) : Event

        /** Alarms were edited on the watch; Gadgetbridge re-requests the list. */
        data object ChangedOnWatch : Event
        data class Other(val command: Int) : Event
    }

    val request: ByteArray get() = byteArrayOf(CMD_REQUEST.toByte())

    /**
     * `03 01 | flags | slot | hour | minute | repeat | 00 00 00 00 00`. Gadgetbridge uses this create
     * command for edits too, and marks the second byte and the last five "?". [Alarm.label] is not
     * sent: the command has no field for it.
     */
    fun set(alarm: Alarm): ByteArray {
        val slot = requireNotNull(alarm.id) { "alarm needs a slot" }
        require(slot in 0 until SLOT_COUNT) { "slot $slot out of range" }
        var flags = 0
        if (alarm.enabled) flags = flags or FLAG_ENABLED
        if (alarm.smartWakeup) flags = flags or FLAG_SMART
        return byteArrayOf(
            CMD_CREATE.toByte(), 0x01, flags.toByte(), slot.toByte(),
            alarm.hour.toByte(), alarm.minute.toByte(), alarm.repeatDays.toByte(),
            0, 0, 0, 0, 0,
        )
    }

    /** `05 01 | slot`. */
    fun delete(slot: Int): ByteArray {
        require(slot in 0 until SLOT_COUNT) { "slot $slot out of range" }
        return byteArrayOf(CMD_DELETE.toByte(), 0x01, slot.toByte())
    }

    fun parse(payload: ByteArray): Event {
        if (payload.isEmpty()) throw ProtocolFormatException("empty alarms message")
        return when (val cmd = payload[0].toInt() and 0xFF) {
            CMD_LIST -> Event.Alarms(parseList(payload))
            CMD_CREATE_ACK, CMD_DELETE_ACK, CMD_UPDATE_ACK ->
                Event.Ack(cmd, if (payload.size > 1) payload[1].toInt() and 0xFF else null)
            CMD_CHANGED_ON_WATCH -> Event.ChangedOnWatch
            else -> Event.Other(cmd)
        }
    }

    /**
     * `0a | count | count × (flags, slot, hour, minute, repeat, 5 bytes not read)`. Gadgetbridge
     * ignores a list whose length does not match the count; WearBridge rejects it, and also rejects
     * records with an impossible time, slot or repeat value instead of storing them.
     */
    private fun parseList(payload: ByteArray): List<Alarm> {
        if (payload.size < 2) throw ProtocolFormatException("alarm list without a count")
        val count = payload[1].toInt() and 0xFF
        if (payload.size != 2 + count * RECORD_BYTES) {
            throw ProtocolFormatException("alarm list of ${payload.size} bytes for $count alarms")
        }
        return List(count) { i ->
            val at = 2 + i * RECORD_BYTES
            val flags = payload[at].toInt() and 0xFF
            val slot = payload[at + 1].toInt() and 0xFF
            val hour = payload[at + 2].toInt() and 0xFF
            val minute = payload[at + 3].toInt() and 0xFF
            val repeat = payload[at + 4].toInt() and 0xFF
            if (slot >= SLOT_COUNT || hour > 23 || minute > 59 || repeat > 0x7F) {
                throw ProtocolFormatException("impossible alarm record at index $i")
            }
            Alarm(
                id = slot,
                hour = hour,
                minute = minute,
                enabled = flags and FLAG_ENABLED != 0,
                repeatDays = repeat,
                smartWakeup = flags and FLAG_SMART != 0,
            )
        }
    }
}
