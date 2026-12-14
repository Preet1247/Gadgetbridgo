package dev.wearbridge.core.model

/** Connection lifecycle of a single device, as exposed to the UI. */
sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data object Connecting : ConnectionState
    data object DiscoveringServices : ConnectionState
    data object Authenticating : ConnectionState
    data object Initializing : ConnectionState
    data object Ready : ConnectionState

    /** Waiting before an automatic reconnect attempt. */
    data class WaitingToReconnect(val attempt: Int, val delayMs: Long) : ConnectionState
    data class Failed(val error: ConnectionError) : ConnectionState

    val isActive: Boolean
        get() = this is Connecting || this is DiscoveringServices || this is Authenticating || this is Initializing
}

/**
 * User-meaningful connection errors. Raw Bluetooth status codes are kept in [detail] for the debug
 * console, but the UI shows [title] / [hint].
 */
sealed class ConnectionError(val title: String, val hint: String, open val detail: String? = null) {
    data class BluetoothOff(override val detail: String? = null) :
        ConnectionError("Bluetooth is off", "Turn on Bluetooth and try again.")

    data class PermissionMissing(val permission: String) :
        ConnectionError(
            "Permission needed",
            "WearBridge needs the \"Nearby devices\" permission to talk to your wearable.",
            permission,
        )

    data class DeviceNotFound(override val detail: String? = null) :
        ConnectionError(
            "Device not found",
            "Make sure the wearable is nearby, awake, and not connected to another phone app.",
        )

    data class Timeout(val operation: String) :
        ConnectionError(
            "The device stopped responding",
            "Move the wearable closer to the phone and retry. If this keeps happening, restart Bluetooth.",
            operation,
        )

    data class GattError(val status: Int, override val detail: String? = null) :
        ConnectionError(
            "Bluetooth connection error",
            "The connection dropped unexpectedly. Retrying usually helps; toggling Bluetooth can clear a stuck stack.",
        )

    /** An established connection dropped (out of range, Bluetooth toggled, watch rebooted). */
    data class LinkLost(override val detail: String? = null) :
        ConnectionError(
            "Connection lost",
            "The wearable went out of range or Bluetooth was interrupted. WearBridge reconnects automatically when it is back.",
        )

    data class AuthKeyMissing(override val detail: String? = null) :
        ConnectionError(
            "Authentication key required",
            "This model only accepts connections from apps that know its pairing key. Enter the key for your own device in device settings.",
        )

    data class AuthFailed(override val detail: String? = null) :
        ConnectionError(
            "Authentication failed",
            "The device rejected the key. Check that the key belongs to this device and was entered correctly; re-pairing in the vendor app changes the key.",
        )

    data class ProtocolError(override val detail: String) :
        ConnectionError(
            "Unexpected response from device",
            "The device sent data WearBridge does not understand. Enable protocol debugging and report the (redacted) log.",
        )

    data class Unsupported(override val detail: String) :
        ConnectionError("Not supported", "This device or firmware is not supported yet.")
}
