package dev.wearbridge.device.xiaomi.proto

import dev.wearbridge.core.model.Alarm
import dev.wearbridge.core.model.BatteryInfo
import dev.wearbridge.core.model.ChargingState
import dev.wearbridge.core.model.DeviceInfo
import dev.wearbridge.core.model.IncomingCall
import dev.wearbridge.core.model.DeviceEvent
import dev.wearbridge.core.model.MusicAction
import dev.wearbridge.core.model.MusicState
import dev.wearbridge.core.model.WearNotification
import dev.wearbridge.core.protocol.proto.ProtoMessage
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Typed builders/parsers for the subset of Xiaomi commands WearBridge implements. Field numbers and
 * subtypes are taken from Gadgetbridge's xiaomi.proto and Xiaomi*Service classes (snapshot a0948ee);
 * see BLUETOOTH_PROTOCOLS.md for the reliability of each.
 */
object XiaomiMessages {
    // ---- Auth (type 1) -------------------------------------------------------------------------
    object Auth {
        const val CMD_SEND_USERID = 5
        const val CMD_NONCE = 26
        const val CMD_AUTH = 27

        // Auth.* fields
        const val USER_ID = 7
        const val STATUS = 8
        const val PHONE_NONCE = 30
        const val WATCH_NONCE = 31
        const val AUTH_STEP3 = 32

        fun nonceRequest(phoneNonce: ByteArray) = XiaomiCommand.of(CommandType.AUTH, CMD_NONCE, XiaomiCommand.AUTH) {
            message(PHONE_NONCE) { bytes(1, phoneNonce) }
        }

        fun step3(encryptedNonces: ByteArray, encryptedDeviceInfo: ByteArray) =
            XiaomiCommand.of(CommandType.AUTH, CMD_AUTH, XiaomiCommand.AUTH) {
                message(AUTH_STEP3) {
                    bytes(1, encryptedNonces)
                    bytes(2, encryptedDeviceInfo)
                }
            }

        /** AuthDeviceInfo: unknown1 = 0, phoneApiLevel (float), phoneName, unknown3 = 224, region. */
        fun deviceInfo(apiLevel: Int, phoneName: String, region: String): ByteArray =
            dev.wearbridge.core.protocol.proto.proto {
                int(1, 0)
                float(2, apiLevel.toFloat())
                string(3, phoneName)
                int(4, 224)
                string(5, region)
            }

        /**
         * Clear-text handshake used on the unencrypted BLE UUID sets: (1,5) with `auth.userId(7)`
         * (GB XiaomiAuthService.java:99-111). The id is passed as ASCII digits; a protobuf string is
         * length-delimited like bytes, so no String copy of the credential is made.
         */
        fun userIdRequest(userIdAscii: ByteArray) = XiaomiCommand.of(CommandType.AUTH, CMD_SEND_USERID, XiaomiCommand.AUTH) {
            bytes(USER_ID, userIdAscii)
        }

        /** `auth.status(8)` of a (1,5) reply; GB treats 1 as success (XiaomiAuthService.java:148-151). */
        fun parseStatus(cmd: XiaomiCommand): Int? = cmd.section(XiaomiCommand.AUTH)?.int(STATUS)

        data class WatchNonce(val nonce: ByteArray, val hmac: ByteArray)

        fun parseWatchNonce(cmd: XiaomiCommand): WatchNonce? {
            val wn = cmd.section(XiaomiCommand.AUTH)?.message(WATCH_NONCE) ?: return null
            return WatchNonce(wn.bytes(1) ?: return null, wn.bytes(2) ?: return null)
        }
    }

    // ---- System (type 2) -----------------------------------------------------------------------
    object System {
        const val CMD_BATTERY = 1
        const val CMD_DEVICE_INFO = 2
        const val CMD_CLOCK = 3
        const val CMD_FIND_PHONE = 17
        const val CMD_FIND_WATCH = 18

