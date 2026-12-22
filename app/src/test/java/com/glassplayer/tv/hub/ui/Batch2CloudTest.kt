package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Only what is in my cloud" never lists a title that is not there. */
class Batch2CloudTest {

    private val films = listOf(
        MediaItemMeta(tmdbId = 1, mediaType = "movie", title = "A"),
        MediaItemMeta(tmdbId = 2, mediaType = "movie", title = "B")
    )
    private val nothing = emptyList<MediaItemMeta>()

    private fun main(rel: String) =
        listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.isFile }.readText()

    private fun subtitle(items: List<MediaItemMeta>, onlyInCloud: Boolean) = curatedSubtitleText(
        items, emptySet(), onlyInCloud, " | ",
        titleCount = { "$it titles" },
        inCloudCount = { "$it in cloud" },
        noneInCloud = { "none in cloud" }
    )

    @Test fun onlyInCloudWithNoMatchReturnsNothing() = runBlocking {
        assertEquals(nothing, curatedTitles(this, true, { films }, { emptySet() }, { _, _ -> }))
    }

    @Test fun onlyInCloudWithAFailedCheckReturnsNothing() = runBlocking {
        assertEquals(nothing, curatedTitles(this, true, { films }, { throw IOException("offline") }, { _, _ -> }))
    }

    @Test fun onlyInCloudStillReturnsTheMatches() = runBlocking {
        assertEquals(listOf(films[1]), curatedTitles(this, true, { films }, { setOf("movie:2") }, { _, _ -> }))
    }

    @Test fun anOrdinaryListKeepsEveryTitle() = runBlocking {
        assertEquals(films, curatedTitles(this, false, { films }, { emptySet() }, { _, _ -> }))
    }

    @Test fun anEmptyCloudListSaysOnlyThat() {
        assertEquals("none in cloud", subtitle(nothing, onlyInCloud = true))
        assertEquals("0 titles", subtitle(nothing, onlyInCloud = false))
    }

    @Test fun theWordsNoLongerPromiseEveryTitle() {
        for ((folder, promise) in listOf("values" to "showing all", "values-ar" to "نعرض الكل")) {
            val line = main("res/$folder/strings_d6_home.xml").lines().single { "\"home_none_in_rd_cloud\"" in it }
            assertFalse("$folder: $line", promise in line)
            assertTrue("$folder: $line", "Real-Debrid" in line)
        }
    }

    @Test fun aCancelledLibraryCheckIsNotSwallowed() {
        val src = main("java/com/glassplayer/tv/hub/ui/HubViewModelVoiceAndAi.kt")
        val lookup = src.substringAfter("val cloudKeyLookup").substringBefore("val markCloudTiles")
        assertTrue(lookup, "getTorrents(" in lookup)
        assertFalse("curatedTitles already turns a failed check into no keys", "runCatching" in lookup)
    }
}
