package com.glassplayer.tv.hub.ui

import androidx.compose.ui.graphics.Color
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyTestStatusTest {
    private fun main(rel: String): String =
        listOf(File("src/main/java/com/glassplayer/tv/hub/$rel"), File("app/src/main/java/com/glassplayer/tv/hub/$rel"))
            .first { it.isFile }.readText()

    @Test
    fun colourFollowsTheFlagNotTheWords() {
        assertEquals(Color.Green, KeyTestStatus("تم التحقق", verified = true).color(Color.Green, Color.Gray))
        assertEquals(Color.Gray, KeyTestStatus("not verified").color(Color.Green, Color.Gray))
    }

    @Test
    fun settingsColourTheStatusByFlag() {
        val settings = main("ui/HubSettingsScreen.kt")
        assertTrue(settings.contains("openAiKeyTestStatus.color("))
        assertFalse(settings.contains("contains(\"verified"))
    }
}
