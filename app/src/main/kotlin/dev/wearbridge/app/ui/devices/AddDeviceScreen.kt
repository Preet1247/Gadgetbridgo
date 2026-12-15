package dev.wearbridge.app.ui.devices

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.automirrored.outlined.BluetoothSearching
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Watch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.wearbridge.app.ui.appViewModel
import dev.wearbridge.core.bluetooth.BluetoothPermissions
import dev.wearbridge.core.bluetooth.ScanUnavailableException
import dev.wearbridge.core.model.AppFeature
import dev.wearbridge.core.model.PermissionPolicy
import dev.wearbridge.core.model.SupportLevel
import dev.wearbridge.core.ui.EmptyState
import dev.wearbridge.core.ui.SectionHeader
import dev.wearbridge.core.ui.SupportBadge
import dev.wearbridge.core.ui.explanation

@Composable
fun AddDeviceScreen(padding: PaddingValues, onPaired: (String) -> Unit) {
    val vm = appViewModel { AddDeviceViewModel(it) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(vm) { vm.paired.collect { onPaired(it) } }

    val needed = remember { PermissionPolicy.runtimePermissionsFor(AppFeature.BLUETOOTH, Build.VERSION.SDK_INT) }
    var granted by remember { mutableStateOf(needed.all { BluetoothPermissions.granted(context, it) }) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        granted = needed.all { result[it] == true || BluetoothPermissions.granted(context, it) }
        if (granted) vm.startScan()
    }
    val enableBt = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.startScan() }

    LazyColumn(
        contentPadding = PaddingValues(
            top = padding.calculateTopPadding() + 8.dp,
            bottom = padding.calculateBottomPadding() + 24.dp,
        ),
    ) {
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(
                    "Put your wearable close to the phone. If it is connected to another app (for example the vendor app), " +
                        "disconnect it there first: most wearables accept only one phone app at a time.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(16.dp))
                when {
                    !granted -> PermissionCard(onGrant = { permissionLauncher.launch(needed.toTypedArray()) })
                    ui.scanError == ScanUnavailableException.Reason.BLUETOOTH_OFF -> Card {
                        Column(Modifier.padding(16.dp)) {
                            Text("Bluetooth is off", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = { runCatching { enableBt.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } }) {
                                Text("Turn on Bluetooth")
                            }
                        }
                    }
                    else -> Row(verticalAlignment = Alignment.CenterVertically) {
                        if (ui.scanning) {
                            OutlinedButton(onClick = vm::stopScan) { Text("Stop scanning") }
                        } else {
                            Button(onClick = { vm.startScan() }) {
                                Icon(Icons.AutoMirrored.Outlined.BluetoothSearching, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(if (ui.candidates.isEmpty()) "Scan for wearables" else "Scan again")
                            }
                        }
                    }
                }
                if (ui.scanning) {
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                ui.scanError?.takeIf { it != ScanUnavailableException.Reason.BLUETOOTH_OFF }?.let { reason ->
                    Spacer(Modifier.height(8.dp))
                    Text(scanErrorText(reason), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        val supported = ui.candidates.filter { it.model != null }
        val other = ui.candidates.filter { it.model == null }

        if (supported.isNotEmpty()) {
            item { SectionHeader("Recognised wearables") }
            items(supported, key = { "s" + it.candidate.address }) { c -> CandidateRow(c, onClick = { vm.select(c) }) }
        } else if (!ui.scanning && granted && ui.candidates.isNotEmpty()) {
            item {
                EmptyState(
                    icon = Icons.Outlined.Watch,
                    title = "No supported wearable found",
                    message = "Make sure it is awake and in pairing mode, and not connected to another app.",
                )
            }
        }

        item {
            SectionHeader("No hardware?")
            Card(
                onClick = vm::addDemo,
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Science, contentDescription = null)
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text("Add the demo watch", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "A simulated watch inside the app that speaks the real Xiaomi protocol. Clearly marked as simulated.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        if (other.isNotEmpty()) {
            item { SectionHeader("Other Bluetooth devices (${other.size})") }
            items(other, key = { "o" + it.candidate.address }) { c ->
                ListItem(
                    headlineContent = { Text(c.candidate.name ?: "Unnamed device") },
                    supportingContent = { Text(c.candidate.address + (c.candidate.rssi?.let { " · $it dBm" } ?: "")) },
                )
            }
        }
    }

    ui.pairing?.let { p ->
        PairingDialog(
            p = p,
            onPair = vm::pair,
            onCancel = vm::cancelPairing,
        )
    }
}

private fun scanErrorText(reason: ScanUnavailableException.Reason) = when (reason) {
    ScanUnavailableException.Reason.NO_ADAPTER -> "This phone has no Bluetooth adapter."
    ScanUnavailableException.Reason.PERMISSION_MISSING -> "The \"Nearby devices\" permission is missing."
    ScanUnavailableException.Reason.SCANNER_FAILED -> "Android's Bluetooth scanner failed. Toggle Bluetooth off and on, then scan again."
    ScanUnavailableException.Reason.BLUETOOTH_OFF -> "Bluetooth is off."
}

@Composable
private fun PermissionCard(onGrant: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp)) {
            Text("Allow access to nearby devices", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    "WearBridge needs this to find and connect to your wearable. It does not give access to your location."
                } else {
                    "Android ${Build.VERSION.RELEASE} only allows Bluetooth scanning with the location permission. " +
                        "WearBridge never reads your location and has no internet access."
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(12.dp))
            Button(onClick = onGrant) { Text("Continue") }
        }
    }
}

@Composable
private fun CandidateRow(c: CandidateUi, onClick: () -> Unit) {
    val model = c.model ?: return
    ListItem(
        modifier = Modifier.padding(horizontal = 4.dp),
        leadingContent = { Icon(Icons.Outlined.Watch, contentDescription = null) },
        headlineContent = { Text(c.candidate.name ?: model.displayName) },
        supportingContent = {
            Column {
                Text(model.displayName + (c.candidate.rssi?.let { " · signal $it dBm" } ?: ""))
                if (c.alreadyAdded) Text("Already added", color = MaterialTheme.colorScheme.primary)
            }
        },
        trailingContent = {
            if (c.canPair) TextButton(onClick = onClick) { Text("Pair") } else SupportBadge(model.supportLevel)
        },
    )
    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
}

@Composable
internal fun PairingDialog(p: PairingUi, onPair: (String) -> Unit, onCancel: () -> Unit) {
    var key by remember(p.candidate.address) { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    val started = p.running || p.error != null || p.step != PairStep.KEY

    AlertDialog(
        onDismissRequest = { if (!p.running) onCancel() },
        title = { Text(p.candidate.name ?: p.model.displayName) },
        text = {
            // Scrolls: with an error and the troubleshooting list open, the content is taller than a small screen.
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SupportBadge(p.model.supportLevel)
                if (p.model.supportLevel == SupportLevel.INFERRED || p.model.supportLevel == SupportLevel.SIMULATOR_TESTED) {
                    Text(p.model.supportLevel.explanation(), style = MaterialTheme.typography.bodySmall)
                }
                val spec = p.keySpec
                if (p.needsKey && spec != null && !started) {
                    Text(
                        "This wearable only talks to apps that know its ${spec.noun}. WearBridge cannot fetch it " +
                            "for you and never contacts any server. Enter the ${spec.noun} of your own device.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it.trim() },
                        label = { Text(spec.label) },
                        placeholder = { Text(spec.placeholder) },
                        singleLine = true,
                        isError = p.keyError != null,
                        supportingText = { Text(p.keyError ?: "Stored encrypted with the Android Keystore") },
                        visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (spec.numeric) KeyboardType.NumberPassword else KeyboardType.Password,
                            autoCorrectEnabled = false,
                        ),
                        trailingIcon = {
                            TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide" else "Show") }
                        },
                    )
                }
                if (started) {
                    p.steps.forEach { step -> StepRow(step, p) }
                }
                p.error?.let { e ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                        Column(Modifier.padding(12.dp)) {
                            Text(e.title, style = MaterialTheme.typography.titleSmall)
                            Text(e.hint, style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(8.dp))
                            Troubleshooting()
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                p.step == PairStep.DONE -> TextButton(onClick = onCancel) { Text("Done") }
                p.error != null -> TextButton(onClick = { onPair(key) }) { Text("Retry") }
                !started -> TextButton(onClick = { onPair(key) }, enabled = !p.needsKey || key.isNotBlank()) { Text("Pair") }
                else -> Unit
            }
        },
        dismissButton = {
            if (p.step != PairStep.DONE) TextButton(onClick = onCancel) { Text("Cancel") }
        },
    )
}

@Composable
private fun StepRow(step: PairStep, p: PairingUi) {
    val order = p.steps
    val currentIndex = order.indexOf(p.step)
    val index = order.indexOf(step)
    val done = index < currentIndex || p.step == PairStep.DONE
    val active = index == currentIndex && p.step != PairStep.DONE
    Row(verticalAlignment = Alignment.CenterVertically) {
        when {
            done -> Icon(Icons.Filled.CheckCircle, contentDescription = "Done", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            active && p.error != null -> Icon(Icons.Outlined.ErrorOutline, contentDescription = "Failed", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
            active -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else -> Icon(Icons.Outlined.RadioButtonUnchecked, contentDescription = null, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(if (step == PairStep.KEY) p.keySpec?.label ?: step.label else step.label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Troubleshooting() {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = !open }, contentPadding = PaddingValues(0.dp)) {
        Text(if (open) "Hide troubleshooting" else "Troubleshooting")
    }
    if (open) {
        Text(
            "• Keep the wearable within a metre of the phone and its screen awake.\n" +
                "• Close or disconnect the vendor app (only one app can be connected).\n" +
                "• If Bluetooth pairing fails, remove the wearable from Android's Bluetooth settings and try again.\n" +
                "• An authentication failure means the key does not match: keys change when the wearable is reset or re-paired in the vendor app.\n" +
                "• Toggle Bluetooth off and on to clear a stuck Bluetooth stack.\n" +
                "• Settings › Protocol console shows a redacted technical log.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
