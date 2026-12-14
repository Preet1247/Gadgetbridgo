package dev.wearbridge.app.notifications

import dev.wearbridge.core.model.NotificationCategory

/** Platform-independent description of a posted notification (unit-testable). */
data class PostedNotification(
    val key: String,
    val packageName: String,
    val category: String?,
    val isOngoing: Boolean,
    val isGroupSummary: Boolean,
    val isLocalOnly: Boolean,
    val title: String?,
    val text: String?,
    /** Notification.EXTRA_CALL_TYPE on Android 12+ (1 = incoming), or null. */
    val callType: Int?,
    val hasFullScreenIntent: Boolean,
)

enum class Decision { FORWARD, INCOMING_CALL, IGNORE }

object NotificationRules {
    private const val CATEGORY_CALL = "call"
    private const val CATEGORY_MISSED_CALL = "missed_call"
    private const val CALL_TYPE_INCOMING = 1

    /**
     * Decides what to do with a notification. Privacy first: nothing is forwarded unless the user
     * enabled forwarding and allowed the app (or chose "all apps by default").
     */
    fun decide(
        n: PostedNotification,
        ownPackage: String,
        forwardingEnabled: Boolean,
        callAlertsEnabled: Boolean,
        appAllowed: Boolean?,
        allowAllByDefault: Boolean,
    ): Decision {
        if (n.packageName == ownPackage) return Decision.IGNORE
        if (n.category == CATEGORY_CALL) {
            return if (callAlertsEnabled && isIncomingCall(n)) Decision.INCOMING_CALL else Decision.IGNORE
        }
        if (!forwardingEnabled) return Decision.IGNORE
        if (n.isOngoing || n.isGroupSummary || n.isLocalOnly) return Decision.IGNORE
        if (n.title.isNullOrBlank() && n.text.isNullOrBlank()) return Decision.IGNORE
        val allowed = appAllowed ?: allowAllByDefault
        return if (allowed) Decision.FORWARD else Decision.IGNORE
    }

    fun isIncomingCall(n: PostedNotification): Boolean =
        n.category == CATEGORY_CALL && (n.callType == CALL_TYPE_INCOMING || (n.callType == null && n.hasFullScreenIntent))

    fun category(n: PostedNotification): NotificationCategory = when (n.category) {
        "msg" -> NotificationCategory.MESSAGE
        "email" -> NotificationCategory.EMAIL
        "social" -> NotificationCategory.SOCIAL
        "event", "reminder" -> NotificationCategory.CALENDAR
        CATEGORY_MISSED_CALL -> NotificationCategory.MISSED_CALL
        else -> NotificationCategory.GENERIC
    }

    /** Stable positive 31-bit id for the wearable, derived from the notification key. */
    fun wearId(key: String): Int = key.hashCode() and 0x7FFFFFFF
}
