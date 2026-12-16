package dev.wearbridge.app

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.text.format.DateFormat
import dev.wearbridge.app.devices.DemoDriver
import dev.wearbridge.app.devices.DemoWatchHost
import dev.wearbridge.app.devices.DeviceManager
import dev.wearbridge.app.devices.RoomDeviceStore
import dev.wearbridge.app.devices.RoutingLinkFactory
import dev.wearbridge.app.notifications.WearBridgeNotificationListener
import dev.wearbridge.app.phone.FindPhoneAlert
import dev.wearbridge.app.phone.MediaBridge
import dev.wearbridge.app.phone.PhoneIntegration
import dev.wearbridge.app.privacy.PrivacyInspector
import dev.wearbridge.app.service.AppNotifications
import dev.wearbridge.app.service.BootReceiver
import dev.wearbridge.app.service.ConnectionService
import dev.wearbridge.core.bluetooth.AndroidLinkFactory
import dev.wearbridge.core.bluetooth.BluetoothAvailability
import dev.wearbridge.core.bluetooth.BluetoothScanner
import dev.wearbridge.core.bluetooth.BondManager
import dev.wearbridge.core.model.Direction
import dev.wearbridge.core.model.ProtocolEvent
import dev.wearbridge.core.model.Sensitivity
import dev.wearbridge.core.protocol.driver.DeviceRegistry
import dev.wearbridge.core.protocol.driver.DriverDependencies
import dev.wearbridge.core.protocol.log.ProtocolLogBuffer
import dev.wearbridge.core.security.KeystoreSecretStore
import dev.wearbridge.core.storage.DataExporter
import dev.wearbridge.core.storage.DataStoreDeviceStateStore
import dev.wearbridge.core.storage.SettingsStore
import dev.wearbridge.core.storage.WearBridgeDatabase
import dev.wearbridge.device.xiaomi.PhoneIdentity
import dev.wearbridge.device.xiaomi.XiaomiDriver
import dev.wearbridge.device.zeppos.ZeppOsDriver
import java.util.Locale
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Manual dependency injection: one object graph for the process. Small enough that a DI framework
 * would add build time and dependencies without paying for itself (see ARCHITECTURE.md, ADR-002).
 */
class AppContainer(private val app: Application) {
    /**
     * An exception escaping an app coroutine is recorded (class name only, no message: it could hold
     * personal data) instead of reaching the thread's uncaught-exception handler, which would kill the
     * process and with it notification forwarding (audit H1). The failed coroutine itself is not
     * restarted; device drivers have their own guard that also fails the connection.
     */
    val appScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
            protocolLog.log(
                ProtocolEvent(System.currentTimeMillis(), "", Direction.INTERNAL, "app",
                    "Unexpected error in a background task (${e.javaClass.simpleName})", sensitivity = Sensitivity.PUBLIC, isError = true),
            )
        },
    )
    val appContext: Context get() = app

    val settings = SettingsStore(app)
    val database = WearBridgeDatabase.open(app)
    val secrets = KeystoreSecretStore(app)
    val deviceState = DataStoreDeviceStateStore(app)
    val availability = BluetoothAvailability(app)
    val scanner = BluetoothScanner(app)
    val bonds = BondManager(app)
    val protocolLog = ProtocolLogBuffer()
    val demo = DemoWatchHost(appScope)
    val exporter = DataExporter(database)
    val privacy = PrivacyInspector(app, database)

    /**
     * Region sent in the Xiaomi auth step 3. Mirrors GB, which sends the upper-cased two-letter
     * *language* code (GB XiaomiAuthService.java:226-227, itself marked "TODO region should be actual
     * device region?"). GB's value is the one known to work with real devices.
     */
    private val phoneIdentity = {
        val language = Locale.getDefault().language.take(2).uppercase(Locale.ROOT).ifEmpty { "EN" }
        PhoneIdentity(Build.VERSION.SDK_INT, Build.MODEL ?: "Android", language)
    }
    private val use24HourClock = { DateFormat.is24HourFormat(app) }

    val registry = DeviceRegistry(
        listOf(
            XiaomiDriver(phoneIdentity, use24HourClock, Dispatchers.Default),
            ZeppOsDriver(Dispatchers.Default),
            DemoDriver(phoneIdentity, use24HourClock, Dispatchers.Default),
        ),
    )

    private val deps = DriverDependencies(
        links = RoutingLinkFactory(AndroidLinkFactory(app, availability), demo),
        secrets = secrets,
        log = protocolLog,
        state = deviceState,
    )

    val deviceManager = DeviceManager(
        appScope, registry, deps, RoomDeviceStore(database),
        autoReconnect = { settings.current().autoReconnect },
        keepUnimportedActivityFiles = { settings.current().keepUnimportedActivityFiles },
        autoSyncActivity = settings.settings.map { it.autoSyncActivity }.distinctUntilChanged(),
        adapterState = availability.state,
    )
    val findPhone = FindPhoneAlert(app, appScope)
    private val media = MediaBridge(app, ComponentName(app, WearBridgeNotificationListener::class.java))
    val phone = PhoneIntegration(app, appScope, deviceManager, media, findPhone, protocolLog,
        shareMediaInfo = { settings.current().shareMediaInfo })

    fun start() {
        AppNotifications.createChannels(app)
        demo.start()
        deviceManager.start()
        phone.start()
        appScope.launch {
            settings.settings.map { it.protocolDebug }.distinctUntilChanged().collect { protocolLog.debugEnabled = it }
        }
        appScope.launch {
            deviceManager.keepAlive.collect { needed ->
                if (needed) withContext(Dispatchers.Main) { ConnectionService.start(app) }
            }
        }
        appScope.launch {
            // Retention is a promise: enforce it daily, not only at start-up (the process can run for weeks).
            while (true) {
                runCatching { applyRetention() }
                delay(24 * 60 * 60 * 1000L)
            }
        }
    }

    /** Deletes samples older than the retention period chosen in settings (0 = keep forever). */
    suspend fun applyRetention(): Int {
        val days = settings.current().retentionDays
        if (days <= 0) return 0
        return database.prune(System.currentTimeMillis() / 1000 - days * 86_400L)
    }

    suspend fun forgetDevice(address: String) {
        deviceManager.forget(address)
        secrets.deleteAllFor(address)
        deviceState.clear(address)
    }

    /**
     * "Delete all data": devices, health history, settings and every stored key. Runs to the end even
     * if the caller is cancelled (for example the user leaves the screen), so nothing is half-deleted.
     */
    suspend fun deleteAllData() = withContext(NonCancellable) {
        deviceManager.disconnectAll()
        database.devices().all().forEach { forgetDevice(it.address) }
        withContext(Dispatchers.IO) { database.clearAllTables() }
        secrets.wipe()
        deviceState.clearAll()
        settings.clear()
        BootReceiver.setEnabled(app, false)
        protocolLog.clear()
    }
}
