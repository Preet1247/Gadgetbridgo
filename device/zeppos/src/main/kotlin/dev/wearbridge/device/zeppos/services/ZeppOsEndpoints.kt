package dev.wearbridge.device.zeppos.services

import dev.wearbridge.core.model.BatteryInfo
import dev.wearbridge.core.model.ChargingState
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException

/**
 * Chunked-transport endpoints used by the WearBridge Zepp OS driver. CONFIRMED-SOURCE, Gadgetbridge
 * v0.83.0 (`J/` = `app/src/main/java/nodomain/freeyourgadget/gadgetbridge/`):
 * `J/devices/huami/Huami2021Service.java` (connection, find device, battery) and the `ENDPOINT`
 * constant of each `J/service/devices/huami/zeppos/services/ZeppOs*Service.java`.
 * Authentication (`0x0082`) lives in [dev.wearbridge.device.zeppos.auth.ZeppOsAuth].
 */
object ZeppOsEndpoints {
    const val SERVICES = 0x0000
    const val ALARMS = 0x000f
    const val CONNECTION = 0x0015
    const val FIND_DEVICE = 0x001a
    const val MUSIC = 0x001b
    const val HEART_RATE = 0x001d
    const val STEPS = 0x0016
    const val NOTIFICATIONS = 0x001e
    const val BATTERY = 0x0029
}

/**
 * The services list (endpoint `0x0000`): which endpoints this watch has and which of them it wants
 * encrypted. `ZeppOsServicesService.java:32-35, 57-95`.
 */
object ZeppOsServicesList {
    private const val CMD_GET_LIST = 0x03
    private const val CMD_LIST = 0x04

    /** One listed endpoint. [encrypted] is null when the watch sent a flag other than 0 or 1. */
    data class Entry(val endpoint: Int, val encrypted: Boolean?)

    val request: ByteArray get() = byteArrayOf(CMD_GET_LIST.toByte())

    /**
     * Parses `04 | count u16 | count × (endpoint u16, encrypted u8)`. Gadgetbridge only warns about
     * bytes after the last entry; so does WearBridge, by ignoring them. A list cut short is rejected.
     */
    fun parse(payload: ByteArray): List<Entry> {
        if (payload.isEmpty() || payload[0].toInt() != CMD_LIST) {
            throw ProtocolFormatException("not a services list")
        }
        if (payload.size < 3) throw ProtocolFormatException("services list too short")
        val count = u16(payload, 1)
        if (payload.size < 3 + count * 3) {
            throw ProtocolFormatException("services list announces $count entries but has ${payload.size} bytes")
        }
        return List(count) { i ->
            val at = 3 + i * 3
            // AbstractZeppOsService.booleanFromByte: 0 = false, 1 = true, anything else unknown.
            val flag = when (payload[at + 2].toInt()) {
                0 -> false
                1 -> true
                else -> null
            }
            Entry(u16(payload, at), flag)
        }
    }
}

/**
 * Connection endpoint `0x0015`. `ZeppOsSupport.java:1157-1163, 1536-1551`;
 * constants `Huami2021Service.java:89-92`.
 */
object ZeppOsConnection {
    private const val CMD_MTU_REQUEST = 0x01
    private const val CMD_MTU_ANNOUNCE = 0x02
    private const val CMD_PING = 0x03
    private const val CMD_PING_REPLY = 0x04

    sealed interface Event {
        /** The watch's MTU. Gadgetbridge adds 3 to the value on the wire; so does this. */
        data class Mtu(val mtu: Int) : Event

        /** Gadgetbridge's "unknown 3" ("some ping?"); answer with [pingReply]. */
        data object Ping : Event
        data class Other(val command: Int) : Event
    }

    val mtuRequest: ByteArray get() = byteArrayOf(CMD_MTU_REQUEST.toByte())
    val pingReply: ByteArray get() = byteArrayOf(CMD_PING_REPLY.toByte())

    fun parse(payload: ByteArray): Event {
        if (payload.isEmpty()) throw ProtocolFormatException("empty connection message")
        return when (val cmd = payload[0].toInt() and 0xFF) {
            CMD_MTU_ANNOUNCE -> {
                if (payload.size < 3) throw ProtocolFormatException("MTU announcement too short")
                Event.Mtu(u16(payload, 1) + 3)
            }
            CMD_PING -> Event.Ping
            else -> Event.Other(cmd)
        }
    }
}

