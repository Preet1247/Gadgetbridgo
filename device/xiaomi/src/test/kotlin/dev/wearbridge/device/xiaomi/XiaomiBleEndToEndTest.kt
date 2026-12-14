package dev.wearbridge.device.xiaomi

import dev.wearbridge.core.model.ActivitySample
import dev.wearbridge.core.model.ActivitySyncFeature
import dev.wearbridge.core.model.Alarm
import dev.wearbridge.core.model.AlarmFeature
import dev.wearbridge.core.model.CallFeature
import dev.wearbridge.core.model.CallState
import dev.wearbridge.core.model.Capability
import dev.wearbridge.core.model.ChargingState
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.ConnectionState
import dev.wearbridge.core.model.DeviceEvent
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.FindDeviceFeature
import dev.wearbridge.core.model.FindPhoneFeature
import dev.wearbridge.core.model.IncomingCall
import dev.wearbridge.core.model.MusicAction
import dev.wearbridge.core.model.MusicFeature
import dev.wearbridge.core.model.MusicState
import dev.wearbridge.core.model.NotificationFeature
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.RealtimeHeartRateFeature
import dev.wearbridge.core.model.ScanCandidate
import dev.wearbridge.core.model.Sensitivity
import dev.wearbridge.core.model.SupportLevel
import dev.wearbridge.core.model.TimeSyncFeature
import dev.wearbridge.core.model.Transport
import dev.wearbridge.core.model.WearNotification
import dev.wearbridge.core.model.feature
import dev.wearbridge.core.protocol.bytes.hexToBytes
import dev.wearbridge.core.protocol.bytes.toHex
import dev.wearbridge.core.protocol.driver.DriverDependencies
import dev.wearbridge.core.protocol.transport.CharacteristicRef
import dev.wearbridge.core.protocol.transport.GattLink
import dev.wearbridge.core.protocol.transport.GattNotification
import dev.wearbridge.core.protocol.transport.GattServiceInfo
import dev.wearbridge.core.protocol.transport.LinkState
import dev.wearbridge.core.protocol.transport.WriteType
import dev.wearbridge.device.xiaomi.ble.XiaomiBleUuids
import dev.wearbridge.testing.simulator.ActivityFault
import dev.wearbridge.testing.simulator.SimulatedActivityFiles
import dev.wearbridge.testing.simulator.SimulatedLinkFactory
import dev.wearbridge.testing.simulator.SimulatedXiaomiBleWatch
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import java.time.DayOfWeek
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * BLE-only Xiaomi watches end to end: [XiaomiDevice] over [XiaomiBleChannel] against
 * [SimulatedXiaomiBleWatch], on each of Gadgetbridge's five UUID sets.
 */
class XiaomiBleEndToEndTest {
    private val logged = mutableListOf<ProtocolEvent>()

    private fun noUnexpectedFailures() =
        assertTrue(logged.none { it.summary.startsWith("Unexpected error in device coroutine") }, "device coroutine failed")

