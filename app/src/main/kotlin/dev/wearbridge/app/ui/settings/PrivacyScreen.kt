package dev.wearbridge.app.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.wearbridge.app.AppContainer
import dev.wearbridge.app.privacy.PrivacyReport
import dev.wearbridge.app.ui.Format
import dev.wearbridge.app.ui.appViewModel
import dev.wearbridge.core.bluetooth.AdapterState
import dev.wearbridge.core.model.PermissionPolicy
import dev.wearbridge.core.ui.LocalStatusColors
import dev.wearbridge.core.ui.SectionHeader
import dev.wearbridge.core.ui.SettingsGroup
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class PrivacyViewModel(private val c: AppContainer) : ViewModel() {
    private val _report = MutableStateFlow<PrivacyReport?>(null)
    val report: StateFlow<PrivacyReport?> = _report.asStateFlow()
    val bluetooth: StateFlow<AdapterState> = c.availability.state.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), c.availability.current())
    val keepAlive: StateFlow<Boolean> = c.deviceManager.keepAlive

    fun refresh() = viewModelScope.launch { _report.value = runCatching { c.privacy.report() }.getOrNull() }
}

@Composable
fun PrivacyScreen(padding: PaddingValues) {
    val vm = appViewModel { PrivacyViewModel(it) }
    val report by vm.report.collectAsStateWithLifecycle()
    val bt by vm.bluetooth.collectAsStateWithLifecycle()
    val background by vm.keepAlive.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }

    LazyColumn(contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 16.dp)) {
        item {
            val internet = report?.declaresInternet
            Card(
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.CloudOff, contentDescription = null, modifier = Modifier.size(36.dp))
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(
                            when (internet) {
                                false -> "No internet access"
                                true -> "This build declares INTERNET"
                                null -> "Checking…"
                            },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            "Checked from the installed package: WearBridge does not declare the INTERNET permission, so Android " +
                                "blocks every network connection it might attempt. No accounts, analytics, ads or telemetry.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
        item {
            SectionHeader("Status")
            SettingsGroup {
                ListItem(headlineContent = { Text("Bluetooth") }, supportingContent = { Text(bt.name.lowercase().replace('_', ' ')) })
                ListItem(
                    headlineContent = { Text("Background connection service") },
                    supportingContent = { Text(if (background) "Running: keeps your wearable connected (shows a notification)" else "Not running") },
                )
                ListItem(
                    headlineContent = { Text("Notification access") },
                    supportingContent = { Text(if (report?.notificationAccess == true) "Granted (forwarding only the apps you allow)" else "Not granted") },
                )
                ListItem(
                    headlineContent = { Text("Start at boot") },
                    supportingContent = { Text(if (report?.bootReceiverEnabled == true) "Enabled" else "Disabled") },
                )
                ListItem(
                    headlineContent = { Text("Battery optimisation") },
                    supportingContent = {
                        Text(
                            if (report?.ignoringBatteryOptimizations == true) "Exempted by you in system settings"
                            else "Managed by Android (recommended unless the connection drops in the background)",
                        )
                    },
                )
            }
        }
        report?.let { r ->
            item {
                SectionHeader("Storage on this phone")
                SettingsGroup {
                    ListItem(
                        headlineContent = { Text("Health database: ${Format.bytes(r.storage.databaseBytes)}") },
                        supportingContent = {
                            Text("${r.storage.heartRateSamples} heart-rate readings, ${r.storage.dailyStepRows} daily step totals, " +
                                "${r.storage.activitySamples} activity samples, ${r.storage.sleepSpans} sleep periods")
                        },
                    )
                    ListItem(headlineContent = { Text("Settings: ${Format.bytes(r.storage.settingsBytes)}") })
                    ListItem(
                        headlineContent = { Text("Encrypted keys: ${Format.bytes(r.storage.secretsBytes)}") },
                        supportingContent = { Text("AES-256-GCM, key held by the Android Keystore; excluded from backups") },
                    )
                }
            }
            item { SectionHeader("Permissions this build declares") }
            items(r.declared, key = { it.name }) { p ->
                val rule = PermissionPolicy.rules.firstOrNull { it.permission == p.name }
                val status = LocalStatusColors.current
                ListItem(
                    leadingContent = {
                        Icon(
                            if (p.granted) Icons.Outlined.CheckCircle else Icons.Outlined.RemoveCircleOutline,
                            contentDescription = if (p.granted) "Granted" else "Not granted",
                            tint = if (p.granted) status.ok else status.neutral,
                        )
                    },
                    headlineContent = { Text(p.name.substringAfterLast('.')) },
                    supportingContent = {
                        Text(
                            rule?.rationale ?: if (p.name.endsWith("DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")) {
                                "Internal to WearBridge (added by AndroidX): protects its own broadcasts from other apps."
                            } else {
                                "Declared by a library"
                            },
                        )
                    },
                )
            }
        }
        item {
            SectionHeader("Deliberately not requested")
            SettingsGroup {
                PermissionPolicy.notRequested.forEach { (name, why) ->
                    ListItem(headlineContent = { Text(name.substringAfterLast('.')) }, supportingContent = { Text(why) })
                }
            }
        }
        item {
            SectionHeader("Network control")
            Text(
                "An app cannot remove its own permissions at runtime, so WearBridge simply never declares INTERNET. " +
                    "You can verify this in Android's app info, or with a firewall app that uses a local VPN.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                modifier = Modifier.padding(horizontal = 16.dp),
                onClick = {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                },
            ) { Text("Open Android app info") }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Spacer(Modifier.height(8.dp))
        }
    }
}
