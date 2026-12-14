package dev.wearbridge.device.zeppos.services

import dev.wearbridge.core.protocol.bytes.ProtocolFormatException

/**
 * Live heart rate on Zepp OS. CONFIRMED-SOURCE, Gadgetbridge v0.83.0:
 * * Control on chunked endpoint `0x001d`: `04 | mode`, mode `01` start, `02` continue, `00` stop
 *   (`J/devices/huami/Huami2021Service.java:94-104`; `J/service/devices/huami/zeppos/ZeppOsSupport.java:394-417`).
 *   GB sends "continue" when realtime is already on, and its live screen re-enables every second
 *   with the comment "have to enable it again and again to keep it measuring"
 *   (`J/activities/charts/LiveActivityFragment.java:350-351`). How long a watch keeps measuring
 *   without it is UNKNOWN.
 * * Values arrive on the standard Heart Rate Measurement characteristic `0x2A37`, which GB
 *   subscribes to together with the start command (`J/service/devices/huami/HuamiSupport.java:1620-1628`).
 *   GB accepts only the 2-byte form `00 | bpm` (`HuamiSupport.java:2404-2417`); so does this.
 * * Replies on `0x001d`: `05 | status` acknowledges (GB: "Seems to be 0 on success"), `06 01` fell
 *   asleep, `06 00` woke up (`ZeppOsSupport.java:1499-1523`).
 */
object ZeppOsHeartRate {
    private const val CMD_REALTIME_SET = 0x04
    private const val CMD_REALTIME_ACK = 0x05
    private const val CMD_SLEEP = 0x06

    enum class Mode(internal val wire: Int) { STOP(0x00), START(0x01), CONTINUE(0x02) }

    sealed interface Event {
        data class Ack(val status: Int?) : Event
        data object FellAsleep : Event
        data object WokeUp : Event
        data class Other(val command: Int) : Event
    }

    fun realtime(mode: Mode): ByteArray = byteArrayOf(CMD_REALTIME_SET.toByte(), mode.wire.toByte())

    fun parse(payload: ByteArray): Event {
        if (payload.isEmpty()) throw ProtocolFormatException("empty heart rate message")
        return when (val cmd = payload[0].toInt() and 0xFF) {
            CMD_REALTIME_ACK -> Event.Ack(if (payload.size > 1) payload[1].toInt() and 0xFF else null)
            CMD_SLEEP -> {
                if (payload.size < 2) throw ProtocolFormatException("sleep event without a state")
                when (payload[1].toInt()) {
                    0x01 -> Event.FellAsleep
                    0x00 -> Event.WokeUp
                    else -> Event.Other(cmd)
                }
            }
            else -> Event.Other(cmd)
        }
    }

    /**
     * Beats per minute from a Heart Rate Measurement value, or null for any form other than
     * `00 | bpm`. The value is passed on as sent, 0 included; the driver decides what is plausible.
     */
    fun parseMeasurement(value: ByteArray): Int? =
        if (value.size == 2 && value[0].toInt() == 0) value[1].toInt() and 0xFF else null
}

/**
 * Live steps on chunked endpoint `0x0016`. CONFIRMED-SOURCE: constants
 * `J/devices/huami/Huami2021Service.java:49-56`; handling `ZeppOsSupport.java:604-609, 1564-1588`;
 * the 13-byte record `J/service/devices/huami/HuamiSupport.java:2419-2435`.
 *
 * * Request today's steps: `03`; reply `04 | status | record` (15 bytes in all).
 * * Turn live updates on or off: `05 | 01/00`; acknowledged with `06 | status | enabled`.
 * * Live update: `07 | record` (14 bytes in all).
 * * Record: byte 0 unknown, bytes 1-2 = steps (u16 LE); the other 10 bytes are not read by GB.
 *   GB passes the value on as the day's running step count.
 */
object ZeppOsSteps {
    private const val CMD_GET = 0x03
    private const val CMD_REPLY = 0x04
    private const val CMD_ENABLE_REALTIME = 0x05
    private const val CMD_ENABLE_REALTIME_ACK = 0x06
    private const val CMD_REALTIME = 0x07
    private const val RECORD_BYTES = 13

    sealed interface Event {
        data class Steps(val todaySteps: Int) : Event
        data class RealtimeAck(val status: Int, val enabled: Boolean) : Event
        data class Other(val command: Int) : Event
    }

    val request: ByteArray get() = byteArrayOf(CMD_GET.toByte())

    fun realtime(enabled: Boolean): ByteArray = byteArrayOf(CMD_ENABLE_REALTIME.toByte(), if (enabled) 1 else 0)

    /** GB drops replies and updates of any other length; WearBridge refuses them. */
    fun parse(payload: ByteArray): Event {
        if (payload.isEmpty()) throw ProtocolFormatException("empty steps message")
        return when (val cmd = payload[0].toInt() and 0xFF) {
            CMD_REPLY -> {
                if (payload.size != 2 + RECORD_BYTES) throw ProtocolFormatException("steps reply of ${payload.size} bytes")
                Event.Steps(u16(payload, 2 + 1))
            }
            CMD_REALTIME -> {
                if (payload.size != 1 + RECORD_BYTES) throw ProtocolFormatException("steps update of ${payload.size} bytes")
                Event.Steps(u16(payload, 1 + 1))
            }
            CMD_ENABLE_REALTIME_ACK -> {
                if (payload.size < 3) throw ProtocolFormatException("steps ack too short")
                Event.RealtimeAck(payload[1].toInt() and 0xFF, payload[2].toInt() != 0)
            }
            else -> Event.Other(cmd)
        }
    }
}