        // System.* fields
        private const val POWER = 2
        private const val DEVICE_INFO = 3
        private const val CLOCK = 4
        private const val FIND_DEVICE = 5

        fun request(subtype: Int) = XiaomiCommand(CommandType.SYSTEM, subtype)

        fun parseBattery(cmd: XiaomiCommand): BatteryInfo? {
            val battery = cmd.section(XiaomiCommand.SYSTEM)?.message(POWER)?.message(1) ?: return null
            val level = battery.int(1) ?: return null
            val state = when (battery.int(2)) {
                1 -> ChargingState.CHARGING
                2, 3 -> ChargingState.DISCHARGING
                else -> ChargingState.UNKNOWN
            }
            return BatteryInfo(level.coerceIn(0, 100), state)
        }

        fun parseDeviceInfo(cmd: XiaomiCommand): DeviceInfo? {
            val info = cmd.section(XiaomiCommand.SYSTEM)?.message(DEVICE_INFO) ?: return null
            return DeviceInfo(model = info.string(4), serialNumber = info.string(1), firmwareVersion = info.string(2))
        }

        /**
         * Clock: date{year, month, day}, time{hour, minute, second, ms}, timezone{zoneOffset (sint32,
         * 15-minute blocks), dstOffset (sint32, 15-minute blocks), name}, isNot24hour.
         */
        fun setClock(now: Instant, zone: ZoneId, use24h: Boolean): XiaomiCommand {
            val local = LocalDateTime.ofInstant(now, zone)
            val rules = zone.rules
            val totalOffsetSec = rules.getOffset(now).totalSeconds
            val dstSec = rules.getDaylightSavings(now).seconds.toInt()
            val standardSec = totalOffsetSec - dstSec
            return XiaomiCommand.of(CommandType.SYSTEM, CMD_CLOCK, XiaomiCommand.SYSTEM) {
                message(CLOCK) {
                    message(1) { int(1, local.year); int(2, local.monthValue); int(3, local.dayOfMonth) }
                    message(2) {
                        int(1, local.hour); int(2, local.minute); int(3, local.second); int(4, local.nano / 1_000_000)
                    }
                    message(3) {
                        sint(1, (standardSec / 60 / 15).toLong())
                        sint(2, (dstSec / 60 / 15).toLong())
                        string(3, zone.id)
                    }
                    bool(4, !use24h)
                }
            }
        }

        /** Find watch: findDevice = 0 starts, 1 stops. */
        fun findWatch(start: Boolean) = XiaomiCommand.of(CommandType.SYSTEM, CMD_FIND_WATCH, XiaomiCommand.SYSTEM) {
            int(FIND_DEVICE, if (start) 0 else 1)
        }

        /** Tells the watch the phone was found (stops its find-phone UI). */
        fun findPhoneStopped() = XiaomiCommand.of(CommandType.SYSTEM, CMD_FIND_PHONE, XiaomiCommand.SYSTEM) {
            int(FIND_DEVICE, 1)
        }

        /** From watch: findDevice 0 = start ringing, otherwise stop. Null if malformed. */
        fun parseFindPhone(cmd: XiaomiCommand): Boolean? =
            cmd.section(XiaomiCommand.SYSTEM)?.int(FIND_DEVICE)?.let { it == 0 }
    }

    // ---- Notifications (type 7) ----------------------------------------------------------------
    object Notification {
        const val CMD_SEND = 0
        const val CMD_DISMISS = 1
        const val CMD_CALL_REJECT = 2
        const val CMD_CALL_IGNORE = 5

        private const val NOTIFICATION2 = 3
        private const val DISMISS = 4
        private val TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

