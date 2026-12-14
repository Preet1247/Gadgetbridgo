package dev.wearbridge.testing.simulator

import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.protocol.transport.BluetoothUuids
import dev.wearbridge.core.protocol.transport.CharacteristicRef
import dev.wearbridge.core.protocol.transport.GattCharacteristicInfo
import dev.wearbridge.core.protocol.transport.GattLink
import dev.wearbridge.core.protocol.transport.GattNotification
import dev.wearbridge.core.protocol.transport.GattServiceInfo
import dev.wearbridge.core.protocol.transport.LinkState
import dev.wearbridge.core.protocol.transport.WriteType
import dev.wearbridge.device.zeppos.ZeppOsGatt
import dev.wearbridge.device.zeppos.auth.ZeppOsAuth
import dev.wearbridge.device.zeppos.crypto.B163
import dev.wearbridge.device.zeppos.services.ZeppOsEndpoints
import dev.wearbridge.device.zeppos.transport.Chunked2021
import dev.wearbridge.device.zeppos.transport.Chunked2021Decoder
import dev.wearbridge.device.zeppos.transport.SessionCipher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import kotlin.random.Random

/**
 * A Zepp OS watch as Gadgetbridge's phone side expects it to behave (snapshot a0948ee), for tests of
 * `ZeppOsDevice`. It is a [GattLink] whose far end is the watch.
 *
 * What is taken from GB (CONFIRMED-SOURCE, see BLUETOOTH_PROTOCOLS.md B1): the services GB looks in,
 * the chunked characteristics, the authentication, the commands of each endpoint and the replies GB
 * parses. What GB cannot tell, and this watch therefore only assumes (INFERRED): that the time
 * characteristic 0x2A2B sits in the 0xFEE0 service; that the watch acknowledges the phone's chunks;
 * the status bytes of acknowledgements; which endpoints a real watch wants encrypted
 * ([encryptedEndpoints] is a test choice, not a recorded list).
 *
 * The chunk framing and the auth codec are WearBridge's own ([Chunked2021], [ZeppOsAuth]), checked
 * against independent vectors in their own tests; this simulator reuses them, so it does not
 * re-verify the framing. What it does check, and records in [violations], is how the phone uses
 * them: order of messages, which ones are encrypted, write sizes and write types.
 */
