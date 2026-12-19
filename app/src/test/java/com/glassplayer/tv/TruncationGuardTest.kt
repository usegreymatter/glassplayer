package com.glassplayer.tv

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Titles and names that come from data must stay line-limited, ellipsized and width-bounded. */
class TruncationGuardTest {
    private fun read(rel: String): String =
        listOf(File("src/main/java/com/glassplayer/tv/$rel"), File("app/src/main/java/com/glassplayer/tv/$rel"))
            .first { it.exists() }.readText()

    /** The whole `Text(...)` call containing [marker], by parenthesis matching. */
    private fun textCall(file: String, marker: String): String {
        val src = read(file)
        val at = src.indexOf(marker)
        assertTrue("$file: marker '$marker' not found", at >= 0)
        val start = src.lastIndexOf("Text(", at)
        assertTrue("$file: no Text( before '$marker'", start >= 0)
        var depth = 0
        for (i in start + 4 until src.length) {
            if (src[i] == '(') depth++
            if (src[i] == ')' && --depth == 0) return src.substring(start, i + 1)
        }
        error("$file: unbalanced Text( at '$marker'")
    }

    private val lineLimited = listOf(
        "PlayerHudChrome.kt" to "text = shownTitle",
        "PausedFrameOverlay.kt" to "Text(shownTitle,",
        "PausedFrameOverlay.kt" to "Text(it, color = CaptionInk.copy(alpha = 0.78f)",
        "MinimalGlassOverlay.kt" to "text = effectiveNextLabel.orEmpty()",
        "StillWatchingCard.kt" to "R.string.still_watching_show",
        "StillWatchingCard.kt" to "text = label,",
        "hub/ui/ProfileTiles.kt" to "text = profile.name",
        "hub/ui/HubProfileScreen.kt" to "text = title,",
        "hub/ui/KidsEmptyHome.kt" to "R.string.kids_home_setup_title",
        "hub/ui/KidsEmptyHome.kt" to "R.string.kids_home_setup_body",
        "hub/ui/SpatialCinemaStageHome.kt" to "modifier = Modifier.padding(start = 6.dp)",
        "hub/ui/HubTheme.kt" to "text = label,\n            color = contentColor"
    )

    @Test fun listedTextCalls_areLineLimitedAndEllipsized() {
        lineLimited.forEach { (file, marker) ->
            val call = textCall(file, marker)
            assertTrue("$file '$marker' needs maxLines:\n$call", call.contains("maxLines"))
            assertTrue("$file '$marker' needs ellipsis:\n$call", call.contains("TextOverflow.Ellipsis"))
        }
    }

    @Test fun siblingsCannotBePushedOffTheSafeArea() {
        assertTrue(textCall("hub/ui/ProfileTiles.kt", "text = profile.name").contains("fillMaxWidth()"))
        assertTrue(textCall("hub/ui/SpatialCinemaStageHome.kt", "modifier = Modifier.padding(start = 6.dp)").contains("widthIn(max = 180.dp)"))
        assertTrue(read("hub/ui/HubHomeScreen.kt").contains("onClick = onNavigateProfiles, modifier = Modifier.widthIn(max = 220.dp)"))
        assertTrue(read("PausedFrameOverlay.kt").contains("end = (56 + insetDp).dp"))
    }
}
