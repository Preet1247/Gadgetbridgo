package dev.wearbridge.app.ui.home

import android.Manifest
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.automirrored.outlined.DirectionsWalk
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.Watch
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.wearbridge.app.AppContainer
import dev.wearbridge.app.devices.DemoWatch
import dev.wearbridge.app.devices.DeviceSnapshot
import dev.wearbridge.app.ui.Format
import dev.wearbridge.app.ui.Screen
import dev.wearbridge.app.ui.appViewModel
import dev.wearbridge.core.model.Capability
import dev.wearbridge.core.model.ConnectionState
import dev.wearbridge.core.model.FindDeviceFeature
import dev.wearbridge.core.model.SleepStage
import dev.wearbridge.core.storage.HeartRateEntity
import dev.wearbridge.core.ui.BatteryLabel
import dev.wearbridge.core.ui.ConnectionStatus
import dev.wearbridge.core.ui.MetricTile
import dev.wearbridge.core.ui.SupportBadge
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.LocalDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow

data class HomeUi(
    val devices: List<DeviceSnapshot> = emptyList(),
    val stepsToday: Int? = null,
    val latestHeartRate: HeartRateEntity? = null,
    val lastNightSleepSec: Long? = null,
)

class HomeViewModel(private val c: AppContainer) : ViewModel() {
    /** Today's local epoch day, re-emitted just after each midnight so "today" never goes stale. */
    private val today: Flow<Long> = flow {
        while (true) {
            val now = LocalDateTime.now()
            emit(now.toLocalDate().toEpochDay())
            delay(Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay()).toMillis() + 1_000)
        }
    }.distinctUntilChanged()

    val ui: StateFlow<HomeUi> = combine(
        c.deviceManager.devices,
        today.flatMapLatest { day ->
            c.database.health().observeDailyStepTotals(day, DemoWatch.ADDRESS).map { list -> list.firstOrNull { it.epochDay == day }?.steps }
        },
        c.database.health().observeLatestHeartRate(DemoWatch.ADDRESS),
        today.flatMapLatest {
            c.database.health().observeSleepSince(System.currentTimeMillis() / 1000 - 36 * 3600, DemoWatch.ADDRESS).map { spans ->
                spans.filter { it.stage != SleepStage.AWAKE.name }.sumOf { it.endEpochSec - it.startEpochSec }.takeIf { it > 0 }
            }
        },
    ) { devices, steps, hr, sleep -> HomeUi(devices, steps, hr, sleep) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUi())

    fun findDevice(address: String) = viewModelScope.launch {
        c.deviceManager.device(address)?.feature(FindDeviceFeature::class)?.let { f ->
            runCatching { f.findDevice(true) }
        }
    }

    fun sync(address: String) = viewModelScope.launch { runCatching { c.deviceManager.syncNow(address) } }

    fun reconnect(address: String) = c.deviceManager.connect(address)
}

@Composable
fun HomeScreen(padding: PaddingValues, onOpen: (Screen) -> Unit) {
    val vm = appViewModel { HomeViewModel(it) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val primary = ui.devices.firstOrNull { it.isReady } ?: ui.devices.firstOrNull()

    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp,
            top = padding.calculateTopPadding() + 8.dp,
            bottom = padding.calculateBottomPadding() + 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { NotificationPermissionCard() }
        if (primary == null) {
            item { WelcomeCard(onAdd = { onOpen(Screen.AddDevice) }) }
        } else {
            item {
                DeviceCard(
                    d = primary,
                    onOpen = { onOpen(Screen.DeviceDetail(primary.address)) },
                    onFind = { vm.findDevice(primary.address) },
                    onSync = { vm.sync(primary.address) },
                    onReconnect = { vm.reconnect(primary.address) },
                )
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricTile(
                    icon = Icons.AutoMirrored.Outlined.DirectionsWalk,
                    label = "Steps today",
                    value = ui.stepsToday?.let(Format::steps) ?: "–",
                    modifier = Modifier.weight(1f),
                    supporting = if (ui.stepsToday == null) "Reported live by the wearable" else null,
                )
                MetricTile(
                    icon = Icons.Outlined.FavoriteBorder,
                    label = "Heart rate",
                    value = ui.latestHeartRate?.let { "${it.bpm} bpm" } ?: "–",
                    modifier = Modifier.weight(1f),
                    supporting = ui.latestHeartRate?.let { Format.relative(it.timestampEpochSec * 1000) } ?: "No readings yet",
                )
            }
        }
        item {
            MetricTile(
                icon = Icons.Outlined.Bedtime,
                label = "Sleep last night",
                value = ui.lastNightSleepSec?.let(Format::duration) ?: "–",
                modifier = Modifier.fillMaxWidth(),
                supporting = if (ui.lastNightSleepSec == null) {
                    "Sleep history sync is not implemented for any device yet (see Known limitations)."
                } else null,
            )
        }
    }
}

@Composable
private fun DeviceCard(
    d: DeviceSnapshot,
    onOpen: () -> Unit,
    onFind: () -> Unit,
    onSync: () -> Unit,
    onReconnect: () -> Unit,
) {
    Card(onClick = onOpen, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Watch, contentDescription = null, modifier = Modifier.size(40.dp))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(d.alias, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(d.model?.displayName ?: "Unknown model", style = MaterialTheme.typography.bodyMedium)
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                ConnectionStatus(d.state, Modifier.weight(1f))
                BatteryLabel(d.batteryPercent, d.battery?.state)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "Last connected ${Format.relative(d.lastConnectedAtEpochMs).lowercase()} · last sync ${Format.relative(d.lastSyncAtEpochMs).lowercase()}",
                style = MaterialTheme.typography.bodySmall,
            )
            val state = d.state
            if (state is ConnectionState.Failed) {
                Spacer(Modifier.height(8.dp))
                Text(state.error.hint, style = MaterialTheme.typography.bodySmall)
            }
            if (d.model != null && d.isSimulated) {
                Spacer(Modifier.height(8.dp))
                SupportBadge(d.model.supportLevel)
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (d.isReady) {
                    if (Capability.FIND_DEVICE in d.capabilities) {
                        FilledTonalButton(onClick = onFind) {
                            Icon(Icons.Outlined.TravelExplore, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Find")
                        }
                    }
                    if (Capability.TIME_SYNC in d.capabilities) {
                        FilledTonalButton(onClick = onSync) {
                            Icon(Icons.Outlined.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Sync time")
                        }
                    }
                } else if (!d.state.isActive) {
                    FilledTonalButton(onClick = onReconnect) { Text("Connect") }
                }
            }
        }
    }
}

@Composable
private fun WelcomeCard(onAdd: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(20.dp)) {
            Text("Welcome to WearBridge", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text(
                "Connect your wearable without a cloud account. Everything stays on this phone: " +
                    "WearBridge has no internet access at all.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = onAdd) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Add a wearable")
            }
        }
    }
}

/** Android 13+: asks for the notification permission used by the status and find-phone notifications. */
@Composable
private fun NotificationPermissionCard() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    var granted by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    if (granted) return
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.NotificationsActive, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Allow status notifications", style = MaterialTheme.typography.titleSmall)
                Text("Needed to show the connection status and find-my-phone alerts.", style = MaterialTheme.typography.bodySmall)
            }
            OutlinedButton(onClick = { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Allow") }
        }
    }
}
