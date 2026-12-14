package dev.wearbridge.testing.simulator

import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.protocol.bytes.ByteWriter
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import dev.wearbridge.core.protocol.engine.RetryableLinkException
import dev.wearbridge.core.protocol.transport.BluetoothUuids
import dev.wearbridge.core.protocol.transport.CharacteristicRef
import dev.wearbridge.core.protocol.transport.GattCharacteristicInfo
import dev.wearbridge.core.protocol.transport.GattLink
import dev.wearbridge.core.protocol.transport.GattNotification
import dev.wearbridge.core.protocol.transport.GattServiceInfo
import dev.wearbridge.core.protocol.transport.LinkState
import dev.wearbridge.core.protocol.transport.WriteType
import dev.wearbridge.device.xiaomi.ble.XiaomiBlePacket
import dev.wearbridge.device.xiaomi.ble.XiaomiBleUuids
import dev.wearbridge.device.xiaomi.crypto.AesCcm
import dev.wearbridge.device.xiaomi.crypto.XiaomiCrypto
import dev.wearbridge.device.xiaomi.proto.XiaomiCommand
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import kotlin.random.Random

/**
 * A software model of a BLE-only Xiaomi protobuf wearable, seen from the phone as a [GattLink]. It
 * plays the *device side* of the packet layer that Gadgetbridge's XiaomiCharacteristic implements
 * on the phone (GB service/devices/xiaomi/XiaomiCharacteristic.java, "XC"), on one of GB's five
 * UUID sets ([XiaomiBleUuids.SETS]). Services and handshakes come from [SimulatedXiaomiWatchBase].
 *
 * What is a protocol fact and what is a simulator choice:
 *  - packet formats, acks, chunking and the encrypted-index prefix follow GB's phone-side code
 *    (CONFIRMED-SOURCE for the phone side; the watch side is the mirror image, INFERRED);
 *  - the watch sends its own messages like GB's phone does (stop-and-wait per characteristic,
 *    chunked when GB's `shouldWriteChunked` rule says so, XC:501-509): INFERRED, real firmware
 *    may chunk differently. Watch-to-phone ciphertext carries no counter, because GB decrypts every
 *    received message with counter 0 (XiaomiAuthService.java:188-199);
 *  - the GATT database layout (properties, the extra battery service and the decoy service) is a
 *    test fixture, not a description of real hardware.
 *
 * Fault hooks: [dropConnection], [failNotifications], [silent], [loseAcks], [nackNext],
 * [nackMessages], [dropIncomingChunks], [dropOnIncomingChunk], [restartNextChunked],
 * [omitOutgoingChunk], [truncateOutgoingChunk], [corruptOutgoingTags], [failMtuRequest] and
 * [sendRawNotification].
 */
