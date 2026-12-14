package dev.wearbridge.device.xiaomi.ble

import dev.wearbridge.core.protocol.bytes.ByteReader
import dev.wearbridge.core.protocol.bytes.ByteWriter
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException

/**
 * The packet format on every Xiaomi BLE characteristic, from Gadgetbridge's XiaomiCharacteristic
 * (GB: service/devices/xiaomi/XiaomiCharacteristic.java, snapshot a0948ee; cited as `XC:line`).
 * All statements are CONFIRMED-SOURCE unless marked otherwise.
 *
 * Every packet starts with a u16 little-endian chunk index (XC:236-238). A non-zero index is a data
 * chunk of a chunked transfer, numbered from 1 (XC:163, XC:239-256). Index 0 is followed by a type
 * byte (XC:280): 0 chunked start, 1 chunked ack, 2 single command, 3 ack.
 *
 * Deviation: GB reads the index and the chunk count as *signed* shorts (`buf.getShort()`, XC:238,
 * XC:292). WearBridge reads them unsigned; the two agree below 0x8000.
 */
sealed interface XiaomiBlePacket {
    /** `index u16 (>= 1) | data` (tx XC:157-166, rx XC:238-277). */
    class Chunk(val index: Int, val data: ByteArray) : XiaomiBlePacket {
        override fun toString() = "Chunk($index, ${data.size} bytes)"
    }

    /** `00 00 | 00 | encrypted u8 | numChunks u16` (tx XC:461-465, rx XC:283-296). */
    data class ChunkedStart(val encrypted: Int, val numChunks: Int) : XiaomiBlePacket

    /**
     * `00 00 | 01 | subtype u8 | payload` (rx XC:297-373). Subtypes: 0 all chunks received, 1 ready
     * for chunks, 2 NACK, 5 resend the chunks listed in the payload as u16 LE (XC:342-356).
     */
    class ChunkedAck(val subtype: Int, val payload: ByteArray) : XiaomiBlePacket {
        /** For subtype 5: the u16 LE chunk indexes; a trailing odd byte is ignored, as in XC:343-348. */
        val requestedChunks: List<Int>
            get() = List(payload.size / 2) { i -> (payload[2 * i].toInt() and 0xFF) or ((payload[2 * i + 1].toInt() and 0xFF) shl 8) }

        override fun toString() = "ChunkedAck($subtype, ${payload.size} bytes)"
    }

    /**
     * `00 00 | 02 | encryption u8 | body` (rx XC:374-394). On receive GB decrypts the rest when
     * encryption == 1 and passes it through otherwise (XC:378-387); there is no counter in a received
     * single packet. Phone-to-watch packets carry a u16 counter first when encrypted (XC:476-489).
     */
    class Single(val encryption: Int, val body: ByteArray) : XiaomiBlePacket {
        override fun toString() = "Single(encryption=$encryption, ${body.size} bytes)"
    }

    /** `00 00 | 03 | result u8`: 0 = acknowledged, anything else = NACK (XC:395-416). */
    data class Ack(val result: Int) : XiaomiBlePacket

    /** Index 0 with a type GB does not handle (XC:419 logs "Unhandled command type"). */
    data class Unknown(val type: Int) : XiaomiBlePacket

