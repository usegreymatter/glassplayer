package com.glassplayer.tv.hub.ui

import androidx.compose.ui.input.key.Key
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Any-screen guards: TV-safe insets, RTL-aware Settings focus, and Arabic for every setup-state string. */
class AnyScreenGuardTest {
    private fun main(rel: String): File =
        listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.exists() }

    @Test
    fun sharedSafeAreaCoversFivePercentOfATvCanvas() {
        // 720p@213dpi and 4K@640dpi are both about 960x540dp.
        assertTrue(HubSafeArea.Horizontal.value >= 960 * ScreenFitRules.SAFE_FRACTION)
        assertTrue(HubSafeArea.Vertical.value >= 540 * ScreenFitRules.SAFE_FRACTION)
    }

    @Test
    fun settingsFocusLinksMirrorInRtl() {
        val absolute = Regex("focusProperties\\s*\\{\\s*(left|right)\\s*=\\s*left")
        val offenders = main("java/com/glassplayer/tv/hub/ui").walkTopDown()
            .filter { it.isFile && it.name.startsWith("Settings") || it.name.startsWith("HubSettings") }
            .filter { absolute.containsMatchIn(it.readText()) }
            .map { it.name }
            .toList()
        assertEquals(emptyList<String>(), offenders)
        assertEquals(Key.DirectionRight, endwardKey(rtl = false))
        assertEquals(Key.DirectionLeft, endwardKey(rtl = true))
    }

    @Test
    fun everyModalClosesWithBack() {
        val modal = Regex("fun \\w*(?:Modal|Dialog)\\(")
        val back = Regex("BackHandler\\(")
        main("java/com/glassplayer/tv/hub").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach {
                val src = it.readText()
                assertTrue("${it.name}: a modal has no BackHandler", back.findAll(src).count() >= modal.findAll(src).count())
            }
    }

    @Test
    fun setupStateStringsExistInArabic() {
        val en = main("res/values/strings.xml").readText()
        val ar = main("res/values-ar/strings.xml").readText()
        val names = Regex("name=\"((?:detail_setup|detail_no_streams|setup_card|home_offline|home_empty|kids_home)\\w*)\"")
            .findAll(en).map { it.groupValues[1] }.toList()
        assertTrue(names.size >= 16)
        assertEquals(emptyList<String>(), names.filterNot { ar.contains("name=\"$it\"") })
    }
}
