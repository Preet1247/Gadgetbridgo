package dev.wearbridge.core.model

/**
 * Declarative permission policy: which Android permission each feature needs on which API levels.
 * Pure data so it can be unit tested and rendered in the privacy dashboard. Permission names are
 * string constants to keep this module free of Android dependencies.
 */
enum class AppFeature(val title: String, val optional: Boolean) {
    BLUETOOTH("Connect to wearables", optional = false),
    STATUS_NOTIFICATION("Connection status notification", optional = false),
    NOTIFICATION_FORWARDING("Forward phone notifications", optional = true),
    CALL_ALERTS("Incoming call alerts", optional = true),
    CALLER_NAMES("Show caller names from contacts", optional = true),
    RECONNECT_ON_BOOT("Reconnect after phone restart", optional = true),
}

data class PermissionRule(
    val permission: String,
    val feature: AppFeature,
    val minSdk: Int = 1,
    val maxSdk: Int = Int.MAX_VALUE,
    val rationale: String,
    /** Install-time permissions are granted automatically; runtime ones need a user prompt. */
    val runtime: Boolean,
    /** Special access (e.g. notification listener) granted in system settings, not via a prompt. */
    val specialAccess: Boolean = false,
) {
    fun appliesTo(sdk: Int): Boolean = sdk in minSdk..maxSdk
}

object PermissionPolicy {
    const val BLUETOOTH = "android.permission.BLUETOOTH"
    const val BLUETOOTH_ADMIN = "android.permission.BLUETOOTH_ADMIN"
    const val BLUETOOTH_SCAN = "android.permission.BLUETOOTH_SCAN"
    const val BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT"
    const val ACCESS_FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION"
    const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
    const val FOREGROUND_SERVICE = "android.permission.FOREGROUND_SERVICE"
    const val FOREGROUND_SERVICE_CONNECTED_DEVICE = "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE"
    const val READ_PHONE_STATE = "android.permission.READ_PHONE_STATE"
    const val READ_CONTACTS = "android.permission.READ_CONTACTS"
    const val RECEIVE_BOOT_COMPLETED = "android.permission.RECEIVE_BOOT_COMPLETED"
    const val NOTIFICATION_LISTENER = "notification_listener_access"

    /** Android API levels referenced below. */
    private const val S = 31
    private const val R = 30
    private const val TIRAMISU = 33
    private const val P = 28
    private const val UPSIDE_DOWN_CAKE = 34

    val rules: List<PermissionRule> = listOf(
        PermissionRule(BLUETOOTH, AppFeature.BLUETOOTH, maxSdk = R, runtime = false,
            rationale = "Legacy Bluetooth access on Android 11 and older."),
        PermissionRule(BLUETOOTH_ADMIN, AppFeature.BLUETOOTH, maxSdk = R, runtime = false,
            rationale = "Legacy Bluetooth scanning on Android 11 and older."),
        PermissionRule(ACCESS_FINE_LOCATION, AppFeature.BLUETOOTH, maxSdk = R, runtime = true,
            rationale = "Android 11 and older only allow Bluetooth scanning with location permission. WearBridge never reads your location."),
        PermissionRule(BLUETOOTH_SCAN, AppFeature.BLUETOOTH, minSdk = S, runtime = true,
            rationale = "Find nearby wearables. Declared with neverForLocation: scan results are not used to derive location."),
        PermissionRule(BLUETOOTH_CONNECT, AppFeature.BLUETOOTH, minSdk = S, runtime = true,
            rationale = "Connect to and pair with your wearable."),
        PermissionRule(FOREGROUND_SERVICE, AppFeature.BLUETOOTH, minSdk = P, runtime = false,
            rationale = "Keep the connection alive while the app is in the background."),
        PermissionRule(FOREGROUND_SERVICE_CONNECTED_DEVICE, AppFeature.BLUETOOTH, minSdk = UPSIDE_DOWN_CAKE, runtime = false,
            rationale = "Required type for a foreground service that talks to a Bluetooth device (Android 14+)."),
        PermissionRule(POST_NOTIFICATIONS, AppFeature.STATUS_NOTIFICATION, minSdk = TIRAMISU, runtime = true,
            rationale = "Show the connection status notification and find-my-phone alerts."),
        PermissionRule(NOTIFICATION_LISTENER, AppFeature.NOTIFICATION_FORWARDING, runtime = false, specialAccess = true,
            rationale = "Read phone notifications so they can be forwarded to the wearable. Only apps you allow are forwarded."),
        PermissionRule(READ_PHONE_STATE, AppFeature.CALL_ALERTS, runtime = true,
            rationale = "Detect incoming calls to alert you on the wearable."),
        PermissionRule(READ_CONTACTS, AppFeature.CALLER_NAMES, runtime = true,
            rationale = "Show the caller's name instead of the number. Contacts never leave the phone."),
        PermissionRule(RECEIVE_BOOT_COMPLETED, AppFeature.RECONNECT_ON_BOOT, runtime = false,
            rationale = "Reconnect to your wearable after the phone restarts (off by default)."),
    )

    fun rulesFor(feature: AppFeature, sdk: Int): List<PermissionRule> =
        rules.filter { it.feature == feature && it.appliesTo(sdk) }

    fun runtimePermissionsFor(feature: AppFeature, sdk: Int): List<String> =
        rulesFor(feature, sdk).filter { it.runtime && !it.specialAccess }.map { it.permission }
}
