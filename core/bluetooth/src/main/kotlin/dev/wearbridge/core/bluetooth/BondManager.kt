package dev.wearbridge.core.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.DeviceException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/**
 * OS-level bonding (pairing) for Bluetooth Classic devices. Xiaomi SPP watches need a bond so the
 * secure RFCOMM socket can be opened; Gadgetbridge does the same (BondingUtil.initiateCorrectBonding).
 */
@SuppressLint("MissingPermission") // Checked in bond().
class BondManager(context: Context) {
    private val appContext = context.applicationContext
    private val adapter get() = (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    fun isBonded(address: String): Boolean = runCatching {
        BluetoothPermissions.canConnect(appContext) && adapter?.getRemoteDevice(address)?.bondState == BluetoothDevice.BOND_BONDED
    }.getOrDefault(false)

    /** Bonds with [address] (the system shows its pairing dialog) and waits until it completes. */
    suspend fun bond(address: String, timeoutMs: Long = 60_000) {
        if (!BluetoothPermissions.canConnect(appContext)) {
            throw DeviceException(ConnectionError.PermissionMissing(BluetoothPermissions.connectPermission ?: "BLUETOOTH"))
        }
        val a = adapter ?: throw DeviceException(ConnectionError.Unsupported("No Bluetooth adapter"))
        if (!a.isEnabled) throw DeviceException(ConnectionError.BluetoothOff())
        val device = a.getRemoteDevice(address)
        if (device.bondState == BluetoothDevice.BOND_BONDED) return

        val result = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val d: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                }
                if (d?.address != device.address) return
                when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)) {
                    BluetoothDevice.BOND_BONDED -> result.complete(true)
                    BluetoothDevice.BOND_NONE -> result.complete(false)
                }
            }
        }
        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            appContext.registerReceiver(receiver, filter)
        }
        try {
            if (BluetoothPermissions.canScan(appContext)) runCatching { a.cancelDiscovery() }
            if (device.bondState != BluetoothDevice.BOND_BONDING && !device.createBond()) {
                throw DeviceException(ConnectionError.DeviceNotFound("The system refused to start pairing"))
            }
            val ok = try {
                withTimeout(timeoutMs) { result.await() }
            } catch (e: TimeoutCancellationException) {
                throw DeviceException(ConnectionError.Timeout("Bluetooth pairing"))
            }
            if (!ok) throw DeviceException(ConnectionError.AuthFailed("Pairing was rejected or cancelled"))
        } finally {
            runCatching { appContext.unregisterReceiver(receiver) }
        }
    }
}
