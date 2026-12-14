package dev.wearbridge.core.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.protocol.engine.OperationQueue
import dev.wearbridge.core.protocol.engine.RetryableLinkException
import dev.wearbridge.core.protocol.transport.BluetoothUuids
import dev.wearbridge.core.protocol.transport.CharacteristicRef
import dev.wearbridge.core.protocol.transport.GattCharacteristicInfo
import dev.wearbridge.core.protocol.transport.GattLink
import dev.wearbridge.core.protocol.transport.GattNotification
import dev.wearbridge.core.protocol.transport.GattServiceInfo
import dev.wearbridge.core.protocol.transport.LinkState
import dev.wearbridge.core.protocol.transport.WriteType
import dev.wearbridge.core.protocol.engine.OperationTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import java.util.UUID

/**
 * BLE GATT link implementing the [GattLink] contract:
 *  - every GATT operation goes through one [OperationQueue] (one outstanding op, per-op timeout),
 *  - each callback completes the outstanding op only if it matches its kind and UUID (stale callbacks
 *    from a timed-out op are ignored instead of completing the next op),
 *  - status 133 / start failures are retried with a fresh BluetoothGatt (close() + reconnect),
 *  - notifications are buffered (single collector), never dropped.
 *
 * Unlike Gadgetbridge's BtLEQueue (untimed CountDownLatch.await), an unanswered operation can never
 * stall the queue.
 */
