package dev.wearbridge.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Battery0Bar
import androidx.compose.material.icons.outlined.Battery2Bar
import androidx.compose.material.icons.outlined.Battery4Bar
import androidx.compose.material.icons.outlined.Battery6Bar
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.BatteryFull
import androidx.compose.material.icons.automirrored.outlined.BatteryUnknown
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.wearbridge.core.model.ChargingState
import dev.wearbridge.core.model.ConnectionState
import dev.wearbridge.core.model.SupportLevel

/** Human-readable connection state, used consistently across screens. */
fun ConnectionState.label(): String = when (this) {
    ConnectionState.Disconnected -> "Disconnected"
    ConnectionState.Connecting -> "Connecting…"
    ConnectionState.DiscoveringServices -> "Discovering services…"
    ConnectionState.Authenticating -> "Authenticating…"
    ConnectionState.Initializing -> "Setting up…"
    ConnectionState.Ready -> "Connected"
    is ConnectionState.WaitingToReconnect -> "Reconnecting in ${(delayMs + 999) / 1000}s"
    is ConnectionState.Failed -> error.title
}

@Composable
fun ConnectionState.color(): Color {
    val s = LocalStatusColors.current
    return when (this) {
        ConnectionState.Ready -> s.ok
        is ConnectionState.Failed -> s.error
        ConnectionState.Disconnected -> s.neutral
        else -> s.warning
    }
}

@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(10.dp).background(color, CircleShape))
}

@Composable
fun ConnectionStatus(state: ConnectionState, modifier: Modifier = Modifier) {
    val label = state.label()
    Row(
        modifier.semantics(mergeDescendants = true) { contentDescription = "Connection: $label" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(state.color())
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

fun batteryIcon(percent: Int?, charging: ChargingState?): ImageVector = when {
    percent == null -> Icons.AutoMirrored.Outlined.BatteryUnknown
    charging == ChargingState.CHARGING -> Icons.Outlined.BatteryChargingFull
    percent >= 90 -> Icons.Outlined.BatteryFull
    percent >= 60 -> Icons.Outlined.Battery6Bar
    percent >= 35 -> Icons.Outlined.Battery4Bar
    percent >= 15 -> Icons.Outlined.Battery2Bar
    else -> Icons.Outlined.Battery0Bar
}

@Composable
fun BatteryLabel(percent: Int?, charging: ChargingState?, modifier: Modifier = Modifier) {
    val text = when {
        percent == null -> "Battery unknown"
        charging == ChargingState.CHARGING -> "$percent% · charging"
        else -> "$percent%"
    }
    Row(modifier.semantics(mergeDescendants = true) { contentDescription = "Battery $text" }, verticalAlignment = Alignment.CenterVertically) {
        Icon(batteryIcon(percent, charging), contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

/** Small statistic tile for dashboards. */
@Composable
fun MetricTile(
    icon: ImageVector,
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
) {
    Card(
        modifier = modifier.semantics(mergeDescendants = true) {},
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(12.dp))
            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (supporting != null) {
                Spacer(Modifier.height(4.dp))
                Text(supporting, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

fun SupportLevel.label(): String = when (this) {
    SupportLevel.HARDWARE_VERIFIED -> "Verified on hardware"
    SupportLevel.SIMULATOR_TESTED -> "Simulator-tested"
    SupportLevel.INFERRED -> "Experimental"
    SupportLevel.DETECTION_ONLY -> "Detected only"
    SupportLevel.SIMULATED -> "Demo device"
}

fun SupportLevel.explanation(): String = when (this) {
    SupportLevel.HARDWARE_VERIFIED -> "Tested with a real device."
    SupportLevel.SIMULATOR_TESTED -> "Protocol implemented from the Gadgetbridge reference and tested against a simulator; not yet verified on real hardware."
    SupportLevel.INFERRED -> "Assumed to use the same protocol as the previous generation. Not in the reference source; may not work."
    SupportLevel.DETECTION_ONLY -> "Recognised, but its protocol is not implemented yet."
    SupportLevel.SIMULATED -> "A simulated watch running inside the app, for trying WearBridge without hardware."
}

@Composable
fun SupportBadge(level: SupportLevel, modifier: Modifier = Modifier) {
    val s = LocalStatusColors.current
    val color = when (level) {
        SupportLevel.HARDWARE_VERIFIED -> s.ok
        SupportLevel.SIMULATOR_TESTED, SupportLevel.SIMULATED -> MaterialTheme.colorScheme.tertiary
        SupportLevel.INFERRED -> s.warning
        SupportLevel.DETECTION_ONLY -> s.neutral
    }
    AssistChip(
        onClick = {},
        label = { Text(level.label()) },
        leadingIcon = { StatusDot(color) },
        modifier = modifier,
        colors = AssistChipDefaults.assistChipColors(),
    )
}

/** A rounded, tonal container for grouping settings rows. */
@Composable
fun SettingsGroup(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column { content() }
    }
}

/**
 * A list row with a switch. The whole row toggles, so the touch target is the full row, and it is
 * one accessibility node: screen readers say "<headline>, switch, on" instead of an unnamed
 * "switch, on".
 */
@Composable
fun SwitchListItem(
    headline: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
    leadingContent: (@Composable () -> Unit)? = null,
) {
    ListItem(
        headlineContent = { Text(headline) },
        supportingContent = supporting?.let { text -> { Text(text) } },
        leadingContent = leadingContent,
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
        modifier = modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
    )
}

/** A text label and a switch in one row that toggles as a whole (see [SwitchListItem]). */
@Composable
fun SwitchRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    Row(
        modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        label()
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
