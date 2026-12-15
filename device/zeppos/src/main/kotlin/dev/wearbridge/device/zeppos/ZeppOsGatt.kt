package dev.wearbridge.device.zeppos

import dev.wearbridge.core.protocol.transport.BluetoothUuids
import java.util.UUID

/**
 * GATT layout Gadgetbridge uses for Zepp OS watches. CONFIRMED-SOURCE (GB snapshot a0948ee):
 *  - GB only looks at characteristics of the services it registers (`HuamiSupport.java:352-364`;
 *    `AbstractBTLEDeviceSupport.java:292-334` keeps only those), and finds a characteristic by its
 *    UUID within them. The Current Time Service (0x1805) is not one of them, so the time
 *    characteristic 0x2A2B is found in one of the services below.
 *  - Chunked transfer: write `…0016…`, read/notify `…0017…` (`devices/huami/HuamiService.java:57-58`).
 *  - Live heart rate arrives on the standard Heart Rate Measurement 0x2A37
 *    (`HuamiSupport.java:1620-1628, 2312-2314`).
 *  - Device information: the standard Device Information Service (`DeviceInfoProfile.java:59-68`).
 */
object ZeppOsGatt {
    private fun huami(short: String): UUID = UUID.fromString("0000$short-0000-3512-2118-0009af100700")

    /** `HuamiSupport.java:354-364`. */
    val SUPPORTED_SERVICES: Set<UUID> = setOf(
        BluetoothUuids.fromShort(0x1800), // generic access
        BluetoothUuids.fromShort(0x1801), // generic attribute
        BluetoothUuids.fromShort(0x180D), // heart rate
        BluetoothUuids.fromShort(0x1802), // immediate alert
        BluetoothUuids.DEVICE_INFORMATION,
        BluetoothUuids.fromShort(0x1811), // alert notification
        BluetoothUuids.fromShort(0xFEE0), // MiBandService.UUID_SERVICE_MIBAND_SERVICE
        BluetoothUuids.fromShort(0xFEE1), // MiBandService.UUID_SERVICE_MIBAND2_SERVICE
        huami("1530"), // HuamiService.UUID_SERVICE_FIRMWARE_SERVICE
    )

    val CHUNKED_WRITE: UUID = huami("0016")
    val CHUNKED_READ: UUID = huami("0017")

    /** Activity fetch control (HuamiService.java:44, UUID_UNKNOWN_CHARACTERISTIC4). */
    val FETCH_CONTROL: UUID = huami("0004")

    /** Activity fetch data (HuamiService.java:45, UUID_CHARACTERISTIC_5_ACTIVITY_DATA). */
    val ACTIVITY_DATA: UUID = huami("0005")
    val CURRENT_TIME: UUID = BluetoothUuids.fromShort(0x2A2B)
    val HEART_RATE_MEASUREMENT: UUID = BluetoothUuids.fromShort(0x2A37)

    val MODEL_NUMBER: UUID = BluetoothUuids.fromShort(0x2A24)
    val SERIAL_NUMBER: UUID = BluetoothUuids.SERIAL_NUMBER
    val FIRMWARE_REVISION: UUID = BluetoothUuids.FIRMWARE_REVISION
    val HARDWARE_REVISION: UUID = BluetoothUuids.HARDWARE_REVISION
}
