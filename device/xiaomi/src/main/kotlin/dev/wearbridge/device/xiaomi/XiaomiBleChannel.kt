package dev.wearbridge.device.xiaomi

import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.Direction
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.ProtocolLogSink
import dev.wearbridge.core.model.Sensitivity
import dev.wearbridge.core.protocol.bytes.ByteWriter
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import dev.wearbridge.core.protocol.engine.OperationTimeoutException
import dev.wearbridge.core.protocol.transport.CharacteristicRef
import dev.wearbridge.core.protocol.transport.GattLink
import dev.wearbridge.core.protocol.transport.GattNotification
import dev.wearbridge.core.protocol.transport.LinkState
import dev.wearbridge.core.protocol.transport.WriteType
import dev.wearbridge.device.xiaomi.ble.XiaomiBlePacket
import dev.wearbridge.device.xiaomi.ble.XiaomiBleUuids
import dev.wearbridge.device.xiaomi.crypto.AesCcm
import dev.wearbridge.device.xiaomi.crypto.XiaomiCrypto
import dev.wearbridge.device.xiaomi.crypto.XiaomiSessionKeys
import dev.wearbridge.device.xiaomi.proto.CommandType
import dev.wearbridge.device.xiaomi.proto.XiaomiCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** Cause attached to the [DeviceException] thrown when the watch NACKs a message. */
class XiaomiNackException(message: String) : Exception(message)

/**
 * Xiaomi protobuf transport over BLE GATT. Follows Gadgetbridge's XiaomiBleSupport ("XBS") and
 * XiaomiCharacteristic ("XC") in service/devices/xiaomi/ (snapshot a0948ee).
 *
 * Connection sequence (XBS:71-181):
 *  1. connect and discover services; pick the UUID set as GB does ([XiaomiBleUuids.select]); none
 *     found: [ConnectionError.Unsupported] (GB: "Failed to find known Xiaomi service", XBS:110-115);
 *  2. request an ATT MTU of 512 (XBS:154); every write carries at most MTU - 3 bytes (XC:529-532);
 *  3. enable notifications on command-write, command-read, activity-data and data-upload, in this
 *     order (XBS:156-159);
 *  4. the caller runs the handshake given by [authMode]: encrypted on the encrypted set, clear-text
 *     user id otherwise (XBS:162-178), and calls [onAuthenticated], which resets every
 *     characteristic as GB's `onAuthSuccess` does (XBS:235-240, XC:108-117).
 *
 * Each characteristic runs GB's XiaomiCharacteristic state machine ([Endpoint]). Commands go out on
 * command-write, stop-and-wait: one message at a time, each finished by the watch's ack or NACK on
 * the same characteristic. Commands come in on command-read and activity file parts on
 * activity-data; GB acknowledges those by writing to the characteristic they arrived on.
 *
 * Deliberate differences from GB, all documented in the BLE report and KNOWN_LIMITATIONS:
 *  - every wait has a timeout ([ackTimeoutMs]); GB has "TODO timeouts" (XC:74) and stalls;
 *  - a NACK fails the send with a [DeviceException] whose cause is [XiaomiNackException]; GB only
 *    calls an optional callback;
 *  - chunks the watch asks for again are sent; GB builds that transaction but never queues it
 *    (XC:351-356, no `builder.queue`);
 *  - a message restarted after an MTU change is re-encrypted from the plaintext with a fresh counter;
 *    GB re-encrypts the already encrypted bytes (XC:362 then XC:440);
 *  - the write size is taken from the negotiated MTU rather than GB's preset 247 (XBS:130-151),
 *    because the MTU exchange completes before the first message here; if the exchange fails, the
 *    link's MTU (23) is used instead of GB's 244-byte assumption;
 *  - the data-upload characteristic is optional (GB would dereference a missing one, XC:89);
 *  - received input is bounded ([MAX_MESSAGE_BYTES]) and each notification is handled in isolation.
 */
