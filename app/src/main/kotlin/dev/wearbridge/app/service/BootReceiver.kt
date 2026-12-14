package dev.wearbridge.app.service

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import dev.wearbridge.app.WearBridgeApp

/**
 * Restarts the connection after a reboot. The component is disabled in the manifest and only
 * enabled while the user has "Reconnect after restart" turned on, so by default WearBridge is never
 * woken at boot. Application.onCreate only loads the saved devices; this connects them and starts
 * the foreground service (connectedDevice services may be started from BOOT_COMPLETED).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        (context.applicationContext as WearBridgeApp).container.deviceManager.connectSaved()
        ConnectionService.start(context)
    }

    companion object {
        fun setEnabled(context: Context, enabled: Boolean) {
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, BootReceiver::class.java),
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
    }
}
