package dev.wearbridge.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.wearbridge.app.ui.AppRoot
import dev.wearbridge.core.storage.AppSettings
import dev.wearbridge.core.storage.ThemeMode
import dev.wearbridge.core.ui.WearBridgeTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as WearBridgeApp).container
        // The user opened the app: saved devices with auto-connect on may now be connected.
        container.deviceManager.connectSaved()
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
            val dark = when (settings.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            WearBridgeTheme(darkTheme = dark, dynamicColor = settings.dynamicColor) {
                AppRoot(container)
            }
        }
    }
}