    @Test
    fun `connects and authenticates on every uuid set`() = runTest {
        for (set in 1..5) {
            logged.clear()
            val w = Ble.watch(set)
            val d = bleDevice(w, Ble.anySetModel, logged)
            d.connect()
            val tag = "set $set"
            assertEquals(ConnectionState.Ready, d.connectionState.value, tag)
            assertTrue(w.authenticated, tag)
            assertEquals("2.3.93-sim", d.deviceInfo.value?.firmwareVersion, tag)
            assertEquals(77, d.battery.value?.levelPercent, tag)
            assertNotNull(w.lastClock, tag)
            // GB: MTU 512 requested (XiaomiBleSupport.java:154); notifications on write, read,
            // activity, upload in this order (XiaomiBleSupport.java:156-159); set 5 has no upload.
            assertEquals(listOf(512), w.requestedMtus, tag)
            val set0 = XiaomiBleUuids.SETS[set - 1]
            assertEquals(listOfNotNull(set0.commandWrite, set0.commandRead, set0.activityData, set0.dataUpload).map { it to false },
                w.subscriptions, tag)
            if (set == 1) {
                assertNotNull(w.lastAuthDeviceInfo, tag)
                assertNull(w.lastUserId, tag)
            } else {
                assertEquals(Ble.USER_ID, w.lastUserId, tag)
                assertNull(w.lastAuthDeviceInfo, tag)
            }
            assertTrue(logged.any { it.summary.startsWith("Xiaomi BLE UUID set $set ") }, tag)
            // Every write went to the selected service (the decoy service is ignored) within MTU - 3.
            assertEquals(emptyList(), w.violations, tag)
            assertTrue(w.writes.all { it.value.size <= w.mtu - 3 }, tag)
            noUnexpectedFailures()
            d.disconnect()
            assertEquals(ConnectionState.Disconnected, d.connectionState.value, tag)
            assertEquals(LinkState.DISCONNECTED, w.state.value, tag)
        }
    }

    @Test
    fun `first write on the encrypted set is the plain auth step 1 single`() = runTest {
        val w = Ble.watch(1)
        val d = bleDevice(w, Ble.band8, logged)
        d.connect()
        val first = w.writes.first { it.characteristic == w.commandWrite }.value
        // 00 00 | 02 (single) | 02 (plain) (XC:476-489) + Command{type 1, subtype 26,
        // auth{phoneNonce(30){nonce(1): 16 bytes}}} (XiaomiAuthService.java:90-97, 247-260; xiaomi.proto:12-16, 39-52).
        assertEquals(31, first.size)
        assertEquals("00000202" + "0801" + "101a" + "1a15" + "f20112" + "0a10", first.copyOfRange(0, 15).toHex())
        // After authentication the phone's counter restarts at 1 and grows by one per message
        // (encryptedIndex reset in XC:108-117; incremented in XC:452 and XC:484).
        assertEquals((1..w.phoneCounters.size).toList(), w.phoneCounters)
        assertTrue(w.phoneCounters.size >= 3) // clock, device info, battery
        d.disconnect()
    }

    @Test
    fun `clear-text handshake on a plaintext set is chunked user id`() = runTest {
        val w = Ble.watch(2)
        val d = bleDevice(w, Ble.miWatchLite, logged, authKey = null)
        d.connect()
        val writes = w.writes.filter { it.characteristic == w.commandWrite }.map { it.value.toHex() }
        // Plaintext sets always chunk (XC:501-505): start 00 00 00 | 00 (not encrypted) | 01 00, then
        // chunk 1 = Command{type 1, subtype 5, auth{userId(7) = "1234567890"}} (XiaomiAuthService.java:99-111).
        assertEquals("000000000100", writes[0])
        assertEquals("0100" + "0801" + "1005" + "1a0c" + "3a0a" + "1234567890".toByteArray().toHex(), writes[1])
        // Nothing is encrypted on a plaintext set.
        assertTrue(w.phoneCounters.isEmpty())
        assertEquals(0, w.phoneSingles)
        assertEquals(ConnectionState.Ready, d.connectionState.value)
        d.disconnect()
    }

