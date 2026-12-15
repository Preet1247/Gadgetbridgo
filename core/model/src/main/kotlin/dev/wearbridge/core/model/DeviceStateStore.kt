package dev.wearbridge.core.model

import java.util.concurrent.ConcurrentHashMap

/**
 * Small numbers a driver keeps per device between connections and app restarts, such as how far
 * the activity history has been fetched. Not for secrets (they belong in the secret store) and not
 * for health data. The app deletes a device's values when the device is forgotten.
 */
interface DeviceStateStore {
    suspend fun getLong(address: String, key: String): Long?

    suspend fun putLong(address: String, key: String, value: Long)
}

/** Keeps values for the life of the process; the default for tests and for drivers that need none. */
class InMemoryDeviceStateStore : DeviceStateStore {
    private val values = ConcurrentHashMap<String, Long>()

    override suspend fun getLong(address: String, key: String): Long? = values["$address/$key"]

    override suspend fun putLong(address: String, key: String, value: Long) {
        values["$address/$key"] = value
    }
}
