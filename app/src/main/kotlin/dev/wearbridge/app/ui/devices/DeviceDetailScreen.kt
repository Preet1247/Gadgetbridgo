package dev.wearbridge.app.ui.devices

import android.os.Build
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DirectionsWalk
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.Watch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.wearbridge.app.devices.ActivitySyncStatus
import dev.wearbridge.app.devices.AuthKeySpec
import dev.wearbridge.app.devices.AuthKeys
import dev.wearbridge.app.devices.DeviceSnapshot
import dev.wearbridge.app.ui.Format
import dev.wearbridge.app.ui.LocalSnackbar
import dev.wearbridge.app.ui.appViewModel
import dev.wearbridge.core.bluetooth.BluetoothPermissions
import dev.wearbridge.core.model.Alarm
import dev.wearbridge.core.model.AppFeature
import dev.wearbridge.core.model.Capability
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.ConnectionState
import dev.wearbridge.core.model.PermissionPolicy
import dev.wearbridge.core.ui.BatteryLabel
import dev.wearbridge.core.ui.ConnectionStatus
import dev.wearbridge.core.ui.SectionHeader
import dev.wearbridge.core.ui.SettingsGroup
import dev.wearbridge.core.ui.SupportBadge
import dev.wearbridge.core.ui.SwitchListItem
import dev.wearbridge.core.ui.SwitchRow
import dev.wearbridge.core.ui.explanation
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceDetailScreen(padding: PaddingValues, address: String, onForgotten: () -> Unit) {
    val vm = appViewModel(key = "device-$address") { DeviceDetailViewModel(it, address) }
    val device by vm.device.collectAsStateWithLifecycle()
    val alarms by vm.alarms.collectAsStateWithLifecycle()
    val realtime by vm.realtimeHeartRate.collectAsStateWithLifecycle()
    val activitySync by vm.activitySync.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbar.current

    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(vm) { vm.forgotten.collect { onForgotten() } }
    val ready = device?.isReady == true
    LaunchedEffect(ready) { if (ready && Capability.ALARMS in device?.capabilities.orEmpty()) vm.loadAlarms() }

    val d = device ?: return
    var editing by remember { mutableStateOf<Alarm?>(null) }
    var creating by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    var editKey by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Header(d, onConnect = vm::connect, onDisconnect = { vm.disconnect() }) }

        item {
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (Capability.FIND_DEVICE in d.capabilities) {
                    FilledTonalButton(onClick = { vm.findDevice() }, enabled = ready) {
                        Icon(Icons.Outlined.TravelExplore, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Find")
                    }
                }
                if (Capability.TIME_SYNC in d.capabilities) {
                    FilledTonalButton(onClick = { vm.syncTime() }, enabled = ready) {
                        Icon(Icons.Outlined.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Sync time")
                    }
                }
                if (Capability.ACTIVITY_SYNC in d.capabilities) {
                    FilledTonalButton(onClick = { vm.syncActivity() }, enabled = ready && activitySync !is ActivitySyncStatus.Running) {
                        Icon(Icons.AutoMirrored.Outlined.DirectionsWalk, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Sync activity")
                    }
                }
            }
        }

        if (Capability.ACTIVITY_SYNC in d.capabilities) {
            activitySync?.let { status -> item { ActivitySyncLine(status) } }
        }

        if (Capability.HEART_RATE_REALTIME in d.capabilities) {
            item {
                SectionHeader("Heart rate")
                SettingsGroup {
                    SwitchListItem(
                        leadingContent = { Icon(Icons.Outlined.FavoriteBorder, contentDescription = null) },
                        headline = "Live heart rate",
                        supporting = when {
                            !ready -> "Connect to measure"
                            realtime && d.realtimeHeartRate != null -> "${d.realtimeHeartRate} bpm"
                            realtime -> "Measuring…"
                            else -> "Uses more battery on the wearable while on"
                        },
                        checked = realtime,
                        onCheckedChange = vm::setRealtimeHeartRate,
                        enabled = ready,
                    )
                }
            }
        }

        if (Capability.ALARMS in d.capabilities) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionHeader("Alarms", Modifier.weight(1f))
                    val count = alarms.alarms?.size ?: 0
                    val full = alarms.maxAlarms?.let { count >= it } == true
                    IconButton(onClick = { creating = true }, enabled = ready && alarms.alarms != null && !full) {
                        Icon(Icons.Filled.Add, contentDescription = "Add alarm")
                    }
                }
            }
            when {
                !ready -> item { Hint("Connect to read and edit the alarms stored on the wearable.") }
                alarms.loading && alarms.alarms == null -> item {
                    Row(Modifier.padding(16.dp)) { CircularProgressIndicator(Modifier.size(24.dp)) }
                }
                alarms.error != null -> item {
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        Text(alarms.error ?: "", color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = vm::loadAlarms) { Text("Retry") }
                    }
                }
                alarms.alarms.isNullOrEmpty() -> item { Hint("No alarms on the wearable.") }
                else -> items(alarms.alarms.orEmpty(), key = { it.id ?: (it.hour * 60 + it.minute) }) { alarm ->
                    AlarmRow(
                        alarm = alarm,
                        onToggle = { vm.saveAlarm(alarm.copy(enabled = it)) },
                        onEdit = { editing = alarm },
                        onDelete = { alarm.id?.let(vm::deleteAlarm) },
                    )
                }
            }
        }

        item {
            SectionHeader("Device")
            SettingsGroup {
                SwitchListItem(
                    headline = "Keep connected",
                    supporting = "Reconnect automatically when the wearable is in range",
                    checked = d.autoConnect,
                    onCheckedChange = { vm.setAutoConnect(it) },
                )
                ListItem(
                    modifier = Modifier,
                    headlineContent = { Text("Name") },
                    supportingContent = { Text(d.alias) },
                    trailingContent = { TextButton(onClick = { renaming = true }) { Text("Rename") } },
                )
                val keySpec = d.model?.let(AuthKeys::specFor)
                if (keySpec != null && !d.isSimulated) {
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.Key, contentDescription = null) },
                        headlineContent = { Text(keySpec.label) },
                        supportingContent = { Text("Stored encrypted. Never shown, exported or logged.") },
                        trailingContent = { TextButton(onClick = { editKey = true }) { Text("Replace") } },
                    )
                }
                ListItem(headlineContent = { Text("Model") }, supportingContent = { Text(d.model?.displayName ?: "Unknown") })
                ListItem(headlineContent = { Text("Firmware") }, supportingContent = { Text(d.firmware ?: "Not read yet") })
                ListItem(headlineContent = { Text("Bluetooth address") }, supportingContent = { Text(d.address) })
            }
        }

        d.model?.let { model ->
            item {
                SectionHeader("Support status")
                Column(Modifier.padding(horizontal = 16.dp)) {
                    SupportBadge(model.supportLevel)
                    Text(model.supportLevel.explanation(), style = MaterialTheme.typography.bodySmall)
                    if (model.notes.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(model.notes, style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.height(8.dp))
                    CapabilityChips(d.capabilities)
                }
            }
        }

        item {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { confirmForget = true },
                modifier = Modifier.padding(horizontal = 16.dp),
            ) {
                Icon(Icons.Outlined.Delete, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Forget this device")
            }
        }
    }

    if (creating || editing != null) {
        AlarmEditor(
            initial = editing,
            onDismiss = { creating = false; editing = null },
            onSave = { vm.saveAlarm(it); creating = false; editing = null },
        )
    }
    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("Forget ${d.alias}?") },
            text = { Text("Removes the device, its stored key and all health data recorded from it from this phone. Data on the wearable is not changed.") },
            confirmButton = { TextButton(onClick = { confirmForget = false; vm.forget() }) { Text("Forget") } },
            dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } },
        )
    }
    val editSpec = d.model?.let(AuthKeys::specFor)
    if (editKey && editSpec != null) {
        KeyDialog(editSpec, onDismiss = { editKey = false }, onSave = { text -> vm.updateAuthKey(text).also { if (it == null) editKey = false } })
    }
    if (renaming) {
        RenameDialog(current = d.alias, onDismiss = { renaming = false }, onSave = { vm.rename(it); renaming = false })
    }
}