    @Test
    fun `every ble-only model connects and exposes exactly its capabilities`() = runTest {
        val bleModels = XiaomiModels.all.filter { XiaomiDevice.usesBle(it) }
        assertEquals(9, bleModels.size)
        for (model in bleModels) {
            assertEquals(SupportLevel.SIMULATOR_TESTED, model.supportLevel, model.id)
            assertEquals(listOf(Transport.BLE), model.transports, model.id)
            // A model GB names a set for is tested on that set; the others on the encrypted and a plaintext set.
            val sets = XiaomiModels.bleUuidSet(model.id)?.let { listOf(it) } ?: listOf(1, 3)
            for (set in sets) {
                logged.clear()
                val w = Ble.watch(set)
                val d = bleDevice(w, model, logged)
                d.connect()
                val tag = "${model.id} on set $set"
                assertEquals(ConnectionState.Ready, d.connectionState.value, tag)
                assertEquals(model.capabilities.contains(Capability.ALARMS), d.feature<AlarmFeature>() != null, tag)
                assertEquals(model.capabilities.contains(Capability.HEART_RATE_REALTIME), d.feature<RealtimeHeartRateFeature>() != null, tag)
                assertNotNull(d.feature<NotificationFeature>(), tag)
                assertNotNull(d.feature<ActivitySyncFeature>(), tag)
                d.disconnect()
            }
        }
        // Models GB drives over either transport (ConnectionType.BOTH) stay on SPP.
        for (id in listOf("redmi_watch_3_active", "redmi_watch_3", "xiaomi_watch_s1_active", "xiaomi_watch_s1")) {
            assertFalse(XiaomiDevice.usesBle(Ble.model(id)), id)
            assertEquals(XiaomiModels.Credential.AUTH_KEY, XiaomiModels.credentialFor(Ble.model(id)), id)
        }
        // GB per-model overrides kept.
        assertNull(Ble.model("redmi_smart_band_pro").capabilities.find { it == Capability.ALARMS })
        assertTrue("redmi_smart_band_pro" in XiaomiModels.skipMacCheck)
        assertFalse(Capability.HEART_RATE_REALTIME in Ble.miWatchLite.capabilities)
        assertEquals(XiaomiModels.Credential.AUTH_KEY, XiaomiModels.credentialFor(Ble.band8))
        assertEquals(XiaomiModels.Credential.USER_ID, XiaomiModels.credentialFor(Ble.miWatchLite))
        assertEquals(XiaomiModels.Credential.AUTH_KEY_OR_USER_ID, XiaomiModels.credentialFor(Ble.anySetModel))
        assertEquals(XiaomiModels.Credential.AUTH_KEY, XiaomiModels.credentialFor(Ble.model("xiaomi_smart_band_9")))
    }

    @Test
    fun `discovery matches gadgetbridge name patterns of ble models`() {
        val driver = XiaomiDriver({ PhoneIdentity(35, "x", "EN") }, { true }, StandardTestDispatcher())
        fun match(name: String) = driver.match(ScanCandidate("00:00:00:00:00:00", name, null))?.id
        assertEquals("xiaomi_smart_band_8", match("Xiaomi Smart Band 8 1A2B"))
        assertEquals("xiaomi_smart_band_8_active", match("Xiaomi Smart Band 8 Active 1A2B"))
        assertEquals("xiaomi_smart_band_8_active", match("Xiaomi Band 8 Active 1A2B"))
        assertEquals("redmi_watch_2_lite", match("Redmi Watch 2 Lite 0A0B"))
        assertEquals("redmi_watch_2", match("Redmi Watch 2 0A0B"))
        assertEquals("redmi_smart_band_pro", match("Redmi Band Pro 0A0B"))
        assertEquals("mi_watch_lite", match("Mi Watch Lite_ABCD"))
        assertEquals("mi_watch_color_sport", match("Mi ColorS 12AB"))
        assertNull(match("Mi Watch Lite ABCD"))
    }

