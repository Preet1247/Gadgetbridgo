package dev.wearbridge.device.zeppos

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
import dev.wearbridge.core.model.WearNotification
import dev.wearbridge.core.model.WearableDevice
import dev.wearbridge.core.protocol.driver.DriverDependencies
import dev.wearbridge.core.protocol.engine.OperationTimeoutException
import dev.wearbridge.core.protocol.engine.PendingRequests
import dev.wearbridge.core.protocol.transport.LinkState
import dev.wearbridge.device.zeppos.activity.FetchEvent
import dev.wearbridge.device.zeppos.activity.ZeppOsActivityFetcher
import dev.wearbridge.device.zeppos.activity.ZeppOsFetchIo
import dev.wearbridge.device.zeppos.auth.ZeppOsAuth
import dev.wearbridge.device.zeppos.crypto.B163
import dev.wearbridge.device.zeppos.services.ZeppOsAlarms
import dev.wearbridge.device.zeppos.services.ZeppOsBattery
import dev.wearbridge.device.zeppos.services.ZeppOsConnection
import dev.wearbridge.device.zeppos.services.ZeppOsEndpoints
import dev.wearbridge.device.zeppos.services.ZeppOsFindDevice
import dev.wearbridge.device.zeppos.services.ZeppOsHeartRate
import dev.wearbridge.device.zeppos.services.ZeppOsMusic
import dev.wearbridge.device.zeppos.services.ZeppOsNotifications
import dev.wearbridge.device.zeppos.services.ZeppOsServicesList
import dev.wearbridge.device.zeppos.services.ZeppOsSteps
import dev.wearbridge.device.zeppos.services.ZeppOsTime
import dev.wearbridge.device.zeppos.transport.SessionCipher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.CoroutineContext
import kotlin.reflect.KClass

/**
 * A Zepp OS watch (Amazfit, Mi Band 7) over BLE, following Gadgetbridge's ZeppOsSupport and
 * InitOperation2021 (snapshot a0948ee; BLUETOOTH_PROTOCOLS.md B1.1 and B1.2).
 *
 * Connection: [ZeppOsChannel.open] (chunked read notifications only), then the authentication of
 * [ZeppOsAuth] in clear on endpoint 0x0082, then, as GB does after `10 05 01`: the time on 0x2A2B,
 * the Device Information Service, the MTU and battery requests, and the services list. GB marks the
 * watch initialised as soon as the list is *requested*; WearBridge waits for it, so that the
 * capabilities ([capabilities]) are those of the endpoints the watch lists, and fails the connection
 * if it never arrives.
 *
 * Deliberate differences from GB, documented in KNOWN_LIMITATIONS (ZEPP-*): no user profile (height,
 * weight, birthday), vibration patterns or canned messages are sent; alarms are read on demand, not
 * at connect; WearBridge never falls back to a default auth key.
 */
