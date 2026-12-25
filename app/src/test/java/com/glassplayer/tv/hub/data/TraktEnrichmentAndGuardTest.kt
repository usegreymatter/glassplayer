package com.glassplayer.tv.hub.data

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** TMDB artwork enrichment for Trakt pulls, plus the empty-200 watchlist guard on the TV. */
class TraktEnrichmentAndGuardTest {
    @get:Rule val folder = TemporaryFolder()
    private val trakt = FakeTrakt()
    private val caller = object : TraktCaller {
        override suspend fun <T> authedCall(block: suspend (String) -> T): T = block("a1")
    }
    private val store by lazy { WatchProgressStore(File(folder.root, "p.json"), trakt.http, trakt.client) }
    private val dir by lazy { File(folder.root, "sync") }
    private val main = ProfileStore.DEFAULT_PROFILE_ID

    private fun sync(
        enrichArt: suspend (mediaType: String, tmdbId: Int) -> Pair<String?, String?>? = { _, _ -> null }
    ) = TvWatchlistSync(store, dir, trakt.client, caller, enrichArt = enrichArt, clientId = { "client" })

    private fun runSync(
        enrichArt: suspend (mediaType: String, tmdbId: Int) -> Pair<String?, String?>? = { _, _ -> null }
    ) = runBlocking { sync(enrichArt).run() }

    private fun onTv() = store.getWatchlist().map { "${it.mediaType}:${it.tmdbId}" }.toSet()

    private fun progress(
        tmdbId: Int,
        mediaType: String = "tv",
        season: Int? = 1,
        episode: Int? = 1,
        posterPath: String? = null,
        backdropPath: String? = null
    ) = WatchProgressEntry(
        tmdbId = tmdbId,
        mediaType = mediaType,
        title = "Title $tmdbId",
        posterPath = posterPath,
        backdropPath = backdropPath,
        season = season,
        episode = episode,
        positionMs = 40_000L,
        durationMs = TRAKT_PERCENT_ONLY_DURATION_MS,
        updatedAtMs = 0L,
        percentOnly = true
    )

    @Test fun traktPulledWatchlistItemGetsTmdbPosterAndSkipsReFetchOnceStored() {
        trakt.watchlist += listOf("movie:9", "tv:1399")
        val lookups = mutableListOf<String>()
        val changed = runSync { type, id ->
            lookups += "$type:$id"
            "/poster-$id.jpg" to "/backdrop-$id.jpg"
        }
        assertEquals(2, changed)
        assertEquals(setOf("movie:9", "tv:1399"), lookups.toSet())
        val byKey = store.getWatchlist().associateBy { "${it.mediaType}:${it.tmdbId}" }
        assertEquals("/poster-9.jpg", byKey.getValue("movie:9").posterPath)
        assertEquals("/poster-1399.jpg", byKey.getValue("tv:1399").posterPath)

        // Second sync does not re-hit TMDB for items that already have a saved poster on the device.
        lookups.clear()
        assertEquals(0, runSync { type, id -> lookups += "$type:$id"; "/other-$id.jpg" to null })
        assertEquals(emptyList<String>(), lookups)
    }

    @Test fun enrichArtFailureStillCompletesWatchlistSyncAndHealsOnLaterSync() {
        trakt.watchlist += "movie:9"
        val changed = runSync { _, _ -> throw java.io.IOException("tmdb offline") }
        assertEquals(1, changed)
        val item = store.getWatchlist().single()
        assertEquals(9, item.tmdbId)
        assertNull(item.posterPath)
        assertEquals(setOf("movie:9"), onTv())

        // Once TMDB recovers, the next sync backfills the missing poster without duplicating the entry.
        val healed = runSync { type, id -> "/healed-$type-$id.jpg" to "/backdrop-$id.jpg" }
        assertEquals(1, healed)
        assertEquals("/healed-movie-9.jpg", store.getWatchlist().single().posterPath)
    }

