package dev.wearbridge.core.model

import java.time.DayOfWeek
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModelTest {
    @Test
    fun `alarm repeat mask maps monday to bit 0`() {
        val mask = Alarm.daysMask(listOf(DayOfWeek.MONDAY, DayOfWeek.SUNDAY))
        assertEquals(0b1000001, mask)
        val a = Alarm(id = null, hour = 7, minute = 30, enabled = true, repeatDays = mask)
        assertTrue(a.repeatsOn(DayOfWeek.MONDAY))
        assertTrue(a.repeatsOn(DayOfWeek.SUNDAY))
        assertFalse(a.repeatsOn(DayOfWeek.WEDNESDAY))
        assertFailsWith<IllegalArgumentException> { Alarm(null, 24, 0, true) }
    }

    @Test
    fun `permission policy is minimal per api level`() {
        // Android 12+: nearby-devices permissions only, no location.
        assertEquals(
            listOf(PermissionPolicy.BLUETOOTH_SCAN, PermissionPolicy.BLUETOOTH_CONNECT),
            PermissionPolicy.runtimePermissionsFor(AppFeature.BLUETOOTH, 31),
        )
        // Android 11 and older: location is unavoidable for BLE scanning.
        assertEquals(
            listOf(PermissionPolicy.ACCESS_FINE_LOCATION),
            PermissionPolicy.runtimePermissionsFor(AppFeature.BLUETOOTH, 30),
        )
        assertEquals(emptyList(), PermissionPolicy.runtimePermissionsFor(AppFeature.STATUS_NOTIFICATION, 32))
        assertEquals(listOf(PermissionPolicy.POST_NOTIFICATIONS), PermissionPolicy.runtimePermissionsFor(AppFeature.STATUS_NOTIFICATION, 33))
        // Notification access is special access, never a runtime prompt.
        assertEquals(emptyList(), PermissionPolicy.runtimePermissionsFor(AppFeature.NOTIFICATION_FORWARDING, 35))
        // INTERNET is deliberately absent from the policy.
        assertTrue(PermissionPolicy.rules.none { it.permission.endsWith("INTERNET") })
        // Call alerts need no phone/contacts permission: only notification access.
        assertEquals(emptyList(), PermissionPolicy.runtimePermissionsFor(AppFeature.CALL_ALERTS, 35))
        assertTrue(PermissionPolicy.rules.none { it.permission.contains("PHONE") || it.permission.contains("CONTACTS") })
        assertTrue(PermissionPolicy.notRequested.any { it.first.endsWith("INTERNET") })
    }

    @Test
    fun `battery level is validated`() {
        assertFailsWith<IllegalArgumentException> { BatteryInfo(101) }
        assertEquals(55, BatteryInfo(55).levelPercent)
    }
}
