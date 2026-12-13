package dev.wearbridge.device.xiaomi.proto

import dev.wearbridge.core.protocol.proto.ProtoMessage
import dev.wearbridge.core.protocol.proto.ProtoWriter

/**
 * Top-level Xiaomi command envelope (`xiaomi.Command` in Gadgetbridge's xiaomi.proto, snapshot
 * a0948ee): `type = 1`, `subtype = 2`, one service sub-message, `status = 100`.
 *
 * WearBridge keeps the service sub-message as raw protobuf bytes plus its field number and decodes
 * it with the typed helpers in [XiaomiMessages].
 */
data class XiaomiCommand(
    val type: Int,
    val subtype: Int,
    val body: Body? = null,
    val status: Int? = null,
) {
    data class Body(val field: Int, val bytes: ByteArray) {
        val message: ProtoMessage get() = ProtoMessage.parse(bytes)

        override fun equals(other: Any?) = other is Body && field == other.field && bytes.contentEquals(other.bytes)
        override fun hashCode() = field * 31 + bytes.contentHashCode()
    }

    val key: Pair<Int, Int> get() = type to subtype

    fun encode(): ByteArray = ProtoWriter().apply {
        int(FIELD_TYPE, type)
        int(FIELD_SUBTYPE, subtype)
        body?.let { bytes(it.field, it.bytes) }
        status?.let { int(FIELD_STATUS, it) }
    }.toByteArray()

    /** Sub-message for [field], or null when absent. */
    fun section(field: Int): ProtoMessage? = if (body?.field == field) body.message else null

    override fun toString(): String = "XiaomiCommand(type=$type, subtype=$subtype, body=${body?.field}, ${body?.bytes?.size ?: 0} bytes, status=$status)"

    companion object {
        const val FIELD_TYPE = 1
        const val FIELD_SUBTYPE = 2
        const val FIELD_STATUS = 100

        // Command.* sub-message field numbers.
        const val AUTH = 3
        const val SYSTEM = 4
        const val WATCHFACE = 6
        const val NOTIFICATION = 9
        const val HEALTH = 10
        const val WEATHER = 12
        const val CALENDAR = 14
        const val SCHEDULE = 19
        const val MUSIC = 20
        const val PHONEBOOK = 23
        const val DATA_UPLOAD = 24

        private val SECTIONS = setOf(AUTH, SYSTEM, WATCHFACE, NOTIFICATION, HEALTH, WEATHER, CALENDAR, SCHEDULE, MUSIC, PHONEBOOK, DATA_UPLOAD)

        fun decode(bytes: ByteArray): XiaomiCommand {
            val m = ProtoMessage.parse(bytes)
            val type = m.int(FIELD_TYPE) ?: throw dev.wearbridge.core.protocol.bytes.ProtocolFormatException("Command without type")
            val bodyField = m.fields.firstOrNull { it.number in SECTIONS && it.wireType == 2 }
            return XiaomiCommand(
                type = type,
                subtype = m.int(FIELD_SUBTYPE) ?: 0,
                body = bodyField?.let { Body(it.number, it.bytes!!) },
                status = m.int(FIELD_STATUS),
            )
        }

        fun of(type: Int, subtype: Int, field: Int, build: ProtoWriter.() -> Unit) =
            XiaomiCommand(type, subtype, Body(field, ProtoWriter().apply(build).toByteArray()))
    }
}

/** Command types (Command.type) used by WearBridge. Source: GB Xiaomi*Service.COMMAND_TYPE. */
object CommandType {
    const val AUTH = 1
    const val SYSTEM = 2
    const val WATCHFACE = 4
    const val NOTIFICATION = 7
    const val HEALTH = 8
    const val WEATHER = 10
    const val CALENDAR = 12
    const val SCHEDULE = 17
    const val MUSIC = 18
    const val PHONEBOOK = 21
    const val DATA_UPLOAD = 22
}