        /** Notification3: package=1, appName=2, title=3, unknown4=4, body=5, timestamp=6, id=7, isCall=8. */
        fun send(n: WearNotification, zone: ZoneId) = XiaomiCommand.of(CommandType.NOTIFICATION, CMD_SEND, XiaomiCommand.NOTIFICATION) {
            message(NOTIFICATION2) {
                message(1) {
                    string(1, n.sourcePackage)
                    string(2, n.sourceAppName.ifEmpty { "UNKNOWN" })
                    if (n.title.isNotEmpty()) string(3, n.title)
                    string(4, "")
                    if (n.body.isNotEmpty()) string(5, n.body)
                    string(6, TIMESTAMP.format(LocalDateTime.ofInstant(Instant.ofEpochMilli(n.postedAtEpochMs), zone)))
                    int(7, n.id)
                }
            }
        }

        fun dismiss(id: Int, sourcePackage: String) = XiaomiCommand.of(CommandType.NOTIFICATION, CMD_DISMISS, XiaomiCommand.NOTIFICATION) {
            message(DISMISS) { message(1) { int(1, id); string(2, sourcePackage) } }
        }

        fun incomingCall(call: IncomingCall, nowEpochMs: Long, zone: ZoneId) =
            XiaomiCommand.of(CommandType.NOTIFICATION, CMD_SEND, XiaomiCommand.NOTIFICATION) {
                message(NOTIFICATION2) {
                    message(1) {
                        string(1, "phone")
                        string(2, "phone")
                        string(3, call.callerName ?: call.callerNumber ?: "?")
                        string(4, "")
                        call.callerNumber?.let { string(5, it) }
                        string(6, TIMESTAMP.format(LocalDateTime.ofInstant(Instant.ofEpochMilli(nowEpochMs), zone)))
                        int(7, 0)
                        bool(8, true)
                        bool(11, false) // replies (SMS) not supported: WearBridge has no SMS permission
                    }
                }
            }

        fun callEnded() = XiaomiCommand.of(CommandType.NOTIFICATION, CMD_DISMISS, XiaomiCommand.NOTIFICATION) {
            message(DISMISS) { message(1) { int(1, 0); string(2, "phone") } }
        }

        /** Notification ids the watch reports as dismissed. */
        fun parseDismissedIds(cmd: XiaomiCommand): List<Int> =
            cmd.section(XiaomiCommand.NOTIFICATION)?.message(DISMISS)?.messages(1)?.mapNotNull { it.int(1) } ?: emptyList()
    }

    // ---- Schedule / alarms (type 17) -----------------------------------------------------------
    object Schedule {
        const val CMD_ALARMS_GET = 0
        const val CMD_ALARMS_CREATE = 1
        const val CMD_ALARMS_EDIT = 2
        const val CMD_ALARMS_DELETE = 4

        private const val ALARMS = 1
        private const val CREATE_ALARM = 2
        private const val EDIT_ALARM = 3
        private const val ACK_ID = 4
        private const val DELETE_ALARM = 5

        private const val REPEAT_ONCE = 0
        private const val REPEAT_DAILY = 1
        private const val REPEAT_WEEKLY = 5
        private const val SMART = 1
        private const val NORMAL = 2

        data class AlarmList(val alarms: List<Alarm>, val maxAlarms: Int?)

        fun getAlarms() = XiaomiCommand(CommandType.SCHEDULE, CMD_ALARMS_GET)

        private fun dev.wearbridge.core.protocol.proto.ProtoWriter.details(a: Alarm) {
            message(2) { int(1, a.hour); int(2, a.minute) }
            when (a.repeatDays) {
                0 -> int(3, REPEAT_ONCE)
                0x7F -> int(3, REPEAT_DAILY)
                else -> { int(3, REPEAT_WEEKLY); int(4, a.repeatDays) }
            }
            bool(5, a.enabled)
            int(7, if (a.smartWakeup) SMART else NORMAL)
        }

        fun create(a: Alarm) = XiaomiCommand.of(CommandType.SCHEDULE, CMD_ALARMS_CREATE, XiaomiCommand.SCHEDULE) {
            message(CREATE_ALARM) { details(a) }
        }

