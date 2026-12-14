package dev.wearbridge.testing.simulator

import dev.wearbridge.core.protocol.bytes.ByteWriter
import dev.wearbridge.core.protocol.bytes.toHex
import dev.wearbridge.core.protocol.proto.ProtoMessage
import dev.wearbridge.core.protocol.proto.ProtoWriter
import dev.wearbridge.device.xiaomi.crypto.AesCcm
import dev.wearbridge.device.xiaomi.crypto.XiaomiCrypto
import dev.wearbridge.device.xiaomi.crypto.XiaomiSessionKeys
import dev.wearbridge.device.xiaomi.proto.CommandType
import dev.wearbridge.device.xiaomi.proto.XiaomiCommand
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import kotlin.random.Random

/**
 * Device side of the Xiaomi protobuf services, shared by the SPP ([SimulatedXiaomiWatch]) and BLE
 * ([SimulatedXiaomiBleWatch]) simulators: handshakes, a subset of services, watch-initiated events
 * and the activity file flow. Subclasses frame and deliver the bytes.
 *
 * It is a test double, not a reference: where real firmware behaviour is unknown (e.g. replies to
 * alarm edits) the simulator stays silent, so the phone code must not depend on such replies.
 */
abstract class SimulatedXiaomiWatchBase(
    private val authKey: ByteArray,
    protected val random: Random,
    /** Numeric user id accepted by the clear-text handshake (1,5); null: (1,5) is ignored. */
    private val plaintextUserId: String? = null,
) {
    // ---- Observable device state (for tests and the demo UI) ----
    var batteryLevel: Int = 77
    var charging: Boolean = false
    var firmware: String = "2.3.93-sim"
    var hardwareModel: String = "SIM-0001"
    var serialNumber: String = "SIMULATED0001"
    val maxAlarms = 10
    val alarms = sortedMapOf<Int, ProtoMessage>()
    val receivedNotifications = mutableListOf<ProtoMessage>()
    val dismissedNotifications = mutableListOf<Int>()
    var lastClock: ProtoMessage? = null
        private set
    var findWatchRinging: Boolean = false
        private set
    /** Set when the phone reports it was found (find-phone stop sent by the phone). */
    var phoneReportedFound: Boolean = false
        private set
    var lastMusicInfo: ProtoMessage? = null
        private set
    var realtimeActive: Boolean = false
        private set
    var authenticated: Boolean = false
        private set
    /** Commands (type, subtype) received after authentication, in order. */
    val receivedCommands = mutableListOf<Pair<Int, Int>>()

    /** Activity files stored on the watch, served by the (8,1)/(8,2)/(8,3) fetch flow. */
    val activityFiles = mutableListOf<SimulatedActivityFile>()

    /** Raw bytes appended to the (8,1) id list (e.g. an all-zero "invalid" id). */
    var extraTodayIds: ByteArray = ByteArray(0)

    /** File bytes per activity part (after the 4-byte part header). */
    var activityPartSize: Int = 64

    /** Hex ids the phone requested with (8,3), and acknowledged with (8,5), in order. */
    val requestedActivityIds = mutableListOf<String>()
    val ackedActivityIds = mutableListOf<String>()

    /** `activitySyncRequestToday` of the last (8,1) request. */
    var lastActivityTodayRequest: ProtoMessage? = null
        private set

    /** Decrypted AuthDeviceInfo the phone sent in step 3. */
    var lastAuthDeviceInfo: ProtoMessage? = null
        private set

    /** User id the phone sent in the clear-text handshake (1,5). */
    var lastUserId: String? = null
        private set

    /** If set, the watch ignores everything (simulates an unresponsive device). */
    @Volatile
    var silent: Boolean = false

    protected val lock = Mutex()
    private var phoneNonce: ByteArray? = null
    private var watchNonce: ByteArray? = null

    /** Session keys, named from the phone's point of view (as [XiaomiCrypto.deriveSessionKeys] returns them). */
    protected var keys: XiaomiSessionKeys? = null
        private set

    // ---- Transport hooks ----

    /** Frames [plain] (an encoded command) and delivers it to the phone. Called with [lock] held. */
    protected abstract suspend fun emitCommandFrame(plain: ByteArray, isAuth: Boolean)

    /** Delivers one activity part `total u16 | number u16 | bytes`. Called with [lock] held. */
    protected abstract suspend fun emitActivityPart(payload: ByteArray)

    /** Simulates the watch going out of range: the link drops without the phone closing it. */
    abstract fun dropConnection()

    protected open fun resetSession() {
        authenticated = false
        realtimeActive = false
        keys?.destroy()
        keys = null
    }

    // ---- Watch-initiated events ----
    suspend fun pressFindPhone(start: Boolean = true) = sendCommand(
        XiaomiCommand.of(CommandType.SYSTEM, 17, XiaomiCommand.SYSTEM) { int(5, if (start) 0 else 1) },
    )

    suspend fun pressMusicKey(key: Int, volume: Int? = null) = sendCommand(
        XiaomiCommand.of(CommandType.MUSIC, 2, XiaomiCommand.MUSIC) { message(2) { int(1, key); volume?.let { int(2, it) } } },
    )

    suspend fun requestMusicInfo() = sendCommand(XiaomiCommand(CommandType.MUSIC, 0))

    suspend fun dismissOnWatch(id: Int) = sendCommand(
        XiaomiCommand.of(CommandType.NOTIFICATION, 1, XiaomiCommand.NOTIFICATION) { message(4) { message(1) { int(1, id) } } },
    )

    suspend fun rejectCall() = sendCommand(XiaomiCommand(CommandType.NOTIFICATION, 2))

    suspend fun pushRealtime(heartRate: Int, steps: Int) = sendCommand(
        XiaomiCommand.of(CommandType.HEALTH, 47, XiaomiCommand.HEALTH) { message(39) { int(1, steps); int(2, steps / 25); int(4, heartRate) } },
    )

    suspend fun pushBattery() = sendCommand(batteryReply())

    protected suspend fun sendCommand(cmd: XiaomiCommand) {
        check(cmd.type == CommandType.AUTH || authenticated) { "Watch not authenticated" }
        lock.withLock { sendCommandLocked(cmd) }
    }

    /**
     * Robustness-test hook: sends [plain] as if it were an encoded command, correctly framed and
     * encrypted but not validated, so the phone's handling of malformed protobuf can be exercised.
     */
    suspend fun sendRawCommand(plain: ByteArray) {
        check(authenticated) { "Watch not authenticated" }
        lock.withLock { emitCommandFrame(plain, isAuth = false) }
    }

    protected suspend fun sendCommandLocked(cmd: XiaomiCommand) =
        emitCommandFrame(cmd.encode(), isAuth = cmd.type == CommandType.AUTH)

    // ---- Services ----
    protected suspend fun onCommand(cmd: XiaomiCommand) {
        if (cmd.type == CommandType.AUTH) return onAuth(cmd)
        if (!authenticated) return
        receivedCommands += cmd.key
        when (cmd.key) {
            CommandType.SYSTEM to 1 -> sendCommandLocked(batteryReply())
            CommandType.SYSTEM to 2 -> sendCommandLocked(XiaomiCommand.of(CommandType.SYSTEM, 2, XiaomiCommand.SYSTEM) {
                message(3) { string(1, serialNumber); string(2, firmware); string(3, ""); string(4, hardwareModel) }
            })
            CommandType.SYSTEM to 3 -> lastClock = cmd.section(XiaomiCommand.SYSTEM)?.message(4)
            CommandType.SYSTEM to 18 -> findWatchRinging = cmd.section(XiaomiCommand.SYSTEM)?.int(5) == 0
            CommandType.SYSTEM to 17 -> if (cmd.section(XiaomiCommand.SYSTEM)?.int(5) == 1) phoneReportedFound = true
            CommandType.NOTIFICATION to 0 -> cmd.section(XiaomiCommand.NOTIFICATION)?.message(3)?.message(1)?.let { receivedNotifications += it }
            CommandType.NOTIFICATION to 1 -> cmd.section(XiaomiCommand.NOTIFICATION)?.message(4)?.messages(1)?.forEach { m -> m.int(1)?.let { dismissedNotifications += it } }
            CommandType.SCHEDULE to 0 -> sendCommandLocked(alarmList())
            CommandType.SCHEDULE to 1 -> {
                val details = cmd.section(XiaomiCommand.SCHEDULE)?.bytes(2) ?: return
                if (alarms.size >= maxAlarms) return
                val id = (1..maxAlarms).first { it !in alarms }
                alarms[id] = ProtoMessage.parse(details)
                sendCommandLocked(XiaomiCommand.of(CommandType.SCHEDULE, 1, XiaomiCommand.SCHEDULE) { int(4, id) })
            }
            CommandType.SCHEDULE to 2 -> {
                val edit = cmd.section(XiaomiCommand.SCHEDULE)?.message(3) ?: return
                val id = edit.int(1) ?: return
                if (id in alarms) alarms[id] = ProtoMessage.parse(edit.bytes(2) ?: return)
            }
            CommandType.SCHEDULE to 4 -> cmd.section(XiaomiCommand.SCHEDULE)?.message(5)?.ints(1)?.forEach { alarms.remove(it.toInt()) }
            CommandType.MUSIC to 1 -> lastMusicInfo = cmd.section(XiaomiCommand.MUSIC)?.message(1)
            CommandType.HEALTH to 1 -> {
                lastActivityTodayRequest = cmd.section(XiaomiCommand.HEALTH)?.message(5)
                sendCommandLocked(activityIdList(1, activityFiles.filter { it.inToday }, extraTodayIds))
            }
            CommandType.HEALTH to 2 -> sendCommandLocked(activityIdList(2, activityFiles.filter { it.inPast }, ByteArray(0)))
            CommandType.HEALTH to 3 -> {
                val id = cmd.section(XiaomiCommand.HEALTH)?.bytes(2) ?: return
                requestedActivityIds += id.toHex()
                // Unknown real behaviour for an unknown id: stay silent (the phone times out).
                activityFiles.firstOrNull { it.id.contentEquals(id) }?.let { sendActivityFile(it) }
            }
            CommandType.HEALTH to 5 -> {
                val id = cmd.section(XiaomiCommand.HEALTH)?.bytes(3) ?: return
                ackedActivityIds += id.toHex()
                // INFERRED: an acknowledged file may be deleted by the watch.
                activityFiles.removeAll { it.id.contentEquals(id) }
            }
            CommandType.HEALTH to 45 -> realtimeActive = true
            CommandType.HEALTH to 46 -> realtimeActive = false
        }
    }

    private fun activityIdList(subtype: Int, files: List<SimulatedActivityFile>, extra: ByteArray) =
        XiaomiCommand.of(CommandType.HEALTH, subtype, XiaomiCommand.HEALTH) {
            bytes(2, ByteWriter().apply { files.forEach { bytes(it.id) }; bytes(extra) }.toByteArray())
        }

    /** Sends a file in parts `total u16 | number u16 | bytes` on the activity channel. */
    private suspend fun sendActivityFile(file: SimulatedActivityFile) {
        val content = if (file.fault == ActivityFault.CORRUPT_CRC) {
            file.content.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x5A).toByte() }
        } else {
            file.content
        }
        val parts = content.toList().chunked(activityPartSize) { it.toByteArray() }
        for ((i, part) in parts.withIndex()) {
            if (i == parts.size / 2 && parts.size > 1) {
                when (file.fault) {
                    ActivityFault.STALL_MID_FILE -> return
                    ActivityFault.DROP_LINK_MID_FILE -> return dropConnection()
                    else -> Unit
                }
            }
            emitActivityPart(ByteWriter().u16le(parts.size).u16le(i + 1).bytes(part).toByteArray())
        }
    }

    private fun batteryReply() = XiaomiCommand.of(CommandType.SYSTEM, 1, XiaomiCommand.SYSTEM) {
        message(2) { message(1) { int(1, batteryLevel); int(2, if (charging) 1 else 2) } }
    }

    private fun alarmList() = XiaomiCommand.of(CommandType.SCHEDULE, 0, XiaomiCommand.SCHEDULE) {
        message(1) {
            alarms.forEach { (id, details) ->
                message(1) { int(1, id); bytes(2, details.reencode()) }
            }
            int(2, maxAlarms)
        }
    }

    private suspend fun onAuth(cmd: XiaomiCommand) {
        val auth = cmd.section(XiaomiCommand.AUTH) ?: return
        when (cmd.subtype) {
            5 -> {
                // Clear-text handshake (GB XiaomiAuthService.java:99-111, 148-158). GB only checks for
                // status 1; the status a real watch sends on refusal is UNKNOWN (0 here).
                val expected = plaintextUserId ?: return
                val got = auth.string(7)
                lastUserId = got
                val ok = got == expected
                if (ok) authenticated = true
                sendCommandLocked(XiaomiCommand.of(CommandType.AUTH, 5, XiaomiCommand.AUTH) { int(8, if (ok) 1 else 0) })
            }
            26 -> {
                val pn = auth.message(30)?.bytes(1) ?: return
                val wn = ByteArray(16).also { random.nextBytes(it) }
                phoneNonce = pn; watchNonce = wn
                // Both sides derive the same 64 bytes; names are from the phone's point of view.
                val k = XiaomiCrypto.deriveSessionKeys(authKey, pn, wn)
                keys = k
                val hmac = XiaomiCrypto.hmacSha256(k.decryptionKey, wn, pn)
                sendCommandLocked(XiaomiCommand.of(CommandType.AUTH, 26, XiaomiCommand.AUTH) { message(31) { bytes(1, wn); bytes(2, hmac) } })
            }
            27 -> {
                val step3 = auth.message(32) ?: return
                val k = keys ?: return
                val expected = XiaomiCrypto.hmacSha256(k.encryptionKey, phoneNonce!!, watchNonce!!)
                if (!MessageDigest.isEqual(expected, step3.bytes(1))) return // unknown real behaviour: stay silent
                val info = runCatching {
                    AesCcm(k.encryptionKey, 4).decrypt(XiaomiCrypto.ccmNonce(k.encryptionNonce, 0), step3.bytes(2)!!)
                }.getOrNull() ?: return
                lastAuthDeviceInfo = ProtoMessage.parse(info)
                authenticated = true
                sendCommandLocked(XiaomiCommand(CommandType.AUTH, 27))
            }
        }
    }
}

/** Re-serialises a parsed message (field order preserved). */
internal fun ProtoMessage.reencode(): ByteArray = ProtoWriter().apply {
    fields.forEach { f ->
        when (f.wireType) {
            0 -> int(f.number, f.varint)
            1 -> fixed64(f.number, f.varint)
            2 -> bytes(f.number, f.bytes!!)
            5 -> fixed32(f.number, f.varint.toInt())
        }
    }
}.toByteArray()
