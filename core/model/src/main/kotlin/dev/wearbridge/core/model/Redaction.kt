package dev.wearbridge.core.model

/** Helpers to keep identifiers and personal data out of logs. */
object Redaction {
    private val MAC = Regex("^([0-9A-Fa-f]{2}):([0-9A-Fa-f]{2}):([0-9A-Fa-f]{2}):[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}$")

    /** Keeps the vendor prefix (OUI) of a MAC address and masks the device-specific half. */
    fun mac(address: String): String =
        MAC.matchEntire(address)?.let { "${it.groupValues[1]}:${it.groupValues[2]}:${it.groupValues[3]}:XX:XX:XX" }
            ?: "<redacted>"

    /** Shows only the length of a free-text value. */
    fun text(value: String?): String = if (value == null) "null" else "<${value.length} chars>"
}