        fun edit(a: Alarm): XiaomiCommand {
            val id = requireNotNull(a.id) { "Editing requires a device alarm id" }
            return XiaomiCommand.of(CommandType.SCHEDULE, CMD_ALARMS_EDIT, XiaomiCommand.SCHEDULE) {
                message(EDIT_ALARM) { int(1, id); message(2) { details(a) } }
            }
        }

        fun delete(ids: List<Int>) = XiaomiCommand.of(CommandType.SCHEDULE, CMD_ALARMS_DELETE, XiaomiCommand.SCHEDULE) {
            message(DELETE_ALARM) { ids.forEach { int(1, it) } }
        }

        fun parseAckId(cmd: XiaomiCommand): Int? = cmd.section(XiaomiCommand.SCHEDULE)?.int(ACK_ID)

        fun parseAlarms(cmd: XiaomiCommand): AlarmList? {
            val alarms = cmd.section(XiaomiCommand.SCHEDULE)?.message(ALARMS) ?: return null
            val list = alarms.messages(1).mapNotNull { parseAlarm(it) }
            return AlarmList(list, alarms.int(2))
        }

        private fun parseAlarm(m: ProtoMessage): Alarm? {
            val id = m.int(1) ?: return null
            val d = m.message(2) ?: return null
            val time = d.message(2) ?: return null
            val repeat = when (d.int(3)) {
                REPEAT_DAILY -> 0x7F
                REPEAT_WEEKLY -> (d.int(4) ?: 0) and 0x7F
                else -> 0
            }
            return Alarm(
                id = id,
                hour = (time.int(1) ?: 0).coerceIn(0, 23),
                minute = (time.int(2) ?: 0).coerceIn(0, 59),
                enabled = d.bool(5) ?: false,
                repeatDays = repeat,
                smartWakeup = d.int(7) == SMART,
            )
        }
    }

    // ---- Music (type 18) -----------------------------------------------------------------------
    object Music {
        const val CMD_MUSIC_GET = 0
        const val CMD_MUSIC_SEND = 1
        const val CMD_MUSIC_BUTTON = 2

        /** MusicInfo: state(0 stopped, 1 playing, 2 paused)=1, volume=2, track=4, artist=5, position=6, duration=7 (seconds). */
        fun state(s: MusicState) = XiaomiCommand.of(CommandType.MUSIC, CMD_MUSIC_SEND, XiaomiCommand.MUSIC) {
            message(1) {
                int(1, if (s.playing) 1 else if (s.title != null) 2 else 0)
                s.volumePercent?.let { int(2, it.coerceIn(0, 100)) }
                s.title?.let { string(4, it) }
                s.artist?.let { string(5, it) }
                s.positionMs?.let { int(6, (it / 1000).toInt()) }
                s.durationMs?.let { int(7, (it / 1000).toInt()) }
            }
        }

        /**
         * MediaKey: key=1 (0 play, 1 pause, 3 previous, 4 next, 5 volume), volume=2.
         * For key 5 the volume field is the volume the watch asks for; Gadgetbridge compares it with
         * the phone's current volume to choose up or down (XiaomiMusicService.java:88-97). An absent
         * field reads as 0 there (protobuf default), so it means "down"; the same is done here.
         */
        fun parseButton(cmd: XiaomiCommand): DeviceEvent? {
            val key = cmd.section(XiaomiCommand.MUSIC)?.message(2) ?: return null
            return when (key.int(1)) {
                0 -> DeviceEvent.MusicControl(MusicAction.PLAY)
                1 -> DeviceEvent.MusicControl(MusicAction.PAUSE)
                3 -> DeviceEvent.MusicControl(MusicAction.PREVIOUS)
                4 -> DeviceEvent.MusicControl(MusicAction.NEXT)
                5 -> DeviceEvent.MusicVolume(key.int(2) ?: 0)
                else -> null
            }
        }
    }

    // ---- Health (type 8): realtime stats only ---------------------------------------------------
    object Health {
        const val CMD_REALTIME_STATS_START = 45
        const val CMD_REALTIME_STATS_STOP = 46
        const val CMD_REALTIME_STATS_EVENT = 47

