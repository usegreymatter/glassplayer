package com.glassplayer.tv.hub.browse

import com.glassplayer.tv.hub.data.StreamingProvider
import com.glassplayer.tv.hub.data.TmdbClient.DiscoveryVibe
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseTilesTest {
    private val today = LocalDate.of(2026, 12, 20)

    private fun query(
        tile: BrowseTile,
        type: String = "movie",
        sort: BrowseSort = BrowseSort.POPULAR,
        kids: Boolean = false,
        page: Int = 1
    ) = browseQuery(tile, type, sort, page, today, "kw", kids)

    @Test fun genreTileMapsToDiscover() {
        assertEquals(
            mapOf(
                "page" to "1", "sort_by" to "popularity.desc", "include_adult" to "false",
                "release_date.lte" to "2026-12-20", "with_genres" to "18"
            ),
            query(BrowseTile.Genre(18))!!.params
        )
    }

    @Test fun genreTileUsesTheTvGenreIdsForTv() {
        assertEquals("10759", query(BrowseTile.Genre(28), "tv")!!.params["with_genres"])
        assertEquals("10765", query(BrowseTile.Genre(878), "tv")!!.params["with_genres"])
        assertEquals("99", query(BrowseTile.Genre(99), "tv")!!.params["with_genres"])
    }

    @Test fun genresWithoutATvCounterpartAreMoviesOnly() {
        listOf(27, 53, 10749).forEach { id ->
            assertEquals(listOf("movie"), BrowseCatalog.mediaTypes(BrowseTile.Genre(id)))
            assertNull(query(BrowseTile.Genre(id), "tv"))
        }
    }

    @Test fun sortChangesOrderAndVoteFloor() {
        val top = query(BrowseTile.Genre(18), sort = BrowseSort.TOP_RATED)!!.params
        assertEquals("vote_average.desc", top["sort_by"])
        assertEquals("200", top["vote_count.gte"])
        assertEquals("primary_release_date.desc", query(BrowseTile.Genre(18), sort = BrowseSort.NEWEST)!!.params["sort_by"])
        assertEquals("first_air_date.desc", query(BrowseTile.Genre(18), "tv", BrowseSort.NEWEST)!!.params["sort_by"])
        assertEquals("3", query(BrowseTile.Genre(18), page = 3)!!.params["page"])
    }

    @Test fun arabicTileAsksForArabicOriginals() {
        val q = query(BrowseTile.Arabic)!!
        assertEquals("ar", q.params["with_original_language"])
        assertFalse(q.strictTitles)
    }

    @Test fun decadeTileBoundsTheReleaseDateAndNeverPassesToday() {
        val eighties = query(BrowseTile.Decade(1980))!!.params
        assertEquals("1980-01-01", eighties["primary_release_date.gte"])
        assertEquals("1989-12-31", eighties["primary_release_date.lte"])
        val current = query(BrowseTile.Decade(2020), "tv")!!.params
        assertEquals("2020-01-01", current["first_air_date.gte"])
        assertEquals("2026-12-20", current["first_air_date.lte"])
    }

    @Test fun moodTileCarriesTheVibeFilters() {
        val feelGood = query(BrowseTile.Mood(DiscoveryVibe.FEEL_GOOD))!!.params
        assertEquals("7.2", feelGood["vote_average.gte"])
        assertEquals("300", feelGood["vote_count.gte"])
        assertEquals("35,10751", feelGood["with_genres"])
        assertEquals("4000", query(BrowseTile.Mood(DiscoveryVibe.HIDDEN_GEMS))!!.params["vote_count.lte"])
        assertEquals("95", query(BrowseTile.Mood(DiscoveryVibe.QUICK_WATCH))!!.params["with_runtime.lte"])
        assertNull(query(BrowseTile.Mood(DiscoveryVibe.QUICK_WATCH), "tv"))
    }

    @Test fun serviceTileFiltersByProviderAndRegion() {
        val params = query(BrowseTile.Service(StreamingProvider.NETFLIX))!!.params
        assertEquals("8", params["with_watch_providers"])
        assertEquals("KW", params["watch_region"])
    }

    @Test fun kidsTilesGoThroughTheKidsDiscover() {
        assertEquals("16", query(BrowseTile.Genre(16), kids = true)!!.kidsGenres)
        assertEquals("16,10762", query(BrowseTile.Genre(16), "tv", kids = true)!!.kidsGenres)
        assertEquals("10759,10762", query(BrowseTile.Genre(12), "tv", kids = true)!!.kidsGenres)
        assertEquals("10751", query(BrowseTile.Genre(10751), "tv", kids = true)!!.kidsGenres)
        assertEquals("10762", query(BrowseTile.Genre(10762), "tv", kids = true)!!.kidsGenres)
        assertNull(query(BrowseTile.Genre(10762), "movie", kids = true))
    }

    @Test fun adultBrowseHasTheSpecifiedRows() {
        val rows = BrowseCatalog.rows(kids = false).associate { it.kind to it.tiles }
        assertEquals(
            listOf(18, 35, 53, 878, 28, 99, 16, 27, 10749, 80).map { BrowseTile.Genre(it) } + BrowseTile.Arabic,
            rows[BrowseRowKind.GENRES]
        )
        assertEquals(listOf(1980, 1990, 2000, 2010, 2020).map { BrowseTile.Decade(it) }, rows[BrowseRowKind.DECADES])
        assertEquals(DiscoveryVibe.entries.map { BrowseTile.Mood(it) }, rows[BrowseRowKind.MOODS])
        assertEquals(
            StreamingProvider.entries.size - 1, // every service but "All"
            rows.getValue(BrowseRowKind.SERVICES).size
        )
    }

    @Test fun kidsOnlyEverSeeKidsGenres() {
        val tiles = BrowseCatalog.rows(kids = true).flatMap { it.tiles }
        assertEquals(listOf(16, 10751, 12, 35, 10762).map { BrowseTile.Genre(it) }, tiles)
    }

    @Test fun kidsCanNeverGetAnAdultGenreOrMoodTile() {
        val kidsTiles = BrowseCatalog.rows(kids = true).flatMap { it.tiles }.toSet()
        val adultOnly = BrowseCatalog.rows(kids = false).flatMap { it.tiles }.filter { it !in kidsTiles }
        assertTrue(adultOnly.containsAll(listOf(BrowseTile.Genre(27), BrowseTile.Genre(53), BrowseTile.Genre(80))))
        adultOnly.forEach { tile ->
            assertFalse(tile.id, BrowseCatalog.allows(tile, kids = true))
            listOf("movie", "tv").forEach { type ->
                BrowseSort.entries.forEach { sort -> assertNull(tile.id, query(tile, type, sort, kids = true)) }
            }
        }
    }
}
