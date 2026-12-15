package dev.wearbridge.core.storage

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * One test method only: the DataStore behind the store is a process-wide singleton, so separate
 * methods would share its file.
 */
@RunWith(RobolectricTestRunner::class)
class DeviceStateStoreTest {
    @Test
    fun valuesArePerDeviceAndAreRemovedWithTheDevice() = runBlocking {
        val store = DataStoreDeviceStateStore(ApplicationProvider.getApplicationContext())
        val a = "AA:BB:CC:00:00:01"
        val b = "AA:BB:CC:00:00:02"
        store.clearAll()

        assertNull(store.getLong(a, "cursor"))
        store.putLong(a, "cursor", 1_750_000_000L)
        store.putLong(a, "other", -1L)
        store.putLong(b, "cursor", 42L)
        assertEquals(1_750_000_000L, store.getLong(a, "cursor"))
        assertEquals(-1L, store.getLong(a, "other"))
        assertEquals(42L, store.getLong(b, "cursor"))
        store.putLong(a, "cursor", 1_750_000_060L)
        assertEquals(1_750_000_060L, store.getLong(a, "cursor"))

        // Forgetting one device removes only its values. An address that is a prefix of another
        // ("…:0" of "…:01") must not take the other's values with it.
        store.putLong("AA:BB:CC:00:00:0", "cursor", 7L)
        store.clear("AA:BB:CC:00:00:0")
        assertNull(store.getLong("AA:BB:CC:00:00:0", "cursor"))
        assertEquals(1_750_000_060L, store.getLong(a, "cursor"))
        store.clear(a)
        assertNull(store.getLong(a, "cursor"))
        assertNull(store.getLong(a, "other"))
        assertEquals(42L, store.getLong(b, "cursor"))

        // A new instance reads what the first one wrote.
        assertEquals(42L, DataStoreDeviceStateStore(ApplicationProvider.getApplicationContext()).getLong(b, "cursor"))

        store.clearAll()
        assertNull(store.getLong(b, "cursor"))
    }
}