        private const val REALTIME_STATS = 39

        data class RealtimeStats(val steps: Int?, val calories: Int?, val heartRate: Int?)

        fun realtime(start: Boolean) = XiaomiCommand(CommandType.HEALTH, if (start) CMD_REALTIME_STATS_START else CMD_REALTIME_STATS_STOP)

        fun parseRealtime(cmd: XiaomiCommand): RealtimeStats? {
            val s = cmd.section(XiaomiCommand.HEALTH)?.message(REALTIME_STATS) ?: return null
            return RealtimeStats(steps = s.int(1), calories = s.int(2), heartRate = s.int(4))
        }

        // ---- Activity file fetch (CONFIRMED-SOURCE) -------------------------------------------
        // Subtypes: GB service/devices/xiaomi/services/XiaomiHealthService.java:72-75.
        // Health.* field numbers: GB app/src/main/proto/xiaomi.proto:440, 442, 443 and 484-486.

        /** Both directions: the phone asks for today's file ids, the watch answers with them. */
        const val CMD_ACTIVITY_FETCH_TODAY = 1

        /** Both directions: the phone asks for older file ids, the watch answers with them. */
        const val CMD_ACTIVITY_FETCH_PAST = 2

        /** Phone -> watch: send one file (it arrives on the activity channel). */
        const val CMD_ACTIVITY_FETCH_REQUEST = 3

        /** Phone -> watch: file received; the watch may delete it. */
        const val CMD_ACTIVITY_FETCH_ACK = 5

        /** `bytes activityRequestFileIds = 2`: concatenated 7-byte file ids. */
        const val ACTIVITY_REQUEST_FILE_IDS = 2

        /** `bytes activitySyncAckFileIds = 3`: one 7-byte file id. */
        const val ACTIVITY_SYNC_ACK_FILE_IDS = 3

        /** `ActivitySyncRequestToday activitySyncRequestToday = 5` with `uint32 unknown1 = 1`. */
        const val ACTIVITY_SYNC_REQUEST_TODAY = 5

        /**
         * (8,1) with `activitySyncRequestToday{unknown1 = 0}` ("official app sends 0, but sometimes 1?").
         * GB: XiaomiHealthService.java:788-800.
         */
        fun activityFetchToday() = XiaomiCommand.of(CommandType.HEALTH, CMD_ACTIVITY_FETCH_TODAY, XiaomiCommand.HEALTH) {
            message(ACTIVITY_SYNC_REQUEST_TODAY) { int(1, 0) }
        }

        /** (8,2) without payload. GB: XiaomiHealthService.java:802-810. */
        fun activityFetchPast() = XiaomiCommand(CommandType.HEALTH, CMD_ACTIVITY_FETCH_PAST)

        /** (8,3) with one file id. GB: XiaomiHealthService.java:812-823. */
        fun activityFetchRequest(fileId: ByteArray) =
            XiaomiCommand.of(CommandType.HEALTH, CMD_ACTIVITY_FETCH_REQUEST, XiaomiCommand.HEALTH) { bytes(ACTIVITY_REQUEST_FILE_IDS, fileId) }

        /** (8,5) with one file id. GB: XiaomiHealthService.java:825-836. */
        fun activityFetchAck(fileId: ByteArray) =
            XiaomiCommand.of(CommandType.HEALTH, CMD_ACTIVITY_FETCH_ACK, XiaomiCommand.HEALTH) { bytes(ACTIVITY_SYNC_ACK_FILE_IDS, fileId) }

        /**
         * File ids in a (8,1) or (8,2) reply; empty when the field is absent (GB reads the protobuf
         * default, an empty ByteString: XiaomiHealthService.java:134-137).
         */
        fun parseActivityFileIds(cmd: XiaomiCommand): ByteArray =
            cmd.section(XiaomiCommand.HEALTH)?.bytes(ACTIVITY_REQUEST_FILE_IDS) ?: ByteArray(0)
    }
}
