package dev.wearbridge.app.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.wearbridge.app.WearBridgeApp
import dev.wearbridge.app.devices.DeviceSnapshot
import dev.wearbridge.core.bluetooth.BluetoothPermissions
import dev.wearbridge.core.ui.label
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Foreground service (type connectedDevice) that keeps the process alive while a wearable should
 * stay connected. It does no Bluetooth work itself: [dev.wearbridge.app.devices.DeviceManager] does.
 * It stops itself as soon as no device needs to be kept connected.
 */
class ConnectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val container get() = (application as WearBridgeApp).container

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            scope.launch {
                container.deviceManager.disconnectAll()
                stopSelf()
            }
            return START_NOT_STICKY
        }
        // A null intent is Android restarting this sticky service after killing the process: a
        // connection was wanted before, so the saved devices are connected again.
        val restarting = if (intent == null) container.deviceManager.connectSaved() else null
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        try {
            ServiceCompat.startForeground(this, AppNotifications.ID_CONNECTION, build(container.deviceManager.devices.value), type)
        } catch (e: RuntimeException) {
            // Android 14+: refused if Bluetooth permission was revoked, or if started from the background.
            stopSelf()
            return START_NOT_STICKY
        }
        scope.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
        scope.launch {
            container.deviceManager.devices.collect { list ->
                try {
                    NotificationManagerCompat.from(this@ConnectionService).notify(AppNotifications.ID_CONNECTION, build(list))
                } catch (_: SecurityException) {
                    // Notification permission revoked (Android 13+): the service keeps running without updates.
                }
            }
        }
        scope.launch {
            // After a restart, keepAlive is false until the saved devices' loops have started.
            restarting?.join()
            container.deviceManager.keepAlive.first { !it }
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun build(devices: List<DeviceSnapshot>): Notification {
        val real = devices.filterNot { it.isSimulated }
        val title = when {
            real.isEmpty() -> "WearBridge"
            real.size == 1 -> real[0].alias
            else -> "${real.size} wearables"
        }
        val text = real.joinToString(" · ") { d ->
            val battery = d.batteryPercent?.let { " · $it%" }.orEmpty()
            (if (real.size > 1) "${d.alias}: " else "") + d.state.label() + battery
        }.ifEmpty { "Keeping your wearable connected" }
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ConnectionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, AppNotifications.CHANNEL_CONNECTION)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, "Disconnect", stop)
            .build()
    }

    companion object {
        private const val ACTION_STOP = "dev.wearbridge.app.action.STOP"

        /** Starts the service if Android allows it right now; returns false otherwise. */
        fun start(context: Context): Boolean {
            if (!BluetoothPermissions.canConnect(context)) return false
            return try {
                ContextCompat.startForegroundService(context, Intent(context, ConnectionService::class.java))
                true
            } catch (_: IllegalStateException) {
                false // background start not allowed (Android 12+); DeviceManager still works while the app is open
            } catch (_: SecurityException) {
                false
            }
        }
    }
}