@SuppressLint("MissingPermission") // connect() checks BLUETOOTH_CONNECT; all other ops require a connection.
class AndroidGattLink(
    private val context: Context,
    private val adapter: BluetoothAdapter,
    override val address: String,
    private val opTimeoutMs: Long = 10_000,
    private val connectTimeoutMs: Long = 30_000,
    queue: OperationQueue? = null,
) : GattLink {
    private val queue = queue ?: OperationQueue()
    private val _state = MutableStateFlow(LinkState.DISCONNECTED)
    override val state: StateFlow<LinkState> = _state.asStateFlow()

    private val notificationChannel = Channel<GattNotification>(Channel.UNLIMITED)
    override val notifications: Flow<GattNotification> = notificationChannel.receiveAsFlow()

    @Volatile override var mtu: Int = 23
        private set

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var pending: Pending? = null

    private enum class Kind { CONNECT, DISCOVER, MTU, READ, WRITE, DESCRIPTOR }

    private class Pending(val kind: Kind, val uuid: UUID?, val result: CompletableDeferred<Any?> = CompletableDeferred())

    // ---------------------------------------------------------------------------------------------

    override suspend fun connect() {
        if (!BluetoothPermissions.canConnect(context)) {
            throw DeviceException(ConnectionError.PermissionMissing(BluetoothPermissions.connectPermission ?: "BLUETOOTH"))
        }
        if (!adapter.isEnabled) throw DeviceException(ConnectionError.BluetoothOff())
        _state.value = LinkState.CONNECTING
        try {
            queue.run<Unit>("connect", connectTimeoutMs, retries = 2, retryDelayMs = 1_000) {
                closeGatt() // status 133 recovery: always start from a fresh client interface
                awaitOp<Unit>(Kind.CONNECT, null) {
                    val device = adapter.getRemoteDevice(address)
                    gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                    gatt != null
                }
            }
            _state.value = LinkState.CONNECTED
        } catch (e: Throwable) {
            closeGatt()
            _state.value = LinkState.DISCONNECTED
            throw e
        }
    }

    override suspend fun discoverServices(): List<GattServiceInfo> = op("discover services", Kind.DISCOVER, null) { g ->
        g.discoverServices()
    }

    override suspend fun requestMtu(mtu: Int): Int = op("request MTU $mtu", Kind.MTU, null) { g -> g.requestMtu(mtu) }

    override suspend fun read(ref: CharacteristicRef): ByteArray = op("read $ref", Kind.READ, ref.characteristic) { g ->
        g.readCharacteristic(characteristic(g, ref))
    }

    override suspend fun write(ref: CharacteristicRef, value: ByteArray, type: WriteType) {
        op<Unit>("write $ref (${value.size} B)", Kind.WRITE, ref.characteristic) { g ->
            val c = characteristic(g, ref)
            val writeType = if (type == WriteType.WITH_RESPONSE) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(c, value, writeType) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                c.writeType = writeType
                @Suppress("DEPRECATION")
                c.value = value
                @Suppress("DEPRECATION")
                g.writeCharacteristic(c)
            }
        }
    }

    override suspend fun setNotifications(ref: CharacteristicRef, enabled: Boolean, indicate: Boolean) {
        op<Unit>("${if (enabled) "enable" else "disable"} notifications $ref", Kind.DESCRIPTOR, BluetoothUuids.CCCD) { g ->
            val c = characteristic(g, ref)
            if (!g.setCharacteristicNotification(c, enabled)) return@op false
            val d = c.getDescriptor(BluetoothUuids.CCCD) ?: throw RetryableLinkException("$ref has no CCCD", -1)
            val value = when {
                !enabled -> BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                indicate -> BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                else -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                d.value = value
                @Suppress("DEPRECATION")
                g.writeDescriptor(d)
            }
        }
    }

    override suspend fun close() {
        _state.value = LinkState.DISCONNECTING
        failPending(RetryableLinkException("link closed", -1))
        closeGatt()
        _state.value = LinkState.DISCONNECTED
    }

    // ---------------------------------------------------------------------------------------------

    private fun characteristic(g: BluetoothGatt, ref: CharacteristicRef): BluetoothGattCharacteristic =
        g.getService(ref.service)?.getCharacteristic(ref.characteristic)
            ?: throw DeviceException(ConnectionError.ProtocolError("Characteristic $ref not found"))

    /**
     * Runs one GATT operation. Android's callbacks carry no request id, so a callback that arrives
     * after its operation timed out would be taken for the next operation of the same kind on the
     * same characteristic. A timeout therefore drops the connection: the device driver reconnects
     * from a clean state instead of continuing with possibly mismatched results.
     */
    private suspend fun <T> op(name: String, kind: Kind, uuid: UUID?, start: (BluetoothGatt) -> Boolean): T =
        try {
            queue.run(name, opTimeoutMs) {
                awaitOp(kind, uuid) {
                    val g = gatt ?: throw DeviceException(ConnectionError.LinkLost("GATT not connected"))
                    start(g)
                }
            }
        } catch (e: OperationTimeoutException) {
            closeGatt()
            _state.value = LinkState.DISCONNECTED
            throw e
        }

    private suspend fun <T> awaitOp(kind: Kind, uuid: UUID?, start: () -> Boolean): T {
        val p = Pending(kind, uuid)
        pending = p
        try {
            if (!start()) throw RetryableLinkException("${kind.name.lowercase()} could not be started", -1)
            @Suppress("UNCHECKED_CAST")
            return p.result.await() as T
        } finally {
            if (pending === p) pending = null
        }
    }

    private fun complete(kind: Kind, uuid: UUID?, value: Any?, status: Int) {
        val p = pending ?: return
        if (p.kind != kind || (p.uuid != null && p.uuid != uuid)) return // stale or unrelated callback
        if (status == BluetoothGatt.GATT_SUCCESS) p.result.complete(value)
        else p.result.completeExceptionally(RetryableLinkException("${kind.name.lowercase()} failed", status))
    }

    private fun failPending(e: Throwable) {
        pending?.result?.completeExceptionally(e)
    }

    private fun closeGatt() {
        val g = gatt ?: return
        gatt = null
        runCatching { g.disconnect() }
        runCatching { g.close() }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            val current = gatt
            if (current != null && g !== current) return // callback from an old, closed client
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                complete(Kind.CONNECT, null, Unit, status)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                failPending(RetryableLinkException("disconnected", status))
                if (_state.value == LinkState.CONNECTED) {
                    closeGatt()
                    _state.value = LinkState.DISCONNECTED
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val services = g.services.map { s ->
                GattServiceInfo(s.uuid, s.characteristics.map { GattCharacteristicInfo(it.uuid, it.properties) })
            }
            complete(Kind.DISCOVER, null, services, status)
        }

        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = newMtu
            complete(Kind.MTU, null, newMtu, status)
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            complete(Kind.READ, c.uuid, value, status)
        }

        @Deprecated("Used below API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            complete(Kind.READ, c.uuid, c.value ?: ByteArray(0), status)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            complete(Kind.WRITE, c.uuid, Unit, status)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            complete(Kind.DESCRIPTOR, d.uuid, Unit, status)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            notificationChannel.trySend(GattNotification(CharacteristicRef(c.service.uuid, c.uuid), value.copyOf()))
        }

        @Deprecated("Used below API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val v = c.value ?: return
            notificationChannel.trySend(GattNotification(CharacteristicRef(c.service.uuid, c.uuid), v.copyOf()))
        }
    }
}
