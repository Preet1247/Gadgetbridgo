package dev.wearbridge.core.protocol.bytes

import java.util.zip.CRC32

object Crc {
    /** Standard CRC-32 (IEEE 802.3, as used by zip). */
    fun crc32(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Long =
        CRC32().apply { update(data, offset, length) }.value

    /**
     * CRC-16/ARC (poly 0x8005 reflected = 0xA001, init 0x0000, no xorout). Check value for
     * "123456789" is 0xBB3D.
     */
    fun crc16Arc(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = 0
        for (i in offset until offset + length) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1 }
        }
        return crc and 0xFFFF
    }

    /**
     * CRC-16/CCITT-FALSE (poly 0x1021, init 0xFFFF, no reflection, no xorout). Check value for
     * "123456789" is 0x29B1.
     */
    fun crc16CcittFalse(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = 0xFFFF
        for (i in offset until offset + length) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) { crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1 }
        }
        return crc and 0xFFFF
    }
}
