package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KidsEmptyHomeTest {
    @Test fun kidsWithNoDecks_showSetupMessage() {
        assertTrue(kidsHomeNeedsSetupMessage(kidsViewer = true, hasDecks = false, isLoading = false))
    }

    @Test fun kidsWhileLoading_orWithDecks_showNoMessage() {
        assertFalse(kidsHomeNeedsSetupMessage(kidsViewer = true, hasDecks = false, isLoading = true))
        assertFalse(kidsHomeNeedsSetupMessage(kidsViewer = true, hasDecks = true, isLoading = false))
    }

    @Test fun adultViewer_neverGetsTheKidsMessage() {
        assertFalse(kidsHomeNeedsSetupMessage(kidsViewer = false, hasDecks = false, isLoading = false))
    }

    @Test fun kidsWithoutRows_hidesTheHero_evenBeforeLoadingEnds() {
        assertTrue(kidsHidesHero(kidsViewer = true, hasRows = false))
        assertFalse(kidsHidesHero(kidsViewer = true, hasRows = true))
        assertFalse(kidsHidesHero(kidsViewer = false, hasRows = false))
    }

    private fun res(rel: String): String =
        listOf(File("src/main/res/$rel"), File("app/src/main/res/$rel")).first { it.exists() }.readText()

    @Test fun message_existsInEnglishAndArabic() {
        for (dir in listOf("values", "values-ar")) {
            val xml = res("$dir/strings.xml")
            assertTrue("$dir title", xml.contains("name=\"kids_home_setup_title\""))
            assertTrue("$dir body", xml.contains("name=\"kids_home_setup_body\""))
        }
        assertTrue(res("values/strings.xml").contains("Ask a grown-up to finish setup"))
    }

    @Test fun stage_hidesAdultHeroFallback_whenKidsEmpty() {
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val src = File(dir, "com/glassplayer/tv/hub/ui/SpatialCinemaStageHome.kt").readText()
        assertTrue(src.contains(".takeUnless { kidsEmpty }"))
        assertTrue(src.contains("KidsSetupMessage()"))
    }
}