@Composable
private fun Header(d: DeviceSnapshot, onConnect: () -> Unit, onDisconnect: () -> Unit) {
    Card(
        modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Watch, contentDescription = null, modifier = Modifier.size(48.dp))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(d.model?.displayName ?: "Unknown model", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("Firmware ${d.firmware ?: "unknown"}", style = MaterialTheme.typography.bodySmall)
                }
                BatteryLabel(d.batteryPercent, d.battery?.state)
            }
            Spacer(Modifier.height(12.dp))
            ConnectionStatus(d.state)
            val state = d.state
            if (state is ConnectionState.Failed) {
                Spacer(Modifier.height(4.dp))
                Text(state.error.hint, style = MaterialTheme.typography.bodySmall)
            }
            Text(
                "Last connected ${Format.relative(d.lastConnectedAtEpochMs).lowercase()} · last sync ${Format.relative(d.lastSyncAtEpochMs).lowercase()}",
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(12.dp))
            val context = LocalContext.current
            val needed = remember { PermissionPolicy.runtimePermissionsFor(AppFeature.BLUETOOTH, Build.VERSION.SDK_INT) }
            val grant = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                if (needed.all { p -> BluetoothPermissions.granted(context, p) }) onConnect()
            }
            when {
                d.isReady || d.state.isActive || d.state is ConnectionState.WaitingToReconnect ->
                    OutlinedButton(onClick = onDisconnect) { Text("Disconnect") }
                state is ConnectionState.Failed && state.error is ConnectionError.PermissionMissing && needed.isNotEmpty() ->
                    FilledTonalButton(onClick = { grant.launch(needed.toTypedArray()) }) { Text("Allow Bluetooth access") }
                else -> FilledTonalButton(onClick = onConnect) { Text("Connect") }
            }
        }
    }
}

