package dev.wearbridge.app.notifications

import android.annotation.SuppressLint
import android.app.Notification
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.wearbridge.app.WearBridgeApp
import dev.wearbridge.core.model.CallFeature
import dev.wearbridge.core.model.CallState
import dev.wearbridge.core.model.IncomingCall
import dev.wearbridge.core.model.NotificationFeature
import dev.wearbridge.core.model.WearNotification
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Receives phone notifications (only after the user grants notification access) and forwards the
 * ones they allowed. Content is personal data: it is sent to the wearable and never logged or stored.
 */
class WearBridgeNotificationListener : NotificationListenerService() {
    private val container get() = (application as WearBridgeApp).container

    /** wearable id -> notification key, for dismissals from the wearable. Bounded. */
    private val forwarded = object : LinkedHashMap<Int, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String>?) = size > 256
    }

    /** Last forwarded content per key, to avoid re-sending identical updates. */
    private val lastContent = ConcurrentHashMap<String, Int>()
    private var activeCallKey: String? = null

    override fun onListenerConnected() {
        instance = this
        container.phone.onNotificationAccessChanged(true)
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        container.phone.onNotificationAccessChanged(false)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val n = describe(sbn)
        val c = container
        c.appScope.launch(serial) {
            val settings = c.settings.current()
            val decision = NotificationRules.decide(
                n, packageName, settings.forwardNotifications, settings.callAlerts,
                c.database.notificationApps().isEnabled(n.packageName), settings.forwardAllAppsByDefault,
            )
            when (decision) {
                Decision.INCOMING_CALL -> {
                    if (activeCallKey == n.key) return@launch
                    activeCallKey = n.key
                    c.deviceManager.readyFeatures(CallFeature::class).forEach { (_, f) ->
                        runCatching { f.setCallState(IncomingCall(callerName = n.title, callerNumber = null), CallState.RINGING) }
                    }
                }
                Decision.FORWARD -> {
                    val hash = (n.title to n.text).hashCode()
                    if (lastContent.put(n.key, hash) == hash) return@launch
                    val id = NotificationRules.wearId(n.key)
                    synchronized(forwarded) { forwarded[id] = n.key }
                    val wear = WearNotification(
                        id = id,
                        sourcePackage = n.packageName,
                        sourceAppName = appLabel(n.packageName),
                        title = n.title.orEmpty(),
                        body = n.text.orEmpty(),
                        postedAtEpochMs = sbn.postTime,
                        category = NotificationRules.category(n),
                    )
                    c.deviceManager.readyFeatures(NotificationFeature::class).forEach { (_, f) ->
                        runCatching { f.sendNotification(wear) }
                    }
                }
                Decision.IGNORE -> {
                    // A call notification that is no longer "incoming" means the call was answered.
                    if (n.key == activeCallKey && !NotificationRules.isIncomingCall(n)) endCall(CallState.ANSWERED)
                }
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        val key = sbn.key
        val c = container
        c.appScope.launch(serial) {
            if (key == activeCallKey) {
                endCall(CallState.ENDED)
                return@launch
            }
            if (lastContent.remove(key) == null) return@launch
            val id = NotificationRules.wearId(key)
            synchronized(forwarded) { forwarded.remove(id) }
            c.deviceManager.readyFeatures(NotificationFeature::class).forEach { (_, f) ->
                runCatching { f.removeNotification(id) }
            }
        }
    }

    private suspend fun endCall(state: CallState) {
        activeCallKey = null
        container.deviceManager.readyFeatures(CallFeature::class).forEach { (_, f) ->
            runCatching { f.setCallState(null, state) }
        }
    }

    /** Dismisses the phone notification that was forwarded with [wearId] (user dismissed it on the wearable). */
    fun dismissFromWearable(wearId: Int) {
        val key = synchronized(forwarded) { forwarded.remove(wearId) } ?: return
        lastContent.remove(key)
        runCatching { cancelNotification(key) }
    }

    private fun appLabel(pkg: String): String = runCatching {
        val pm = packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun describe(sbn: StatusBarNotification): PostedNotification {
        val notification = sbn.notification
        val extras = notification.extras
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT)
        // EXTRA_CALL_TYPE became public in API 34, but Notification.CallStyle (API 31) already writes the
        // same key, "android.callType": checked in the Android 12 framework bytecode (android-all
        // 12-robolectric-7732740, Notification$CallStyle). Reading a key that is absent is harmless.
        @SuppressLint("InlinedApi")
        val callType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && extras.containsKey(Notification.EXTRA_CALL_TYPE)) {
            extras.getInt(Notification.EXTRA_CALL_TYPE)
        } else {
            null
        }
        return PostedNotification(
            key = sbn.key,
            packageName = sbn.packageName,
            category = notification.category,
            isOngoing = sbn.isOngoing,
            isGroupSummary = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0,
            isLocalOnly = notification.flags and Notification.FLAG_LOCAL_ONLY != 0,
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            text = text?.toString(),
            callType = callType,
            hasFullScreenIntent = notification.fullScreenIntent != null,
        )
    }

    companion object {
        /** Notifications are handled one at a time, in order. */
        private val serial = Dispatchers.Default.limitedParallelism(1)

        @Volatile
        var instance: WearBridgeNotificationListener? = null
            private set
    }
}
