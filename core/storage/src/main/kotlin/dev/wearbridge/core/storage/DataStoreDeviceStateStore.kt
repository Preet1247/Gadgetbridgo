package dev.wearbridge.core.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.wearbridge.core.model.DeviceStateStore
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import java.io.IOException

private val Context.deviceStateDataStore: DataStore<Preferences> by preferencesDataStore(name = "device_state")

/**
 * [DeviceStateStore] in a DataStore file of its own (`device_state`), apart from the user's settings.
 * Keys are `<address>/<key>`. Holds bookkeeping such as sync cursors: no secrets, no health values.
 * Not exported; the app has backups turned off.
 */
class DataStoreDeviceStateStore(context: Context) : DeviceStateStore {
    private val store = context.applicationContext.deviceStateDataStore

    override suspend fun getLong(address: String, key: String): Long? =
        store.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }.first()[longKey(address, key)]

    override suspend fun putLong(address: String, key: String, value: Long) {
        store.edit { it[longKey(address, key)] = value }
    }

    /** Removes every value of [address] (the device is forgotten). */
    suspend fun clear(address: String) {
        store.edit { prefs ->
            prefs.asMap().keys.filter { it.name.startsWith(prefix(address)) }.forEach { prefs -= it }
        }
    }

    /** Removes every value of every device ("Delete all data"). */
    suspend fun clearAll() {
        store.edit { it.clear() }
    }

    private fun prefix(address: String) = "$address/"

    private fun longKey(address: String, key: String) = longPreferencesKey(prefix(address) + key)
}
