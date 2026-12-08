package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.HomeCacheClient
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.ui.interleaveMediaLists
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for provider movie/TV interleaving (`interleaveMediaLists`),
 * [HomeCacheClient.normalizeServerUrl] validation, and [HubCredentials] Clean Shell defaults.
 */
class HomeCacheAndProviderTest {

    private fun movie(id: Int, title: String = "Movie $id") = MediaItemMeta(
        tmdbId = id,
        mediaType = "movie",
        title = title
    )

    private fun show(id: Int, title: String = "Show $id") = MediaItemMeta(
        tmdbId = id,
        mediaType = "tv",
        title = title
    )

    @Test
    fun interleaveMediaLists_equalLengths_alternatesMovieShow() {
        val movies = listOf(movie(1), movie(2), movie(3))
        val shows = listOf(show(10), show(20), show(30))

        val result = interleaveMediaLists(movies, shows)

        assertEquals(
            listOf("movie:1", "tv:10", "movie:2", "tv:20", "movie:3", "tv:30"),
            result.map { "${it.mediaType}:${it.tmdbId}" }
        )
    }

    @Test
    fun interleaveMediaLists_unequalLengths_appendsRemainingTail() {
        val moreMovies = interleaveMediaLists(
            listOf(movie(1), movie(2), movie(3)),
            listOf(show(10))
        )
        assertEquals(
            listOf("movie:1", "tv:10", "movie:2", "movie:3"),
            moreMovies.map { "${it.mediaType}:${it.tmdbId}" }
        )

        val moreShows = interleaveMediaLists(
            listOf(movie(1)),
            listOf(show(10), show(20), show(30))
        )
        assertEquals(
            listOf("movie:1", "tv:10", "tv:20", "tv:30"),
            moreShows.map { "${it.mediaType}:${it.tmdbId}" }
        )
    }

    @Test
    fun interleaveMediaLists_emptyInputs_handledCleanly() {
        assertTrue(interleaveMediaLists(emptyList(), emptyList()).isEmpty())

        val onlyMovies = interleaveMediaLists(listOf(movie(1), movie(2)), emptyList())
        assertEquals(listOf("movie:1", "movie:2"), onlyMovies.map { "${it.mediaType}:${it.tmdbId}" })

        val onlyShows = interleaveMediaLists(emptyList(), listOf(show(10), show(20)))
        assertEquals(listOf("tv:10", "tv:20"), onlyShows.map { "${it.mediaType}:${it.tmdbId}" })
    }

    @Test
    fun interleaveMediaLists_deduplicatesByMediaTypeAndTmdbId() {
        val movies = listOf(movie(1), movie(1), movie(2))
        val shows = listOf(show(1), show(10), show(10), movie(2))

        val result = interleaveMediaLists(movies, shows)

        // movie:1 and tv:1 share tmdbId=1 but differ in mediaType, so both are preserved;
        // duplicate movie:1, tv:10, and cross-list movie:2 are deduplicated.
        assertEquals(
            listOf("movie:1", "tv:1", "movie:2", "tv:10"),
            result.map { "${it.mediaType}:${it.tmdbId}" }
        )
    }

    @Test
    fun normalizeServerUrl_acceptsValidHttpAndHttpsAndTrimsTrailingSlashes() {
        assertEquals(
            "http://192.168.4.50:8780",
            HomeCacheClient.normalizeServerUrl("http://192.168.4.50:8780")
        )
        assertEquals(
            "http://192.168.4.50:8780",
            HomeCacheClient.normalizeServerUrl("  http://192.168.4.50:8780/  ")
        )
        assertEquals(
            "http://192.168.4.50:8780",
            HomeCacheClient.normalizeServerUrl("HTTP://192.168.4.50:8780///")
        )
        assertEquals(
            "https://nas.home.lan/cache",
            HomeCacheClient.normalizeServerUrl("https://nas.home.lan/cache/")
        )
    }

    @Test
    fun normalizeServerUrl_rejectsUnsafeAndMalformedUrls() {
        assertEquals("", HomeCacheClient.normalizeServerUrl(""))
        assertEquals("", HomeCacheClient.normalizeServerUrl("   "))
        assertEquals("", HomeCacheClient.normalizeServerUrl("file:///etc/passwd"))
        assertEquals("", HomeCacheClient.normalizeServerUrl("javascript:alert(1)"))
        assertEquals("", HomeCacheClient.normalizeServerUrl("ftp://192.168.4.50:21"))
        assertEquals("", HomeCacheClient.normalizeServerUrl("192.168.4.50:8780"))
        assertEquals("", HomeCacheClient.normalizeServerUrl("http://"))
        assertEquals("", HomeCacheClient.normalizeServerUrl("http://192.168.4.50:8780 /bad"))
    }

    @Test
    fun hubCredentials_cleanShellDefaultHomeCacheServerUrlIsBlank() {
        assertEquals("", HubCredentials().homeCacheServerUrl)
    }
}
