package dev.wearbridge.core.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

enum class AdapterState { UNSUPPORTED, OFF, TURNING_ON, ON, TURNING_OFF }

/** Observes the Bluetooth adapter's on/off state (no permission required for the broadcast). */
class BluetoothAvailability(context: Context) {
    private val appContext = context.applicationContext
    val adapter: BluetoothAdapter? =
        (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    fun current(): AdapterState = when {
        adapter == null -> AdapterState.UNSUPPORTED
        else -> map(adapter.state)
    }

    val state: Flow<AdapterState> = callbackFlow {
        trySend(current())
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(map(intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)))
            }
        }
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            appContext.registerReceiver(receiver, filter)
        }
        awaitClose { appContext.unregisterReceiver(receiver) }
    }.distinctUntilChanged()

    private fun map(state: Int) = when (state) {
        BluetoothAdapter.STATE_ON -> AdapterState.ON
        BluetoothAdapter.STATE_TURNING_ON -> AdapterState.TURNING_ON
        BluetoothAdapter.STATE_TURNING_OFF -> AdapterState.TURNING_OFF
        else -> AdapterState.OFF
    }
}
