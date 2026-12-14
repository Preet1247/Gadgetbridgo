package dev.wearbridge.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.wearbridge.app.AppContainer
import dev.wearbridge.app.ui.devices.AddDeviceScreen
import dev.wearbridge.app.ui.devices.DeviceDetailScreen
import dev.wearbridge.app.ui.devices.DevicesScreen
import dev.wearbridge.app.ui.health.HealthScreen
import dev.wearbridge.app.ui.home.HomeScreen
import dev.wearbridge.app.ui.notifications.NotificationsScreen
import dev.wearbridge.app.ui.settings.AboutScreen
import dev.wearbridge.app.ui.settings.PrivacyScreen
import dev.wearbridge.app.ui.settings.ProtocolLogScreen
import dev.wearbridge.app.ui.settings.SettingsScreen

@Composable
fun AppRoot(container: AppContainer) {
    val nav: NavViewModel = viewModel()
    val snackbar = remember { SnackbarHostState() }
    val devices by container.deviceManager.devices.collectAsStateWithLifecycle()
    val ringing by container.findPhone.ringing.collectAsStateWithLifecycle()
    val current = nav.current
    val isRoot = nav.stack.size == 1

    BackHandler(enabled = nav.canGoBack) { nav.back() }

    val title = when (current) {
        Screen.Home -> "WearBridge"
        Screen.Devices -> "Devices"
        Screen.Health -> "Health"
        Screen.Notifications -> "Notifications"
        Screen.Settings -> "Settings"
        Screen.AddDevice -> "Add a wearable"
        is Screen.DeviceDetail -> devices.firstOrNull { it.address == current.address }?.alias ?: "Device"
        Screen.Privacy -> "Privacy dashboard"
        Screen.ProtocolLog -> "Protocol console"
        Screen.About -> "About"
    }

    CompositionLocalProvider(LocalSnackbar provides snackbar) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(title) },
                    navigationIcon = {
                        if (!isRoot) {
                            IconButton(onClick = { nav.back() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                            }
                        }
                    },
                )
            },
            bottomBar = {
                if (isRoot) {
                    NavigationBar {
                        Tab.entries.forEach { tab ->
                            val selected = nav.currentTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { nav.selectTab(tab) },
                                icon = { Icon(if (selected) tab.selectedIcon else tab.icon, contentDescription = null) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            AnimatedContent(
                targetState = current,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                label = "screen",
                modifier = Modifier.fillMaxSize(),
            ) { screen ->
                when (screen) {
                    Screen.Home -> HomeScreen(padding, onOpen = nav::open)
                    Screen.Devices -> DevicesScreen(padding, onOpen = nav::open)
                    Screen.Health -> HealthScreen(padding)
                    Screen.Notifications -> NotificationsScreen(padding)
                    Screen.Settings -> SettingsScreen(padding, onOpen = nav::open)
                    Screen.AddDevice -> AddDeviceScreen(padding, onPaired = { nav.replaceTop(Screen.DeviceDetail(it)) })
                    is Screen.DeviceDetail -> DeviceDetailScreen(padding, screen.address, onForgotten = { nav.back() })
                    Screen.Privacy -> PrivacyScreen(padding)
                    Screen.ProtocolLog -> ProtocolLogScreen(padding)
                    Screen.About -> AboutScreen(padding)
                }
            }
        }

        if (ringing) {
            AlertDialog(
                onDismissRequest = {},
                icon = { Icon(Icons.Filled.PhoneInTalk, contentDescription = null) },
                title = { Text("Your wearable is looking for this phone") },
                text = { Text("The alarm stops automatically after a minute.") },
                confirmButton = { TextButton(onClick = { container.findPhone.stopByUser() }) { Text("Found it") } },
            )
        }
    }
}
