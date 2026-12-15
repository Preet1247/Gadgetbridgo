package dev.wearbridge.device.zeppos

import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.Direction
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.ProtocolLogSink
import dev.wearbridge.core.model.Sensitivity
import dev.wearbridge.core.protocol.transport.CharacteristicRef
import dev.wearbridge.core.protocol.transport.GattCharacteristicInfo
import dev.wearbridge.core.protocol.transport.GattLink
import dev.wearbridge.core.protocol.transport.GattNotification
import dev.wearbridge.core.protocol.transport.LinkState
import dev.wearbridge.core.protocol.transport.WriteType
import dev.wearbridge.device.zeppos.auth.ZeppOsAuth
import dev.wearbridge.device.zeppos.services.ZeppOsEndpoints
import dev.wearbridge.device.zeppos.transport.Chunked2021
import dev.wearbridge.device.zeppos.transport.Chunked2021Decoder
import dev.wearbridge.device.zeppos.transport.SessionCipher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/** Decoded traffic from a Zepp OS watch. */
sealed interface ZeppOsInbound {
    /** A complete message for [endpoint]; [payload] is decrypted. */
    class Message(val endpoint: Int, val payload: ByteArray, val encrypted: Boolean) : ZeppOsInbound

    /** A Heart Rate Measurement (0x2A37) notification. */
    class HeartRateMeasurement(val value: ByteArray) : ZeppOsInbound

    /** A notification of the activity fetch control characteristic (0004). */
    class FetchControl(val value: ByteArray) : ZeppOsInbound

    /** A packet of activity history (0005): a counter byte, then data. */
    class ActivityData(val value: ByteArray) : ZeppOsInbound
}

/**
 * The Huami 2021 chunked transport ([Chunked2021]) over a [GattLink], as Gadgetbridge's
 * ZeppOsSupport/HuamiSupport drive it (snapshot a0948ee):
 *  - only notifications on the chunked read characteristic are enabled at connect
 *    (`ZeppOsSupport.java:801-811`); 0x2A37 is enabled while live heart rate runs;
 *  - every message gets the next handle, starting at 1 and wrapping as a byte
 *    (`Huami2021ChunkedEncoder.java:65-71`: `writeHandle++` before use);
 *  - a message is encrypted when its endpoint is in [encryptedEndpoints], which only the services
 *    list fills (`ZeppOsSupport.java:1126-1131, 1188-1206`); before that everything is sent in clear;
 *  - a chunk that asks for an acknowledgement is answered on the *read* characteristic
 *    (`HuamiSupport.java:2519-2535`);
 *  - chunk size follows the MTU: GB starts at 23 (`HuamiSupport.java:337`) and takes whichever
 *    arrives last of the watch's announcement on the connection endpoint (`02 | mtu-3`,
 *    `ZeppOsSupport.java:1536-1551`) and Android's MTU callback (`HuamiSupport.java:2174-2179`),
 *    ignoring values below 23 (`:4249-4263`). On a first connection GB never requests an MTU; on a
 *    reconnection it requests the previous one (`:4186-4192`).
 *
 * WearBridge choices (INFERRED, not in GB): the chunk size is the smaller of the announced MTU and the
 * MTU Android reports for the link, so a watch announcement the link has not confirmed cannot cause
 * oversized writes; no MTU is requested, also not on reconnection; the write type follows the
 * characteristic's properties, as Android's default does when GB sets none.
 */