@Composable
internal fun ActivitySyncLine(status: ActivitySyncStatus) {
    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth()) {
        when (status) {
            is ActivitySyncStatus.Running -> {
                Text(
                    if (status.filesTotal == 0) "Syncing activity: reading the file list…"
                    else "Syncing activity: file ${minOf(status.filesDone + 1, status.filesTotal)} of ${status.filesTotal}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(4.dp))
                if (status.filesTotal == 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { status.filesDone.toFloat() / status.filesTotal }, modifier = Modifier.fillMaxWidth())
            }
            is ActivitySyncStatus.Done -> Text(activitySyncSummary(status), style = MaterialTheme.typography.bodySmall)
            is ActivitySyncStatus.Failed -> Text(
                "Activity sync failed ${Format.relative(status.atEpochMs).lowercase()}: ${status.message}. Files not yet confirmed stay on the wearable.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

internal fun activitySyncSummary(s: ActivitySyncStatus.Done): String = buildString {
    append("Activity synced ${Format.relative(s.atEpochMs).lowercase()}: ")
    if (s.filesListed == 0) {
        append("nothing new on the wearable.")
        return@buildString
    }
    append("${s.filesImported} of ${s.filesListed} files imported (${s.samples} minutes, ${s.sleepSessions} sleep ${if (s.sleepSessions == 1) "session" else "sessions"}")
    if (s.readings > 0) append(", ${s.readings} SpO2/stress readings")
    append(")")
    if (s.filesUnsupported > 0) {
        append(" · ${s.filesUnsupported} in formats WearBridge cannot read yet")
        if (s.filesKept == 0) append(" (not kept; see Settings)")
    }
    if (s.filesFailed > 0) append(" · ${s.filesFailed} failed (see the protocol log)")
    if (s.filesKept > 0) append(" · ${s.filesKept} left on the wearable for later")
    append(".")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CapabilityChips(capabilities: Set<Capability>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        capabilities.sortedBy { it.ordinal }.forEach { cap ->
            AssistChip(onClick = {}, label = { Text(cap.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }) })
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
}

@Composable
private fun AlarmRow(alarm: Alarm, onToggle: (Boolean) -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    val name = "alarm at ${Format.time(context, alarm.hour, alarm.minute)}"
    ListItem(
        modifier = Modifier.padding(horizontal = 4.dp),
        leadingContent = { Icon(Icons.Outlined.Alarm, contentDescription = null) },
        headlineContent = { Text(Format.time(context, alarm.hour, alarm.minute), style = MaterialTheme.typography.titleLarge) },
        supportingContent = {
            Text(Format.days(alarm.repeatDays) + (if (alarm.smartWakeup) " · smart wake-up" else "") + alarm.label.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty())
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onEdit, modifier = Modifier.semantics { contentDescription = "Edit $name" }) { Text("Edit") }
                IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, contentDescription = "Delete $name") }
                Switch(
                    checked = alarm.enabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.semantics { contentDescription = name.replaceFirstChar { it.uppercase() } },
                )
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlarmEditor(initial: Alarm?, onDismiss: () -> Unit, onSave: (Alarm) -> Unit) {
    val context = LocalContext.current
    val time = rememberTimePickerState(initial?.hour ?: 7, initial?.minute ?: 0, DateFormat.is24HourFormat(context))
    var days by remember { mutableIntStateOf(initial?.repeatDays ?: 0) }
    var smart by remember { mutableStateOf(initial?.smartWakeup ?: false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "New alarm" else "Edit alarm") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                TimePicker(state = time)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    DayOfWeek.entries.forEach { day ->
                        val bit = 1 shl (day.value - 1)
                        FilterChip(
                            selected = days and bit != 0,
                            onClick = { days = days xor bit },
                            label = { Text(day.getDisplayName(TextStyle.NARROW, Locale.getDefault())) },
                            // One letter is ambiguous when read aloud (T, S): say the full name.
                            modifier = Modifier.semantics { contentDescription = day.getDisplayName(TextStyle.FULL, Locale.getDefault()) },
                        )
                    }
                }
                SwitchRow(checked = smart, onCheckedChange = { smart = it }, modifier = Modifier.fillMaxWidth()) {
                    Text("Smart wake-up", Modifier.weight(1f))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    Alarm(
                        id = initial?.id,
                        hour = time.hour,
                        minute = time.minute,
                        enabled = initial?.enabled ?: true,
                        repeatDays = days,
                        smartWakeup = smart,
                        label = initial?.label.orEmpty(),
                    ),
                )
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun KeyDialog(spec: AuthKeySpec, onDismiss: () -> Unit, onSave: (String) -> String?) {
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var showKey by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Replace ${spec.noun}") },
        text = {
            // Same protection as the pairing dialog: hidden by default, and a password keyboard so
            // the IME neither learns nor suggests the key (audit L1).
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.trim(); error = null },
                label = { Text("New ${spec.noun}") },
                placeholder = { Text(spec.placeholder) },
                singleLine = true,
                isError = error != null,
                supportingText = { Text(error ?: "Stored encrypted with the Android Keystore") },
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (spec.numeric) KeyboardType.NumberPassword else KeyboardType.Password,
                    autoCorrectEnabled = false,
                ),
                trailingIcon = {
                    TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide" else "Show") }
                },
            )
        },
        confirmButton = { TextButton(onClick = { error = onSave(text) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun RenameDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename") },
        text = { OutlinedTextField(value = text, onValueChange = { text = it.take(40) }, singleLine = true) },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