class SimulatedXiaomiBleWatch(
    override val address: String,
    authKey: ByteArray,
    /** GB UUID set number, 1 to 5 (XiaomiUuids.java:27-79). Set 1 is the encrypted one. */
    val uuidSetNumber: Int = 1,
    /** Numeric user id accepted by the clear-text handshake (sets 2-5). */
    userId: String = DEFAULT_USER_ID,
    /** Largest ATT MTU the watch agrees to in an MTU exchange. */
    var maxMtu: Int = 247,
    random: Random = Random.Default,
    /** Expose the data-upload characteristic when the set defines one. */
    withDataUpload: Boolean = true,
    /** The Xiaomi characteristics also allow write-without-response. */
    writeWithoutResponse: Boolean = false,
    /** The Xiaomi characteristics offer indications only (no notifications). */
    indicateOnly: Boolean = false,
    /**
     * Add a service GB does not support that carries the characteristic UUIDs of another set: GB only
     * looks for characteristics inside its supported services (AbstractBTLEDeviceSupport.java:292-334),
     * so the phone must ignore it.
     */
    decoyService: Boolean = true,
) : SimulatedXiaomiWatchBase(authKey, random, plaintextUserId = userId), GattLink {
    val uuidSet: XiaomiBleUuids.UuidSet = XiaomiBleUuids.SETS.first { it.number == uuidSetNumber }
    val commandRead: UUID get() = uuidSet.commandRead
    val commandWrite: UUID get() = uuidSet.commandWrite
    val activityData: UUID get() = uuidSet.activityData
    val dataUpload: UUID? = if (withDataUpload) uuidSet.dataUpload else null

    private val xiaomiProperties = (if (indicateOnly) GattCharacteristicInfo.PROPERTY_INDICATE else GattCharacteristicInfo.PROPERTY_NOTIFY) or
        GattCharacteristicInfo.PROPERTY_WRITE or (if (writeWithoutResponse) GattCharacteristicInfo.PROPERTY_WRITE_NO_RESPONSE else 0)

    private val decoySet = XiaomiBleUuids.SETS.first { it.number == if (uuidSetNumber == 1) 2 else 1 }

    /** The GATT database: decoy first, so a phone that ignored service UUIDs would pick the wrong set. */
    val services: List<GattServiceInfo> = buildList {
        if (decoyService) {
            add(GattServiceInfo(DECOY_SERVICE, listOf(decoySet.commandRead, decoySet.commandWrite, decoySet.activityData)
                .map { GattCharacteristicInfo(it, xiaomiProperties) }))
        }
        add(GattServiceInfo(BluetoothUuids.BATTERY_SERVICE, listOf(GattCharacteristicInfo(BluetoothUuids.BATTERY_LEVEL,
            GattCharacteristicInfo.PROPERTY_READ or GattCharacteristicInfo.PROPERTY_NOTIFY))))
        add(GattServiceInfo(uuidSet.service, listOfNotNull(commandRead, commandWrite, activityData, dataUpload)
            .map { GattCharacteristicInfo(it, xiaomiProperties) }))
    }
    private val properties: Map<UUID, Int> = services.flatMap { s -> s.characteristics.map { s.uuid to it } }
        .filter { it.first == uuidSet.service || it.first == BluetoothUuids.BATTERY_SERVICE }
        .associate { it.second.uuid to it.second.properties }

    // ---- Fault hooks ----

    /** Upcoming phone messages whose final ack (single ack or chunked end ack) the watch withholds. */
    @Volatile
    var loseAcks: Int = 0

    /** Upcoming phone messages the watch rejects with a NACK (and does not process). */
    @Volatile
    var nackNext: Int = 0

    /** Phone messages, numbered from 1 per connection (see [phoneMessages]), that the watch NACKs. */
    @Volatile
    var nackMessages: Set<Int> = emptySet()

    /** Chunk indexes of the next chunked phone message that are "lost" once; the watch then asks for them. */
    @Volatile
    var dropIncomingChunks: Set<Int> = emptySet()

    /** The link drops when the watch receives this chunk index. */
    @Volatile
    var dropOnIncomingChunk: Int? = null

    /**
     * On the next chunked phone message the watch switches to this ATT MTU and answers the start with
     * an empty resend request, GB's "MTU changed, send everything again" (XC:357-368).
     */
    @Volatile
    var restartNextChunked: Int? = null

    /** This chunk of the watch's next chunked message is left out; sent when the phone asks for it. */
    @Volatile
    var omitOutgoingChunk: Int? = null

    /** This chunk of the watch's next chunked message is sent as one undecodable byte. */
    @Volatile
    var truncateOutgoingChunk: Int? = null

    /** Encrypted watch messages carry a wrong CCM tag (the ciphertext itself is intact). */
    @Volatile
    var corruptOutgoingTags: Boolean = false

    /** The MTU exchange fails (the link's MTU stays 23). */
    @Volatile
    var failMtuRequest: Boolean = false

    // ---- Observations ----

    data class Write(val characteristic: UUID, val value: ByteArray, val type: WriteType) {
        override fun equals(other: Any?) = other is Write && other.characteristic == characteristic &&
            other.value.contentEquals(value) && other.type == type
        override fun hashCode() = (characteristic.hashCode() * 31 + value.contentHashCode()) * 31 + type.hashCode()
    }

    /** Every write of the phone, in order. */
    val writes = mutableListOf<Write>()

    /** (characteristic, indicate) of every notification subscription, in order. */
    val subscriptions = mutableListOf<Pair<UUID, Boolean>>()

    /** MTUs the phone asked for. */
    val requestedMtus = mutableListOf<Int>()

    /** Counters (encrypted index) of the encrypted phone messages, in order. */
    val phoneCounters = mutableListOf<Int>()

    /** Phone messages (singles and chunked starts) since the last connect. */
    var phoneMessages = 0
        private set

    /** Phone messages sent as single packets / in chunks. */
    var phoneSingles = 0
        private set
    var phoneChunked = 0
        private set

    /** Watch messages sent as single packets / in chunks. */
    var watchSingles = 0
        private set
    var watchChunked = 0
        private set

    /** Missing-chunk requests the phone sent (chunk lists), and the ones the watch sent. */
    val phoneResendRequests = mutableListOf<List<Int>>()
    val watchResendRequests = mutableListOf<List<Int>>()

    /** Phone messages that could not be decrypted or decoded. */
    var undecodable = 0
        private set

    /** Protocol violations by the phone (unexpected packets, oversized writes, wrong write types). */
    val violations = mutableListOf<String>()

    /** Empty watch messages the simulator did not send (see [Outbox]). */
    var skippedEmptyMessages = 0
        private set

    /** Notifications not delivered because the phone had not enabled them. */
    var undeliveredNotifications = 0
        private set

    var connectCount = 0
        private set

    // ---- GattLink ----
    private val _state = MutableStateFlow(LinkState.DISCONNECTED)
    override val state: StateFlow<LinkState> = _state.asStateFlow()
    private var out = Channel<GattNotification>(Channel.UNLIMITED)
    override val notifications: Flow<GattNotification> get() = out.receiveAsFlow()

    @Volatile
    override var mtu: Int = MIN_MTU
        private set

    private val enabled = HashSet<UUID>()

    override suspend fun connect() {
        resetSession()
        out = Channel(Channel.UNLIMITED)
        mtu = MIN_MTU
        enabled.clear()
        phoneMessages = 0
        connectCount++
        _state.value = LinkState.CONNECTED
    }

    override suspend fun discoverServices(): List<GattServiceInfo> {
        ensureConnected()
        return services
    }

    override suspend fun requestMtu(mtu: Int): Int {
        ensureConnected()
        requestedMtus += mtu
        // AndroidGattLink reports a failed exchange as a RetryableLinkException with the GATT status.
        if (failMtuRequest) throw RetryableLinkException("MTU request failed (simulated)", 133)
        this.mtu = mtu.coerceIn(MIN_MTU, maxMtu)
        return this.mtu
    }

    override suspend fun read(ref: CharacteristicRef): ByteArray {
        ensureConnected()
        if (ref.characteristic == BluetoothUuids.BATTERY_LEVEL) return byteArrayOf(batteryLevel.toByte())
        throw DeviceException(ConnectionError.GattError(2, "read not permitted (simulated)"))
    }

    override suspend fun setNotifications(ref: CharacteristicRef, enabled: Boolean, indicate: Boolean) {
        ensureConnected()
        val props = properties[ref.characteristic] ?: throw DeviceException(ConnectionError.ProtocolError("Characteristic $ref not found"))
        val supported = if (indicate) props and GattCharacteristicInfo.PROPERTY_INDICATE else props and GattCharacteristicInfo.PROPERTY_NOTIFY
        if (supported == 0) {
            violations += "${if (indicate) "indications" else "notifications"} enabled on $ref without the property"
            throw DeviceException(ConnectionError.GattError(6, "request not supported (simulated)"))
        }
        subscriptions += ref.characteristic to indicate
        if (enabled) this.enabled += ref.characteristic else this.enabled -= ref.characteristic
    }

    override suspend fun write(ref: CharacteristicRef, value: ByteArray, type: WriteType) {
        ensureConnected()
        if (ref.service != uuidSet.service) {
            violations += "write to $ref outside the selected service"
            throw DeviceException(ConnectionError.ProtocolError("Characteristic $ref not found"))
        }
        val props = properties[ref.characteristic] ?: throw DeviceException(ConnectionError.ProtocolError("Characteristic $ref not found"))
        val needed = if (type == WriteType.WITH_RESPONSE) GattCharacteristicInfo.PROPERTY_WRITE else GattCharacteristicInfo.PROPERTY_WRITE_NO_RESPONSE
        if (props and needed == 0) {
            violations += "$type write to $ref without the property"
            throw DeviceException(ConnectionError.GattError(3, "write not permitted (simulated)"))
        }
        if (value.size > mtu - ATT_HEADER) {
            violations += "${value.size}-byte write with ATT MTU $mtu"
            // GATT_INVALID_ATTRIBUTE_LENGTH (0x0d).
            throw DeviceException(ConnectionError.GattError(13, "value longer than MTU - 3 (simulated)"))
        }
        lock.withLock {
            writes += Write(ref.characteristic, value.copyOf(), type)
            if (silent) return
            val packet = try {
                XiaomiBlePacket.decode(value)
            } catch (e: ProtocolFormatException) {
                violations += "undecodable ${value.size}-byte write to $ref"
                return
            }
            when (ref.characteristic) {
                commandWrite -> onPhoneMessagePacket(packet)
                commandRead -> outboxes.getValue(commandRead).onPhoneControl(packet)
                activityData -> outboxes.getValue(activityData).onPhoneControl(packet)
                else -> violations += "write of $packet to $ref"
            }
        }
    }

    override suspend fun close() {
        resetSession()
        out.close()
        _state.value = LinkState.DISCONNECTED
    }

    override fun dropConnection() {
        resetSession()
        out.close()
        _state.value = LinkState.DISCONNECTED
    }

    /** Robustness-test hook: the phone's notification stream fails; the link state is unchanged. */
    fun failNotifications() {
        out.close(java.io.IOException("simulated notification failure"))
    }

    private fun shouldNack(): Boolean {
        phoneMessages++
        if (phoneMessages in nackMessages) return true
        if (nackNext > 0) {
            nackNext--
            return true
        }
        return false
    }

    override fun resetSession() {
        super.resetSession()
        outboxes.values.forEach { it.reset() }
        resetReceive()
    }

    private fun ensureConnected() {
        // AndroidGattLink fails operations on a closed link with LinkLost.
        if (_state.value != LinkState.CONNECTED) throw DeviceException(ConnectionError.LinkLost("GATT not connected"))
    }

    // ---- Watch -> phone ----

    /** Robustness-test hook: notifies [bytes] on [characteristic] as they are. */
    suspend fun sendRawNotification(characteristic: UUID, bytes: ByteArray) = lock.withLock { notify(characteristic, bytes) }

    /** Changes the ATT MTU, as a peripheral-initiated MTU exchange would. */
    fun changeMtu(newMtu: Int) {
        mtu = newMtu.coerceIn(MIN_MTU, maxMtu)
    }

    private fun notify(characteristic: UUID, bytes: ByteArray) {
        if (_state.value != LinkState.CONNECTED || characteristic !in enabled) {
            undeliveredNotifications++
            return
        }
        out.trySend(GattNotification(CharacteristicRef(uuidSet.service, characteristic), bytes))
    }

    override suspend fun emitCommandFrame(plain: ByteArray, isAuth: Boolean) {
        // Auth replies are never encrypted; on the plaintext sets nothing is (XC:437-441, mirrored).
        val encrypt = uuidSet.encrypted && !isAuth && authenticated && keys != null
        outboxes.getValue(commandRead).enqueue(if (encrypt) encryptForPhone(plain) else plain, encrypt)
    }

    override suspend fun emitActivityPart(payload: ByteArray) {
        val encrypt = uuidSet.encrypted && keys != null
        outboxes.getValue(activityData).enqueue(if (encrypt) encryptForPhone(payload) else payload, encrypt)
    }

    /** GB decrypts received messages with the watch key and counter 0 (XiaomiAuthService.java:188-199). */
    private fun encryptForPhone(plain: ByteArray): ByteArray {
        val k = keys!!
        val ct = AesCcm(k.decryptionKey, XiaomiCrypto.CCM_TAG_LENGTH).encrypt(XiaomiCrypto.ccmNonce(k.decryptionNonce, 0), plain)
        if (corruptOutgoingTags) ct[ct.size - 1] = (ct[ct.size - 1].toInt() xor 0x55).toByte()
        return ct
    }

    private val outboxes: Map<UUID, Outbox> = listOf(commandRead, activityData).associateWith { Outbox(it) }

    /** The watch's sending side on one characteristic: GB's stop-and-wait sender, mirrored. */
    private inner class Outbox(private val characteristic: UUID) {
        private val queue = ArrayDeque<Pair<ByteArray, Boolean>>()
        private var state = State.IDLE
        private var chunks: List<ByteArray> = emptyList()

        fun reset() {
            queue.clear()
            state = State.IDLE
            chunks = emptyList()
        }

        fun enqueue(body: ByteArray, encrypted: Boolean) {
            queue.addLast(body to encrypted)
            if (state == State.IDLE) sendNext()
        }

        private fun sendNext() {
            var next = queue.removeFirstOrNull()
            // An empty message would be a chunked transfer of 0 chunks, which never completes (GB
            // sends no chunks and the receiver never sends the end ack). The simulator skips it.
            while (next != null && next.first.isEmpty()) {
                skippedEmptyMessages++
                next = queue.removeFirstOrNull()
            }
            val (body, encrypted) = next ?: run { state = State.IDLE; return }
            val maxWrite = mtu - ATT_HEADER
            if (!XiaomiBlePacket.shouldChunk(uuidSet.encrypted, body.size, maxWrite)) {
                // Watch -> phone singles carry no counter (XC:374-387).
                val single = ByteWriter(body.size + 4).u16le(0).u8(XiaomiBlePacket.TYPE_SINGLE)
                    .u8(if (encrypted) XiaomiBlePacket.SINGLE_ENCRYPTED else XiaomiBlePacket.SINGLE_PLAIN).bytes(body).toByteArray()
                watchSingles++
                state = State.WAIT_ACK
                notify(characteristic, single)
            } else {
                val per = maxWrite - XiaomiBlePacket.CHUNK_HEADER
                val n = XiaomiBlePacket.numChunks(body.size, maxWrite)
                chunks = (1..n).map { XiaomiBlePacket.chunk(body, it, per) }
                watchChunked++
                state = State.WAIT_START
                notify(characteristic, XiaomiBlePacket.chunkedStart(encrypted, n))
            }
        }

        fun onPhoneControl(p: XiaomiBlePacket) {
            when {
                p is XiaomiBlePacket.Ack && state == State.WAIT_ACK -> {
                    if (p.result != 0) violations += "phone NACKed a watch message"
                    sendNext()
                }
                p is XiaomiBlePacket.ChunkedAck && p.subtype == XiaomiBlePacket.CHUNK_ACK_START && state == State.WAIT_START -> {
                    state = State.WAIT_END
                    val omit = omitOutgoingChunk.also { omitOutgoingChunk = null }
                    val truncate = truncateOutgoingChunk.also { truncateOutgoingChunk = null }
                    chunks.forEachIndexed { i, chunk ->
                        when (i + 1) {
                            omit -> Unit
                            truncate -> notify(characteristic, byteArrayOf(chunk[0]))
                            else -> notify(characteristic, chunk)
                        }
                    }
                }
                p is XiaomiBlePacket.ChunkedAck && p.subtype == XiaomiBlePacket.CHUNK_ACK_END && state == State.WAIT_END -> sendNext()
                p is XiaomiBlePacket.ChunkedAck && p.subtype == XiaomiBlePacket.CHUNK_ACK_RESEND && state == State.WAIT_END -> {
                    val requested = p.requestedChunks
                    phoneResendRequests += requested
                    requested.filter { it in 1..chunks.size }.forEach { notify(characteristic, chunks[it - 1]) }
                }
                else -> violations += "unexpected $p from the phone on $characteristic (watch sender ${state.name})"
            }
        }
    }

    private enum class State { IDLE, WAIT_ACK, WAIT_START, WAIT_END }

    // ---- Phone -> watch (command-write) ----
    private var rxNumChunks = 0
    private var rxEncrypted = 0
    private val rxChunks = HashMap<Int, ByteArray>()
    private var rxDrop: Set<Int> = emptySet()

    private fun resetReceive() {
        rxNumChunks = 0
        rxEncrypted = 0
        rxChunks.clear()
        rxDrop = emptySet()
    }

    private suspend fun onPhoneMessagePacket(p: XiaomiBlePacket) {
        when (p) {
            is XiaomiBlePacket.Single -> {
                phoneSingles++
                if (shouldNack()) {
                    return notify(commandWrite, byteArrayOf(0, 0, XiaomiBlePacket.TYPE_ACK.toByte(), 1))
                }
                if (loseAcks > 0) loseAcks-- else notify(commandWrite, XiaomiBlePacket.ACK)
                val plain = when (p.encryption) {
                    XiaomiBlePacket.SINGLE_ENCRYPTED -> decryptFromPhone(p.body) ?: return
                    XiaomiBlePacket.SINGLE_PLAIN -> p.body
                    else -> {
                        violations += "single with encryption byte ${p.encryption}"
                        return
                    }
                }
                dispatch(plain)
            }
            is XiaomiBlePacket.ChunkedStart -> {
                phoneChunked++
                if (shouldNack()) {
                    return notify(commandWrite, byteArrayOf(0, 0, XiaomiBlePacket.TYPE_CHUNKED_ACK.toByte(), XiaomiBlePacket.CHUNK_ACK_NACK.toByte()))
                }
                restartNextChunked?.let { newMtu ->
                    restartNextChunked = null
                    changeMtu(newMtu)
                    return notify(commandWrite, XiaomiBlePacket.resendRequest(emptyList()))
                }
                resetReceive()
                rxNumChunks = p.numChunks
                rxEncrypted = p.encrypted
                rxDrop = dropIncomingChunks.also { dropIncomingChunks = emptySet() }
                notify(commandWrite, XiaomiBlePacket.START_ACK)
            }
            is XiaomiBlePacket.Chunk -> {
                if (p.index !in 1..rxNumChunks) {
                    violations += "chunk ${p.index} while expecting $rxNumChunks"
                    return
                }
                if (p.index == dropOnIncomingChunk) {
                    dropOnIncomingChunk = null
                    return dropConnection()
                }
                if (p.index in rxDrop) rxDrop = rxDrop - p.index else rxChunks[p.index] = p.data
                if (rxChunks.size == rxNumChunks) {
                    val payload = ByteWriter().apply { for (i in 1..rxNumChunks) bytes(rxChunks.getValue(i)) }.toByteArray()
                    val encrypted = rxEncrypted == 1
                    resetReceive()
                    if (loseAcks > 0) loseAcks-- else notify(commandWrite, XiaomiBlePacket.END_ACK)
                    dispatch(if (encrypted) decryptFromPhone(payload) ?: return else payload)
                } else if (p.index == rxNumChunks) {
                    val missing = (1..rxNumChunks).filter { it !in rxChunks }
                    watchResendRequests += missing
                    notify(commandWrite, XiaomiBlePacket.resendRequest(missing))
                }
            }
            else -> violations += "unexpected $p from the phone on command-write"
        }
    }

    /** `counter u16 LE | ciphertext`, encrypted with the phone key and that counter (XC:447-455, XC:476-489). */
    private fun decryptFromPhone(body: ByteArray): ByteArray? {
        val k = keys
        if (k == null || body.size < 2) {
            undecodable++
            return null
        }
        val counter = (body[0].toInt() and 0xFF) or ((body[1].toInt() and 0xFF) shl 8)
        phoneCounters += counter
        return try {
            AesCcm(k.encryptionKey, XiaomiCrypto.CCM_TAG_LENGTH)
                .decrypt(XiaomiCrypto.ccmNonce(k.encryptionNonce, counter), body.copyOfRange(2, body.size))
        } catch (e: Exception) {
            undecodable++
            null
        }
    }

    private suspend fun dispatch(plain: ByteArray) {
        val cmd = try {
            XiaomiCommand.decode(plain)
        } catch (e: ProtocolFormatException) {
            undecodable++
            return
        }
        onCommand(cmd)
    }

    companion object {
        /** A user id for tests; GB's default when none is stored is "0000000000" (XiaomiAuthService.java:315-324). */
        const val DEFAULT_USER_ID = "1234567890"
        private const val MIN_MTU = 23
        private const val ATT_HEADER = 3

        /** Test fixture: a service UUID no Xiaomi device uses. */
        val DECOY_SERVICE: UUID = UUID.fromString("00000000-0000-0000-0000-00000000dec0")
    }
}