    @Test
    fun `features reach the watch over ble`() = runTest {
        for (set in listOf(1, 2)) {
            val tag = "set $set"
            val w = Ble.watch(set)
            val d = bleDevice(w, Ble.anySetModel, logged)
            d.connect()

            val n = assertNotNull(d.feature<NotificationFeature>())
            n.sendNotification(WearNotification(42, "org.example.chat", "Chat", "Alice", "Lunch?", 1_750_000_000_000L))
            n.removeNotification(42)
            d.feature<CallFeature>()!!.setCallState(IncomingCall("Bob", "+100"), CallState.RINGING)
            d.feature<FindDeviceFeature>()!!.findDevice(true)
            d.feature<RealtimeHeartRateFeature>()!!.setRealtimeHeartRate(true)
            d.feature<MusicFeature>()!!.sendMusicState(MusicState(true, "Song", "Artist", null, 30_000, 180_000, 50))
            d.feature<TimeSyncFeature>()!!.syncTime(1_760_000_000_000L, java.time.ZoneId.of("UTC"))
            testScheduler.advanceUntilIdle()

            val got = w.receivedNotifications.first()
            assertEquals("Alice", got.string(3), tag)
            assertEquals("Lunch?", got.string(5), tag)
            assertEquals(listOf(42), w.dismissedNotifications, tag)
            assertEquals("Bob", w.receivedNotifications.last().string(3), tag)
            assertTrue(w.findWatchRinging, tag)
            assertTrue(w.realtimeActive, tag)
            assertEquals("Song", w.lastMusicInfo!!.string(4), tag)

            // Alarms round trip (request/response over both characteristics).
            val alarms = assertNotNull(d.feature<AlarmFeature>())
            val weekdays = Alarm.daysMask(listOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY))
            val created = alarms.saveAlarm(Alarm(null, 6, 45, enabled = true, repeatDays = weekdays))
            assertEquals(1, created.id, tag)
            assertEquals(listOf(1), alarms.readAlarms().map { it.id }, tag)
            alarms.deleteAlarm(1)
            assertEquals(emptyList(), alarms.readAlarms(), tag)

            // Battery pushed by the watch.
            w.batteryLevel = 12; w.charging = true
            val update = launch { d.battery.first { it?.levelPercent == 12 } }
            w.pushBattery()
            testScheduler.advanceUntilIdle()
            update.join()
            assertEquals(ChargingState.CHARGING, d.battery.value?.state, tag)
            assertEquals(emptyList(), w.violations, tag)
            noUnexpectedFailures()
            d.disconnect()
        }
    }

    @Test
    fun `watch initiated events are surfaced over ble`() = runTest {
        for (set in listOf(1, 4)) {
            val w = Ble.watch(set)
            val d = bleDevice(w, Ble.anySetModel, logged)
            d.connect()
            val events = async { d.events.take(6).toList() }
            testScheduler.advanceUntilIdle()
            w.pressFindPhone(true)
            w.pressMusicKey(4)
            w.pressMusicKey(5, volume = 100)
            w.dismissOnWatch(9)
            w.rejectCall()
            w.pushRealtime(heartRate = 72, steps = 4321)
            testScheduler.advanceUntilIdle()
            assertEquals(
                listOf(
                    DeviceEvent.FindPhone(true),
                    DeviceEvent.MusicControl(MusicAction.NEXT),
                    DeviceEvent.MusicVolume(100),
                    DeviceEvent.NotificationDismissed(9),
                    DeviceEvent.CallAction(DeviceEvent.CallAction.Action.REJECT),
                    DeviceEvent.RealtimeHeartRate(72),
                ),
                events.await(),
                "set $set",
            )
            d.feature<FindPhoneFeature>()!!.findPhoneStopped()
            testScheduler.advanceUntilIdle()
            assertTrue(w.phoneReportedFound)
            d.disconnect()
        }
    }

    @Test
    fun `activity history syncs over the activity characteristic`() = runTest {
        val dayStart = 1_749_970_800L
        val steps = List(90) { (it % 7) * 10 }
        val heartRates = List(90) { if (it % 5 == 0) 0 else 60 + it % 30 }
        val daily = SimulatedActivityFiles.dailyDetails(dayStart, version = 3, steps = steps, heartRates = heartRates)
        for ((set, mtu) in listOf(1 to 247, 2 to 23, 2 to 247)) {
            val tag = "set $set, MTU $mtu"
            logged.clear()
            val w = Ble.watch(set, maxMtu = mtu)
            w.activityFiles += daily.stored()
            val d = bleDevice(w, Ble.anySetModel, logged)
            d.connect()
            val result = d.feature<ActivitySyncFeature>()!!.syncActivity()
            assertEquals(1, result.filesImported, tag)
            assertEquals(0, result.filesFailed, tag)
            assertEquals(List(90) { i -> ActivitySample(dayStart + 60L * i, steps[i], heartRates[i].takeIf { it != 0 }) },
                result.data.samples, tag)
            assertEquals(daily.id.toHex(), w.ackedActivityIds.single(), tag)
            // The parts came on the activity characteristic: the phone acknowledged them there.
            assertTrue(w.writes.any { it.characteristic == w.activityData }, tag)
            val parts = logged.filter { it.summary == "activity part" }
            assertEquals(12, parts.size, tag)
            assertTrue(parts.all { it.payload == null && it.sensitivity == Sensitivity.PERSONAL }, tag)
            assertEquals(emptyList(), w.violations, tag)
            assertEquals(ConnectionState.Ready, d.connectionState.value, tag)
            d.disconnect()
        }
    }

    @Test
    fun `a link drop during activity sync is reported as link loss`() = runTest {
        val daily = SimulatedActivityFiles.dailyDetails(1_749_970_800L, version = 3, steps = List(90) { 5 }, heartRates = List(90) { 70 })
        val w = Ble.watch(2)
        w.activityFiles += daily.stored(fault = ActivityFault.DROP_LINK_MID_FILE)
        val d = bleDevice(w, Ble.anySetModel, logged)
        d.connect()
        val e = assertFailsWith<DeviceException> { d.feature<ActivitySyncFeature>()!!.syncActivity() }
        assertIs<ConnectionError.LinkLost>(e.error)
        testScheduler.advanceUntilIdle()
        assertIs<ConnectionError.LinkLost>(assertIs<ConnectionState.Failed>(d.connectionState.value).error)
        assertTrue(w.ackedActivityIds.isEmpty())
        noUnexpectedFailures()
    }

    @Test
    fun `dropped link after ready is reported as link lost and reconnect works`() = runTest {
        for (set in listOf(1, 2)) {
            val w = Ble.watch(set)
            val d = bleDevice(w, Ble.anySetModel, logged)
            d.connect()
            w.dropConnection()
            testScheduler.advanceUntilIdle()
            val state = assertIs<ConnectionState.Failed>(d.connectionState.value)
            assertIs<ConnectionError.LinkLost>(state.error)
            val countersBefore = w.phoneCounters.size
            d.connect()
            assertEquals(ConnectionState.Ready, d.connectionState.value, "set $set")
            assertTrue(w.authenticated)
            assertEquals(2, w.connectCount)
            // The new session starts its counter at 1 again (new session keys, XC:108-117).
            if (set == 1) assertEquals(1, w.phoneCounters[countersBefore])
            d.feature<FindDeviceFeature>()!!.findDevice(true)
            testScheduler.advanceUntilIdle()
            assertTrue(w.findWatchRinging)
            noUnexpectedFailures()
            d.disconnect()
        }
    }

    @Test
    fun `wrong key fails with auth failed and leaks no secret`() = runTest {
        val w = Ble.watch(1)
        val wrong = "ffeeddccbbaa99887766554433221100".hexToBytes()
        val d = bleDevice(w, Ble.band8, logged, authKey = wrong)
        val e = assertFailsWith<DeviceException> { d.connect() }
        assertIs<ConnectionError.AuthFailed>(e.error)
        assertIs<ConnectionState.Failed>(d.connectionState.value)
        assertFalse(w.authenticated)
        assertTrue(logged.filter { it.channel.startsWith("cmd 1,") }.all { it.sensitivity == Sensitivity.SECRET })
        assertTrue(Ble.leaksNothing(logged, wrong))
        assertTrue(Ble.leaksNothing(logged, Ble.KEY))
        assertFalse(e.toString().contains(wrong.toHex(), ignoreCase = true))
        assertEquals(LinkState.DISCONNECTED, w.state.value)
    }

    @Test
    fun `wrong user id fails with auth failed and is never logged`() = runTest {
        val w = Ble.watch(4)
        val wrong = "8675309421"
        val d = bleDevice(w, Ble.model("mi_watch_color_sport"), logged, authKey = null, userId = wrong)
        val e = assertFailsWith<DeviceException> { d.connect() }
        assertIs<ConnectionError.AuthFailed>(e.error)
        assertEquals(wrong, w.lastUserId) // the watch saw it...
        assertFalse(w.authenticated)
        // ...but no log event that may be shown carries it, in any form.
        assertTrue(Ble.leaksNothing(logged, wrong.toByteArray()))
        assertTrue(logged.filter { it.channel.startsWith("cmd 1,") }.all { it.sensitivity == Sensitivity.SECRET })
        assertFalse(e.message.orEmpty().contains(wrong))
    }

    @Test
    fun `missing or unsuitable credentials are reported as auth key missing`() = runTest {
        // Nothing stored: refused before any connection.
        val w0 = Ble.watch(1)
        val e0 = assertFailsWith<DeviceException> { bleDevice(w0, Ble.anySetModel, logged, authKey = null, userId = null).connect() }
        assertIs<ConnectionError.AuthKeyMissing>(e0.error)
        assertEquals(0, w0.connectCount)
        // Encrypted set but only a user id stored.
        val e1 = assertFailsWith<DeviceException> { bleDevice(Ble.watch(1), Ble.anySetModel, logged, authKey = null).connect() }
        assertIs<ConnectionError.AuthKeyMissing>(e1.error)
        assertTrue(e1.message!!.contains("32-hex-digit"))
        // Plaintext set but only a key stored.
        val e2 = assertFailsWith<DeviceException> { bleDevice(Ble.watch(2), Ble.anySetModel, logged, userId = null).connect() }
        assertIs<ConnectionError.AuthKeyMissing>(e2.error)
        assertTrue(e2.message!!.contains("numeric user ID"))
        // A user id that is not GB's digits-only pattern (XiaomiCoordinator.java:73-74).
        val e3 = assertFailsWith<DeviceException> { bleDevice(Ble.watch(2), Ble.anySetModel, logged, userId = "12ab").connect() }
        assertIs<ConnectionError.AuthKeyMissing>(e3.error)
    }

    @Test
    fun `unresponsive watch times out instead of hanging`() = runTest {
        for (set in listOf(1, 2)) {
            val w = Ble.watch(set) { silent = true }
            val e = assertFailsWith<DeviceException> { bleDevice(w, Ble.anySetModel, logged).connect() }
            assertIs<ConnectionError.Timeout>(e.error, "set $set")
            assertEquals(LinkState.DISCONNECTED, w.state.value)
        }
    }

    @Test
    fun `a device without a known xiaomi service is unsupported`() = runTest {
        val link = object : GattLink {
            override val address = Ble.ADDRESS
            override val state = MutableStateFlow(LinkState.DISCONNECTED)
            override val notifications = emptyFlow<GattNotification>()
            override val mtu = 23
            override suspend fun connect() { state.value = LinkState.CONNECTED }
            override suspend fun discoverServices() = listOf(GattServiceInfo(SimulatedXiaomiBleWatch.DECOY_SERVICE, emptyList()))
            override suspend fun requestMtu(mtu: Int) = 23
            override suspend fun read(ref: CharacteristicRef) = ByteArray(0)
            override suspend fun write(ref: CharacteristicRef, value: ByteArray, type: WriteType) { error("no write expected") }
            override suspend fun setNotifications(ref: CharacteristicRef, enabled: Boolean, indicate: Boolean) { error("no CCCD expected") }
            override suspend fun close() { state.value = LinkState.DISCONNECTED }
        }
        val deps = DriverDependencies(SimulatedLinkFactory(gatts = mapOf(Ble.ADDRESS to link)), { _, _ -> Ble.KEY.copyOf() }, { logged += it })
        val d = XiaomiDevice(Ble.ADDRESS, Ble.band8, deps, { PhoneIdentity(35, "x", "EN") }, context = StandardTestDispatcher(testScheduler))
        val e = assertFailsWith<DeviceException> { d.connect() }
        assertIs<ConnectionError.Unsupported>(e.error)
        assertEquals(LinkState.DISCONNECTED, link.state.value)
    }

    @Test
    fun `invalid ccm tags are accepted only for the model gadgetbridge exempts`() = runTest {
        // RedmiSmartBandProCoordinator.checkDecryptionMac() = false (:56-61).
        val pro = Ble.model("redmi_smart_band_pro")
        val w = Ble.watch(1) { corruptOutgoingTags = true }
        val d = bleDevice(w, pro, logged)
        d.connect()
        assertEquals(77, d.battery.value?.levelPercent)
        assertEquals("2.3.93-sim", d.deviceInfo.value?.firmwareVersion)
        d.disconnect()

        // Any other model drops such messages (logged), so the replies never arrive.
        logged.clear()
        val w2 = Ble.watch(1) { corruptOutgoingTags = true }
        val d2 = bleDevice(w2, Ble.band8, logged)
        d2.connect()
        assertEquals(ConnectionState.Ready, d2.connectionState.value) // the handshake itself is not encrypted
        assertNull(d2.battery.value)
        assertTrue(logged.any { it.isError && it.summary.contains("could not decrypt") })
        noUnexpectedFailures()
        d2.disconnect()
    }

    @Test
    fun `write type follows the characteristic properties`() = runTest {
        for (noResponse in listOf(false, true)) {
            val w = SimulatedXiaomiBleWatch(Ble.ADDRESS, Ble.KEY, uuidSetNumber = 1, writeWithoutResponse = noResponse)
            val d = bleDevice(w, Ble.band8, logged)
            d.connect()
            val expected = if (noResponse) WriteType.WITHOUT_RESPONSE else WriteType.WITH_RESPONSE
            assertTrue(w.writes.isNotEmpty())
            assertTrue(w.writes.all { it.type == expected }, "noResponse=$noResponse")
            d.disconnect()
        }
    }

    @Test
    fun `indications are used when notifications are not offered`() = runTest {
        // NotifyAction prefers notifications and falls back to indications (NotifyAction.java:101-113).
        val w = SimulatedXiaomiBleWatch(Ble.ADDRESS, Ble.KEY, uuidSetNumber = 3, indicateOnly = true)
        val d = bleDevice(w, Ble.anySetModel, logged)
        d.connect()
        assertEquals(ConnectionState.Ready, d.connectionState.value)
        assertTrue(w.subscriptions.isNotEmpty() && w.subscriptions.all { it.second })
        d.disconnect()
    }

    @Test
    fun `ble session keys and payloads stay out of displayable logs`() = runTest {
        val w = Ble.watch(1)
        val d = bleDevice(w, Ble.band8, logged)
        d.connect()
        d.feature<NotificationFeature>()!!.sendNotification(
            WearNotification(7, "org.example.mail", "Mail", "Private subject", "Private body text", 1_750_000_000_000L))
        testScheduler.advanceUntilIdle()
        assertEquals("Private body text", w.receivedNotifications.single().string(5))
        // Only control packets (acks, chunked starts) are PUBLIC; everything carrying a message is not.
        for (e in logged.filter { it.sensitivity == Sensitivity.PUBLIC && it.payload != null }) {
            assertTrue(e.payload!!.size <= 6, "PUBLIC payload of ${e.payload!!.size} bytes in ${e.channel}: ${e.summary}")
        }
        assertTrue(logged.none { it.summary.contains("Private") })
        d.disconnect()
    }

}
