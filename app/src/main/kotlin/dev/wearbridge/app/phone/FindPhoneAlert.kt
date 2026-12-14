package dev.wearbridge.app.phone

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.wearbridge.app.WearBridgeApp
import dev.wearbridge.app.service.AppNotifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Rings the phone (alarm stream, so it is audible in silent mode) when the wearable asks for it.
 * Stops after [maxDurationMs], from the notification action, from the app, or from the wearable.
 */
class FindPhoneAlert(
    private val context: Context,
    private val scope: CoroutineScope,
    private val maxDurationMs: Long = 60_000,
) {
    private val _ringing = MutableStateFlow(false)
    val ringing: StateFlow<Boolean> = _ringing.asStateFlow()
    private var player: MediaPlayer? = null
    private var timeout: Job? = null

    /** Called with true when the user stops the alert on the phone (so the wearable can be told). */
    var onStoppedByUser: () -> Unit = {}

    @Synchronized
    fun start() {
        if (_ringing.value) return
        _ringing.value = true
        val uri = RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val mp = MediaPlayer()
        player = try {
            mp.apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                if (uri == null) error("No alarm or ringtone sound configured")
                setDataSource(context, uri)
                isLooping = true
                prepare()
                start()
            }
        } catch (e: Exception) {
            // Missing/unsupported sound: release the native player; the notification still shows.
            runCatching { mp.release() }
            null
        }
        showNotification()
        timeout = scope.launch {
            delay(maxDurationMs)
            stop()
        }
    }

    @Synchronized
    fun stop() {
        if (!_ringing.value) return
        _ringing.value = false
        timeout?.cancel()
        timeout = null
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        NotificationManagerCompat.from(context).cancel(AppNotifications.ID_FIND_PHONE)
    }

    /** User pressed "Found it" in the app or the notification. */
    fun stopByUser() {
        val wasRinging = _ringing.value
        stop()
        if (wasRinging) onStoppedByUser()
    }

    @SuppressLint("MissingPermission") // NotificationManagerCompat checks; posting is skipped without permission.
    private fun showNotification() {
        val nm = NotificationManagerCompat.from(context)
        if (!nm.areNotificationsEnabled()) return
        val stopIntent = PendingIntent.getBroadcast(
            context, 0, Intent(context, FindPhoneStopReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val openIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, 1, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val n = NotificationCompat.Builder(context, AppNotifications.CHANNEL_FIND_PHONE)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Your wearable is looking for this phone")
            .setContentText("Tap \"Found it\" to stop the sound.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Found it", stopIntent)
            .build()
        runCatching { nm.notify(AppNotifications.ID_FIND_PHONE, n) }
    }
}

class FindPhoneStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.applicationContext as? WearBridgeApp)?.container?.findPhone?.stopByUser()
    }
}
