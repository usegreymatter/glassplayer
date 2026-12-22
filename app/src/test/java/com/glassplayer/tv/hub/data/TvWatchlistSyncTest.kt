package com.glassplayer.tv.hub.data

import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The TV's own list follows Trakt, and the first sync loses nothing that was saved only on the TV. */
class TvWatchlistSyncTest {
    @get:Rule val folder = TemporaryFolder()

    private val onTrakt = sortedSetOf<String>()
    private val writes = mutableListOf<String>()
    private var requests = 0
    private var online = true
    private var during: () -> Unit = {}

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val path = request.url.encodedPath
        val text = request.body?.let { b -> Buffer().also(b::writeTo).readUtf8() }.orEmpty()
        requests++
        during()
        var body = "{}"
        if (online && request.method == "POST") {
            val key = (if ("\"movies\"" in text) "movie:" else "tv:") + Regex("\"tmdb\":(\\d+)").find(text)!!.groupValues[1]
            if (path.endsWith("/remove")) onTrakt -= key else onTrakt += key
            writes += (if (path.endsWith("/remove")) "remove " else "add ") + key
        } else if (online) {
            val (type, field) = if (path.endsWith("/movies")) "movie" to "movie" else "tv" to "show"
            body = onTrakt.filter { it.startsWith("$type:") }.joinToString(",", "[", "]") {
                val id = it.substringAfter(':')
                """{"$field":{"title":"Title $id","ids":{"tmdb":$id}}}"""
            }
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (online) 200 else 503).message("fake")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()

    private val trakt = TraktClient(http, "http://trakt.test", "http://trakt.test")
    private val caller = object : TraktCaller {
        override suspend fun <T> authedCall(block: suspend (String) -> T): T = block("at")
    }
    private val store by lazy { WatchProgressStore(File(folder.root, "p.json"), http, trakt) }
    private val dir by lazy { File(folder.root, "sync") }
    private val main = ProfileStore.DEFAULT_PROFILE_ID

    private fun sync() = TvWatchlistSync(store, dir, trakt, caller) { "client" }
    private fun run() = runBlocking { sync().run() }
    private fun item(id: Int, type: String = "movie") = WatchlistItem(tmdbId = id, mediaType = type, title = "TV $id")
    private fun onTv() = store.getWatchlist().map { "${it.mediaType}:${it.tmdbId}" }.toSet()

    @Test fun theFirstSyncAddsTvOnlyTitlesToTraktAndKeepsABackup() {
        store.addToWatchlist(item(1))
        store.addToWatchlist(item(2))
        store.addToWatchlist(item(3, "tv"))
        onTrakt += listOf("movie:2", "movie:9")
        assertNotNull(run())
        val all = setOf("movie:1", "movie:2", "tv:3", "movie:9")
        assertEquals(all, onTrakt.toSet())
        assertEquals(all, onTv())
        assertEquals("titles already on Trakt are not sent", setOf("add movie:1", "add tv:3"), writes.toSet())
        val backup = File(dir, "watchlist_before_sync.json")
        assertEquals(setOf(1, 2, 3), WatchProgressStore.decodeWatchlistJson(backup.readText()).map { it.tmdbId }.toSet())
    }

    @Test fun laterSyncsFollowThePhone() {
        store.addToWatchlist(item(1))
        run()
        writes.clear()
        onTrakt -= "movie:1" // removed on the phone
        onTrakt += "tv:5" // added on the phone
        assertEquals(2, run())
        assertEquals(setOf("tv:5"), onTv())
        assertEquals("Title 5", store.getWatchlist().single().title)
        assertEquals("following the phone writes nothing", emptyList<String>(), writes)
        assertEquals(0, run())
    }

    @Test fun aTapOnTheTvReachesTrakt() {
        onTrakt += listOf("movie:1", "movie:2")
        run()
        assertEquals(false, sync().toggle(item(1), main))
        assertEquals(true, sync().toggle(item(7), main))
        assertEquals(setOf("movie:2", "movie:7"), onTv())
        assertNotNull(run())
        assertEquals(setOf("movie:2", "movie:7"), onTrakt.toSet())
        assertEquals("TV 7", store.getWatchlist().single { it.tmdbId == 7 }.title)
    }

    @Test fun offlineLosesNothing() {
        store.addToWatchlist(item(1))
        online = false
        assertNull(run())
        assertEquals(setOf("movie:1"), onTv())
        online = true
        onTrakt += "movie:2"
        assertNotNull(run())
        assertEquals(setOf("movie:1", "movie:2"), onTrakt.toSet())
        online = false
        sync().toggle(item(2), main)
        assertNull(run())
        assertEquals(setOf("movie:1"), onTv())
        online = true
        run()
        assertEquals(setOf("movie:1"), onTrakt.toSet())
    }

    @Test fun aTapDuringASyncIsKept() {
        onTrakt += listOf("movie:1", "movie:2")
        run()
        during = {
            during = {}
            sync().toggle(item(2), main)
            sync().toggle(item(8), main)
        }
        run()
        assertEquals(setOf("movie:1", "movie:8"), onTv())
        run()
        assertEquals(setOf("movie:1", "movie:8"), onTrakt.toSet())
    }

    @Test fun anotherProfileNeverReachesTrakt() {
        onTrakt += "movie:1"
        store.setActiveProfileId("kids")
        assertEquals(true, sync().toggle(item(4), "kids"))
        assertNull(run())
        assertEquals(0, requests)
        assertEquals(setOf("movie:4"), onTv())
        store.setActiveProfileId(main)
        run()
        assertEquals(setOf("movie:1"), onTrakt.toSet())
        assertEquals(setOf("movie:1"), onTv())
    }

    @Test fun aProfileSwitchDuringASyncLeavesBothListsAlone() {
        store.addToWatchlist(item(1))
        run()
        onTrakt += "movie:2"
        store.setActiveProfileId("kids")
        store.addToWatchlist(item(4))
        store.setActiveProfileId(main)
        during = {
            during = {}
            store.setActiveProfileId("kids")
        }
        assertNull(run())
        assertEquals(setOf("movie:4"), onTv())
        assertNull("a tap for a profile that is no longer active", sync().toggle(item(6), main))
        assertFalse("movie:4" in onTrakt)
        store.setActiveProfileId(main)
        assertEquals(setOf("movie:1"), onTv())
        run()
        assertTrue(onTrakt.toString(), "movie:6" !in onTrakt)
    }
}