    @Test fun progressArtFillsMissingAndDedupesPerShow() {
        var calls = 0
        val entries = listOf(
            progress(1399, season = 1, episode = 1),
            progress(1399, season = 1, episode = 2),
            progress(603, mediaType = "movie", season = null, episode = null)
        )
        val result = runBlocking {
            enrichTraktProgressArt(entries, { null }) { type, id ->
                calls++
                assertEquals(if (id == 1399) "tv" else "movie", type)
                "/poster-$id.jpg" to "/backdrop-$id.jpg"
            }
        }
        assertEquals("each show/movie is fetched once", 2, calls)
        assertEquals(listOf("/poster-1399.jpg", "/poster-1399.jpg", "/poster-603.jpg"), result.map { it.posterPath })
        assertEquals(
            listOf("/backdrop-1399.jpg", "/backdrop-1399.jpg", "/backdrop-603.jpg"),
            result.map { it.backdropPath }
        )
    }

    @Test fun progressArtReusesLocalArtworkBeforeFetchingAndNeverOverwritesExistingArt() {
        val local = mapOf(
            1399 to progress(1399, posterPath = "/local-poster-1399.jpg", backdropPath = "/local-backdrop-1399.jpg"),
            100 to progress(100, posterPath = "/local-poster-100.jpg", backdropPath = null)
        )
        val entries = listOf(
            progress(1399, season = 1, episode = 1),
            progress(100, season = 1, episode = 4),
            progress(603, mediaType = "movie", season = null, episode = null, posterPath = "/own.jpg", backdropPath = " ")
        )
        val fetched = mutableListOf<String>()
        val result = runBlocking {
            enrichTraktProgressArt(entries, { local[it.tmdbId] }) { type, id ->
                fetched += "$type:$id"
                "/fetched-poster-$id.jpg" to "/fetched-backdrop-$id.jpg"
            }
        }
        assertEquals(listOf("tv:100", "movie:603"), fetched)
        assertEquals("/local-poster-1399.jpg", result[0].posterPath)
        assertEquals("/local-backdrop-1399.jpg", result[0].backdropPath)
        assertEquals("/local-poster-100.jpg", result[1].posterPath)
        assertEquals("/fetched-backdrop-100.jpg", result[1].backdropPath)
        assertEquals("/own.jpg", result[2].posterPath)
        assertEquals("/fetched-backdrop-603.jpg", result[2].backdropPath)
    }

    @Test fun progressArtFailureKeepsEntriesUsable() {
        val entries = listOf(
            progress(1399, season = 1, episode = 1),
            progress(1399, season = 1, episode = 2),
            progress(603, mediaType = "movie", season = null, episode = null)
        )
        var calls = 0
        val result = runBlocking {
            enrichTraktProgressArt(entries, { null }) { _, id ->
                calls++
                if (id == 1399) throw RuntimeException("tmdb down")
                "/poster-$id.jpg" to "/backdrop-$id.jpg"
            }
        }
        assertEquals(2, calls)
        assertNull(result[0].posterPath)
        assertNull(result[1].posterPath)
        assertEquals("/poster-603.jpg", result[2].posterPath)
        assertEquals("/backdrop-603.jpg", result[2].backdropPath)
    }

    @Test fun emptyTraktReplyPreservesLocalWatchlistWhileExplicitLastRemoveClearsIt() {
        trakt.watchlist += listOf("movie:1", "movie:2")
        assertNotNull(runSync())
        assertEquals(setOf("movie:1", "movie:2"), onTv())

        trakt.watchlist.clear()
        assertNull("anomalous empty-200 reply must refuse to wipe local list", runSync())
        assertEquals(setOf("movie:1", "movie:2"), onTv())

        // Restore movie:1 on Trakt, sync down to 1 item, then explicitly tap remove on the final item.
        trakt.watchlist += "movie:1"
        assertEquals(1, runSync())
        assertEquals(setOf("movie:1"), onTv())
        assertEquals(false, sync().toggle(WatchlistItem(tmdbId = 1, mediaType = "movie", title = "Trakt 1"), main))
        assertEquals(0, runSync())
        assertEquals(emptySet<String>(), onTv())
        assertEquals(emptySet<String>(), trakt.watchlist)
    }
}