class SimulatedZeppOsWatch(
    override val address: String,
    private val authKey: ByteArray,
    private val random: Random = Random(7),
) : GattLink {
    // ---- Configuration -----------------------------------------------------------------------

    /** The MTU an Android link would report. GB-style chunking must stay within it. */
    var linkMtu: Int = 247

    /** MTU announced in reply to the phone's MTU request; null sends no announcement. */
    var announcedMtu: Int? = 247

    /** Endpoints in the services list. */
    var listedEndpoints: Set<Int> = setOf(
        ZeppOsEndpoints.CONNECTION, ZeppOsEndpoints.BATTERY, ZeppOsEndpoints.NOTIFICATIONS, ZeppOsEndpoints.ALARMS,
        ZeppOsEndpoints.FIND_DEVICE, ZeppOsEndpoints.MUSIC, ZeppOsEndpoints.HEART_RATE, ZeppOsEndpoints.STEPS,
    )

    /** Of [listedEndpoints], those listed as encrypted. A test choice (see the class comment). */
    var encryptedEndpoints: Set<Int> = setOf(ZeppOsEndpoints.NOTIFICATIONS, ZeppOsEndpoints.ALARMS, ZeppOsEndpoints.MUSIC)

    /** Raw encryption flag per endpoint, overriding the 0/1 of [encryptedEndpoints] (robustness tests). */
    var rawEncryptionFlags: Map<Int, Int> = emptyMap()

    var hasTimeCharacteristic = true
    var hasHeartRateService = true
    var rejectKey = false
    var answerAuth = true
    var answerServicesList = true
    var batteryLevel = 64
    var charging = false
    var notificationServiceVersion = 5

    /** Sent after the phone acknowledges find-phone: 1 ring, 0 vibrate, null nothing. */
    var findPhoneMode: Int? = 1

    var modelNumber = "A2166"
    var firmware = "3.18.1.1"

    // ---- What the phone did ------------------------------------------------------------------

    class PhoneMessage(val endpoint: Int, val payload: ByteArray, val encrypted: Boolean) {
        override fun toString() = "PhoneMessage(0x%04x, %d bytes, encrypted=%s)".format(endpoint, payload.size, encrypted)
    }

    val messages = mutableListOf<PhoneMessage>()
    val chunkWrites = mutableListOf<ByteArray>()
    val timeWrites = mutableListOf<ByteArray>()
    val acksFromPhone = mutableListOf<ByteArray>()

    /** Order of what the phone did: `time`, `read <uuid>` and `0x<endpoint>` per message. */
    val trace = mutableListOf<String>()

    /** Everything the phone did that GB would not do, or that a watch would refuse. */
    val violations = mutableListOf<String>()
    var connectCount = 0
        private set

    /** Alarms by slot: `flags, slot, hour, minute, repeat` (+5 bytes GB does not read). */
    val alarms = sortedMapOf<Int, ByteArray>()

    var heartRateContinues = 0
        private set
    var heartRateOn = false
        private set
    var stepsRealtimeOn = false
        private set
    var findWatchActive = false
        private set

    fun messagesFor(endpoint: Int): List<PhoneMessage> = messages.filter { it.endpoint == endpoint }

    // ---- GATT layout -------------------------------------------------------------------------

    private val feE0 = BluetoothUuids.fromShort(0xFEE0)
    private val deviceInfo = BluetoothUuids.DEVICE_INFORMATION
    private val heartRateService = BluetoothUuids.fromShort(0x180D)

    /** Not one of GB's services: its 0x2A2B must not be used. */
    private val currentTimeService = BluetoothUuids.fromShort(0x1805)

    private val read = GattCharacteristicInfo.PROPERTY_READ
    private val write = GattCharacteristicInfo.PROPERTY_WRITE
    private val writeNr = GattCharacteristicInfo.PROPERTY_WRITE_NO_RESPONSE
    private val notifyP = GattCharacteristicInfo.PROPERTY_NOTIFY

    private val services: List<GattServiceInfo>
        get() = buildList {
            add(GattServiceInfo(currentTimeService, listOf(GattCharacteristicInfo(ZeppOsGatt.CURRENT_TIME, read or write or notifyP))))
            add(GattServiceInfo(deviceInfo, listOf(
                GattCharacteristicInfo(ZeppOsGatt.MODEL_NUMBER, read),
                GattCharacteristicInfo(ZeppOsGatt.SERIAL_NUMBER, read),
                GattCharacteristicInfo(ZeppOsGatt.FIRMWARE_REVISION, read),
                GattCharacteristicInfo(ZeppOsGatt.HARDWARE_REVISION, read),
            )))
            add(GattServiceInfo(feE0, buildList {
                add(GattCharacteristicInfo(ZeppOsGatt.CHUNKED_WRITE, write or writeNr))
                add(GattCharacteristicInfo(ZeppOsGatt.CHUNKED_READ, writeNr or notifyP))
                if (hasTimeCharacteristic) add(GattCharacteristicInfo(ZeppOsGatt.CURRENT_TIME, read or write or notifyP))
            }))
            if (hasHeartRateService) {
                add(GattServiceInfo(heartRateService, listOf(GattCharacteristicInfo(ZeppOsGatt.HEART_RATE_MEASUREMENT, notifyP))))
            }
        }

    private fun propertiesOf(ref: CharacteristicRef): Int? =
        services.firstOrNull { it.uuid == ref.service }?.characteristic(ref.characteristic)?.properties

    // ---- GattLink ----------------------------------------------------------------------------

    private val _state = MutableStateFlow(LinkState.DISCONNECTED)
    override val state: StateFlow<LinkState> = _state.asStateFlow()
    private var out = Channel<GattNotification>(Channel.UNLIMITED)
    override val notifications: Flow<GattNotification> get() = out.receiveAsFlow()

    @Volatile
    override var mtu: Int = 23
        private set

    private val enabled = HashSet<UUID>()
    private val lock = Mutex()

    override suspend fun connect() {
        resetSession()
        out = Channel(Channel.UNLIMITED)
        // Android 14+ exchanges a large MTU on its own; tests lower [linkMtu] for older behaviour.
        mtu = linkMtu
        enabled.clear()
        connectCount++
        _state.value = LinkState.CONNECTED
    }

    override suspend fun discoverServices(): List<GattServiceInfo> {
        ensureConnected()
        return services
    }

    override suspend fun requestMtu(mtu: Int): Int {
        ensureConnected()
        violations += "MTU requested ($mtu); GB does not request one on a first connection"
        this.mtu = mtu.coerceIn(23, linkMtu)
        return this.mtu
    }

    override suspend fun read(ref: CharacteristicRef): ByteArray {
        ensureConnected()
        val props = propertiesOf(ref) ?: throw DeviceException(ConnectionError.ProtocolError("Characteristic $ref not found"))
        if (props and read == 0) throw DeviceException(ConnectionError.GattError(2, "read not permitted (simulated)"))
        trace += "read ${ref.characteristic}"
        return when (ref.characteristic) {
            ZeppOsGatt.MODEL_NUMBER -> modelNumber.toByteArray()
            ZeppOsGatt.SERIAL_NUMBER -> "SIM0001".toByteArray()
            ZeppOsGatt.FIRMWARE_REVISION -> firmware.toByteArray()
            ZeppOsGatt.HARDWARE_REVISION -> "V0.1.2".toByteArray()
            ZeppOsGatt.CURRENT_TIME -> timeWrites.lastOrNull() ?: ByteArray(11)
            else -> throw DeviceException(ConnectionError.GattError(2, "read not permitted (simulated)"))
        }
    }

    override suspend fun setNotifications(ref: CharacteristicRef, enabled: Boolean, indicate: Boolean) {
        ensureConnected()
        val props = propertiesOf(ref) ?: throw DeviceException(ConnectionError.ProtocolError("Characteristic $ref not found"))
        if (indicate || props and notifyP == 0) {
            violations += "${if (indicate) "indications" else "notifications"} on $ref"
            throw DeviceException(ConnectionError.GattError(6, "request not supported (simulated)"))
        }
        if (enabled) this.enabled += ref.characteristic else this.enabled -= ref.characteristic
    }

    override suspend fun write(ref: CharacteristicRef, value: ByteArray, type: WriteType) {
        ensureConnected()
        val props = propertiesOf(ref) ?: throw DeviceException(ConnectionError.ProtocolError("Characteristic $ref not found"))
        if (ref.service == currentTimeService) violations += "write to $ref, outside GB's services"
        val needed = if (type == WriteType.WITH_RESPONSE) write else writeNr
        if (props and needed == 0) {
            violations += "$type write to $ref without the property"
            throw DeviceException(ConnectionError.GattError(3, "write not permitted (simulated)"))
        }
        if (value.size > mtu - 3) {
            violations += "${value.size}-byte write with ATT MTU $mtu"
            throw DeviceException(ConnectionError.GattError(13, "value longer than MTU - 3 (simulated)"))
        }
        lock.withLock {
            when (ref.characteristic) {
                ZeppOsGatt.CHUNKED_WRITE -> onPhoneChunk(value)
                ZeppOsGatt.CHUNKED_READ -> onPhoneAck(value)
                ZeppOsGatt.CURRENT_TIME -> {
                    if (!authenticated) violations += "time written before authentication"
                    timeWrites += value.copyOf()
                    trace += "time"
                }
                else -> violations += "write to $ref"
            }
        }
    }

    override suspend fun close() {
        resetSession()
        out.close()
        _state.value = LinkState.DISCONNECTED
    }

    /** The watch walks away. */
    fun dropConnection() {
        resetSession()
        out.close()
        _state.value = LinkState.DISCONNECTED
    }

    private fun ensureConnected() {
        if (_state.value != LinkState.CONNECTED) throw DeviceException(ConnectionError.LinkLost("GATT not connected"))
    }

    // ---- Session -----------------------------------------------------------------------------

    private var watchPrivate: ByteArray? = null
    private var watchRandom: ByteArray? = null
    private var cipher: SessionCipher? = null
    private var authenticated = false
    private var listSent = false
    private var handle = 0
    private val decoder = Chunked2021Decoder(cipher = { cipher })
    private var findPhonePending = false

    private fun resetSession() {
        watchPrivate?.fill(0)
        watchPrivate = null
        watchRandom = null
        cipher?.destroy()
        cipher = null
        authenticated = false
        listSent = false
        handle = 0
        heartRateOn = false
        stepsRealtimeOn = false
        findPhonePending = false
    }

    private suspend fun onPhoneChunk(chunk: ByteArray) {
        chunkWrites += chunk.copyOf()
        val fed = decoder.feed(chunk)
        // INFERRED: the watch acknowledges like the phone does; GB ignores these (ZeppOsChannel logs them).
        fed.ack?.let { notify(ZeppOsGatt.CHUNKED_READ, it) }
        when (val r = fed.result) {
            is Chunked2021Decoder.Result.Partial -> Unit
            is Chunked2021Decoder.Result.Dropped -> violations += "undecodable chunk: ${r.reason}"
            is Chunked2021Decoder.Result.Complete -> {
                val m = r.message
                if (m.trailer == Chunked2021Decoder.Trailer.CRC_DIFFERS) violations += "bad CRC on 0x%04x".format(m.endpoint)
                messages += PhoneMessage(m.endpoint, m.payload, m.encrypted)
                trace += "0x%04x".format(m.endpoint)
                checkEncryption(m.endpoint, m.encrypted)
                onPhoneMessage(m.endpoint, m.payload)
            }
        }
    }

    private fun onPhoneAck(value: ByteArray) {
        if (value.size != 5 || value[0].toInt() != Chunked2021.ACK) violations += "malformed ack (${value.size} bytes)"
        acksFromPhone += value.copyOf()
    }

    /** GB: in clear until the list says otherwise; afterwards exactly as listed. */
    private fun checkEncryption(endpoint: Int, encrypted: Boolean) {
        if (endpoint == ZeppOsAuth.ENDPOINT) {
            if (encrypted) violations += "encrypted auth message"
            return
        }
        if (!authenticated) violations += "message on 0x%04x before authentication".format(endpoint)
        if (endpoint == ZeppOsEndpoints.SERVICES) return
        if (listSent && endpoint !in listedEndpoints) violations += "message on unlisted endpoint 0x%04x".format(endpoint)
        val shouldEncrypt = listSent && listedFlag(endpoint) == 1
        if (encrypted != shouldEncrypt) violations += "0x%04x sent ${if (encrypted) "encrypted" else "in clear"}".format(endpoint)
    }

    private fun listedFlag(endpoint: Int): Int = rawEncryptionFlags[endpoint] ?: if (endpoint in encryptedEndpoints) 1 else 0

    private suspend fun onPhoneMessage(endpoint: Int, p: ByteArray) {
        if (p.isEmpty()) {
            violations += "empty message on 0x%04x".format(endpoint)
            return
        }
        val cmd = p[0].toInt() and 0xFF
        when (endpoint) {
            ZeppOsAuth.ENDPOINT -> onAuth(p)
            ZeppOsEndpoints.SERVICES -> if (cmd == 0x03 && answerServicesList) {
                val ordered = listedEndpoints.sorted()
                val body = ByteArray(3 + 3 * ordered.size)
                body[0] = 0x04
                body[1] = ordered.size.toByte()
                body[2] = (ordered.size shr 8).toByte()
                ordered.forEachIndexed { i, ep ->
                    body[3 + 3 * i] = ep.toByte()
                    body[4 + 3 * i] = (ep shr 8).toByte()
                    body[5 + 3 * i] = listedFlag(ep).toByte()
                }
                send(ZeppOsEndpoints.SERVICES, body, encrypt = false)
                listSent = true
            }
            ZeppOsEndpoints.CONNECTION -> when (cmd) {
                0x01 -> announcedMtu?.let { announceMtu(it) }
                0x04 -> Unit // ping reply
                else -> violations += "connection command $cmd"
            }
            ZeppOsEndpoints.BATTERY -> if (cmd == 0x03) {
                // 04 | 20-byte Huami battery record: byte 1 level, byte 2 state (HuamiBatteryInfo).
                val record = ByteArray(20).also { it[1] = batteryLevel.toByte(); it[2] = if (charging) 1 else 0 }
                send(ZeppOsEndpoints.BATTERY, byteArrayOf(0x04) + record)
            }
            ZeppOsEndpoints.NOTIFICATIONS -> when (cmd) {
                0x01 -> send(ZeppOsEndpoints.NOTIFICATIONS, capabilities())
                0x03, 0x05 -> Unit // recorded in [messages]
                else -> violations += "notification command $cmd"
            }
            ZeppOsEndpoints.ALARMS -> when (cmd) {
                0x09 -> send(ZeppOsEndpoints.ALARMS, byteArrayOf(0x0a, alarms.size.toByte()) + alarms.values.fold(ByteArray(0)) { a, r -> a + r })
                0x03 -> if (p.size == 12 && p[1].toInt() == 1) {
                    val slot = p[3].toInt() and 0xFF
                    alarms[slot] = p.copyOfRange(2, 7) + ByteArray(5)
                    send(ZeppOsEndpoints.ALARMS, byteArrayOf(0x04, 0x01))
                } else {
                    violations += "malformed alarm create (${p.size} bytes)"
                }
                0x05 -> if (p.size == 3) {
                    alarms.remove(p[2].toInt() and 0xFF)
                    send(ZeppOsEndpoints.ALARMS, byteArrayOf(0x06, 0x01))
                } else {
                    violations += "malformed alarm delete"
                }
                else -> violations += "alarm command $cmd"
            }
            ZeppOsEndpoints.FIND_DEVICE -> when (cmd) {
                0x03 -> {
                    findWatchActive = true
                    send(ZeppOsEndpoints.FIND_DEVICE, byteArrayOf(0x04))
                }
                0x06 -> findWatchActive = false
                0x12 -> {
                    if (!findPhonePending) violations += "find-phone ack without a request"
                    findPhonePending = false
                    findPhoneMode?.let { send(ZeppOsEndpoints.FIND_DEVICE, byteArrayOf(0x15, it.toByte())) }
                }
                0x14 -> Unit // phone found
                else -> violations += "find device command $cmd"
            }
            ZeppOsEndpoints.MUSIC -> Unit // recorded in [messages]
            ZeppOsEndpoints.HEART_RATE -> when {
                cmd == 0x04 && p.size == 2 -> when (p[1].toInt()) {
                    0x01 -> {
                        heartRateOn = true
                        send(ZeppOsEndpoints.HEART_RATE, byteArrayOf(0x05, 0x00))
                    }
                    0x02 -> {
                        if (!heartRateOn) violations += "heart rate 'continue' while off"
                        heartRateContinues++
                    }
                    0x00 -> heartRateOn = false
                    else -> violations += "heart rate mode ${p[1]}"
                }
                else -> violations += "heart rate command $cmd"
            }
            ZeppOsEndpoints.STEPS -> if (cmd == 0x05 && p.size == 2) {
                stepsRealtimeOn = p[1].toInt() == 1
                send(ZeppOsEndpoints.STEPS, byteArrayOf(0x06, 0x00, p[1]))
            } else {
                violations += "steps command $cmd"
            }
            else -> violations += "message on endpoint 0x%04x".format(endpoint)
        }
    }

    /** InitOperation2021 seen from the watch. */
    private suspend fun onAuth(p: ByteArray) {
        if (!answerAuth) return
        when (p[0].toInt()) {
            0x04 -> {
                if (p.size != 4 + B163.PUBLIC_KEY_BYTES || p[1].toInt() != 2 || p[2].toInt() != 0 || p[3].toInt() != 2) {
                    violations += "malformed public key command"
                    return
                }
                val phonePublic = p.copyOfRange(4, p.size)
                val priv = privateKey()
                watchPrivate = priv
                val rnd = random.nextBytes(ZeppOsAuth.RANDOM_BYTES)
                watchRandom = rnd
                val shared = B163.sharedSecret(priv, phonePublic)
                val session = ZeppOsAuth.deriveSession(shared, authKey)
                // The phone's messages start at the session's sequence number; the watch's own counter
                // is not visible to GB (it does not check it), so the watch starts at the same value.
                cipher = SessionCipher(session.key, session.firstSequence)
                pendingSessionKey = session.key.copyOf()
                session.destroy()
                shared.fill(0)
                send(ZeppOsAuth.ENDPOINT, byteArrayOf(0x10, 0x04, 0x01) + rnd + B163.publicKey(priv), encrypt = false)
            }
            0x05 -> {
                val rnd = watchRandom
                val sessionKey = pendingSessionKey
                if (rnd == null || sessionKey == null) {
                    violations += "proof before the key exchange"
                    return
                }
                val expected = ZeppOsAuth.proofCommand(rnd, authKey, sessionKey)
                sessionKey.fill(0)
                pendingSessionKey = null
                if (rejectKey || !expected.contentEquals(p)) {
                    send(ZeppOsAuth.ENDPOINT, byteArrayOf(0x10, 0x05, 0x25), encrypt = false)
                } else {
                    authenticated = true
                    send(ZeppOsAuth.ENDPOINT, byteArrayOf(0x10, 0x05, 0x01), encrypt = false)
                }
            }
            else -> violations += "auth step ${p[0]}"
        }
    }

    private var pendingSessionKey: ByteArray? = null

    private fun privateKey(): ByteArray {
        while (true) {
            val k = random.nextBytes(B163.PRIVATE_KEY_BYTES)
            k[20] = (k[20].toInt() and 0x03).toByte()
            k.fill(0, 21, 24)
            if (k.any { it != 0.toByte() }) return k
        }
    }

    /** Version 5 layout as GB parses it (ZeppOsNotificationService.java:122-150). */
    private fun capabilities(): ByteArray {
        val v = notificationServiceVersion
        val body = mutableListOf<Byte>(0x02, v.toByte())
        if (v >= 4) body += listOf(100, 0, 0, 0, 0, 0).map { it.toByte() }
        if (v >= 5) body += listOf<Byte>(0, 0)
        return body.toByteArray()
    }

    // ---- Watch -> phone ----------------------------------------------------------------------

    /**
     * Sends [payload] on [endpoint] as the watch: chunked for the current MTU and, by default,
     * encrypted when the endpoint is listed encrypted and the session is up.
     */
    suspend fun send(endpoint: Int, payload: ByteArray, encrypt: Boolean? = null) {
        val c = cipher
        val doEncrypt = encrypt ?: (authenticated && listSent && listedFlag(endpoint) == 1)
        handle = (handle + 1) and 0xFF
        val chunkMtu = minOf(announcedMtu ?: 23, mtu)
        for (chunk in Chunked2021.encode(endpoint, payload, handle, chunkMtu, if (doEncrypt) c else null)) {
            notify(ZeppOsGatt.CHUNKED_READ, chunk)
        }
    }

    suspend fun announceMtu(value: Int) {
        val wire = value - 3
        send(ZeppOsEndpoints.CONNECTION, byteArrayOf(0x02, wire.toByte(), (wire shr 8).toByte()))
    }

    suspend fun ping() = send(ZeppOsEndpoints.CONNECTION, byteArrayOf(0x03))

    /** `00 | bpm` on 0x2A37, the only form GB accepts. */
    fun heartRate(bpm: Int) = notify(ZeppOsGatt.HEART_RATE_MEASUREMENT, byteArrayOf(0, bpm.toByte()))

    /** `07 | 13-byte record`, steps at record bytes 1-2. */
    suspend fun steps(today: Int) {
        val record = ByteArray(13).also { it[1] = today.toByte(); it[2] = (today shr 8).toByte() }
        send(ZeppOsEndpoints.STEPS, byteArrayOf(0x07) + record)
    }

    suspend fun startFindPhone() {
        findPhonePending = true
        send(ZeppOsEndpoints.FIND_DEVICE, byteArrayOf(0x11))
    }

    suspend fun stopFindPhone() = send(ZeppOsEndpoints.FIND_DEVICE, byteArrayOf(0x13))

    /** `05 | 03 | id u32`: the user dismissed a notification on the watch. */
    suspend fun dismissNotification(id: Int) =
        send(ZeppOsEndpoints.NOTIFICATIONS, byteArrayOf(0x05, 0x03, id.toByte(), (id shr 8).toByte(), (id shr 16).toByte(), (id shr 24).toByte()))

    suspend fun sendRawChunk(bytes: ByteArray) = notify(ZeppOsGatt.CHUNKED_READ, bytes)

    fun changeLinkMtu(newMtu: Int) {
        mtu = newMtu
    }

    private fun notify(characteristic: UUID, bytes: ByteArray) {
        if (_state.value != LinkState.CONNECTED || characteristic !in enabled) return
        val service = if (characteristic == ZeppOsGatt.HEART_RATE_MEASUREMENT) heartRateService else feE0
        out.trySend(GattNotification(CharacteristicRef(service, characteristic), bytes))
    }
}