class XiaomiBleChannel(
    private val link: GattLink,
    private val scope: CoroutineScope,
    private val log: ProtocolLogSink,
    private val clock: () -> Long,
    private val verifyMac: Boolean = true,
    private val ackTimeoutMs: Long = ACK_TIMEOUT_MS,
    private val missingChunkDelayMs: Long = MISSING_CHUNK_DELAY_MS,
) : XiaomiChannel {
    enum class Role(val label: String) {
        COMMAND_READ("cmd-read"),
        COMMAND_WRITE("cmd-write"),
        ACTIVITY_DATA("activity"),
        DATA_UPLOAD("upload"),
    }

    private val _inbound = MutableSharedFlow<XiaomiInbound>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.SUSPEND)
    override val inbound: SharedFlow<XiaomiInbound> = _inbound
    override val linkState: StateFlow<LinkState> get() = link.state

    /** UUID set found by [open]. */
    @Volatile
    var uuidSet: XiaomiBleUuids.UuidSet? = null
        private set

    override val authMode: XiaomiAuthMode
        get() = if (checkNotNull(uuidSet) { "BLE channel not open" }.encrypted) XiaomiAuthMode.ENCRYPTED else XiaomiAuthMode.PLAINTEXT

    @Volatile
    private var endpoints: Map<UUID, Endpoint> = emptyMap()

    @Volatile
    private var commandWrite: Endpoint? = null

    /** Guards the session keys: [close] destroys them, so they cannot vanish mid-encryption. */
    private val crypto = Any()
    private var keys: XiaomiSessionKeys? = null
    private var ccmOut: AesCcm? = null
    private var ccmIn: AesCcm? = null

    @Volatile
    private var authenticated = false

    @Volatile
    private var encryptionActive = false

    @Volatile
    private var closed = false
    private var reader: Job? = null
    private var linkWatcher: Job? = null

    override suspend fun open() {
        link.connect()
        // Subscribed before notifications are enabled, so nothing the watch sends is missed.
        reader = scope.launch(start = CoroutineStart.UNDISPATCHED) { readLoop() }
        linkWatcher = scope.launch {
            link.state.first { it == LinkState.DISCONNECTED }
            failTransfers(notConnected("disconnected"))
        }

        val selection = XiaomiBleUuids.select(link.discoverServices()) ?: run {
            internal("No known Xiaomi BLE service found", error = true)
            throw DeviceException(ConnectionError.Unsupported("No known Xiaomi BLE service on this device"))
        }
        val set = selection.set
        uuidSet = set
        val all = listOfNotNull(
            Endpoint(Role.COMMAND_WRITE, selection.commandWrite),
            Endpoint(Role.COMMAND_READ, selection.commandRead),
            Endpoint(Role.ACTIVITY_DATA, selection.activityData),
            // GB never increments the counter on data upload (XBS:150). WearBridge does not upload.
            selection.dataUpload?.let { Endpoint(Role.DATA_UPLOAD, it, incrementNonce = false) },
        )
        endpoints = all.associateBy { it.ref.characteristic }
        commandWrite = all.first { it.role == Role.COMMAND_WRITE }
        internal("Xiaomi BLE UUID set ${set.number} (${if (set.encrypted) "encrypted" else "plaintext"}), " +
            "data upload ${if (selection.dataUpload != null) "present" else "absent"}")

        try {
            link.requestMtu(REQUESTED_MTU)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            internal("MTU request failed (${e.javaClass.simpleName}); continuing with ATT MTU ${link.mtu}", error = true)
        }
        internal("ATT MTU ${link.mtu}: up to ${maxWriteSize()} bytes per write")

        for (ep in all) {
            // GB's NotifyAction prefers notifications and falls back to indications
            // (NotifyAction.java:101-113); with neither property it writes no descriptor.
            if (!ep.info.canNotify && !ep.info.canIndicate) {
                internal("${ep.role} supports neither notifications nor indications; not enabled")
                continue
            }
            link.setNotifications(ep.ref, true, indicate = !ep.info.canNotify)
        }
    }

    override fun setSessionKeys(sessionKeys: XiaomiSessionKeys) = synchronized(crypto) {
        keys = sessionKeys
        ccmOut = AesCcm(sessionKeys.encryptionKey, XiaomiCrypto.CCM_TAG_LENGTH)
        ccmIn = AesCcm(sessionKeys.decryptionKey, XiaomiCrypto.CCM_TAG_LENGTH)
    }

    override fun encryptCcm(plaintext: ByteArray, counter: Int): ByteArray = synchronized(crypto) {
        val k = requireNotNull(keys) { "Session keys not set" }
        requireNotNull(ccmOut).encrypt(XiaomiCrypto.ccmNonce(k.encryptionNonce, counter), plaintext)
    }

    override suspend fun onAuthenticated() {
        val set = checkNotNull(uuidSet) { "BLE channel not open" }
        if (set.encrypted) synchronized(crypto) {
            check(keys != null) { "Session keys not set" }
            encryptionActive = true
        }
        authenticated = true
        endpoints.values.forEach { it.resetAfterAuth() }
    }

    override suspend fun send(command: XiaomiCommand, description: String) {
        val isAuth = command.type == CommandType.AUTH
        val ep = commandWrite ?: throw notConnected("not connected")
        if (closed) throw notConnected("not connected")
        check(isAuth || authenticated) { "Not authenticated" }
        ep.send(command.encode(), "$description (${command.type},${command.subtype})", if (isAuth) Sensitivity.SECRET else Sensitivity.PERSONAL)
    }

    override suspend fun close(): Unit = withContext(NonCancellable) {
        closed = true
        reader?.cancel()
        linkWatcher?.cancel()
        endpoints.values.forEach { it.cancelTimer() }
        failTransfers(notConnected("disconnected"))
        runCatching { link.close() }
        synchronized(crypto) {
            encryptionActive = false
            authenticated = false
            keys?.destroy()
            keys = null
            ccmOut = null
            ccmIn = null
        }
    }

    // ---------------------------------------------------------------------------------------------

    /** GB: `maxWriteSize = mtu - 3` (XC:529-532), kept within the ATT limits. */
    private fun maxWriteSize(): Int = minOf(maxOf(link.mtu, MIN_ATT_MTU) - ATT_HEADER, MAX_ATTRIBUTE_VALUE)

    /**
     * The reader must never die from bad input (audit H1): each notification is handled in
     * isolation. If the notification stream itself fails, the link is closed so the device sees a
     * link loss.
     */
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
            internal("BLE reader stopped (${e.javaClass.simpleName})", error = true)
            runCatching { link.close() }
        } finally {
            failTransfers(notConnected("disconnected"))
        }
    }

    private suspend fun onNotification(n: GattNotification) {
        val ep = endpoints[n.ref.characteristic] ?: run {
            internal("Notification from unexpected characteristic ${n.ref} ignored")
            return
        }
        when (val p = XiaomiBlePacket.decode(n.value)) {
            is XiaomiBlePacket.Chunk -> ep.onChunk(p)
            is XiaomiBlePacket.ChunkedStart -> ep.onChunkedStart(p)
            is XiaomiBlePacket.ChunkedAck, is XiaomiBlePacket.Ack -> ep.onSenderEvent(p)
            is XiaomiBlePacket.Single -> ep.onSingle(p)
            is XiaomiBlePacket.Unknown -> internal("${ep.role.label}: unhandled packet type ${p.type}")
        }
    }

    private fun failTransfers(cause: Throwable) = endpoints.values.forEach { it.failTransfer(cause) }

    /** Watch-to-phone payloads are always decrypted with counter 0 (XiaomiAuthService.java:188-199). */
    private fun decrypt(role: Role, payload: ByteArray): ByteArray? = synchronized(crypto) {
        val k = keys
        val ccm = ccmIn
        if (k == null || ccm == null) {
            internal("${role.label}: encrypted message before key exchange; dropped", error = true)
            return null
        }
        try {
            ccm.decrypt(XiaomiCrypto.ccmNonce(k.decryptionNonce, 0), payload, verifyTag = verifyMac)
        } catch (e: Exception) {
            internal("${role.label}: could not decrypt a ${payload.size}-byte message (${e.javaClass.simpleName}); dropped", error = true)
            null
        }
    }

    /** Activity file parts are health data: logged by size only, never with their bytes. */
    private suspend fun emitActivity(plain: ByteArray) {
        log.log(ProtocolEvent(clock(), link.address, Direction.RX, "ble activity", "activity part", plain.size, Sensitivity.PERSONAL))
        _inbound.emit(XiaomiInbound.Activity(plain))
    }

    private suspend fun emitCommand(plain: ByteArray) {
        val cmd = try {
            XiaomiCommand.decode(plain)
        } catch (e: ProtocolFormatException) {
            internal("Undecodable command (${plain.size} bytes): ${e.message}", error = true)
            return
        } catch (e: Exception) {
            internal("Undecodable command (${plain.size} bytes): ${e.javaClass.simpleName}", error = true)
            return
        }
        log.log(ProtocolEvent(clock(), link.address, Direction.RX, "cmd ${cmd.type},${cmd.subtype}", cmd.toString(), plain.size,
            if (cmd.type == CommandType.AUTH) Sensitivity.SECRET else Sensitivity.PERSONAL, plain))
        _inbound.emit(XiaomiInbound.Command(cmd))
    }

    private fun notConnected(detail: String) = DeviceException(ConnectionError.GattError(-1, detail))

    private fun internal(summary: String, error: Boolean = false) =
        log.log(ProtocolEvent(clock(), link.address, Direction.INTERNAL, "ble", summary, isError = error, sensitivity = Sensitivity.PUBLIC))

    /** One characteristic with GB's XiaomiCharacteristic send and receive state. */
    private inner class Endpoint(val role: Role, found: XiaomiBleUuids.Found, private val incrementNonce: Boolean = true) {
        val ref: CharacteristicRef = found.ref
        val info = found.info

        /**
         * GB's WriteAction does not set a write type (WriteAction.java:44-59), so Android's default
         * applies: "no response" when the characteristic supports it. INFERRED (Android framework).
         */
        private val writeType = if (info.canWriteNoResponse) WriteType.WITHOUT_RESPONSE else WriteType.WITH_RESPONSE
        private val channelName = "ble ${role.label}"

        // ---- Receiving (XC:235-296) ----
        private val rxLock = Mutex()
        private var numChunks = 0
        private val received = HashMap<Int, ByteArray>()
        private var receivedBytes = 0

        @Volatile
        private var missingTimer: Job? = null

        // ---- Sending (XC:423-509) ----
        private val txLock = Mutex()

        /** XC:62; set to 1 after authentication, "0 is used by auth service" (XC:110). */
        private var encryptedIndex = 0

        @Volatile
        private var transfer: Channel<XiaomiBlePacket>? = null

        suspend fun resetAfterAuth() {
            txLock.withLock { encryptedIndex = 1 }
            rxLock.withLock { resetReceiveLocked() }
        }

        fun cancelTimer() {
            missingTimer?.cancel()
        }

        fun failTransfer(cause: Throwable) {
            transfer?.close(cause)
        }

        // ---- Receive path ----

        /** GB acks a single packet before decrypting it (XC:374-394). */
        suspend fun onSingle(p: XiaomiBlePacket.Single) {
            writeControl(XiaomiBlePacket.ACK, "ack")
            val plain = if (p.encryption == XiaomiBlePacket.SINGLE_ENCRYPTED) decrypt(role, p.body) ?: return else p.body
            deliver(plain)
        }

        /** XC:283-296. A start whose encrypted flag differs from the set's flag is dropped. */
        suspend fun onChunkedStart(p: XiaomiBlePacket.ChunkedStart) {
            val expected = if (checkNotNull(uuidSet).encrypted) 1 else 0
            if (p.encrypted != expected) {
                internal("${role.label}: chunked start with encrypted=${p.encrypted}, expected $expected; dropped", error = true)
                return
            }
            rxLock.withLock {
                resetReceiveLocked()
                numChunks = p.numChunks
            }
            writeControl(XiaomiBlePacket.START_ACK, "chunked start ack (${p.numChunks} chunks)")
        }

        /** XC:238-277: chunks are stored by index; the last one completes the message. */
        suspend fun onChunk(p: XiaomiBlePacket.Chunk) {
            val complete: ByteArray = rxLock.withLock {
                if (p.index > numChunks) {
                    internal("${role.label}: ignoring chunk ${p.index}, expecting $numChunks")
                    return
                }
                val previous = received.put(p.index, p.data)
                if (previous != null) internal("${role.label}: chunk ${p.index} received again")
                receivedBytes += p.data.size - (previous?.size ?: 0)
                if (receivedBytes > MAX_MESSAGE_BYTES) {
                    internal("${role.label}: chunked message over $MAX_MESSAGE_BYTES bytes; dropped", error = true)
                    resetReceiveLocked()
                    return
                }
                if (received.size < numChunks) {
                    rescheduleMissingTimerLocked()
                    return
                }
                val out = ByteWriter(receivedBytes)
                for (i in 1..numChunks) out.bytes(received.getValue(i))
                resetReceiveLocked()
                out.toByteArray()
            }
            writeControl(XiaomiBlePacket.END_ACK, "chunked end ack")
            if (complete.isEmpty()) {
                internal("${role.label}: reassembled message is empty", error = true)
                return
            }
            // On the encrypted set GB decrypts every reassembled message (XC:265-267).
            val plain = if (checkNotNull(uuidSet).encrypted) decrypt(role, complete) ?: return else complete
            deliver(plain)
        }

        private fun resetReceiveLocked() {
            missingTimer?.cancel()
            missingTimer = null
            numChunks = 0
            received.clear()
            receivedBytes = 0
        }

        /** GB requests missing chunks when none arrived for 5 s (XC:206-213). */
        private fun rescheduleMissingTimerLocked() {
            missingTimer?.cancel()
            missingTimer = scope.launch {
                delay(missingChunkDelayMs)
                requestMissingChunks()
            }
        }

        /** XC:172-204: at most `(maxWriteSize - 4) / 2` indexes per request; sent once. */
        private suspend fun requestMissingChunks() {
            val request = rxLock.withLock {
                if (numChunks <= 0) return
                val missing = (1..numChunks).filter { it !in received }
                val count = minOf(missing.size, XiaomiBlePacket.maxResendEntries(maxWriteSize()))
                if (count == 0) return
                missing.take(count)
            }
            internal("${role.label}: no chunk for $missingChunkDelayMs ms; asking for ${request.size} missing chunk(s)")
            writeControl(XiaomiBlePacket.resendRequest(request), "missing chunks request")
        }

        private suspend fun deliver(plain: ByteArray) = when (role) {
            Role.COMMAND_READ -> emitCommand(plain)
            Role.ACTIVITY_DATA -> emitActivity(plain)
            // GB has no channel handler for these characteristics (XC:271-272, XC:389-392).
            else -> internal("${role.label}: ${plain.size}-byte message has no handler; dropped")
        }

        /** Acks and NACKs for the message this endpoint is sending (XC:297-416). */
        fun onSenderEvent(p: XiaomiBlePacket) {
            val t = transfer
            if (t == null) {
                internal("${role.label}: $p while nothing is being sent; ignored")
                return
            }
            t.trySend(p)
        }

        // ---- Send path ----

        suspend fun send(plain: ByteArray, description: String, sensitivity: Sensitivity) = txLock.withLock {
            var restarts = 0
            while (!transmit(plain, description, sensitivity)) {
                if (++restarts > MAX_RESTARTS) {
                    throw DeviceException(ConnectionError.ProtocolError("Watch kept restarting $description"))
                }
                internal("${role.label}: MTU changed while sending $description; sending it again")
            }
        }

        /** GB's `sendNext` (XC:423-499). Returns false when the watch asked for a restart. */
        private suspend fun transmit(plain: ByteArray, description: String, sensitivity: Sensitivity): Boolean {
            val encryptedSet = checkNotNull(uuidSet).encrypted
            val prepared = synchronized(crypto) {
                if (closed) throw notConnected("not connected")
                // XC:437-441: encrypt only on the encrypted set once the handshake finished.
                val encrypt = encryptedSet && encryptionActive
                val counter = if (incrementNonce) encryptedIndex else 0
                if (encrypt && counter > 0xFFFF) {
                    // The wire field is a u16; GB would truncate it and desynchronise (XC:452, XC:484).
                    throw DeviceException(ConnectionError.ProtocolError("BLE encryption counter exhausted; reconnect"))
                }
                val body = if (encrypt) {
                    requireNotNull(ccmOut).encrypt(XiaomiCrypto.ccmNonce(requireNotNull(keys).encryptionNonce, counter), plain)
                } else {
                    plain
                }
                Prepared(encrypt, counter, body)
            }
            // GB reads the size once per message (`maxWriteSizeForCurrentMessage`, XC:443-444).
            val maxWrite = maxWriteSize()
            if (!XiaomiBlePacket.shouldChunk(encryptedSet, prepared.body.size, maxWrite)) {
                if (prepared.encrypt && incrementNonce) encryptedIndex++
                sendSingle(XiaomiBlePacket.single(prepared.encrypt, prepared.counter, prepared.body), description, sensitivity)
                return true
            }
            // XC:447-455: the counter goes in front of the ciphertext before it is cut into chunks.
            val payload = if (prepared.encrypt && incrementNonce) {
                encryptedIndex++
                ByteWriter(prepared.body.size + 2).u16le(prepared.counter).bytes(prepared.body).toByteArray()
            } else {
                prepared.body
            }
            return sendChunked(payload, prepared.encrypt, maxWrite, description, sensitivity)
        }

        /** XC:473-497, then the ack handling of XC:395-416. */
        private suspend fun sendSingle(frame: ByteArray, description: String, sensitivity: Sensitivity) {
            val events = openTransfer()
            try {
                write(frame, "$description, single", sensitivity)
                while (true) {
                    when (val ev = awaitEvent(events, description)) {
                        is XiaomiBlePacket.Ack -> if (ev.result == 0) return else throw nack(description, "result ${ev.result}")
                        else -> internal("${role.label}: $ev while waiting for the ack of $description; ignored")
                    }
                }
            } finally {
                closeTransfer(events)
            }
        }

        /** XC:457-471, then the chunked-ack handling of XC:297-373. */
        private suspend fun sendChunked(payload: ByteArray, encrypt: Boolean, maxWrite: Int, description: String, sensitivity: Sensitivity): Boolean {
            val chunkPayloadSize = maxWrite - XiaomiBlePacket.CHUNK_HEADER
            val count = XiaomiBlePacket.numChunks(payload.size, maxWrite)
            if (count > 0xFFFF) {
                throw DeviceException(ConnectionError.ProtocolError("Command too large for one BLE transfer (${payload.size} bytes)"))
            }
            val events = openTransfer()
            try {
                write(XiaomiBlePacket.chunkedStart(encrypt, count), "$description, chunked start ($count chunks)", Sensitivity.PUBLIC)
                var rounds = 0
                while (true) {
                    val ev = awaitEvent(events, description)
                    if (ev !is XiaomiBlePacket.ChunkedAck) {
                        internal("${role.label}: $ev while sending $description in chunks; ignored")
                        continue
                    }
                    when (ev.subtype) {
                        XiaomiBlePacket.CHUNK_ACK_START -> {
                            rounds = nextRound(rounds, description)
                            writeChunks(payload, 1..count, chunkPayloadSize, count, description, sensitivity)
                        }
                        XiaomiBlePacket.CHUNK_ACK_END -> return true
                        XiaomiBlePacket.CHUNK_ACK_NACK -> throw nack(description, "chunked NACK")
                        XiaomiBlePacket.CHUNK_ACK_RESEND -> {
                            val requested = ev.requestedChunks
                            when {
                                requested.isNotEmpty() -> {
                                    val valid = requested.filter { it in 1..count }
                                    if (valid.size != requested.size) {
                                        internal("${role.label}: ignoring ${requested.size - valid.size} invalid chunk index(es)", error = true)
                                    }
                                    rounds = nextRound(rounds, description)
                                    internal("${role.label}: watch asked for ${valid.size} chunk(s) of $description again")
                                    writeChunks(payload, valid, chunkPayloadSize, count, description, sensitivity)
                                }
                                // XC:360-367: no list and a changed MTU means "send it all again".
                                maxWriteSize() != maxWrite -> return false
                                else -> internal("${role.label}: resend request without chunk list for $description; ignored")
                            }
                        }
                        else -> internal("${role.label}: unknown chunked ack subtype ${ev.subtype} for $description")
                    }
                }
            } finally {
                closeTransfer(events)
            }
        }

        private suspend fun writeChunks(payload: ByteArray, indexes: Iterable<Int>, chunkPayloadSize: Int, count: Int, description: String, sensitivity: Sensitivity) {
            for (i in indexes) write(XiaomiBlePacket.chunk(payload, i, chunkPayloadSize), "$description, chunk $i/$count", sensitivity)
        }

        private fun nextRound(rounds: Int, description: String): Int {
            if (rounds >= MAX_TRANSMIT_ROUNDS) {
                throw DeviceException(ConnectionError.ProtocolError("Watch kept asking for the chunks of $description"))
            }
            return rounds + 1
        }

        private fun openTransfer(): Channel<XiaomiBlePacket> {
            val events = Channel<XiaomiBlePacket>(Channel.UNLIMITED)
            transfer = events
            if (closed || link.state.value == LinkState.DISCONNECTED) events.close(notConnected("not connected"))
            return events
        }

        private fun closeTransfer(events: Channel<XiaomiBlePacket>) {
            if (transfer === events) transfer = null
            events.close()
        }

        private suspend fun awaitEvent(events: Channel<XiaomiBlePacket>, what: String): XiaomiBlePacket =
            withTimeoutOrNull(ackTimeoutMs) { events.receive() } ?: throw OperationTimeoutException("BLE ack for $what", ackTimeoutMs)

        private fun nack(description: String, detail: String): DeviceException {
            internal("${role.label}: watch rejected $description ($detail)", error = true)
            return DeviceException(ConnectionError.ProtocolError("Watch rejected $description ($detail)"), XiaomiNackException(detail))
        }

        /** Control packets carry no personal data. A failed write must not stop the reader. */
        private suspend fun writeControl(bytes: ByteArray, description: String) {
            try {
                write(bytes, description, Sensitivity.PUBLIC)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                internal("${role.label}: could not write $description (${e.javaClass.simpleName})", error = true)
            }
        }

        private suspend fun write(bytes: ByteArray, description: String, sensitivity: Sensitivity) {
            val start = clock()
            link.write(ref, bytes, writeType)
            log.log(ProtocolEvent(start, link.address, Direction.TX, channelName, description, bytes.size, sensitivity, bytes,
                durationMs = clock() - start))
        }
    }

    /** A message ready to frame: encrypted or not, with the counter used for its nonce. */
    private class Prepared(val encrypt: Boolean, val counter: Int, val body: ByteArray)

    companion object {
        /** GB requests the largest MTU (XBS:153-154). */
        const val REQUESTED_MTU = 512

        /** "subtract ATT packet header size" (XC:530-531). */
        const val ATT_HEADER = 3

        /** Default and minimum LE ATT MTU (Bluetooth Core spec; also the [GattLink.mtu] contract). */
        const val MIN_ATT_MTU = 23

        /** Largest attribute value (Bluetooth Core spec); caps the write size for MTUs above 515. */
        const val MAX_ATTRIBUTE_VALUE = 512

        /** GB's `TIMEOUT_TASK_DELAY` before asking for missing chunks (XC:49). */
        const val MISSING_CHUNK_DELAY_MS = 5_000L

        /** WearBridge choice: GB never times out a send ("TODO timeouts", XC:74). */
        const val ACK_TIMEOUT_MS = 5_000L

        /** WearBridge limit (not a protocol fact) on one reassembled incoming message. */
        const val MAX_MESSAGE_BYTES = 1 shl 20

        /** WearBridge limits: rounds of chunk (re)sending per message, and MTU restarts. */
        const val MAX_TRANSMIT_ROUNDS = 4
        const val MAX_RESTARTS = 2
    }
}
