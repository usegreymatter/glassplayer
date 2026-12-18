package com.glassplayer.tv.hub.home

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchlistItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeRowBuilderTest {
    private val now = 1_800_000_000_000L
    private val day = 24L * 60 * 60 * 1000
    private val adult = UserProfile(id = "a", name = "Adult")
    private val kid = UserProfile(id = "k", name = "Kid", isKids = true)

    private fun movie(id: Int, cert: String? = null, vararg genres: String) =
        MediaItemMeta(tmdbId = id, mediaType = "movie", title = "M$id", posterPath = "/p.jpg", genres = genres.toList(), certification = cert)

    private fun show(id: Int, cert: String? = null, vararg genres: String) =
        MediaItemMeta(tmdbId = id, mediaType = "tv", title = "S$id", posterPath = "/p.jpg", genres = genres.toList(), certification = cert)

    private fun entry(id: Int, pct: Int, ageDays: Long, type: String = "movie") = WatchProgressEntry(
        tmdbId = id, mediaType = type, title = "E$id", posterPath = "/p.jpg", positionMs = pct.toLong(), durationMs = 100L,
        updatedAtMs = now - ageDays * day
    )

    private fun HomeRow.keys() = (entries.map { "${it.mediaType}:${it.tmdbId}" } +
        watchlist.map { "${it.mediaType}:${it.tmdbId}" } + metas.map { "${it.mediaType}:${it.tmdbId}" })

    private fun List<HomeRow>.row(kind: HomeRowKind) = firstOrNull { it.kind == kind }

    // (a) Kids ---------------------------------------------------------------------------------------------------

    @Test
    fun kids_hideRatedRAndTvMa_adultProfileUnchanged() {
        val movies = listOf(movie(1, "R", "Action"), movie(2, "PG", "Comedy"), movie(3, "G", "Family"))
        val shows = listOf(show(10, "TV-MA", "Drama"), show(11, "TV-Y7", "Animation"))
        fun inputs(p: UserProfile) = HomeInputs(profile = p, trendingMovies = movies, trendingShows = shows)

        val kids = HomeRowBuilder.build(inputs(kid), now)
        assertEquals(listOf("movie:2", "movie:3"), kids.row(HomeRowKind.TRENDING_MOVIES)!!.keys())
        assertEquals(listOf("tv:11"), kids.row(HomeRowKind.TRENDING_SHOWS)!!.keys())
        assertTrue("no R / TV-MA anywhere on Kids", kids.flatMap { it.keys() }.none { it == "movie:1" || it == "tv:10" })

        val grownUp = HomeRowBuilder.build(inputs(adult), now)
        assertEquals(listOf("movie:1", "movie:2", "movie:3"), grownUp.row(HomeRowKind.TRENDING_MOVIES)!!.keys())
        assertEquals(listOf("tv:10", "tv:11"), grownUp.row(HomeRowKind.TRENDING_SHOWS)!!.keys())
    }

    @Test
    fun kids_unratedHiddenUnlessAnimationOrFamily() {
        val movies = listOf(
            movie(1, null, "Action"), movie(2, null, "Animation"), movie(3, "NR", "Family"),
            movie(4, null, "Comedy"), movie(5, null, "Animation", "Horror")
        )
        val rows = HomeRowBuilder.build(HomeInputs(profile = kid, trendingMovies = movies), now)
        assertEquals(listOf("movie:2", "movie:3"), rows.row(HomeRowKind.TRENDING_MOVIES)!!.keys())
        val adultRows = HomeRowBuilder.build(HomeInputs(profile = adult, trendingMovies = movies), now)
        assertEquals(5, adultRows.row(HomeRowKind.TRENDING_MOVIES)!!.size)
    }

    @Test
    fun kids_neverGetGenreDecksOrHorror_andKidsDecksFollowKidsOrder() {
        val family = DeckInput("genre_10751", "Family films", listOf(movie(1, "PG", "Family")))
        val horror = DeckInput("genre_27", "Horror", listOf(movie(2, "PG", "Horror")))
        val tv = DeckInput("kidstv_10762", "Kids TV", listOf(show(3, null, "Kids")))
        val rows = HomeRowBuilder.build(
            HomeInputs(profile = kid, genreDecks = listOf(horror), kidsDecks = listOf(family, tv)), now
        )
        assertEquals(listOf("genre_10751", "kidstv_10762"), rows.map { it.deckKey })
    }

    @Test
    fun kids_continueWatchingAndMyList_failClosedWithoutKnownCatalogMeta() {
        val cw = listOf(entry(1, 50, 1), entry(2, 50, 1))
        val wl = listOf(WatchlistItem(1, "movie", "M1"), WatchlistItem(2, "movie", "M2"))
        val known = mapOf("movie:1" to movie(1, "G", "Family"))
        val rows = HomeRowBuilder.build(HomeInputs(profile = kid, continueWatching = cw, watchlist = wl, knownMeta = known), now)
        assertEquals(listOf("movie:1"), rows.row(HomeRowKind.CONTINUE_WATCHING)!!.keys())
        assertTrue("unknown meta fails closed; movie:1 already lives in Continue Watching", rows.row(HomeRowKind.MY_LIST) == null)
        val adultRows = HomeRowBuilder.build(HomeInputs(profile = adult, continueWatching = cw, watchlist = wl), now)
        assertEquals(2, adultRows.row(HomeRowKind.CONTINUE_WATCHING)!!.size)
    }

    @Test
    fun kids_recommendationRows_needAKnownAllowedRating_adultsUnchanged() {
        val unratedAnimation = movie(1, null, "Animation")
        val stamped = movie(2, "PG", "Animation")
        val recs = listOf(SeedRecs("movie:9", "Seed", listOf(unratedAnimation, stamped)))
        val kidRows = HomeRowBuilder.build(
            HomeInputs(profile = kid, becauseYouWatched = recs, newEpisodes = listOf(show(20, null, "Animation"), show(21, "TV-Y7", "Animation"))), now
        )
        assertEquals(listOf("movie:2"), kidRows.row(HomeRowKind.BECAUSE_YOU_WATCHED)!!.keys())
        assertEquals(listOf("tv:21"), kidRows.row(HomeRowKind.NEW_EPISODES)!!.keys())
        val adultRows = HomeRowBuilder.build(HomeInputs(profile = adult, becauseYouWatched = recs), now)
        assertEquals(listOf("movie:1", "movie:2"), adultRows.row(HomeRowKind.BECAUSE_YOU_WATCHED)!!.keys())
    }

    @Test
    fun posterlessWatchlistItems_areDroppedFromMyList() {
        val rows = HomeRowBuilder.build(
            HomeInputs(profile = adult, watchlist = listOf(
                WatchlistItem(tmdbId = 1, mediaType = "movie", title = "M1"),
                WatchlistItem(tmdbId = 2, mediaType = "movie", title = "M2", posterPath = "/p.jpg")
            )), now
        )
        assertEquals(listOf("movie:2"), rows.row(HomeRowKind.MY_LIST)!!.keys())
    }

    // (b) dedupe / caps / order ------------------------------------------------------------------------------------

    @Test
    fun titleInThreeInputs_appearsOnceInHighestPriorityRow() {
        val dup = movie(7, null, "Action")
        val rows = HomeRowBuilder.build(
            HomeInputs(
                profile = adult,
                becauseYouWatched = listOf(SeedRecs("movie:1", "Seed", listOf(dup, movie(8)))),
                trendingMovies = listOf(dup, movie(9)),
                genreDecks = listOf(DeckInput("genre_28", "Action", listOf(dup, movie(10))))
            ), now
        )
        assertEquals(1, rows.flatMap { it.keys() }.count { it == "movie:7" })
        assertTrue("movie:7" in rows.row(HomeRowKind.BECAUSE_YOU_WATCHED)!!.keys())
        assertFalse("movie:7" in rows.row(HomeRowKind.TRENDING_MOVIES)!!.keys())
        assertFalse("movie:7" in rows.row(HomeRowKind.GENRE)!!.keys())
    }

    @Test
    fun capsAtEightRowsTwentyCards_emptyRowsHidden_andOrderIsFixed() {
        fun many(from: Int, n: Int) = (from until from + n).map { movie(it) }
        val rows = HomeRowBuilder.build(
            HomeInputs(
                profile = adult,
                continueWatching = listOf(entry(1, 50, 1)),
                newEpisodes = emptyList(), // empty -> hidden
                becauseYouWatched = listOf(
                    SeedRecs("a", "A", many(100, 5)), SeedRecs("b", "B", many(200, 5)), SeedRecs("c", "C", many(300, 5))
                ),
                watchlist = listOf(WatchlistItem(tmdbId = 2, mediaType = "movie", title = "M2", posterPath = "/p.jpg")),
                arabicPicks = many(400, 3),
                trendingMovies = many(500, 30),
                trendingShows = (600 until 630).map { show(it) },
                genreDecks = listOf(
                    DeckInput("genre_28", "Action", many(700, 3)),
                    DeckInput("genre_35", "Comedy", many(800, 3)),
                    DeckInput("genre_18", "Drama", many(900, 3))
                )
            ), now
        )
        assertEquals(HomeRowBuilder.MAX_ROWS, rows.size)
        assertTrue(rows.none { it.size == 0 })
        assertTrue(
            "non-paginating rows stay at the first-page cap",
            rows.filter { rowMetaCap(it.kind) == HomeRowBuilder.MAX_CARDS }.all { it.size <= HomeRowBuilder.MAX_CARDS }
        )
        assertTrue("paginating rows may hold up to the soft cap", rows.all { it.size <= ROW_SOFT_CAP })
        assertEquals(
            listOf(
                HomeRowKind.CONTINUE_WATCHING, HomeRowKind.BECAUSE_YOU_WATCHED, HomeRowKind.BECAUSE_YOU_WATCHED,
                HomeRowKind.BECAUSE_YOU_WATCHED, HomeRowKind.MY_LIST, HomeRowKind.ARABIC_PICKS,
                HomeRowKind.TRENDING_MOVIES, HomeRowKind.TRENDING_SHOWS
            ),
            rows.map { it.kind }
        )
        // Trending is paginating: the builder keeps all 30 (cap 200), not 20.
        assertEquals(30, rows.row(HomeRowKind.TRENDING_MOVIES)!!.size)
        assertEquals(30, rows.row(HomeRowKind.TRENDING_SHOWS)!!.size)
    }

    @Test
    fun nonPaginatingRows_stillCapAtTwenty_paginatingRowsCapAtTwoHundred() {
        val rows = HomeRowBuilder.build(
            HomeInputs(
                profile = adult,
                continueWatching = (1..30).map { entry(it, 50, 1) },
                watchlist = (100..130).map { WatchlistItem(tmdbId = it, mediaType = "movie", title = "M$it", posterPath = "/p.jpg") },
                trendingMovies = (1000 until 1250).map { movie(it) }
            ), now
        )
        assertEquals(HomeRowBuilder.MAX_CARDS, rows.row(HomeRowKind.CONTINUE_WATCHING)!!.size)
        assertEquals(HomeRowBuilder.MAX_CARDS, rows.row(HomeRowKind.MY_LIST)!!.size)
        assertEquals(ROW_SOFT_CAP, rows.row(HomeRowKind.TRENDING_MOVIES)!!.size)
    }

    @Test
    fun longTrendingRow_claimsOnlyItsFirstPage_soGenreRowsAreNotStarved() {
        // Trending holds 200 titles; the genre deck overlaps trending only beyond the first 20.
        val trending = (1 .. 200).map { movie(it) }
        val genre = DeckInput("genre_28", "Action", (150 .. 160).map { movie(it) } + listOf(movie(5)))
        val rows = HomeRowBuilder.build(HomeInputs(profile = adult, trendingMovies = trending, genreDecks = listOf(genre)), now)
        assertEquals(ROW_SOFT_CAP, rows.row(HomeRowKind.TRENDING_MOVIES)!!.size)
        // movie:5 is on trending's visible first page -> de-duped out of genre; 150..160 are not claimed -> kept.
        assertEquals((150 .. 160).map { "movie:$it" }, rows.row(HomeRowKind.GENRE)!!.keys())
    }

    @Test
    fun atMostTwoGenreRows_andEmptyGenreSkipped() {
        val rows = HomeRowBuilder.build(
            HomeInputs(
                profile = adult,
                genreDecks = listOf(
                    DeckInput("genre_28", "Action", emptyList()),
                    DeckInput("genre_35", "Comedy", listOf(movie(1))),
                    DeckInput("genre_18", "Drama", listOf(movie(2))),
                    DeckInput("genre_53", "Thriller", listOf(movie(3)))
                )
            ), now
        )
        assertEquals(listOf("genre_35", "genre_18"), rows.map { it.deckKey })
    }

    @Test
    fun topHistoryGenres_countsAndIgnoresUncurated() {
        val curated = mapOf("Action" to 28, "Comedy" to 35)
        val history = listOf(movie(1, null, "Comedy", "Drama"), movie(2, null, "Comedy"), movie(3, null, "Action"))
        assertEquals(listOf(35 to "Comedy", 28 to "Action"), HomeRowBuilder.topHistoryGenres(history, curated))
    }

    // (c) watched hidden from discovery rows --------------------------------------------------------------------

    @Test
    fun watchedTitle_goneFromTrendingAndGenre_butNotFromLibrary() {
        val rows = HomeRowBuilder.build(
            HomeInputs(
                profile = adult,
                watchlist = listOf(WatchlistItem(tmdbId = 1, mediaType = "movie", title = "M1", posterPath = "/p.jpg")),
                trendingMovies = listOf(movie(1), movie(2)),
                arabicPicks = listOf(movie(1), movie(5)),
                becauseYouWatched = listOf(SeedRecs("s", "S", listOf(movie(1), movie(6)))),
                genreDecks = listOf(DeckInput("genre_28", "Action", listOf(movie(1), movie(3)))),
                watchedKeys = setOf("movie:1")
            ), now
        )
        assertEquals(listOf("movie:6"), rows.row(HomeRowKind.BECAUSE_YOU_WATCHED)!!.keys())
        assertEquals(listOf("movie:5"), rows.row(HomeRowKind.ARABIC_PICKS)!!.keys())
        assertEquals(listOf("movie:2"), rows.row(HomeRowKind.TRENDING_MOVIES)!!.keys())
        assertEquals(listOf("movie:3"), rows.row(HomeRowKind.GENRE)!!.keys())
        assertEquals(listOf("movie:1"), rows.row(HomeRowKind.MY_LIST)!!.keys()) // Library untouched
    }

    // (d) abandoned entries: display only ----------------------------------------------------------------------

    private class FakeStore(val entries: MutableList<WatchProgressEntry>) {
        var writes = 0
        @Suppress("unused") fun remove(e: WatchProgressEntry) { writes++; entries.remove(e) }
        @Suppress("unused") fun upsert(e: WatchProgressEntry) { writes++; entries.add(e) }
    }

    @Test
    fun staleLowProgressEntry_movesToPickUpAgain_withoutTouchingTheStore() {
        val stale = entry(1, 20, 46)
        val recent = entry(2, 20, 44)
        val highProgress = entry(3, 50, 46)
        val store = FakeStore(mutableListOf(stale, recent, highProgress))
        val before = store.entries.toList()

        val rows = HomeRowBuilder.build(HomeInputs(profile = adult, continueWatching = store.entries.toList()), now)

        assertEquals(listOf("movie:2", "movie:3"), rows.row(HomeRowKind.CONTINUE_WATCHING)!!.keys())
        assertEquals(listOf("movie:1"), rows.row(HomeRowKind.PICK_UP_AGAIN)!!.keys())
        assertEquals(before, store.entries)
        assertEquals(0, store.writes)
    }

    @Test
    fun exactlyFortyFiveDaysAndFortyPercent_stayInContinueWatching() {
        val rows = HomeRowBuilder.build(
            HomeInputs(profile = adult, continueWatching = listOf(entry(1, 20, 45), entry(2, 40, 90))), now
        )
        assertEquals(listOf("movie:1", "movie:2"), rows.row(HomeRowKind.CONTINUE_WATCHING)!!.keys())
        assertTrue(rows.row(HomeRowKind.PICK_UP_AGAIN) == null)
    }

    @Test
    fun noInputs_noRows() {
        assertTrue(HomeRowBuilder.build(HomeInputs(profile = adult), now).isEmpty())
    }
}