class ZeppOsChannel(
    private val link: GattLink,
    private val scope: CoroutineScope,
    private val log: ProtocolLogSink,
    private val clock: () -> Long,
) {
    private val _inbound = MutableSharedFlow<ZeppOsInbound>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.SUSPEND)
    val inbound: SharedFlow<ZeppOsInbound> = _inbound

    val linkState: StateFlow<LinkState> get() = link.state

    /** Set once authenticated; destroyed by [close]. */
    @Volatile
    var cipher: SessionCipher? = null

    /** Endpoints the services list marked encrypted. */
    @Volatile
    var encryptedEndpoints: Set<Int> = emptySet()

    /** MTU the watch announced (value + 3), or null before the announcement. */
    @Volatile
    var announcedMtu: Int? = null

    private var characteristics: Map<UUID, Pair<CharacteristicRef, GattCharacteristicInfo>> = emptyMap()
    private lateinit var writeRef: CharacteristicRef
    private lateinit var readRef: CharacteristicRef
    private var writeType = WriteType.WITH_RESPONSE
    private var ackWriteType = WriteType.WITH_RESPONSE

    private val sendLock = Mutex()
    private var handle = 0
    private val decoder = Chunked2021Decoder(cipher = { cipher })

    @Volatile
    private var closed = false
    private var reader: Job? = null

    suspend fun open() {
        link.connect()
        // Collecting before notifications are enabled, so nothing the watch sends is missed.
        reader = scope.launch(start = CoroutineStart.UNDISPATCHED) { readLoop() }

        val found = HashMap<UUID, Pair<CharacteristicRef, GattCharacteristicInfo>>()
        for (service in link.discoverServices()) {
            if (service.uuid !in ZeppOsGatt.SUPPORTED_SERVICES) continue
            for (c in service.characteristics) found.putIfAbsent(c.uuid, CharacteristicRef(service.uuid, c.uuid) to c)
        }
        characteristics = found
        val write = found[ZeppOsGatt.CHUNKED_WRITE]
        val read = found[ZeppOsGatt.CHUNKED_READ]
        if (write == null || read == null) {
            internal("Chunked transfer characteristics not found", error = true)
            throw DeviceException(ConnectionError.Unsupported("This watch does not offer the Zepp OS chunked transfer"))
        }
        writeRef = write.first
        readRef = read.first
        writeType = typeFor(write.second)
        ackWriteType = typeFor(read.second)
        link.setNotifications(readRef, true, indicate = !read.second.canNotify && read.second.canIndicate)
        internal("Chunked transfer ready; time ${has(ZeppOsGatt.CURRENT_TIME)}, heart rate ${has(ZeppOsGatt.HEART_RATE_MEASUREMENT)}")
    }

    fun has(uuid: UUID): Boolean = uuid in characteristics

    /** Reads a characteristic of the supported services; null when the watch does not have it. */
    suspend fun read(uuid: UUID): ByteArray? {
        val (ref, _) = characteristics[uuid] ?: return null
        val value = link.read(ref)
        log.log(ProtocolEvent(clock(), link.address, Direction.RX, "gatt", "read $ref", value.size, Sensitivity.PUBLIC, value))
        return value
    }

    /** Writes a characteristic of the supported services; false when the watch does not have it. */
    suspend fun writeCharacteristic(uuid: UUID, value: ByteArray, description: String, sensitivity: Sensitivity = Sensitivity.PUBLIC): Boolean {
        val (ref, info) = characteristics[uuid] ?: return false
        link.write(ref, value, typeFor(info))
        log.log(ProtocolEvent(clock(), link.address, Direction.TX, "gatt", description, value.size, sensitivity, value))
        return true
    }

    /** Turns notifications of [uuid] on or off; false when the watch has no such characteristic. */
    suspend fun setNotifications(uuid: UUID, enabled: Boolean): Boolean {
        val (ref, info) = characteristics[uuid] ?: return false
        link.setNotifications(ref, enabled, indicate = !info.canNotify && info.canIndicate)
        return true
    }

    /** Turns 0x2A37 notifications on or off; false when the watch has no such characteristic. */
    suspend fun setHeartRateNotifications(enabled: Boolean): Boolean {
        val (ref, info) = characteristics[ZeppOsGatt.HEART_RATE_MEASUREMENT] ?: return false
        link.setNotifications(ref, enabled, indicate = !info.canNotify && info.canIndicate)
        return true
    }

    /** Sends one message on [endpoint]; messages are written one after another, never interleaved. */
    suspend fun send(endpoint: Int, payload: ByteArray, description: String) = sendLock.withLock {
        if (closed || link.state.value == LinkState.DISCONNECTED) throw notConnected()
        val encrypt = endpoint in encryptedEndpoints
        val c = if (encrypt) checkNotNull(cipher) { "Encrypted endpoint before authentication" } else null
        handle = (handle + 1) and 0xFF
        val mtu = effectiveMtu()
        val chunks = Chunked2021.encode(endpoint, payload, handle, mtu, c)
        val start = clock()
        for (chunk in chunks) link.write(writeRef, chunk, writeType)
        log.log(ProtocolEvent(start, link.address, Direction.TX, channelName(endpoint),
            "$description (${chunks.size} chunk(s)${if (encrypt) ", encrypted" else ""})", payload.size,
            sensitivityOf(endpoint), payload, durationMs = clock() - start))
    }

    /** Safe to call from a cancelled coroutine. */
    suspend fun close(): Unit = withContext(NonCancellable) {
        closed = true
        reader?.cancel()
        runCatching { link.close() }
        cipher?.destroy()
        cipher = null
    }

    /** The link's MTU, capped by the watch's announcement once there is one (see the class comment). */
    fun effectiveMtu(): Int = minOf(announcedMtu ?: Int.MAX_VALUE, link.mtu, MAX_MTU).coerceAtLeast(MIN_MTU)

    // ---------------------------------------------------------------------------------------------

    /** Bad input must never stop the reader: each notification is handled on its own. */
    private suspend fun readLoop() {
        try {
            link.notifications.collect { n ->
                try {
                    onNotification(n)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    internal("Dropped malformed notification (${n.value.size} bytes, ${e.javaClass.simpleName})", error = true)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            internal("Reader stopped (${e.javaClass.simpleName})", error = true)
            runCatching { link.close() }
        }
    }

    private suspend fun onNotification(n: GattNotification) {
        when (n.ref.characteristic) {
            ZeppOsGatt.CHUNKED_READ -> onChunk(n.value)
            ZeppOsGatt.HEART_RATE_MEASUREMENT -> {
                log.log(ProtocolEvent(clock(), link.address, Direction.RX, "heart rate", "measurement", n.value.size, Sensitivity.PERSONAL))
                _inbound.emit(ZeppOsInbound.HeartRateMeasurement(n.value))
            }
            // Fetch answers carry the time the user's data starts and its size: personal, no payload logged.
            ZeppOsGatt.FETCH_CONTROL -> {
                log.log(ProtocolEvent(clock(), link.address, Direction.RX, "fetch", "control", n.value.size, Sensitivity.PERSONAL))
                _inbound.emit(ZeppOsInbound.FetchControl(n.value))
            }
            ZeppOsGatt.ACTIVITY_DATA -> {
                log.log(ProtocolEvent(clock(), link.address, Direction.RX, "fetch", "activity data", n.value.size, Sensitivity.PERSONAL))
                _inbound.emit(ZeppOsInbound.ActivityData(n.value))
            }
            else -> internal("Notification from ${n.ref} ignored")
        }
    }

    private suspend fun onChunk(value: ByteArray) {
        if (value.isNotEmpty() && value[0].toInt() == Chunked2021.ACK) {
            // The watch acknowledging our message; GB does not act on these either.
            log.log(ProtocolEvent(clock(), link.address, Direction.RX, "zepp", "ack", value.size, Sensitivity.PUBLIC, value))
            return
        }
        val fed = decoder.feed(value)
        fed.ack?.let { ack ->
            try {
                link.write(readRef, ack, ackWriteType)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                internal("Could not acknowledge a chunk (${e.javaClass.simpleName})", error = true)
            }
        }
        when (val r = fed.result) {
            is Chunked2021Decoder.Result.Partial -> Unit
            is Chunked2021Decoder.Result.Dropped -> internal("Dropped chunk: ${r.reason}", error = true)
            is Chunked2021Decoder.Result.Complete -> {
                val m = r.message
                if (m.trailer == Chunked2021Decoder.Trailer.CRC_DIFFERS) {
                    internal("Message for ${channelName(m.endpoint)}: trailer CRC differs (not enforced, as in GB)")
                }
                log.log(ProtocolEvent(clock(), link.address, Direction.RX, channelName(m.endpoint),
                    if (m.encrypted) "message (encrypted)" else "message", m.payload.size, sensitivityOf(m.endpoint), m.payload))
                _inbound.emit(ZeppOsInbound.Message(m.endpoint, m.payload, m.encrypted))
            }
        }
    }

    private fun typeFor(info: GattCharacteristicInfo) =
        if (info.canWriteNoResponse) WriteType.WITHOUT_RESPONSE else WriteType.WITH_RESPONSE

    private fun notConnected() = DeviceException(ConnectionError.GattError(-1, "not connected"))

    private fun internal(summary: String, error: Boolean = false) =
        log.log(ProtocolEvent(clock(), link.address, Direction.INTERNAL, "zepp", summary, isError = error, sensitivity = Sensitivity.PUBLIC))

    companion object {
        /** GB's `MIN_MTU` (`HuamiSupport.java:337`). */
        const val MIN_MTU = 23

        /** Largest attribute value (512) plus the ATT header (Bluetooth Core spec). */
        const val MAX_MTU = 515

        fun channelName(endpoint: Int) = "zepp 0x%04x".format(endpoint)

        /**
         * Authentication is secret; the services list, connection and battery messages carry no
         * personal data; everything else (notifications, alarms, music, health) is personal.
         */
        fun sensitivityOf(endpoint: Int): Sensitivity = when (endpoint) {
            ZeppOsAuth.ENDPOINT -> Sensitivity.SECRET
            ZeppOsEndpoints.SERVICES, ZeppOsEndpoints.CONNECTION, ZeppOsEndpoints.BATTERY -> Sensitivity.PUBLIC
            else -> Sensitivity.PERSONAL
        }
    }
}
