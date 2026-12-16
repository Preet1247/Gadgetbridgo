package dev.wearbridge.app.ui.settings

import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.wearbridge.app.AppContainer
import dev.wearbridge.app.service.BootReceiver
import dev.wearbridge.app.ui.LocalSnackbar
import dev.wearbridge.app.ui.Screen
import dev.wearbridge.app.ui.appViewModel
import dev.wearbridge.core.storage.AppSettings
import dev.wearbridge.core.storage.ThemeMode
import dev.wearbridge.core.ui.SectionHeader
import dev.wearbridge.core.ui.SettingsGroup
import dev.wearbridge.core.ui.SwitchListItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import dev.wearbridge.core.storage.ImportException
import kotlinx.coroutines.CancellationException

class SettingsViewModel(private val c: AppContainer) : ViewModel() {
    val settings: StateFlow<AppSettings> = c.settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    fun setTheme(mode: ThemeMode) = viewModelScope.launch { c.settings.setThemeMode(mode) }
    fun setDynamicColor(v: Boolean) = viewModelScope.launch { c.settings.setDynamicColor(v) }
    fun setAutoReconnect(v: Boolean) = viewModelScope.launch { c.settings.setAutoReconnect(v) }
    fun setDebug(v: Boolean) = viewModelScope.launch { c.settings.setProtocolDebug(v) }
    fun setKeepUnimportedActivityFiles(v: Boolean) = viewModelScope.launch { c.settings.setKeepUnimportedActivityFiles(v) }
    fun setAutoSyncActivity(v: Boolean) = viewModelScope.launch { c.settings.setAutoSyncActivity(v) }

    fun setReconnectOnBoot(v: Boolean) = viewModelScope.launch {
        c.settings.setReconnectOnBoot(v)
        BootReceiver.setEnabled(c.appContext, v)
    }

    fun setRetention(days: Int) = viewModelScope.launch {
        c.settings.setRetentionDays(days)
        val removed = c.applyRetention()
        if (removed > 0) _messages.tryEmit("Removed $removed old records")
    }

    fun export(uri: Uri) = viewModelScope.launch {
        val result = runCatching {
            withContext(Dispatchers.IO) {
                c.appContext.contentResolver.openOutputStream(uri)?.use { c.exporter.export(it, System.currentTimeMillis()) }
                    ?: error("Cannot write file")
            }
        }
        _messages.tryEmit(result.fold({ "Exported ${it.devices} devices, ${it.heartRate} heart-rate readings" }, { "Export failed" }))
    }

    fun import(uri: Uri) = viewModelScope.launch {
        // Only ordinary exceptions are reported; errors such as OutOfMemoryError are not swallowed.
        val message = try {
            val summary = withContext(Dispatchers.IO) {
                c.appContext.contentResolver.openInputStream(uri)?.use { c.exporter.import(it) }
            }
            if (summary == null) "Import failed: the file could not be opened"
            else "Restored ${summary.devices} devices, ${summary.heartRate + summary.activity} samples and " +
                "${summary.measurements} SpO2/stress readings. " +
                "Re-enter authentication keys: they are never exported."
        } catch (e: CancellationException) {
            throw e
        } catch (e: ImportException) {
            "Import failed: ${e.message}. Nothing was changed."
        } catch (e: Exception) {
            "Import failed: the file could not be read. Nothing was changed."
        }
        _messages.tryEmit(message)
    }

    fun deleteAll() = viewModelScope.launch {
        c.deleteAllData()
        _messages.tryEmit("All WearBridge data deleted")
    }
}

private val retentionChoices = listOf(0 to "Keep forever", 30 to "30 days", 90 to "90 days", 365 to "1 year")

