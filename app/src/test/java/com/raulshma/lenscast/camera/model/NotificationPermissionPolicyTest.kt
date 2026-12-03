package com.raulshma.lenscast.camera.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the POST_NOTIFICATIONS facts the setup checklist rides:
 * the real permission name and the API-33 boundary that decides whether
 * the checklist carries a notifications item at all.
 */
class NotificationPermissionPolicyTest {

    @Test
    fun `pins the real permission name and api gate`() {
        assertEquals("android.permission.POST_NOTIFICATIONS", NotificationPermissionPolicy.PERMISSION)
        assertEquals(33, NotificationPermissionPolicy.REQUIRED_API_LEVEL)
    }

    @Test
    fun `api 33 is the exact required boundary`() {
        assertFalse(NotificationPermissionPolicy.isRequired(23))
        assertFalse(NotificationPermissionPolicy.isRequired(32))
        assertTrue(NotificationPermissionPolicy.isRequired(33))
        assertTrue(NotificationPermissionPolicy.isRequired(36))
    }
}
