package dev.wearbridge.app.ui.notifications

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.wearbridge.app.AppContainer
import dev.wearbridge.app.ui.LocalSnackbar
import dev.wearbridge.app.ui.appViewModel
import dev.wearbridge.core.model.NotificationFeature
import dev.wearbridge.core.model.WearNotification
import dev.wearbridge.core.storage.AppSettings
import dev.wearbridge.core.storage.NotificationAppEntity
import dev.wearbridge.core.ui.SectionHeader
import dev.wearbridge.core.ui.SettingsGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AppEntry(val packageName: String, val label: String, val enabled: Boolean, val explicit: Boolean)

data class NotificationsUi(
    val access: Boolean = false,
    val settings: AppSettings = AppSettings(),
    val apps: List<AppEntry> = emptyList(),
    val appsLoaded: Boolean = false,
)

class NotificationsViewModel(private val c: AppContainer) : ViewModel() {
    private val access = MutableStateFlow(false)
    private val installed = MutableStateFlow<List<Pair<String, String>>?>(null)
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    val ui: StateFlow<NotificationsUi> = combine(
        access, c.settings.settings, installed, c.database.notificationApps().observeAll(),
    ) { access, settings, apps, choices ->
        val byPkg = choices.associateBy(NotificationAppEntity::packageName)
        NotificationsUi(
            access = access,
            settings = settings,
            apps = apps.orEmpty().map { (pkg, label) ->
                val choice = byPkg[pkg]
                AppEntry(pkg, label, choice?.enabled ?: settings.forwardAllAppsByDefault, choice != null)
            },
            appsLoaded = apps != null,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NotificationsUi())

    fun refresh() {
        access.value = NotificationManagerCompat.getEnabledListenerPackages(c.appContext).contains(c.appContext.packageName)
        if (installed.value == null) viewModelScope.launch {
            installed.value = withContext(Dispatchers.IO) {
                val pm = c.appContext.packageManager
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                pm.queryIntentActivities(intent, 0)
                    .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                    .filter { it.first != c.appContext.packageName }
                    .distinctBy { it.first }
                    .sortedBy { it.second.lowercase() }
            }
        }
    }

    fun setForwarding(enabled: Boolean) = viewModelScope.launch { c.settings.setForwardNotifications(enabled) }
    fun setCallAlerts(enabled: Boolean) = viewModelScope.launch { c.settings.setCallAlerts(enabled) }
    fun setShareMedia(enabled: Boolean) = viewModelScope.launch { c.settings.setShareMediaInfo(enabled) }
    fun setAllByDefault(enabled: Boolean) = viewModelScope.launch { c.settings.setForwardAllAppsByDefault(enabled) }
    fun setApp(pkg: String, enabled: Boolean) = viewModelScope.launch {
        c.database.notificationApps().upsert(NotificationAppEntity(pkg, enabled))
    }

    fun sendTest() = viewModelScope.launch {
        val targets = c.deviceManager.readyFeatures(NotificationFeature::class)
        if (targets.isEmpty()) {
            _messages.tryEmit("No connected wearable supports notifications")
            return@launch
        }
        val n = WearNotification(
            id = 1, sourcePackage = c.appContext.packageName, sourceAppName = "WearBridge",
            title = "Test notification", body = "If you can read this on your wrist, forwarding works.",
            postedAtEpochMs = System.currentTimeMillis(),
        )
        targets.forEach { (_, f) -> runCatching { f.sendNotification(n) } }
        _messages.tryEmit("Test notification sent")
    }
}

@Composable
fun NotificationsScreen(padding: PaddingValues) {
    val vm = appViewModel { NotificationsViewModel(it) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    var query by rememberSaveable { mutableStateOf("") }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }

    val filtered = remember(ui.apps, query) {
        if (query.isBlank()) ui.apps else ui.apps.filter { it.label.contains(query, ignoreCase = true) }
    }

    LazyColumn(contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 16.dp)) {
        item {
            if (!ui.access) {
                Card(
                    modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Notification access is off", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Android requires special access for an app to read notifications. WearBridge uses it only to forward " +
                                "the apps you choose below, and to detect incoming calls. Nothing is stored or sent anywhere else.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }) { Text("Open system settings") }
                    }
                }
            }
        }
        item {
            SectionHeader("Forwarding")
            SettingsGroup {
                ListItem(
                    headlineContent = { Text("Forward notifications") },
                    supportingContent = { Text("Off by default. Only apps you allow are forwarded.") },
                    trailingContent = { Switch(checked = ui.settings.forwardNotifications, onCheckedChange = vm::setForwarding, enabled = ui.access) },
                )
                ListItem(
                    headlineContent = { Text("Incoming call alerts") },
                    supportingContent = { Text("Shows the caller name from the dialer's notification. No phone or contacts permission needed.") },
                    trailingContent = { Switch(checked = ui.settings.callAlerts, onCheckedChange = vm::setCallAlerts, enabled = ui.access) },
                )
                ListItem(
                    headlineContent = { Text("Show what's playing on the wearable") },
                    supportingContent = { Text("Sends track, artist and play state for the music controls. Off by default; the buttons work either way.") },
                    trailingContent = { Switch(checked = ui.settings.shareMediaInfo, onCheckedChange = vm::setShareMedia, enabled = ui.access) },
                )
                ListItem(
                    headlineContent = { Text("Allow new apps by default") },
                    supportingContent = { Text("When off, apps must be allowed one by one.") },
                    trailingContent = { Switch(checked = ui.settings.forwardAllAppsByDefault, onCheckedChange = vm::setAllByDefault) },
                )
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { vm.sendTest() }, modifier = Modifier.padding(horizontal = 16.dp)) { Text("Send a test notification") }
        }
        item {
            SectionHeader("Apps")
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                placeholder = { Text("Search apps") },
                singleLine = true,
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
            )
        }
        if (!ui.appsLoaded) {
            item { Text("Loading apps…", Modifier.padding(16.dp)) }
        }
        items(filtered, key = { it.packageName }) { app ->
            ListItem(
                headlineContent = { Text(app.label) },
                supportingContent = { if (!app.explicit) Text("Default") },
                trailingContent = { Switch(checked = app.enabled, onCheckedChange = { vm.setApp(app.packageName, it) }) },
            )
        }
    }
}