@Composable
fun SettingsScreen(padding: PaddingValues, onOpen: (Screen) -> Unit) {
    val vm = appViewModel { SettingsViewModel(it) }
    val s by vm.settings.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current
    var confirmDelete by remember { mutableStateOf(false) }
    var retentionMenu by remember { mutableStateOf(false) }

    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(vm::export)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::import)
    }

    LazyColumn(contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 16.dp)) {
        item {
            SectionHeader("Appearance")
            SettingsGroup {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(16.dp)) {
                    ThemeMode.entries.forEachIndexed { i, mode ->
                        SegmentedButton(
                            selected = s.themeMode == mode,
                            onClick = { vm.setTheme(mode) },
                            shape = SegmentedButtonDefaults.itemShape(i, ThemeMode.entries.size),
                        ) { Text(mode.name.lowercase().replaceFirstChar { it.uppercase() }) }
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SwitchListItem(
                        headline = "Dynamic colour",
                        supporting = "Use colours from your wallpaper",
                        checked = s.dynamicColor,
                        onCheckedChange = vm::setDynamicColor,
                    )
                }
            }
        }
        item {
            SectionHeader("Connection")
            SettingsGroup {
                SwitchListItem(
                    headline = "Reconnect automatically",
                    supporting = "Retries with increasing delays when a wearable goes out of range",
                    checked = s.autoReconnect, onCheckedChange = vm::setAutoReconnect,
                )
                SwitchListItem(
                    headline = "Reconnect after restart",
                    supporting = "Off: WearBridge is never started at boot",
                    checked = s.reconnectOnBoot, onCheckedChange = vm::setReconnectOnBoot,
                )
            }
        }
        item {
            SectionHeader("Privacy & data")
            SettingsGroup {
                NavRow(Icons.Outlined.PrivacyTip, "Privacy dashboard", "Permissions, network access, storage") { onOpen(Screen.Privacy) }
                ListItem(
                    headlineContent = { Text("Keep health data") },
                    supportingContent = { Text(retentionChoices.firstOrNull { it.first == s.retentionDays }?.second ?: "${s.retentionDays} days") },
                    trailingContent = {
                        TextButton(onClick = { retentionMenu = true }) { Text("Change") }
                        DropdownMenu(expanded = retentionMenu, onDismissRequest = { retentionMenu = false }) {
                            retentionChoices.forEach { (days, label) ->
                                DropdownMenuItem(text = { Text(label) }, onClick = { retentionMenu = false; vm.setRetention(days) })
                            }
                        }
                    },
                )
                SwitchListItem(
                    headline = "Sync activity and sleep automatically",
                    supporting = "While a watch is connected: about 10 seconds after it connects, then every 4 hours. Uses more battery than syncing by hand. Android may delay it when the phone is idle. Off: tap Sync activity on the device page",
                    checked = s.autoSyncActivity, onCheckedChange = vm::setAutoSyncActivity,
                )
                SwitchListItem(
                    headline = "Keep unreadable activity files on the watch",
                    supporting = "Xiaomi: files WearBridge cannot read yet (such as workouts) stay on the watch and are downloaded again at each sync. Off: the watch may delete them, as with Gadgetbridge. Zepp OS watches always keep data WearBridge could not read",
                    checked = s.keepUnimportedActivityFiles, onCheckedChange = vm::setKeepUnimportedActivityFiles,
                )
                ListItem(
                    headlineContent = { Text("Export data") },
                    supportingContent = { Text("Plain JSON with your devices and health history: store it somewhere private. Authentication keys are never exported.") },
                    trailingContent = { TextButton(onClick = { exportLauncher.launch("wearbridge-${LocalDate.now()}.json") }) { Text("Export") } },
                )
                ListItem(
                    headlineContent = { Text("Restore from export") },
                    trailingContent = { TextButton(onClick = { importLauncher.launch(arrayOf("application/json")) }) { Text("Import") } },
                )
                ListItem(
                    headlineContent = { Text("Delete all data", color = MaterialTheme.colorScheme.error) },
                    supportingContent = { Text("Devices, keys, health history and settings") },
                    trailingContent = { TextButton(onClick = { confirmDelete = true }) { Text("Delete") } },
                )
            }
        }
        item {
            SectionHeader("Developer")
            SettingsGroup {
                SwitchListItem(
                    headline = "Protocol debugging",
                    supporting = "Records commands, sizes and timing. Keys and personal content are always redacted.",
                    checked = s.protocolDebug, onCheckedChange = vm::setDebug,
                )
                NavRow(Icons.Outlined.Terminal, "Protocol console", "Connection events and Bluetooth traffic") { onOpen(Screen.ProtocolLog) }
            }
        }
        item {
            SectionHeader("About")
            SettingsGroup {
                NavRow(Icons.Outlined.Info, "About WearBridge", "Version, licence, acknowledgements") { onOpen(Screen.About) }
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete all data?") },
            text = { Text("This removes every device, authentication key, health record and setting from this phone. It cannot be undone.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.deleteAll() }) { Text("Delete everything") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun NavRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        leadingContent = { Icon(icon, contentDescription = null) },
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
        trailingContent = { Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null) },
    )
}
