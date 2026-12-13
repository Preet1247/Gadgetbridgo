package dev.wearbridge.core.model

fun interface SecretProvider {
    /** Returns the secret for [address] under [name], or null if the user has not provided one. */
    suspend fun secret(address: String, name: String): ByteArray?
}

/** Sink for protocol debug events. Implementations must apply redaction (see [Sensitivity]). */
fun interface ProtocolLogSink {
    fun log(event: ProtocolEvent)

    companion object {
        val NONE = ProtocolLogSink { }
    }
}

enum class Direction { TX, RX, INTERNAL }

/** How sensitive the payload of a protocol event is. Controls what the debug console may display. */
enum class Sensitivity {
    /** Safe to show raw bytes (e.g. battery level request). */
    PUBLIC,

    /** Personal data (notifications, health, contacts): show size/type only. */
    PERSONAL,

    /** Authentication material: never show bytes, not even in debug builds. */
    SECRET,
}

data class ProtocolEvent(
    val timestampMs: Long,
    val deviceAddress: String,
    val direction: Direction,
    val channel: String,
    val summary: String,
    val sizeBytes: Int? = null,
    val sensitivity: Sensitivity = Sensitivity.PERSONAL,
    /** Raw payload; consumers must only display it when [sensitivity] is [Sensitivity.PUBLIC]. */
    val payload: ByteArray? = null,
    val durationMs: Long? = null,
    val isError: Boolean = false,
) {
    /** Payload that may be displayed, after redaction. */
    val displayablePayload: ByteArray? get() = if (sensitivity == Sensitivity.PUBLIC) payload else null

    override fun equals(other: Any?): Boolean = other is ProtocolEvent && other.timestampMs == timestampMs &&
        other.deviceAddress == deviceAddress && other.direction == direction && other.channel == channel &&
        other.summary == summary && other.sizeBytes == sizeBytes && other.sensitivity == sensitivity &&
        other.payload.contentEqualsNullable(payload) && other.durationMs == durationMs && other.isError == isError

    override fun hashCode(): Int = listOf(timestampMs, deviceAddress, direction, channel, summary, sizeBytes, sensitivity)
        .hashCode() * 31 + (payload?.contentHashCode() ?: 0)
}

private fun ByteArray?.contentEqualsNullable(other: ByteArray?): Boolean =
    if (this == null) other == null else other != null && contentEquals(other)
