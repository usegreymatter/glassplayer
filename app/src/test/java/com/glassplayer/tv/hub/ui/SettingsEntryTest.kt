package com.glassplayer.tv.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsEntryTest {
    @Test
    fun defaultLanding_isPictureAndSound() {
        assertEquals(SettingsCategory.PICTURE_SOUND, resolveInitialSettingsCategory(null))
    }

    @Test
    fun phoneSetupRequest_landsOnSetupQr() {
        assertEquals(SettingsCategory.SETUP_QR, resolveInitialSettingsCategory(SettingsCategory.SETUP_QR))
    }

    @Test
    fun pendingRequest_isConsumedOnce_thenDefaultAgain() {
        val pending = PendingSettingsCategory()
        assertNull(pending.consume())
        pending.request(SettingsCategory.SETUP_QR)
        assertEquals(SettingsCategory.SETUP_QR, pending.consume())
        // A later plain Settings open must not inherit the earlier request.
        assertNull(pending.consume())
        assertEquals(SettingsCategory.PICTURE_SOUND, resolveInitialSettingsCategory(pending.consume()))
    }
}
