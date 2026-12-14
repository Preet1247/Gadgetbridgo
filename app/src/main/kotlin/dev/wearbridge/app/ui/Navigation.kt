package dev.wearbridge.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Watch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.ViewModel

sealed interface Screen {
    data object Home : Screen
    data object Devices : Screen
    data object Health : Screen
    data object Notifications : Screen
    data object Settings : Screen
    data object AddDevice : Screen
    data class DeviceDetail(val address: String) : Screen
    data object Privacy : Screen
    data object ProtocolLog : Screen
    data object About : Screen
}

enum class Tab(val screen: Screen, val label: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    HOME(Screen.Home, "Home", Icons.Outlined.Home, Icons.Filled.Home),
    DEVICES(Screen.Devices, "Devices", Icons.Outlined.Watch, Icons.Filled.Watch),
    HEALTH(Screen.Health, "Health", Icons.Outlined.FavoriteBorder, Icons.Filled.Favorite),
    NOTIFICATIONS(Screen.Notifications, "Notifications", Icons.Outlined.Notifications, Icons.Filled.Notifications),
    SETTINGS(Screen.Settings, "Settings", Icons.Outlined.Settings, Icons.Filled.Settings),
}

/**
 * Minimal back stack, held in a ViewModel so it survives configuration changes. Each tab is a root;
 * detail screens are pushed on top of the current tab.
 */
class NavViewModel : ViewModel() {
    var stack by mutableStateOf(listOf<Screen>(Screen.Home))
        private set

    val current: Screen get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1 || stack.first() != Screen.Home

    val currentTab: Tab get() = Tab.entries.firstOrNull { it.screen == stack.first() } ?: Tab.HOME

    fun open(screen: Screen) {
        if (current != screen) stack = stack + screen
    }

    fun selectTab(tab: Tab) {
        stack = listOf(tab.screen)
    }

    /** Returns false when there is nothing left to go back to (let the system finish the activity). */
    fun back(): Boolean = when {
        stack.size > 1 -> { stack = stack.dropLast(1); true }
        stack.first() != Screen.Home -> { stack = listOf(Screen.Home); true }
        else -> false
    }

    /** Replace the top screen (e.g. after pairing, go to the new device instead of back to the scan). */
    fun replaceTop(screen: Screen) {
        stack = stack.dropLast(1) + screen
    }
}
