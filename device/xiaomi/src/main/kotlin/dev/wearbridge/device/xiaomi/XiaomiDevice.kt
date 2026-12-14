package dev.wearbridge.device.xiaomi

import dev.wearbridge.core.model.ActivityData
import dev.wearbridge.core.model.ActivitySyncFeature
import dev.wearbridge.core.model.ActivitySyncProgress
import dev.wearbridge.core.model.ActivitySyncResult
import dev.wearbridge.core.model.Alarm
import dev.wearbridge.core.model.AlarmFeature
import dev.wearbridge.core.model.BatteryInfo
import dev.wearbridge.core.model.CallFeature
import dev.wearbridge.core.model.CallState
import dev.wearbridge.core.model.Capability
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.ConnectionState
import dev.wearbridge.core.model.DeviceEvent
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.DeviceFeature
import dev.wearbridge.core.model.DeviceInfo
import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.core.model.Direction
import dev.wearbridge.core.model.FindDeviceFeature
import dev.wearbridge.core.model.FindPhoneFeature
import dev.wearbridge.core.model.IncomingCall
import dev.wearbridge.core.model.MusicFeature
import dev.wearbridge.core.model.MusicState
import dev.wearbridge.core.model.NotificationFeature
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.RealtimeHeartRateFeature
import dev.wearbridge.core.model.Sensitivity
import dev.wearbridge.core.model.SupportLevel
import dev.wearbridge.core.model.TimeSyncFeature
import dev.wearbridge.core.model.Transport
import dev.wearbridge.core.model.WearNotification
import dev.wearbridge.core.model.WearableDevice
import dev.wearbridge.core.protocol.driver.DriverDependencies
import dev.wearbridge.core.protocol.engine.OperationTimeoutException
import dev.wearbridge.core.protocol.engine.PendingRequests
import dev.wearbridge.core.protocol.transport.LinkState
import dev.wearbridge.device.xiaomi.activity.ActivityFileAssembler
import dev.wearbridge.device.xiaomi.activity.XiaomiActivityFetcher
import dev.wearbridge.device.xiaomi.crypto.XiaomiCrypto
import dev.wearbridge.device.xiaomi.proto.CommandType
import dev.wearbridge.device.xiaomi.proto.XiaomiCommand
import dev.wearbridge.device.xiaomi.proto.XiaomiMessages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong

import kotlin.coroutines.CoroutineContext
import kotlin.reflect.KClass

/** Phone details sent (encrypted) to the wearable during authentication. */
data class PhoneIdentity(val apiLevel: Int, val name: String, val region: String)

/**
 * Xiaomi protobuf-protocol device over Bluetooth Classic SPP ([XiaomiSppChannel]) or BLE
 * ([XiaomiBleChannel]). Models that only list [Transport.BLE] use BLE; every other model, including
 * those Gadgetbridge can drive over either transport, uses SPP.
 *
 * Encrypted authentication (SPP, and the encrypted BLE UUID set; Gadgetbridge XiaomiAuthService,
 * verified by known-answer tests):
 *  1. phone -> (1,26) Auth.phoneNonce{16 random bytes}
 *  2. watch -> (1,26) Auth.watchNonce{nonce, hmac}
 *  3. keys = HKDF-SHA256(salt = phoneNonce||watchNonce, ikm = authKey, "miwear-auth", 64);
 *     check hmac == HMAC(decKey, watchNonce||phoneNonce) (constant time)
 *  4. phone -> (1,27) Auth.authStep3{HMAC(encKey, phoneNonce||watchNonce), CCM(encKey, AuthDeviceInfo)}
 *  5. watch -> (1,27) => authenticated; further commands are encrypted.
 *
 * Clear-text authentication (the other BLE UUID sets, GB XiaomiAuthService.java:99-111, 148-158):
 *  phone -> (1,5) Auth.userId; watch -> (1,5) Auth.status, 1 = authenticated; traffic stays plaintext.
 *  The user id is the numeric id stored under [USER_ID_SECRET].
 */
