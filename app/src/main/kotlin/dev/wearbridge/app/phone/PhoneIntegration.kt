package dev.wearbridge.app.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import dev.wearbridge.app.devices.DeviceEventEnvelope
import dev.wearbridge.app.devices.DeviceManager
import dev.wearbridge.app.notifications.WearBridgeNotificationListener
import dev.wearbridge.core.model.DeviceEvent
import dev.wearbridge.core.model.Direction
import dev.wearbridge.core.model.FindPhoneFeature
import dev.wearbridge.core.model.MusicFeature
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.ProtocolLogSink
import dev.wearbridge.core.model.Sensitivity
import dev.wearbridge.core.model.TimeSyncFeature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.ZoneId

/**
 * Connects wearable events to phone features (ringing, media, notifications) and phone events
 * (time / time-zone changes) to the wearables.
 */
class PhoneIntegration(
    private val context: Context,
    private val scope: CoroutineScope,
    private val devices: DeviceManager,
    private val media: MediaBridge,
    val findPhone: FindPhoneAlert,
    private val log: ProtocolLogSink,
    /** User setting: may track and artist be sent to the wearable? Off by default. */
    private val shareMediaInfo: suspend () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _notificationAccess = MutableStateFlow(false)
    val notificationAccess: StateFlow<Boolean> = _notificationAccess.asStateFlow()

    fun start() {
        findPhone.onStoppedByUser = {
            scope.launch {
                devices.readyFeatures(FindPhoneFeature::class).forEach { (_, f) -> runCatching { f.findPhoneStopped() } }
            }
        }
        scope.launch { devices.events.collect { handle(it) } }

        // Keep wearable clocks right when the user travels or the clock changes.
        val timeReceiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                scope.launch {
                    devices.readyFeatures(TimeSyncFeature::class).forEach { (_, f) ->
                        runCatching { f.syncTime(clock(), ZoneId.systemDefault()) }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        androidx.core.content.ContextCompat.registerReceiver(
            context, timeReceiver, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    fun onNotificationAccessChanged(granted: Boolean) {
        _notificationAccess.value = granted
        if (granted) media.observe { scope.launch { pushMusicState() } } else media.stopObserving()
    }

    private suspend fun handle(envelope: DeviceEventEnvelope) {
        when (val e = envelope.event) {
            is DeviceEvent.FindPhone -> if (e.start) findPhone.start() else findPhone.stop()
            is DeviceEvent.MusicControl -> {
                if (!media.perform(e.action)) note(envelope.address, "Music button ignored: no active media app or no notification access")
                delay(300)
                pushMusicState()
            }
            is DeviceEvent.MusicVolume -> {
                media.requestVolume(e.requestedPercent)
                delay(300)
                pushMusicState()
            }
            DeviceEvent.MusicStateRequested -> pushMusicState()
            is DeviceEvent.NotificationDismissed ->
                WearBridgeNotificationListener.instance?.dismissFromWearable(e.notificationId)
            is DeviceEvent.CallAction ->
                note(envelope.address, "Call ${e.action.name.lowercase()} pressed on wearable: not supported without phone-call permissions")
            else -> Unit
        }
    }

    private suspend fun pushMusicState() {
        if (!shareMediaInfo()) return
        val state = media.currentState() ?: return
        devices.readyFeatures(MusicFeature::class).forEach { (_, f) -> runCatching { f.sendMusicState(state) } }
    }

    private fun note(address: String, text: String) =
        log.log(ProtocolEvent(clock(), address, Direction.INTERNAL, "app", text, sensitivity = Sensitivity.PUBLIC))
}
