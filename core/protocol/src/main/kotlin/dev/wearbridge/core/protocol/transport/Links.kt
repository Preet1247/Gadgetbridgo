package dev.wearbridge.core.protocol.transport

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/** State of a raw Bluetooth link (below authentication). */
enum class LinkState { DISCONNECTED, CONNECTING, CONNECTED, DISCONNECTING }

enum class WriteType { WITH_RESPONSE, WITHOUT_RESPONSE }

data class CharacteristicRef(val service: UUID, val characteristic: UUID) {
    override fun toString(): String = "${service.short()}/${characteristic.short()}"
}

data class GattCharacteristicInfo(val uuid: UUID, val properties: Int) {
    val canRead get() = properties and PROPERTY_READ != 0
    val canWrite get() = properties and PROPERTY_WRITE != 0
    val canWriteNoResponse get() = properties and PROPERTY_WRITE_NO_RESPONSE != 0
    val canNotify get() = properties and PROPERTY_NOTIFY != 0
    val canIndicate get() = properties and PROPERTY_INDICATE != 0

    companion object {
        // Values match android.bluetooth.BluetoothGattCharacteristic.PROPERTY_*.
        const val PROPERTY_READ = 0x02
        const val PROPERTY_WRITE_NO_RESPONSE = 0x04
        const val PROPERTY_WRITE = 0x08
        const val PROPERTY_NOTIFY = 0x10
        const val PROPERTY_INDICATE = 0x20
    }
}

data class GattServiceInfo(val uuid: UUID, val characteristics: List<GattCharacteristicInfo>) {
    fun characteristic(uuid: UUID): GattCharacteristicInfo? = characteristics.firstOrNull { it.uuid == uuid }
}

data class GattNotification(val ref: CharacteristicRef, val value: ByteArray) {
    override fun equals(other: Any?) = other is GattNotification && other.ref == ref && other.value.contentEquals(value)
    override fun hashCode() = ref.hashCode() * 31 + value.contentHashCode()
}

/**
 * A BLE GATT connection to one device. Implementations MUST:
 *  - serialise operations (one outstanding GATT operation at a time),
 *  - enforce a timeout on every operation,
 *  - correlate callbacks to the operation that is outstanding and ignore stale callbacks,
 *  - write the CCCD descriptor in [setNotifications].
 */
interface GattLink {
    val address: String
    val state: StateFlow<LinkState>
    val notifications: Flow<GattNotification>

    /** Negotiated ATT MTU (23 until [requestMtu] succeeds). */
    val mtu: Int

    suspend fun connect()
    suspend fun discoverServices(): List<GattServiceInfo>
    suspend fun requestMtu(mtu: Int): Int
    suspend fun read(ref: CharacteristicRef): ByteArray
    suspend fun write(ref: CharacteristicRef, value: ByteArray, type: WriteType = WriteType.WITH_RESPONSE)
    suspend fun setNotifications(ref: CharacteristicRef, enabled: Boolean, indicate: Boolean = false)
    suspend fun close()
}

/** A Bluetooth Classic RFCOMM (SPP) byte stream. */
interface StreamLink {
    val address: String
    val state: StateFlow<LinkState>

    /**
     * Raw incoming bytes, in arrival order. Chunk boundaries carry no meaning. Like a socket input
     * stream, bytes received before collection starts are buffered (single collector).
     */
    val incoming: Flow<ByteArray>

    suspend fun connect(serviceUuid: UUID)
    suspend fun write(data: ByteArray)
    suspend fun close()
}

/** Opens links; implemented by the Android Bluetooth layer and by the simulator. */
interface LinkFactory {
    fun gatt(address: String): GattLink
    fun stream(address: String): StreamLink
}

object BluetoothUuids {
    private const val BASE_SUFFIX = "-0000-1000-8000-00805f9b34fb"

    /** Expands a 16-bit SIG-assigned UUID to 128 bits. */
    fun fromShort(short: Int): UUID = UUID.fromString(String.format("%08x", short) + BASE_SUFFIX)

    val CCCD: UUID = fromShort(0x2902)
    val BATTERY_SERVICE: UUID = fromShort(0x180F)
    val BATTERY_LEVEL: UUID = fromShort(0x2A19)
    val DEVICE_INFORMATION: UUID = fromShort(0x180A)
    val FIRMWARE_REVISION: UUID = fromShort(0x2A26)
    val HARDWARE_REVISION: UUID = fromShort(0x2A27)
    val SERIAL_NUMBER: UUID = fromShort(0x2A25)

    /** Standard Serial Port Profile UUID. */
    val SPP: UUID = fromShort(0x1101)
}

/** Short display form for SIG base UUIDs ("0x2a19"); full string otherwise. */
fun UUID.short(): String {
    val s = toString()
    return if (s.endsWith("-0000-1000-8000-00805f9b34fb") && s.startsWith("0000")) "0x" + s.substring(4, 8) else s
}
