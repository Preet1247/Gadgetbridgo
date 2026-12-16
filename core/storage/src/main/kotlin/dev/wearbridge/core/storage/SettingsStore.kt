package dev.wearbridge.core.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Ordinary (non-secret) user preferences. Privacy-sensitive features default to OFF. */
data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val forwardNotifications: Boolean = false,
    /** When false, only apps explicitly enabled by the user are forwarded. */
    val forwardAllAppsByDefault: Boolean = false,
    val callAlerts: Boolean = false,
    /** Send the playing track, artist and playback state to the wearable (music control). */
    val shareMediaInfo: Boolean = false,
    val autoReconnect: Boolean = true,
    val reconnectOnBoot: Boolean = false,
    val protocolDebug: Boolean = false,
    /** 0 = keep forever. */
    val retentionDays: Int = 0,
    /**
     * Leave activity files WearBridge cannot import on the wearable instead of letting it delete
     * them. Off by default, as in Gadgetbridge.
     */
    val keepUnimportedActivityFiles: Boolean = false,
    /** Sync activity and sleep automatically while a device is connected. Off by default (ADR-018). */
    val autoSyncActivity: Boolean = false,
    val onboardingDone: Boolean = false,
)

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class SettingsStore(context: Context) {
    private val store = context.applicationContext.settingsDataStore

    private object Keys {
        val theme = stringPreferencesKey("theme_mode")
        val dynamicColor = booleanPreferencesKey("dynamic_color")
        val forward = booleanPreferencesKey("forward_notifications")
        val forwardAll = booleanPreferencesKey("forward_all_apps_default")
        val calls = booleanPreferencesKey("call_alerts")
        val media = booleanPreferencesKey("share_media_info")
        val autoReconnect = booleanPreferencesKey("auto_reconnect")
        val boot = booleanPreferencesKey("reconnect_on_boot")
        val debug = booleanPreferencesKey("protocol_debug")
        val retention = intPreferencesKey("retention_days")
        val keepUnimported = booleanPreferencesKey("keep_unimported_activity_files")
        val autoSync = booleanPreferencesKey("auto_sync_activity")
        val onboarding = booleanPreferencesKey("onboarding_done")
    }

    val settings: Flow<AppSettings> = store.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { p ->
            val d = AppSettings()
            AppSettings(
                themeMode = p[Keys.theme]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: d.themeMode,
                dynamicColor = p[Keys.dynamicColor] ?: d.dynamicColor,
                forwardNotifications = p[Keys.forward] ?: d.forwardNotifications,
                forwardAllAppsByDefault = p[Keys.forwardAll] ?: d.forwardAllAppsByDefault,
                callAlerts = p[Keys.calls] ?: d.callAlerts,
                shareMediaInfo = p[Keys.media] ?: d.shareMediaInfo,
                autoReconnect = p[Keys.autoReconnect] ?: d.autoReconnect,
                reconnectOnBoot = p[Keys.boot] ?: d.reconnectOnBoot,
                protocolDebug = p[Keys.debug] ?: d.protocolDebug,
                retentionDays = p[Keys.retention] ?: d.retentionDays,
                keepUnimportedActivityFiles = p[Keys.keepUnimported] ?: d.keepUnimportedActivityFiles,
                autoSyncActivity = p[Keys.autoSync] ?: d.autoSyncActivity,
                onboardingDone = p[Keys.onboarding] ?: d.onboardingDone,
            )
        }

    suspend fun current(): AppSettings = settings.first()

    suspend fun setThemeMode(mode: ThemeMode) = store.edit { it[Keys.theme] = mode.name }
    suspend fun setDynamicColor(enabled: Boolean) = store.edit { it[Keys.dynamicColor] = enabled }
    suspend fun setForwardNotifications(enabled: Boolean) = store.edit { it[Keys.forward] = enabled }
    suspend fun setForwardAllAppsByDefault(enabled: Boolean) = store.edit { it[Keys.forwardAll] = enabled }
    suspend fun setCallAlerts(enabled: Boolean) = store.edit { it[Keys.calls] = enabled }
    suspend fun setShareMediaInfo(enabled: Boolean) = store.edit { it[Keys.media] = enabled }
    suspend fun setAutoReconnect(enabled: Boolean) = store.edit { it[Keys.autoReconnect] = enabled }
    suspend fun setReconnectOnBoot(enabled: Boolean) = store.edit { it[Keys.boot] = enabled }
    suspend fun setProtocolDebug(enabled: Boolean) = store.edit { it[Keys.debug] = enabled }
    suspend fun setRetentionDays(days: Int) = store.edit { it[Keys.retention] = days.coerceAtLeast(0) }
    suspend fun setKeepUnimportedActivityFiles(enabled: Boolean) = store.edit { it[Keys.keepUnimported] = enabled }
    suspend fun setAutoSyncActivity(enabled: Boolean) = store.edit { it[Keys.autoSync] = enabled }
    suspend fun setOnboardingDone(done: Boolean) = store.edit { it[Keys.onboarding] = done }

    suspend fun clear() = store.edit { it.clear() }
}
