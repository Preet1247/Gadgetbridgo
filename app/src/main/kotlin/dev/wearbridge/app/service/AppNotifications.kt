package dev.wearbridge.app.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

object AppNotifications {
    const val CHANNEL_CONNECTION = "connection"
    const val CHANNEL_FIND_PHONE = "find_phone"
    const val ID_CONNECTION = 1
    const val ID_FIND_PHONE = 2

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_CONNECTION, "Wearable connection", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while WearBridge keeps your wearable connected."
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_FIND_PHONE, "Find my phone", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Shown when your wearable is looking for this phone."
                setSound(null, null) // WearBridge plays the alarm sound itself.
            },
        )
    }
}