    companion object {
        const val TYPE_CHUNKED_START = 0
        const val TYPE_CHUNKED_ACK = 1
        const val TYPE_SINGLE = 2
        const val TYPE_ACK = 3

        const val CHUNK_ACK_END = 0
        const val CHUNK_ACK_START = 1
        const val CHUNK_ACK_NACK = 2
        const val CHUNK_ACK_RESEND = 5

        /** Encryption byte of a single packet: 1 encrypted, 2 plaintext (XC:481). */
        const val SINGLE_ENCRYPTED = 1
        const val SINGLE_PLAIN = 2

        /** Header bytes GB budgets for a single encrypted packet (`payload.length + 6`, XC:507-508). */
        const val SINGLE_OVERHEAD = 6

        /** Bytes of the chunk index in front of every data chunk (XC:162-163). */
        const val CHUNK_HEADER = 2

        /** `PAYLOAD_ACK`, GB's ack of a received single command (XC:51, XC:511-515). */
        val ACK: ByteArray get() = byteArrayOf(0, 0, TYPE_ACK.toByte(), 0)

        /** Ack of a chunked start: "send the chunks" (XC:517-521). */
        val START_ACK: ByteArray get() = byteArrayOf(0, 0, TYPE_CHUNKED_ACK.toByte(), CHUNK_ACK_START.toByte())

        /** Ack sent once every chunk arrived (XC:523-527). */
        val END_ACK: ByteArray get() = byteArrayOf(0, 0, TYPE_CHUNKED_ACK.toByte(), CHUNK_ACK_END.toByte())

        /**
         * Parses one notification or write. Never throws anything but [ProtocolFormatException]
         * (GB would throw a BufferUnderflowException on a short packet).
         */
        fun decode(bytes: ByteArray): XiaomiBlePacket {
            if (bytes.size < 2) throw ProtocolFormatException("BLE packet of ${bytes.size} bytes")
            val r = ByteReader(bytes)
            val index = r.u16le()
            if (index != 0) return Chunk(index, r.rest())
            if (!r.hasRemaining()) throw ProtocolFormatException("BLE control packet without type")
            return when (val type = r.u8()) {
                TYPE_CHUNKED_START -> {
                    if (r.remaining < 3) throw ProtocolFormatException("Truncated chunked start")
                    ChunkedStart(encrypted = r.u8(), numChunks = r.u16le())
                }
                TYPE_CHUNKED_ACK -> {
                    if (!r.hasRemaining()) throw ProtocolFormatException("Chunked ack without subtype")
                    ChunkedAck(r.u8(), r.rest())
                }
                TYPE_SINGLE -> {
                    if (!r.hasRemaining()) throw ProtocolFormatException("Single packet without encryption byte")
                    Single(r.u8(), r.rest())
                }
                TYPE_ACK -> {
                    if (!r.hasRemaining()) throw ProtocolFormatException("Ack without result")
                    Ack(r.u8())
                }
                else -> Unknown(type)
            }
        }

        /**
         * Phone-to-watch single packet (XC:476-489): `00 00 02`, then 1 + `counter u16` + ciphertext
         * when encrypted, or 2 + plaintext.
         */
        fun single(encrypted: Boolean, counter: Int, body: ByteArray): ByteArray {
            val w = ByteWriter(body.size + SINGLE_OVERHEAD).u16le(0).u8(TYPE_SINGLE).u8(if (encrypted) SINGLE_ENCRYPTED else SINGLE_PLAIN)
            if (encrypted) w.u16le(counter)
            return w.bytes(body).toByteArray()
        }

        /** Chunked start (XC:461-465). */
        fun chunkedStart(encrypted: Boolean, numChunks: Int): ByteArray =
            ByteWriter(6).u16le(0).u8(TYPE_CHUNKED_START).u8(if (encrypted) 1 else 0).u16le(numChunks).toByteArray()

        /**
         * Chunk [index] (1-based) of [payload] cut into pieces of [chunkPayloadSize] bytes
         * (XC:157-166; GB's `sendChunk` takes the 0-based index and writes index + 1).
         */
        fun chunk(payload: ByteArray, index: Int, chunkPayloadSize: Int): ByteArray {
            val start = (index - 1) * chunkPayloadSize
            val end = minOf(index * chunkPayloadSize, payload.size)
            require(index >= 1 && start < end) { "Chunk $index out of range" }
            return ByteWriter(CHUNK_HEADER + end - start).u16le(index).bytes(payload.copyOfRange(start, end)).toByteArray()
        }

        /** Request for missing chunks: `00 00 01 05 <index u16 LE>...` (XC:194-200). */
        fun resendRequest(chunks: List<Int>): ByteArray =
            ByteWriter(4 + 2 * chunks.size).u16le(0).u8(TYPE_CHUNKED_ACK).u8(CHUNK_ACK_RESEND).apply { chunks.forEach { u16le(it) } }.toByteArray()

        /** `ceil(size / (maxWriteSize - 2))` (XC:465), in integer arithmetic. */
        fun numChunks(size: Int, maxWriteSize: Int): Int {
            val per = maxWriteSize - CHUNK_HEADER
            require(per > 0) { "maxWriteSize $maxWriteSize too small" }
            return (size + per - 1) / per
        }

        /**
         * GB's `shouldWriteChunked` (XC:501-509): plaintext UUID sets always chunk; encrypted sets
         * chunk when the (already encrypted) payload plus 6 bytes exceeds the write size.
         */
        fun shouldChunk(encryptedSet: Boolean, payloadSize: Int, maxWriteSize: Int): Boolean =
            !encryptedSet || payloadSize + SINGLE_OVERHEAD > maxWriteSize

        /** Number of indexes GB puts into one missing-chunk request: `(maxWriteSize - 4) / 2` (XC:187). */
        fun maxResendEntries(maxWriteSize: Int): Int = maxOf(0, (maxWriteSize - 4) / 2)
    }
}
