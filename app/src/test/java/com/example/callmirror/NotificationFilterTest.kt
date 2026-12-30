package com.example.callmirror

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationFilterTest {

    @Test
    fun shouldMirror_respectsBlocklistAndAllowlist() {
        assertTrue(NotificationFilter.shouldMirror("com.whatsapp"))
        assertFalse(NotificationFilter.shouldMirror("com.whatsapp", blocklist = setOf("com.whatsapp")))
        assertTrue(NotificationFilter.shouldMirror("com.whatsapp", allowlist = setOf("com.whatsapp")))
        assertFalse(NotificationFilter.shouldMirror("com.other", allowlist = setOf("com.whatsapp")))
    }

    @Test
    fun isInQuietHours_handlesOvernightWindow() {
        assertTrue(NotificationFilter.isInQuietHours(currentHour = 23, startHour = 22, endHour = 7))
        assertTrue(NotificationFilter.isInQuietHours(currentHour = 3, startHour = 22, endHour = 7))
        assertFalse(NotificationFilter.isInQuietHours(currentHour = 12, startHour = 22, endHour = 7))
    }
}