/**
 * Battery endpoint `0x0029`. Request `03`; reply `04` followed by the 20-byte Huami battery record,
 * of which only the level (record byte 1) and state (record byte 2) are used.
 * `ZeppOsSupport.java:420-424, 1601-1613`; `J/service/devices/huami/HuamiBatteryInfo.java`.
 */
object ZeppOsBattery {
    private const val CMD_REQUEST = 0x03
    private const val CMD_REPLY = 0x04

    val request: ByteArray get() = byteArrayOf(CMD_REQUEST.toByte())

    /**
     * Gadgetbridge reports 50 % when the record is too short ("actually unknown"); WearBridge
     * rejects it instead, and rejects levels outside 0-100.
     */
    fun parse(payload: ByteArray): BatteryInfo {
        if (payload.isEmpty() || payload[0].toInt() != CMD_REPLY) throw ProtocolFormatException("not a battery reply")
        if (payload.size < 3) throw ProtocolFormatException("battery reply too short (${payload.size} bytes)")
        val level = payload[2].toInt()
        if (level !in 0..100) throw ProtocolFormatException("battery level out of range: $level")
        val state = when (if (payload.size > 3) payload[3].toInt() else -1) {
            0 -> ChargingState.DISCHARGING
            1 -> ChargingState.CHARGING
            else -> ChargingState.UNKNOWN
        }
        return BatteryInfo(level, state)
    }
}

/**
 * Find device endpoint `0x001a`, both directions. `ZeppOsSupport.java:287-323, 1455-1497`;
 * constants `Huami2021Service.java:39-47`.
 */
object ZeppOsFindDevice {
    private const val FIND_WATCH_START = 0x03
    private const val FIND_WATCH_ACK = 0x04
    private const val FIND_WATCH_STOP_FROM_PHONE = 0x06
    private const val FIND_WATCH_STOP_FROM_WATCH = 0x07
    private const val FIND_PHONE_START = 0x11
    private const val FIND_PHONE_ACK = 0x12
    private const val FIND_PHONE_STOP_FROM_WATCH = 0x13
    private const val FIND_PHONE_STOP_FROM_PHONE = 0x14
    private const val FIND_PHONE_MODE = 0x15
    private const val SUCCESS = 0x01

    sealed interface Event {
        data object FindWatchAcknowledged : Event
        data object FindWatchStoppedOnWatch : Event

        /** The watch asks the phone to ring. Answer with [findPhoneAck] (the watch waits for it). */
        data object FindPhoneStart : Event
        data object FindPhoneStop : Event

        /** Sent after the ack: `ring` false means vibrate only (Gadgetbridge: "0 to only vibrate, 1 to ring"). */
        data class FindPhoneMode(val ring: Boolean) : Event
        data class Other(val command: Int) : Event
    }

    fun findWatch(start: Boolean): ByteArray =
        byteArrayOf((if (start) FIND_WATCH_START else FIND_WATCH_STOP_FROM_PHONE).toByte())

    val findPhoneAck: ByteArray get() = byteArrayOf(FIND_PHONE_ACK.toByte(), SUCCESS.toByte())

    /** Tells the watch the phone was found (Gadgetbridge `stopFindPhone`). */
    val findPhoneStopped: ByteArray get() = byteArrayOf(FIND_PHONE_STOP_FROM_PHONE.toByte())

    fun parse(payload: ByteArray): Event {
        if (payload.isEmpty()) throw ProtocolFormatException("empty find-device message")
        return when (val cmd = payload[0].toInt() and 0xFF) {
            FIND_WATCH_ACK -> Event.FindWatchAcknowledged
            FIND_WATCH_STOP_FROM_WATCH -> Event.FindWatchStoppedOnWatch
            FIND_PHONE_START -> Event.FindPhoneStart
            FIND_PHONE_STOP_FROM_WATCH -> Event.FindPhoneStop
            FIND_PHONE_MODE -> {
                if (payload.size < 2) throw ProtocolFormatException("find-phone mode without a mode byte")
                Event.FindPhoneMode(ring = payload[1].toInt() == 1)
            }
            else -> Event.Other(cmd)
        }
    }
}

internal fun u16(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

internal fun u32(b: ByteArray, at: Int): Long =
    (0 until 4).fold(0L) { acc, i -> acc or ((b[at + i].toLong() and 0xFF) shl (8 * i)) }
