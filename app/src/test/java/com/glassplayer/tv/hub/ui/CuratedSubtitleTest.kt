package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import org.junit.Assert.assertEquals
import org.junit.Test

/** The curated grid subtitle, built once for the first render and again when the library marks arrive. */
class CuratedSubtitleTest {

    private val films = listOf(
        MediaItemMeta(tmdbId = 1, mediaType = "movie", title = "A"),
        MediaItemMeta(tmdbId = 2, mediaType = "movie", title = "B"),
        MediaItemMeta(tmdbId = 3, mediaType = "movie", title = "C")
    )

    private fun subtitle(inCloud: Set<String>, onlyInCloud: Boolean) = curatedSubtitleText(
        films, inCloud, onlyInCloud, " | ",
        titleCount = { "$it titles" },
        inCloudCount = { "$it in cloud" },
        noneInCloud = { "none in cloud" }
    )

    @Test fun noMatchShowsOnlyTheTitleCount() {
        assertEquals("3 titles", subtitle(emptySet(), onlyInCloud = false))
    }

    @Test fun matchesAreCounted() {
        assertEquals("3 titles | 2 in cloud", subtitle(setOf("movie:1", "movie:3", "tv:2"), onlyInCloud = false))
    }

    @Test fun onlyInCloudWithNoMatchSaysSo() {
        assertEquals("3 titles | none in cloud", subtitle(emptySet(), onlyInCloud = true))
    }
}
