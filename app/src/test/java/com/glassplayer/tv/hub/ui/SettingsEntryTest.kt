package com.glassplayer.tv.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun systemAssignedFocus_cannotReplaceThePhoneSetupLanding() {
        val landing = SettingsLanding(SettingsCategory.SETUP_QR)
        // Before any key press the first sidebar entry may be focused by the system: Phone setup stays.
        assertFalse(landing.accepts(SettingsCategory.PICTURE_SOUND))
        assertTrue(landing.accepts(SettingsCategory.SETUP_QR))
        assertFalse(landing.accepts(SettingsCategory.PICTURE_SOUND))
        landing.onUserKey()
        assertTrue(landing.accepts(SettingsCategory.PICTURE_SOUND))
        // A plain Settings open holds nothing.
        assertTrue(SettingsLanding(SettingsCategory.PICTURE_SOUND).accepts(SettingsCategory.HELP))
    }

    @Test
    fun aHeldKeyRepeating_doesNotReleaseTheLanding() {
        val landing = SettingsLanding(SettingsCategory.SETUP_QR)
        for (repeat in 1..3) landing.onUserKey(repeat)
        assertFalse(landing.accepts(SettingsCategory.PICTURE_SOUND))
        landing.onUserKey(0)
        assertTrue(landing.accepts(SettingsCategory.PICTURE_SOUND))
        val screen = listOf("src/main/java", "app/src/main/java")
            .map { java.io.File("$it/com/glassplayer/tv/hub/ui/HubSettingsScreen.kt") }.first { it.exists() }.readText()
        assertTrue(screen.contains("landing.onUserKey(it.nativeKeyEvent.repeatCount)"))
    }

    @Test
    fun settingsScreen_asksTheLandingGuardBeforeSelectingOnFocus() {
        val screen = listOf("src/main/java", "app/src/main/java")
            .map { java.io.File("$it/com/glassplayer/tv/hub/ui/HubSettingsScreen.kt") }.first { it.exists() }.readText()
        assertTrue(screen.contains("if (landing.accepts(category)) selectedCategory = category"))
        assertTrue(screen.contains("landing.onUserKey()"))
        assertFalse(screen.contains("onFocused = { selectedCategory = category }"))
    }

    @Test
    fun handingFocusBack_rechecksTheGuardAfterTheFrameWait() {
        val screen = listOf("src/main/java", "app/src/main/java")
            .map { java.io.File("$it/com/glassplayer/tv/hub/ui/HubSettingsScreen.kt") }.first { it.exists() }.readText()
        val handBack = screen.substringAfter("hand the ring back").substringBefore("requestWhenAttached(sidebarRequesters")
        assertTrue(handBack.substringAfter("withFrameNanos").contains("!landing.accepts(category)"))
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
