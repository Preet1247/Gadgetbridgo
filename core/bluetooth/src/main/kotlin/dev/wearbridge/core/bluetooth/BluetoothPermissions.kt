package dev.wearbridge.core.bluetooth

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** Runtime checks for the permissions the Bluetooth layer needs, per Android version. */
object BluetoothPermissions {
    /** Permission needed to connect to / bond with devices. */
    val connectPermission: String?
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Manifest.permission.BLUETOOTH_CONNECT else null

    /** Permission needed to discover devices. */
    val scanPermission: String
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Manifest.permission.BLUETOOTH_SCAN
        else Manifest.permission.ACCESS_FINE_LOCATION

    fun canConnect(context: Context): Boolean = connectPermission?.let { granted(context, it) } ?: true

    fun canScan(context: Context): Boolean = granted(context, scanPermission)

    fun granted(context: Context, permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
