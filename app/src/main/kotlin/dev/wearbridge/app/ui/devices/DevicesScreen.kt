package dev.wearbridge.app.ui.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Watch
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.wearbridge.app.devices.DeviceSnapshot
import dev.wearbridge.app.ui.Format
import dev.wearbridge.app.ui.Screen
import dev.wearbridge.app.ui.appContainer
import dev.wearbridge.core.ui.BatteryLabel
import dev.wearbridge.core.ui.ConnectionStatus
import dev.wearbridge.core.ui.EmptyState

@Composable
fun DevicesScreen(padding: PaddingValues, onOpen: (Screen) -> Unit) {
    val container = LocalContext.current.appContainer()
    val devices by container.deviceManager.devices.collectAsStateWithLifecycle()

    Box(Modifier.fillMaxSize()) {
        if (devices.isEmpty()) {
            EmptyState(
                icon = Icons.Outlined.Watch,
                title = "No wearables yet",
                message = "Add your wearable, or try the demo watch to explore WearBridge without hardware.",
                modifier = Modifier.padding(padding),
                actionLabel = "Add a wearable",
                onAction = { onOpen(Screen.AddDevice) },
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(
                    start = 16.dp, end = 16.dp,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = padding.calculateBottomPadding() + 88.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(devices, key = { it.address }) { d ->
                    DeviceRow(d, onClick = { onOpen(Screen.DeviceDetail(d.address)) })
                }
            }
        }
        ExtendedFloatingActionButton(
            onClick = { onOpen(Screen.AddDevice) },
            icon = { Icon(Icons.Filled.Add, contentDescription = null) },
            text = { Text("Add") },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = padding.calculateBottomPadding() + 16.dp),
        )
    }
}

@Composable
private fun DeviceRow(d: DeviceSnapshot, onClick: () -> Unit) {
    Card(onClick = onClick, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Watch, contentDescription = null, modifier = Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(d.alias, style = MaterialTheme.typography.titleMedium)
                Text(d.model?.displayName ?: "Unknown model", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.size(6.dp))
                ConnectionStatus(d.state)
                Text("Last connected: ${Format.relative(d.lastConnectedAtEpochMs)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            BatteryLabel(d.batteryPercent, d.battery?.state)
        }
    }
}
