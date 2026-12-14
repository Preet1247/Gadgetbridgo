package dev.wearbridge.core.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import dev.wearbridge.core.model.ScanCandidate
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Why a scan could not run. */
class ScanUnavailableException(val reason: Reason) : Exception(reason.name) {
    enum class Reason { NO_ADAPTER, BLUETOOTH_OFF, PERMISSION_MISSING, SCANNER_FAILED }
}

/**
 * Finds nearby wearables. Combines, in one stream of de-duplicated candidates:
 *  - already bonded devices (no radio activity needed),
 *  - BLE advertisements (most Huami/older Xiaomi models),
 *  - Bluetooth Classic inquiry (Xiaomi SPP models such as Smart Band 9 advertise their name this way).
 *
 * Scanning stops when the collector is cancelled; callers should bound it with a timeout to save battery.
 * On Android 12+ the BLUETOOTH_SCAN permission is declared with neverForLocation, so no location is derived.
 */
@SuppressLint("MissingPermission") // Permission is checked when the flow starts.
class BluetoothScanner(context: Context) {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    fun scan(includeClassic: Boolean = true): Flow<List<ScanCandidate>> = callbackFlow {
        val adapter = manager?.adapter ?: throw ScanUnavailableException(ScanUnavailableException.Reason.NO_ADAPTER)
        if (!BluetoothPermissions.canScan(appContext) || !BluetoothPermissions.canConnect(appContext)) {
            throw ScanUnavailableException(ScanUnavailableException.Reason.PERMISSION_MISSING)
        }
        if (!adapter.isEnabled) throw ScanUnavailableException(ScanUnavailableException.Reason.BLUETOOTH_OFF)

        val found = LinkedHashMap<String, ScanCandidate>()
        fun publish(candidate: ScanCandidate) {
            synchronized(found) {
                val previous = found[candidate.address]
                found[candidate.address] = candidate.copy(
                    name = candidate.name ?: previous?.name,
                    rssi = candidate.rssi ?: previous?.rssi,
                    serviceUuids = (previous?.serviceUuids.orEmpty() + candidate.serviceUuids).distinct(),
                    bonded = candidate.bonded || previous?.bonded == true,
                )
                trySend(found.values.toList())
            }
        }

        adapter.bondedDevices.orEmpty().forEach { d ->
            publish(ScanCandidate(d.address, d.name, rssi = null, bonded = true))
        }

        val leCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val d = result.device
                publish(
                    ScanCandidate(
                        address = d.address,
                        name = result.scanRecord?.deviceName ?: d.name,
                        rssi = result.rssi,
                        serviceUuids = result.scanRecord?.serviceUuids.orEmpty().map { it.uuid.toString() },
                        bonded = d.bondState == BluetoothDevice.BOND_BONDED,
                    ),
                )
            }

            override fun onScanFailed(errorCode: Int) {
                close(ScanUnavailableException(ScanUnavailableException.Reason.SCANNER_FAILED))
            }
        }
        val leScanner = adapter.bluetoothLeScanner
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        leScanner?.startScan(null, settings, leCallback)

        val classicReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != BluetoothDevice.ACTION_FOUND) return
                val extra: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                }
                val d = extra ?: return
                val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE)
                publish(
                    ScanCandidate(
                        address = d.address,
                        name = intent.getStringExtra(BluetoothDevice.EXTRA_NAME) ?: d.name,
                        rssi = if (rssi == Short.MIN_VALUE) null else rssi.toInt(),
                        bonded = d.bondState == BluetoothDevice.BOND_BONDED,
                    ),
                )
            }
        }
        if (includeClassic) {
            // ACTION_FOUND is a system broadcast; it must be receivable from the system, hence EXPORTED.
            val filter = IntentFilter(BluetoothDevice.ACTION_FOUND)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(classicReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                appContext.registerReceiver(classicReceiver, filter)
            }
            adapter.startDiscovery()
        }

        awaitClose {
            runCatching { leScanner?.stopScan(leCallback) }
            if (includeClassic) {
                runCatching { adapter.cancelDiscovery() }
                runCatching { appContext.unregisterReceiver(classicReceiver) }
            }
        }
    }
}
