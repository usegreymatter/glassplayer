package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.R
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real-Debrid card declutter: when Kids Mode hides device settings and there is no account,
 * the connect description and share note must not render as dead text.
 */
class KidsRdCardDeclutterTest {

    @Test
    fun connectedAdultShowsConnectedDescriptionAndShareNote() {
        assertEquals(R.string.settings_rd_connected_desc, rdCardDescriptionRes(hasRdAuth = true, hideDeviceSettings = false))
        assertTrue(showRdShareNote(hasRdAuth = true, hideDeviceSettings = false))
    }

    @Test
    fun connectedKidsShowsConnectedDescriptionAndShareNote() {
        assertEquals(R.string.settings_rd_connected_desc, rdCardDescriptionRes(hasRdAuth = true, hideDeviceSettings = true))
        assertTrue(showRdShareNote(hasRdAuth = true, hideDeviceSettings = true))
    }

    @Test
    fun disconnectedAdultShowsConnectDescriptionAndShareNote() {
        assertEquals(R.string.settings_rd_connect_desc, rdCardDescriptionRes(hasRdAuth = false, hideDeviceSettings = false))
        assertTrue(showRdShareNote(hasRdAuth = false, hideDeviceSettings = false))
    }

    @Test
    fun disconnectedKidsHidesConnectDescriptionAndShareNote() {
        assertNull(rdCardDescriptionRes(hasRdAuth = false, hideDeviceSettings = true))
        assertFalse(showRdShareNote(hasRdAuth = false, hideDeviceSettings = true))
    }

    private fun settingsSource(): String {
        val userDir = System.getProperty("user.dir") ?: "."
        val candidates = listOf(
            "src/main/java/com/glassplayer/tv/hub/ui/HubSettingsScreen.kt",
            "app/src/main/java/com/glassplayer/tv/hub/ui/HubSettingsScreen.kt",
        ).map { File(userDir, it) }
        val file = candidates.firstOrNull { it.isFile }
            ?: error("HubSettingsScreen.kt not found under $userDir")
        return file.readText()
    }

    @Test
    fun rdCardWiresDescriptionAndShareNoteToHelpers() {
        val src = settingsSource()
        assertTrue(src.contains("rdCardDescriptionRes(creds.hasRdAuth, hideDeviceSettings)"))
        assertTrue(src.contains("showRdShareNote(creds.hasRdAuth, hideDeviceSettings)"))
        assertTrue(src.contains("if (descriptionRes != null)"))
        assertTrue(src.contains("if (showRdShareNote(creds.hasRdAuth, hideDeviceSettings))"))
        assertTrue(src.contains("val hideDeviceSettings = kidsHides(KidsFeature.DEVICE_SETTINGS)"))
    }
}