class XiaomiDevice(
    override val address: String,
    override val model: DeviceModel,
    private val deps: DriverDependencies,
    private val phoneIdentity: () -> PhoneIdentity,
    private val use24HourClock: () -> Boolean = { true },
    context: CoroutineContext,
    private val responseTimeoutMs: Long = 10_000,
    private val random: SecureRandom = SecureRandom(),
) : WearableDevice {
    /**
     * Last line of defence (audit H1): an exception escaping a device coroutine must not reach the
     * thread's uncaught-exception handler, which would kill the app. It is logged without detail and
     * the connection is failed. Malformed input is normally caught earlier, per packet and command.
     */
    private val crashGuard = CoroutineExceptionHandler { _, e -> onUnexpectedFailure(e) }
    private val scope = CoroutineScope(context + SupervisorJob() + crashGuard)
    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    override val connectionState: StateFlow<ConnectionState> = _state.asStateFlow()
    private val _info = MutableStateFlow<DeviceInfo?>(null)
    override val deviceInfo: StateFlow<DeviceInfo?> = _info.asStateFlow()
    private val _battery = MutableStateFlow<BatteryInfo?>(null)
    override val battery: StateFlow<BatteryInfo?> = _battery.asStateFlow()
    private val _events = MutableSharedFlow<DeviceEvent>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: Flow<DeviceEvent> = _events.asSharedFlow()
    private val _capabilities = MutableStateFlow(model.capabilities)
    override val capabilities: StateFlow<Set<Capability>> = _capabilities.asStateFlow()

    private val pending = PendingRequests<Pair<Int, Int>, XiaomiCommand>()
    private val lifecycle = Mutex()
    private var channel: XiaomiChannel? = null
    private var dispatcher: Job? = null
    private var linkWatcher: Job? = null

    /** Serialises activity syncs: one at a time per device. */
    private val activitySyncLock = Mutex()

    /** Receives activity-channel parts while a sync runs; null otherwise (parts are then dropped). */
    @Volatile
    private var activityParts: ActivityPartQueue? = null

    /**
     * Never blocks the dispatcher (which also delivers command replies); memory is bounded by
     * [ACTIVITY_QUEUE_MAX_BYTES] instead of a part count.
     */
    private class ActivityPartQueue {
        val channel = Channel<ByteArray>(Channel.UNLIMITED)
        private val queuedBytes = AtomicLong()

        fun offer(bytes: ByteArray): Boolean {
            if (queuedBytes.addAndGet(bytes.size.toLong()) > ACTIVITY_QUEUE_MAX_BYTES || channel.trySend(bytes).isFailure) {
                queuedBytes.addAndGet(-bytes.size.toLong())
                return false
            }
            return true
        }

        suspend fun take(): ByteArray = channel.receive().also { queuedBytes.addAndGet(-it.size.toLong()) }
    }

    /** Notification id -> source package, needed to dismiss on the watch. Bounded. */
    private val notificationPackages = object : LinkedHashMap<Int, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String>?) = size > 256
    }

    override suspend fun connect() = lifecycle.withLock {
        if (_state.value == ConnectionState.Ready) return@withLock
        if (model.supportLevel == SupportLevel.DETECTION_ONLY) {
            fail(ConnectionError.Unsupported(model.notes))
        }
        // Credential copies are zeroed on every path, including failures and cancellation (audit L3).
        var authKey: ByteArray? = null
        var userId: ByteArray? = null
        try {
            _state.value = ConnectionState.Connecting
            val ble = usesBle(model)
            authKey = deps.secrets.secret(address, AUTH_KEY_SECRET)
            // Which handshake a BLE watch needs is only known after service discovery, so either
            // credential is accepted up front (GB XiaomiCoordinator.validateAuthKey accepts both).
            if (ble) userId = deps.secrets.secret(address, USER_ID_SECRET)
            val key = authKey
            if (key == null && userId == null) fail(ConnectionError.AuthKeyMissing())
            if (key != null && key.size != XiaomiCrypto.AUTH_KEY_LENGTH) fail(ConnectionError.AuthKeyMissing("Stored key has wrong length"))

            val verifyMac = model.id !in XiaomiModels.skipMacCheck
            val ch: XiaomiChannel = if (ble) {
                XiaomiBleChannel(deps.links.gatt(address), scope, deps.log, deps.clock, verifyMac = verifyMac)
            } else {
                XiaomiSppChannel(deps.links.stream(address), scope, deps.log, deps.clock, verifyMac = verifyMac)
            }
            channel = ch
            // UNDISPATCHED: subscribed before open() returns, so no early reply is missed (audit L15).
            dispatcher = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                ch.inbound.collect {
                    when (it) {
                        is XiaomiInbound.Command -> dispatch(it.command)
                        is XiaomiInbound.Activity -> onActivityPart(it.bytes)
                    }
                }
            }
            ch.open()

            _state.value = ConnectionState.Authenticating
            when (ch.authMode) {
                XiaomiAuthMode.ENCRYPTED -> authenticate(ch, key
                    ?: fail(ConnectionError.AuthKeyMissing("This watch uses the encrypted handshake, which needs the 32-hex-digit key")))
                XiaomiAuthMode.PLAINTEXT -> authenticatePlaintext(ch, userId
                    ?: fail(ConnectionError.AuthKeyMissing("This watch uses the clear-text handshake, which needs the numeric user ID")))
            }
            key?.fill(0)
            userId?.fill(0)

            _state.value = ConnectionState.Initializing
            initialize()
            _state.value = ConnectionState.Ready
            watchLink(ch)
        } catch (e: DeviceException) {
            teardown()
            _state.value = ConnectionState.Failed(e.error)
            throw e
        } catch (e: OperationTimeoutException) {
            teardown()
            val err = ConnectionError.Timeout(e.operation)
            _state.value = ConnectionState.Failed(err)
            throw DeviceException(err, e)
        } catch (e: CancellationException) {
            teardown()
            _state.value = ConnectionState.Disconnected
            throw e
        } catch (e: Exception) {
            teardown()
            val err = ConnectionError.ProtocolError("${e.javaClass.simpleName}: ${e.message}")
            _state.value = ConnectionState.Failed(err)
            throw DeviceException(err, e)
        } finally {
            authKey?.fill(0)
            userId?.fill(0)
        }
    }

    override suspend fun disconnect() = lifecycle.withLock {
        teardown()
        _state.value = ConnectionState.Disconnected
    }

    /** Releases the device permanently (also cancels its coroutines). */
    override suspend fun dispose() {
        disconnect()
        scope.cancel()
    }

    /**
     * After the device is ready, a drop of the RFCOMM link (out of range, Bluetooth toggled) must be
     * reported as [ConnectionError.LinkLost] so the connection manager can schedule a reconnect.
     */
    private fun watchLink(ch: XiaomiChannel) {
        linkWatcher = scope.launch {
            ch.linkState.first { it == LinkState.DISCONNECTED }
            // Handle in a separate coroutine: teardown() cancels this watcher.
            scope.launch {
                lifecycle.withLock {
                    if (channel === ch && _state.value == ConnectionState.Ready) {
                        internal("Link lost", error = true)
                        teardown()
                        _state.value = ConnectionState.Failed(ConnectionError.LinkLost())
                    }
                }
            }
        }
    }

    private suspend fun teardown() {
        linkWatcher?.cancel()
        linkWatcher = null
        pending.failAll(DeviceException(ConnectionError.GattError(-1, "disconnected")))
        activityParts?.channel?.close(DeviceException(ConnectionError.LinkLost("activity sync interrupted")))
        dispatcher?.cancel()
        dispatcher = null
        channel?.close()
        channel = null
    }

    private fun fail(error: ConnectionError): Nothing = throw DeviceException(error)

    private suspend fun authenticate(ch: XiaomiChannel, authKey: ByteArray) {
        val phoneNonce = ByteArray(XiaomiCrypto.NONCE_LENGTH).also(random::nextBytes)
        val nonceReply = request(XiaomiMessages.Auth.nonceRequest(phoneNonce), "auth step 1")
        val watch = XiaomiMessages.Auth.parseWatchNonce(nonceReply)
            ?: fail(ConnectionError.ProtocolError("Auth reply without watch nonce"))

        val keys = XiaomiCrypto.deriveSessionKeys(authKey, phoneNonce, watch.nonce)
        val expected = XiaomiCrypto.hmacSha256(keys.decryptionKey, watch.nonce, phoneNonce)
        if (!MessageDigest.isEqual(expected, watch.hmac)) {
            keys.destroy()
            fail(ConnectionError.AuthFailed("Watch HMAC mismatch: the auth key does not match this device"))
        }
        ch.setSessionKeys(keys)

        val identity = phoneIdentity()
        val encryptedNonces = XiaomiCrypto.hmacSha256(keys.encryptionKey, phoneNonce, watch.nonce)
        val encryptedInfo = ch.encryptCcm(XiaomiMessages.Auth.deviceInfo(identity.apiLevel, identity.name, identity.region), 0)
        request(XiaomiMessages.Auth.step3(encryptedNonces, encryptedInfo), "auth step 3")
        // Gadgetbridge treats any (1,27) reply as success; the meaning of its status fields is unknown.
        ch.onAuthenticated()
        internal("Authenticated; session encrypted")
    }

    /**
     * Clear-text handshake (GB XiaomiAuthService.startClearTextHandshake, :99-111). GB sends the stored
     * key string, or "0000000000" when none is stored (:315-324); WearBridge sends only a stored
     * numeric id and never a default.
     */
    private suspend fun authenticatePlaintext(ch: XiaomiChannel, userId: ByteArray) {
        if (!isValidUserId(userId)) fail(ConnectionError.AuthKeyMissing("The stored user ID must be 1 to $MAX_USER_ID_LENGTH digits"))
        val reply = request(XiaomiMessages.Auth.userIdRequest(userId), "auth (user id)")
        val status = XiaomiMessages.Auth.parseStatus(reply)
        if (status != 1) fail(ConnectionError.AuthFailed("The watch refused the user ID (status ${status ?: "missing"})"))
        ch.onAuthenticated()
        internal("Authenticated; session in plaintext (clear-text handshake)")
    }

    private suspend fun initialize() {
        try {
            syncTimeInternal()
        } catch (e: DeviceException) {
            // Only BLE has NACKs. GB ignores a NACK of the clock (no callback); so does the connection.
            if (e.cause !is XiaomiNackException) throw e
            internal("Watch rejected the clock update", error = true)
        }
        runCatching { request(XiaomiMessages.System.request(XiaomiMessages.System.CMD_DEVICE_INFO), "device info") }
            .onFailure { internal("Device info not received: ${it.message}", error = true) }
        runCatching { request(XiaomiMessages.System.request(XiaomiMessages.System.CMD_BATTERY), "battery") }
            .onFailure { internal("Battery not received: ${it.message}", error = true) }
    }

    private suspend fun send(cmd: XiaomiCommand, description: String) {
        val ch = channel ?: throw DeviceException(ConnectionError.GattError(-1, "not connected"))
        ch.send(cmd, description)
    }

    /** Sends [cmd] and waits for the reply with the same (type, subtype). */
    private suspend fun request(cmd: XiaomiCommand, description: String, replyKey: Pair<Int, Int> = cmd.key): XiaomiCommand =
        pending.await(replyKey, responseTimeoutMs) { send(cmd, description) }

    /**
     * A command whose nested messages are malformed is dropped (logged without content) instead of
     * failing the dispatcher (audit H1). A waiting request still gets the reply: its own parser then
     * fails and the request reports a protocol error.
     */
    private suspend fun dispatch(cmd: XiaomiCommand) {
        guarded(cmd) { updateState(cmd) }
        if (pending.complete(cmd.key, cmd)) return
        guarded(cmd) { handleUnsolicited(cmd) }
    }

    private suspend inline fun guarded(cmd: XiaomiCommand, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            internal("Dropped malformed command ${cmd.type},${cmd.subtype} (${e.javaClass.simpleName})", error = true)
        }
    }

    /** State updates are applied whether or not someone is waiting for the reply. */
    private fun updateState(cmd: XiaomiCommand) {
        when (cmd.key) {
            CommandType.SYSTEM to XiaomiMessages.System.CMD_BATTERY ->
                XiaomiMessages.System.parseBattery(cmd)?.let { _battery.value = it }
            CommandType.SYSTEM to XiaomiMessages.System.CMD_DEVICE_INFO ->
                XiaomiMessages.System.parseDeviceInfo(cmd)?.let { _info.value = it }
        }
    }

    private suspend fun handleUnsolicited(cmd: XiaomiCommand) {
        when (cmd.key) {
            CommandType.SYSTEM to XiaomiMessages.System.CMD_FIND_PHONE ->
                XiaomiMessages.System.parseFindPhone(cmd)?.let { _events.emit(DeviceEvent.FindPhone(it)) }
            CommandType.NOTIFICATION to XiaomiMessages.Notification.CMD_DISMISS ->
                XiaomiMessages.Notification.parseDismissedIds(cmd).forEach { _events.emit(DeviceEvent.NotificationDismissed(it)) }
            CommandType.NOTIFICATION to XiaomiMessages.Notification.CMD_CALL_REJECT ->
                _events.emit(DeviceEvent.CallAction(DeviceEvent.CallAction.Action.REJECT))
            CommandType.NOTIFICATION to XiaomiMessages.Notification.CMD_CALL_IGNORE ->
                _events.emit(DeviceEvent.CallAction(DeviceEvent.CallAction.Action.IGNORE))
            CommandType.MUSIC to XiaomiMessages.Music.CMD_MUSIC_GET -> _events.emit(DeviceEvent.MusicStateRequested)
            CommandType.MUSIC to XiaomiMessages.Music.CMD_MUSIC_BUTTON ->
                XiaomiMessages.Music.parseButton(cmd)?.let { _events.emit(it) }
            CommandType.HEALTH to XiaomiMessages.Health.CMD_REALTIME_STATS_EVENT ->
                XiaomiMessages.Health.parseRealtime(cmd)?.let { s ->
                    s.heartRate?.takeIf { it in 25..250 }?.let { _events.emit(DeviceEvent.RealtimeHeartRate(it)) }
                    s.steps?.let { _events.emit(DeviceEvent.Steps(it)) }
                }
            CommandType.SYSTEM to XiaomiMessages.System.CMD_BATTERY,
            CommandType.SYSTEM to XiaomiMessages.System.CMD_DEVICE_INFO -> Unit
            else -> internal("Unhandled command ${cmd.type},${cmd.subtype}")
        }
    }

    private fun onUnexpectedFailure(e: Throwable) {
        internal("Unexpected error in device coroutine (${e.javaClass.simpleName}); connection closed", error = true)
        scope.launch {
            lifecycle.withLock {
                if (_state.value == ConnectionState.Ready) {
                    teardown()
                    _state.value = ConnectionState.Failed(ConnectionError.ProtocolError("Internal error (${e.javaClass.simpleName})"))
                }
            }
        }
    }

    private fun onActivityPart(bytes: ByteArray) {
        val sink = activityParts
        when {
            sink == null -> internal("Activity part outside a sync ignored (${bytes.size} bytes)")
            !sink.offer(bytes) -> internal("Activity part dropped: queue full or sync ending (${bytes.size} bytes)", error = true)
        }
    }

    private suspend fun syncTimeInternal() {
        send(XiaomiMessages.System.setClock(Instant.ofEpochMilli(deps.clock()), deps.zone(), use24HourClock()), "set time")
    }

    private fun requireReady() {
        if (_state.value != ConnectionState.Ready) throw DeviceException(ConnectionError.GattError(-1, "device not ready"))
    }

    private fun internal(summary: String, error: Boolean = false) =
        deps.log.log(ProtocolEvent(deps.clock(), address, Direction.INTERNAL, "xiaomi", summary, isError = error, sensitivity = Sensitivity.PUBLIC))

    // ---- Features --------------------------------------------------------------------------------

    private val timeSync = object : TimeSyncFeature {
        override suspend fun syncTime(nowEpochMs: Long, zone: java.time.ZoneId) {
            requireReady()
            send(XiaomiMessages.System.setClock(Instant.ofEpochMilli(nowEpochMs), zone, use24HourClock()), "set time")
        }
    }

    private val notifications = object : NotificationFeature {
        override suspend fun sendNotification(notification: WearNotification) {
            requireReady()
            synchronized(notificationPackages) { notificationPackages[notification.id] = notification.sourcePackage }
            send(XiaomiMessages.Notification.send(notification, deps.zone()), "notification")
        }

        override suspend fun removeNotification(notificationId: Int) {
            requireReady()
            val pkg = synchronized(notificationPackages) { notificationPackages.remove(notificationId) } ?: return
            send(XiaomiMessages.Notification.dismiss(notificationId, pkg), "dismiss notification")
        }
    }

    private val calls = object : CallFeature {
        override suspend fun setCallState(call: IncomingCall?, state: CallState) {
            requireReady()
            when (state) {
                CallState.RINGING -> send(XiaomiMessages.Notification.incomingCall(call ?: IncomingCall(null, null), deps.clock(), deps.zone()), "incoming call")
                CallState.ANSWERED, CallState.ENDED -> send(XiaomiMessages.Notification.callEnded(), "call ended")
            }
        }
    }

    private val alarms = object : AlarmFeature {
        @Volatile
        private var lastMax: Int? = null
        override val maxAlarms: Int? get() = lastMax

        override suspend fun readAlarms(): List<Alarm> {
            requireReady()
            val reply = request(XiaomiMessages.Schedule.getAlarms(), "get alarms")
            val list = XiaomiMessages.Schedule.parseAlarms(reply)
                ?: throw DeviceException(ConnectionError.ProtocolError("Alarm list missing in reply"))
            lastMax = list.maxAlarms
            return list.alarms
        }

        override suspend fun saveAlarm(alarm: Alarm): Alarm {
            requireReady()
            if (alarm.id == null) {
                val ack = request(XiaomiMessages.Schedule.create(alarm), "create alarm")
                val id = XiaomiMessages.Schedule.parseAckId(ack)
                // Verify by reading back: never report success the device did not confirm.
                val stored = readAlarms()
                return stored.firstOrNull { it.id == id }
                    ?: stored.firstOrNull { it.hour == alarm.hour && it.minute == alarm.minute && it.repeatDays == alarm.repeatDays }
                    ?: throw DeviceException(ConnectionError.ProtocolError("Created alarm not found on device"))
            }
            send(XiaomiMessages.Schedule.edit(alarm), "edit alarm")
            return readAlarms().firstOrNull { it.id == alarm.id && it == alarm.copy(label = "") }
                ?: throw DeviceException(ConnectionError.ProtocolError("Edited alarm not confirmed by device"))
        }

        override suspend fun deleteAlarm(alarmId: Int) {
            requireReady()
            send(XiaomiMessages.Schedule.delete(listOf(alarmId)), "delete alarm")
            if (readAlarms().any { it.id == alarmId }) {
                throw DeviceException(ConnectionError.ProtocolError("Alarm $alarmId still present after delete"))
            }
        }
    }

    private val realtime = object : RealtimeHeartRateFeature {
        override suspend fun setRealtimeHeartRate(enabled: Boolean) {
            requireReady()
            send(XiaomiMessages.Health.realtime(enabled), if (enabled) "realtime start" else "realtime stop")
        }
    }

    private val music = object : MusicFeature {
        override suspend fun sendMusicState(state: MusicState) {
            requireReady()
            send(XiaomiMessages.Music.state(state), "music state")
        }
    }

    private val find = object : FindDeviceFeature {
        override suspend fun findDevice(start: Boolean) {
            requireReady()
            send(XiaomiMessages.System.findWatch(start), "find watch")
        }
    }

    private val findPhone = object : FindPhoneFeature {
        override suspend fun findPhoneStopped() {
            requireReady()
            send(XiaomiMessages.System.findPhoneStopped(), "find phone stop")
        }
    }

    /** Marks an exception thrown by the caller's `onFile`, so it is rethrown unchanged. */
    private class CallerFailure(val error: Exception) : Exception(error)

    private val activitySync = object : ActivitySyncFeature {
        override suspend fun syncActivity(
            onProgress: (ActivitySyncProgress) -> Unit,
            onFile: suspend (ActivityData) -> Unit,
            keepUnimportedFiles: Boolean,
        ): ActivitySyncResult = activitySyncLock.withLock {
            requireReady()
            val ch = channel ?: throw DeviceException(ConnectionError.GattError(-1, "not connected"))
            val parts = ActivityPartQueue()
            activityParts = parts
            val deliver: suspend (ActivityData) -> Unit = { data ->
                try {
                    onFile(data)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw CallerFailure(e)
                }
            }
            try {
                XiaomiActivityFetcher(::request, ::send, parts::take, { summary, error -> internal(summary, error) })
                    .run(onProgress, deliver, keepUnimportedFiles)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The device state machine is left to connect()/watchLink(); only the sync fails.
                throw when {
                    e is CallerFailure -> e.error
                    channel !== ch || ch.linkState.value == LinkState.DISCONNECTED ->
                        DeviceException(ConnectionError.LinkLost("activity sync interrupted"), e)
                    e is DeviceException -> e
                    e is OperationTimeoutException -> DeviceException(ConnectionError.Timeout(e.operation), e)
                    else -> DeviceException(ConnectionError.ProtocolError("Activity sync failed: ${e.javaClass.simpleName}"), e)
                }
            } finally {
                if (activityParts === parts) activityParts = null
                parts.channel.cancel()
            }
        }
    }

    private val features: Map<KClass<out DeviceFeature>, Pair<Capability, DeviceFeature>> = mapOf(
        TimeSyncFeature::class to (Capability.TIME_SYNC to timeSync),
        NotificationFeature::class to (Capability.NOTIFICATIONS to notifications),
        CallFeature::class to (Capability.CALL_NOTIFICATIONS to calls),
        AlarmFeature::class to (Capability.ALARMS to alarms),
        RealtimeHeartRateFeature::class to (Capability.HEART_RATE_REALTIME to realtime),
        MusicFeature::class to (Capability.MUSIC_CONTROL to music),
        FindDeviceFeature::class to (Capability.FIND_DEVICE to find),
        FindPhoneFeature::class to (Capability.FIND_PHONE to findPhone),
        ActivitySyncFeature::class to (Capability.ACTIVITY_SYNC to activitySync),
    )

    @Suppress("UNCHECKED_CAST")
    override fun <T : DeviceFeature> feature(type: KClass<T>): T? {
        val (cap, impl) = features[type] ?: return null
        return if (cap in _capabilities.value) impl as T else null
    }

    companion object {
        /** Secret name under which the 16-byte auth key is stored. */
        const val AUTH_KEY_SECRET = "xiaomi_auth_key"

        /**
         * Secret name under which the numeric user id of a clear-text BLE watch is stored, as ASCII
         * digits. GB calls it the auth key of "plaintext devices" (XiaomiCoordinator.java:73-74).
         */
        const val USER_ID_SECRET = "xiaomi_user_id"

        /** WearBridge limit, not a protocol fact: GB accepts any digits-only string. */
        const val MAX_USER_ID_LENGTH = 64

        /** GB's `AUTH_KEY_PATTERN` `^[0-9]+$` (XiaomiCoordinator.java:74), plus a length limit. */
        fun isValidUserId(ascii: ByteArray): Boolean =
            ascii.size in 1..MAX_USER_ID_LENGTH && ascii.all { it in '0'.code.toByte()..'9'.code.toByte() }

        /** BLE-only models use BLE; models Gadgetbridge drives over either transport stay on SPP. */
        fun usesBle(model: DeviceModel): Boolean = Transport.BLE in model.transports && Transport.CLASSIC !in model.transports

        /**
         * WearBridge limit (not a protocol fact) on activity bytes queued while a sync runs: twice the
         * largest accepted file. Parts beyond it are dropped; the file then fails its CRC or times out
         * and is not acknowledged.
         */
        private const val ACTIVITY_QUEUE_MAX_BYTES = 2L * ActivityFileAssembler.MAX_FILE_BYTES

    }
}