class ZeppOsDevice(
    override val address: String,
    override val model: DeviceModel,
    private val deps: DriverDependencies,
    context: CoroutineContext,
    private val responseTimeoutMs: Long = 10_000,
    private val random: SecureRandom = SecureRandom(),
    /** GB's live-activity screen re-sends "continue" every second to keep the sensor on. */
    private val heartRateKeepAliveMs: Long = 1_000,
) : WearableDevice {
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

    /** Until the services list arrives, nothing is offered. */
    private val _capabilities = MutableStateFlow<Set<Capability>>(emptySet())
    override val capabilities: StateFlow<Set<Capability>> = _capabilities.asStateFlow()

    private enum class Reply { AUTH, SERVICES, ALARMS }

    private val pending = PendingRequests<Reply, ByteArray>()
    private val lifecycle = Mutex()
    private var channel: ZeppOsChannel? = null
    private var dispatcher: Job? = null
    private var linkWatcher: Job? = null
    private var heartRateKeepAlive: Job? = null

    /** One activity sync at a time; [fetchEvents] receives fetch notifications while one runs. */
    private val syncLock = Mutex()

    @Volatile
    private var fetchEvents: Channel<FetchEvent>? = null

    @Volatile
    private var notificationCaps = ZeppOsNotifications.Capabilities.UNKNOWN

    override suspend fun connect() = lifecycle.withLock {
        if (_state.value == ConnectionState.Ready) return@withLock
        if (model.supportLevel == SupportLevel.DETECTION_ONLY) fail(ConnectionError.Unsupported(model.notes))
        var authKey: ByteArray? = null
        try {
            _state.value = ConnectionState.Connecting
            val key = deps.secrets.secret(address, AUTH_KEY_SECRET) ?: fail(ConnectionError.AuthKeyMissing())
            authKey = key
            if (key.size != ZeppOsAuth.AUTH_KEY_BYTES) fail(ConnectionError.AuthKeyMissing("Stored key has wrong length"))

            val ch = ZeppOsChannel(deps.links.gatt(address), scope, deps.log, deps.clock)
            channel = ch
            // UNDISPATCHED: subscribed before open() returns, so no early message is missed.
            dispatcher = scope.launch(start = CoroutineStart.UNDISPATCHED) { ch.inbound.collect { dispatch(ch, it) } }
            ch.open()

            _state.value = ConnectionState.Authenticating
            authenticate(ch, key)
            key.fill(0)

            _state.value = ConnectionState.Initializing
            initialize(ch)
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
            val err = ConnectionError.ProtocolError(e.javaClass.simpleName)
            _state.value = ConnectionState.Failed(err)
            throw DeviceException(err, e)
        } finally {
            authKey?.fill(0)
        }
    }

    override suspend fun disconnect() = lifecycle.withLock {
        teardown()
        _state.value = ConnectionState.Disconnected
    }

    override suspend fun dispose() {
        disconnect()
        scope.cancel()
    }

    // ---- Connection --------------------------------------------------------------------------

    /** BLUETOOTH_PROTOCOLS B1.1 / `InitOperation2021.java:91-204`. Every value here is secret. */
    private suspend fun authenticate(ch: ZeppOsChannel, authKey: ByteArray) {
        val keyPair = B163.generateKeyPair(random)
        var session: ZeppOsAuth.Session? = null
        try {
            val first = ZeppOsAuth.parseReply(request(ch, Reply.AUTH, ZeppOsAuth.ENDPOINT, ZeppOsAuth.publicKeyCommand(keyPair.publicKey), "auth: public key"))
            val watchKey = first as? ZeppOsAuth.Reply.WatchKey
                ?: fail(ConnectionError.ProtocolError("Unexpected reply to the key exchange"))
            val shared = keyPair.sharedSecret(watchKey.publicKey)
            session = ZeppOsAuth.deriveSession(shared, authKey)
            shared.fill(0)
            val proof = ZeppOsAuth.proofCommand(watchKey.random, authKey, session.key)
            when (ZeppOsAuth.parseReply(request(ch, Reply.AUTH, ZeppOsAuth.ENDPOINT, proof, "auth: proof"))) {
                ZeppOsAuth.Reply.Authenticated -> Unit
                ZeppOsAuth.Reply.WrongKey -> fail(ConnectionError.AuthFailed("The watch rejected the authentication key"))
                else -> fail(ConnectionError.ProtocolError("Unexpected reply to the authentication proof"))
            }
            ch.cipher = SessionCipher(session.key, session.firstSequence)
            internal("Authenticated")
        } finally {
            keyPair.destroy()
            session?.destroy()
        }
    }

    /** `InitOperation2021.java:181-195`, then `ZeppOsServicesService` and `initializeServices`. */
    private suspend fun initialize(ch: ZeppOsChannel) {
        runCatching { writeTime(ch, Instant.ofEpochMilli(deps.clock()), deps.zone()) }
            .onFailure { if (it is CancellationException) throw it; internal("Time not set (${it.javaClass.simpleName})", error = true) }
        _info.value = readDeviceInfo(ch)

        // Phase 2 (ZeppOsSupport.java:1157-1171): sent before the services list, so in clear.
        ch.send(ZeppOsEndpoints.CONNECTION, ZeppOsConnection.mtuRequest, "MTU request")
        ch.send(ZeppOsEndpoints.BATTERY, ZeppOsBattery.request, "battery request")

        // Phase 3 (ZeppOsSupport.java:1181-1197).
        val list = ZeppOsServicesList.parse(request(ch, Reply.SERVICES, ZeppOsEndpoints.SERVICES, ZeppOsServicesList.request, "services list"))
        val endpoints = list.map { it.endpoint }.toSet()
        // GB: `encrypted != null && encrypted` (ZeppOsServicesService.java:86).
        ch.encryptedEndpoints = list.filter { it.encrypted == true }.map { it.endpoint }.toSet()
        _capabilities.value = capabilitiesFor(model.capabilities, endpoints, ch)
        internal("Watch lists ${endpoints.size} services, ${ch.encryptedEndpoints.size} encrypted")

        // The notification service asks for the watch's capabilities on initialise (ZeppOsNotificationService.java:105-107).
        if (ZeppOsEndpoints.NOTIFICATIONS in endpoints) {
            ch.send(ZeppOsEndpoints.NOTIFICATIONS, ZeppOsNotifications.capabilitiesRequest, "notification capabilities request")
        }
    }

    private suspend fun writeTime(ch: ZeppOsChannel, now: Instant, zone: ZoneId) {
        if (!ch.writeCharacteristic(ZeppOsGatt.CURRENT_TIME, ZeppOsTime.currentTime(now, zone), "current time")) {
            internal("The watch has no time characteristic")
        }
    }

    /** Each read may fail on its own; GB reads them all in one transaction and ignores missing ones. */
    private suspend fun readDeviceInfo(ch: ZeppOsChannel): DeviceInfo {
        suspend fun text(uuid: java.util.UUID): String? = try {
            ch.read(uuid)?.toString(Charsets.UTF_8)?.trim('\u0000', ' ')?.takeIf { it.isNotEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            internal("Device information read failed (${e.javaClass.simpleName})", error = true)
            null
        }
        return DeviceInfo(
            model = text(ZeppOsGatt.MODEL_NUMBER) ?: model.displayName,
            serialNumber = text(ZeppOsGatt.SERIAL_NUMBER),
            firmwareVersion = text(ZeppOsGatt.FIRMWARE_REVISION),
            hardwareVersion = text(ZeppOsGatt.HARDWARE_REVISION),
        )
    }

    private suspend fun request(ch: ZeppOsChannel, reply: Reply, endpoint: Int, payload: ByteArray, description: String): ByteArray =
        pending.await(reply, responseTimeoutMs) { ch.send(endpoint, payload, description) }

    private fun watchLink(ch: ZeppOsChannel) {
        linkWatcher = scope.launch {
            ch.linkState.first { it == LinkState.DISCONNECTED }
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
        heartRateKeepAlive?.cancel()
        heartRateKeepAlive = null
        linkWatcher?.cancel()
        linkWatcher = null
        pending.failAll(DeviceException(ConnectionError.GattError(-1, "disconnected")))
        dispatcher?.cancel()
        dispatcher = null
        channel?.close()
        channel = null
        notificationCaps = ZeppOsNotifications.Capabilities.UNKNOWN
        _capabilities.value = emptySet()
    }

    private fun onUnexpectedFailure(e: Throwable) {
        internal("Unexpected ${e.javaClass.simpleName}; disconnecting", error = true)
        scope.launch {
            lifecycle.withLock {
                teardown()
                _state.value = ConnectionState.Failed(ConnectionError.ProtocolError("Internal error (${e.javaClass.simpleName})"))
            }
        }
    }

    // ---- Incoming ----------------------------------------------------------------------------

    /** Each message is handled on its own; a malformed one is logged and dropped. */
    private suspend fun dispatch(ch: ZeppOsChannel, inbound: ZeppOsInbound) {
        try {
            when (inbound) {
                is ZeppOsInbound.HeartRateMeasurement ->
                    // 0 means "no reading"; the range matches the Xiaomi driver's.
                    ZeppOsHeartRate.parseMeasurement(inbound.value)?.takeIf { it in 25..250 }?.let { emit(DeviceEvent.RealtimeHeartRate(it)) }
                is ZeppOsInbound.Message -> onMessage(ch, inbound.endpoint, inbound.payload)
                is ZeppOsInbound.FetchControl -> forwardFetch(FetchEvent.Control(inbound.value))
                is ZeppOsInbound.ActivityData -> forwardFetch(FetchEvent.Data(inbound.value))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val ep = (inbound as? ZeppOsInbound.Message)?.endpoint
            internal("Dropped message${ep?.let { " for " + ZeppOsChannel.channelName(it) } ?: ""} (${e.javaClass.simpleName})", error = true)
        }
    }

    /** GB ignores activity data when no fetch is running (AbstractFetchOperation.java:179-183). */
    private fun forwardFetch(event: FetchEvent) {
        if (fetchEvents?.trySend(event)?.isSuccess != true) internal("Fetch notification outside an activity sync ignored")
    }

    private suspend fun onMessage(ch: ZeppOsChannel, endpoint: Int, payload: ByteArray) {
        when (endpoint) {
            // Raw replies go to the waiting request, whose parser reports malformed ones.
            ZeppOsAuth.ENDPOINT -> complete(Reply.AUTH, payload)
            ZeppOsEndpoints.SERVICES -> complete(Reply.SERVICES, payload)
            ZeppOsEndpoints.CONNECTION -> when (val ev = ZeppOsConnection.parse(payload)) {
                is ZeppOsConnection.Event.Mtu -> if (ev.mtu < ZeppOsChannel.MIN_MTU) {
                    internal("Watch announced an MTU of ${ev.mtu}; ignored, as GB does", error = true)
                } else {
                    ch.announcedMtu = ev.mtu
                    internal("Watch announced MTU ${ev.mtu}; writing chunks for MTU ${ch.effectiveMtu()}")
                }
                ZeppOsConnection.Event.Ping -> ch.send(ZeppOsEndpoints.CONNECTION, ZeppOsConnection.pingReply, "ping reply")
                is ZeppOsConnection.Event.Other -> internal("Connection command ${ev.command} ignored")
            }
            ZeppOsEndpoints.BATTERY -> _battery.value = ZeppOsBattery.parse(payload)
            ZeppOsEndpoints.ALARMS -> when (val ev = ZeppOsAlarms.parse(payload)) {
                is ZeppOsAlarms.Event.Alarms -> complete(Reply.ALARMS, payload)
                is ZeppOsAlarms.Event.Ack -> internal("Alarm command 0x%02x acknowledged".format(ev.command))
                ZeppOsAlarms.Event.ChangedOnWatch -> internal("Alarms changed on the watch")
                is ZeppOsAlarms.Event.Other -> internal("Alarm command ${ev.command} ignored")
            }
            ZeppOsEndpoints.NOTIFICATIONS -> when (val ev = ZeppOsNotifications.parse(payload)) {
                is ZeppOsNotifications.Event.CapabilitiesReported -> {
                    notificationCaps = ev.capabilities
                    internal("Notification service version ${ev.capabilities.version}")
                }
                is ZeppOsNotifications.Event.FromWatch -> emit(ev.event)
                ZeppOsNotifications.Event.ReplyIgnored -> internal("Notification reply from the watch ignored")
                is ZeppOsNotifications.Event.Other -> internal("Notification command ${ev.command} ignored")
            }
            ZeppOsEndpoints.FIND_DEVICE -> when (val ev = ZeppOsFindDevice.parse(payload)) {
                ZeppOsFindDevice.Event.FindPhoneStart -> {
                    // GB acknowledges, then starts ringing (ZeppOsFindDeviceService).
                    ch.send(ZeppOsEndpoints.FIND_DEVICE, ZeppOsFindDevice.findPhoneAck, "find phone ack")
                    emit(DeviceEvent.FindPhone(true))
                }
                ZeppOsFindDevice.Event.FindPhoneStop -> emit(DeviceEvent.FindPhone(false))
                is ZeppOsFindDevice.Event.FindPhoneMode -> internal("Find phone mode: ${if (ev.ring) "ring" else "vibrate"}")
                ZeppOsFindDevice.Event.FindWatchAcknowledged -> internal("Find watch acknowledged")
                ZeppOsFindDevice.Event.FindWatchStoppedOnWatch -> internal("Find watch stopped on the watch")
                is ZeppOsFindDevice.Event.Other -> internal("Find device command ${ev.command} ignored")
            }
            ZeppOsEndpoints.MUSIC -> when (val ev = ZeppOsMusic.parse(payload)) {
                is ZeppOsMusic.Event.FromWatch -> emit(ev.event)
                ZeppOsMusic.Event.MusicScreenClosed -> internal("Music screen closed")
                is ZeppOsMusic.Event.Other -> internal("Music command ${ev.command} ignored")
            }
            ZeppOsEndpoints.HEART_RATE -> when (val ev = ZeppOsHeartRate.parse(payload)) {
                is ZeppOsHeartRate.Event.Ack -> internal("Live heart rate acknowledged")
                ZeppOsHeartRate.Event.FellAsleep -> internal("Watch reports sleep start")
                ZeppOsHeartRate.Event.WokeUp -> internal("Watch reports wake-up")
                is ZeppOsHeartRate.Event.Other -> internal("Heart rate command ${ev.command} ignored")
            }
            ZeppOsEndpoints.STEPS -> when (val ev = ZeppOsSteps.parse(payload)) {
                is ZeppOsSteps.Event.Steps -> emit(DeviceEvent.Steps(ev.todaySteps))
                is ZeppOsSteps.Event.RealtimeAck -> internal("Live steps ${if (ev.enabled) "on" else "off"}")
                is ZeppOsSteps.Event.Other -> internal("Steps command ${ev.command} ignored")
            }
            else -> internal("Message for ${ZeppOsChannel.channelName(endpoint)} has no handler")
        }
    }

    private fun complete(reply: Reply, payload: ByteArray) {
        if (!pending.complete(reply, payload)) internal("Unsolicited $reply reply ignored")
    }

    private fun emit(event: DeviceEvent) {
        _events.tryEmit(event)
    }

    // ---- Features ----------------------------------------------------------------------------

    private fun ready(): ZeppOsChannel {
        val ch = channel
        if (ch == null || _state.value != ConnectionState.Ready) throw DeviceException(ConnectionError.GattError(-1, "not connected"))
        return ch
    }

    private val timeSync = object : TimeSyncFeature {
        override suspend fun syncTime(nowEpochMs: Long, zone: ZoneId) = writeTime(ready(), Instant.ofEpochMilli(nowEpochMs), zone)
    }

    private val notifications = object : NotificationFeature {
        override suspend fun sendNotification(notification: WearNotification) =
            ready().send(ZeppOsEndpoints.NOTIFICATIONS, ZeppOsNotifications.show(notification, notificationCaps), "notification")

        override suspend fun removeNotification(notificationId: Int) =
            ready().send(ZeppOsEndpoints.NOTIFICATIONS, ZeppOsNotifications.remove(notificationId), "remove notification")
    }

    private val calls = object : CallFeature {
        override suspend fun setCallState(call: IncomingCall?, state: CallState) =
            ready().send(ZeppOsEndpoints.NOTIFICATIONS, ZeppOsNotifications.call(call, state), "call $state")
    }

    private val alarms = object : AlarmFeature {
        override val maxAlarms: Int = ZeppOsAlarms.SLOT_COUNT

        override suspend fun readAlarms(): List<Alarm> {
            val ch = ready()
            val ev = ZeppOsAlarms.parse(request(ch, Reply.ALARMS, ZeppOsEndpoints.ALARMS, ZeppOsAlarms.request, "alarms request"))
            return (ev as? ZeppOsAlarms.Event.Alarms ?: throw DeviceException(ConnectionError.ProtocolError("No alarm list"))).alarms
        }

        /**
         * GB uses the create command for edits too and does not wait for the watch's ack. A new
         * alarm takes the lowest free slot of the watch's current list.
         */
        override suspend fun saveAlarm(alarm: Alarm): Alarm {
            val ch = ready()
            val stored = if (alarm.id != null) {
                alarm
            } else {
                val used = readAlarms().mapNotNull { it.id }.toSet()
                val slot = (0 until ZeppOsAlarms.SLOT_COUNT).firstOrNull { it !in used }
                    ?: throw DeviceException(ConnectionError.ProtocolError("All ${ZeppOsAlarms.SLOT_COUNT} alarm slots are in use"))
                alarm.copy(id = slot)
            }
            ch.send(ZeppOsEndpoints.ALARMS, ZeppOsAlarms.set(stored), "set alarm")
            return stored
        }

        override suspend fun deleteAlarm(alarmId: Int) =
            ready().send(ZeppOsEndpoints.ALARMS, ZeppOsAlarms.delete(alarmId), "delete alarm")
    }

    /**
     * Live heart rate and, when the watch lists the steps service, live steps: GB's live activity
     * screen switches both together (`LiveActivityFragment.java:368-377`). While on, "continue" is
     * re-sent every second, as that screen does ("have to enable it again and again", :350-351).
     */
    private val realtime = object : RealtimeHeartRateFeature {
        override suspend fun setRealtimeHeartRate(enabled: Boolean) {
            val ch = ready()
            heartRateKeepAlive?.cancel()
            heartRateKeepAlive = null
            if (Capability.STEPS in _capabilities.value) ch.send(ZeppOsEndpoints.STEPS, ZeppOsSteps.realtime(enabled), "live steps $enabled")
            if (enabled) {
                ch.setHeartRateNotifications(true)
                ch.send(ZeppOsEndpoints.HEART_RATE, ZeppOsHeartRate.realtime(ZeppOsHeartRate.Mode.START), "live heart rate start")
                heartRateKeepAlive = scope.launch {
                    while (isActive) {
                        delay(heartRateKeepAliveMs)
                        try {
                            ch.send(ZeppOsEndpoints.HEART_RATE, ZeppOsHeartRate.realtime(ZeppOsHeartRate.Mode.CONTINUE), "live heart rate continue")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            internal("Live heart rate keep-alive stopped (${e.javaClass.simpleName})", error = true)
                            break
                        }
                    }
                }
            } else {
                ch.send(ZeppOsEndpoints.HEART_RATE, ZeppOsHeartRate.realtime(ZeppOsHeartRate.Mode.STOP), "live heart rate stop")
                ch.setHeartRateNotifications(false)
            }
        }
    }

    private val music = object : MusicFeature {
        override suspend fun sendMusicState(state: MusicState) {
            val ch = ready()
            ch.send(ZeppOsEndpoints.MUSIC, ZeppOsMusic.state(state), "music state")
            state.volumePercent?.let { ch.send(ZeppOsEndpoints.MUSIC, ZeppOsMusic.volume(it), "music volume") }
        }
    }

    private val find = object : FindDeviceFeature {
        override suspend fun findDevice(start: Boolean) =
            ready().send(ZeppOsEndpoints.FIND_DEVICE, ZeppOsFindDevice.findWatch(start), "find watch $start")
    }

    private val findPhone = object : FindPhoneFeature {
        override suspend fun findPhoneStopped() =
            ready().send(ZeppOsEndpoints.FIND_DEVICE, ZeppOsFindDevice.findPhoneStopped, "phone found")
    }

    private val activitySync = object : ActivitySyncFeature {
        /**
         * [keepUnimportedFiles] changes nothing here: data WearBridge cannot read is always left on the
         * watch ("keep" acknowledgement), as GB does (see [ZeppOsActivityFetcher]).
         */
        override suspend fun syncActivity(
            onProgress: (ActivitySyncProgress) -> Unit,
            onFile: suspend (ActivityData) -> Unit,
            keepUnimportedFiles: Boolean,
        ): ActivitySyncResult = syncLock.withLock {
            val ch = ready()
            val events = Channel<FetchEvent>(Channel.UNLIMITED)
            fetchEvents = events
            val io = object : ZeppOsFetchIo {
                override suspend fun setNotifications(control: Boolean, data: Boolean) {
                    ch.setNotifications(ZeppOsGatt.FETCH_CONTROL, control)
                    ch.setNotifications(ZeppOsGatt.ACTIVITY_DATA, data)
                }

                // The start command carries the time the history starts: personal, not shown in the log.
                override suspend fun writeControl(value: ByteArray, description: String) {
                    ch.writeCharacteristic(ZeppOsGatt.FETCH_CONTROL, value, description, Sensitivity.PERSONAL)
                }

                override val events: ReceiveChannel<FetchEvent> = events
            }
            try {
                ZeppOsActivityFetcher(address, io, deps.state, deps.clock, deps.zone, { s, e -> internal(s, e) }).run(onProgress, onFile)
            } finally {
                fetchEvents = null
                events.close()
                // GB turns both notifications off when a fetch ends (AbstractFetchOperation.java:76-82).
                withContext(NonCancellable) { runCatching { io.setNotifications(control = false, data = false) } }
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

    private fun fail(error: ConnectionError): Nothing = throw DeviceException(error)

    private fun internal(summary: String, error: Boolean = false) =
        deps.log.log(ProtocolEvent(deps.clock(), address, Direction.INTERNAL, "zepp", summary, isError = error, sensitivity = Sensitivity.PUBLIC))

    companion object {
        /** Secret name of the 16-byte Zepp OS auth key in the secret store. */
        const val AUTH_KEY_SECRET = "zeppos_auth_key"

        /**
         * The capabilities the watch can actually offer: those of [modelCaps] whose endpoint (or
         * characteristic) the watch has. Device information needs neither.
         */
        internal fun capabilitiesFor(modelCaps: Set<Capability>, endpoints: Set<Int>, ch: ZeppOsChannel): Set<Capability> =
            capabilitiesFor(
                modelCaps, endpoints, ch.has(ZeppOsGatt.CURRENT_TIME), ch.has(ZeppOsGatt.HEART_RATE_MEASUREMENT),
                hasFetch = ch.has(ZeppOsGatt.FETCH_CONTROL) && ch.has(ZeppOsGatt.ACTIVITY_DATA),
            )

        internal fun capabilitiesFor(
            modelCaps: Set<Capability>,
            endpoints: Set<Int>,
            hasTime: Boolean,
            hasHeartRate: Boolean,
            hasFetch: Boolean = false,
        ): Set<Capability> =
            modelCaps.filterTo(LinkedHashSet()) { cap ->
                when (cap) {
                    Capability.DEVICE_INFO -> true
                    Capability.TIME_SYNC -> hasTime
                    Capability.BATTERY -> ZeppOsEndpoints.BATTERY in endpoints
                    Capability.NOTIFICATIONS, Capability.NOTIFICATION_DISMISS, Capability.CALL_NOTIFICATIONS ->
                        ZeppOsEndpoints.NOTIFICATIONS in endpoints
                    Capability.ALARMS -> ZeppOsEndpoints.ALARMS in endpoints
                    Capability.HEART_RATE_REALTIME -> ZeppOsEndpoints.HEART_RATE in endpoints && hasHeartRate
                    Capability.STEPS -> ZeppOsEndpoints.STEPS in endpoints
                    Capability.MUSIC_CONTROL -> ZeppOsEndpoints.MUSIC in endpoints
                    Capability.FIND_DEVICE, Capability.FIND_PHONE -> ZeppOsEndpoints.FIND_DEVICE in endpoints
                    // History comes over the fetch characteristics, not over a listed service.
                    Capability.ACTIVITY_SYNC, Capability.SLEEP, Capability.SPO2, Capability.STRESS -> hasFetch
                    else -> false
                }
            }
    }
}
