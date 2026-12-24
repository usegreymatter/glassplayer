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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A title removed in Kids mode stays off the TV although Trakt still holds it. */
class KidsWatchlistRemovalTest {
    @get:Rule val folder = TemporaryFolder()

    private val onTrakt = sortedSetOf<String>()
    private val writes = mutableListOf<String>()
    private var online = true

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val path = request.url.encodedPath
        val text = request.body?.let { b -> Buffer().also(b::writeTo).readUtf8() }.orEmpty()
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
    private lateinit var store: WatchProgressStore
    private val main = ProfileStore.DEFAULT_PROFILE_ID

    @Before fun setUp() {
        store = newStore()
    }

    private fun newStore() = WatchProgressStore(File(folder.root, "p.json"), http, trakt)
    private fun sync() = TvWatchlistSync(store, File(folder.root, "sync"), trakt, caller) { "client" }
    private fun run() = runBlocking { sync().run() }
    private fun item(id: Int, type: String = "movie") = WatchlistItem(tmdbId = id, mediaType = type, title = "TV $id")
    private fun kids(id: Int, type: String = "movie") = item(id, type).copy(localOnly = true)
    private fun onTv() = store.getWatchlist().map { "${it.mediaType}:${it.tmdbId}" }.toSet()

    /** A folder where the temporary file goes makes the save fail. Not empty, so the writer cannot delete it. */
    private fun blockWrites() = File(folder.root, "hub_watchlist.json.tmp").also { File(it, "x").mkdirs() }

    private fun seed() {
        onTrakt += listOf("movie:1", "movie:2", "tv:2")
        assertNotNull(run())
    }

    @Test fun aKidsRemovalSurvivesSyncRestartAndSignIn() {
        seed()
        assertEquals(false, sync().toggle(kids(2), main))
        run()
        store = newStore()
        run()
        assertTrue(sync().newSignIn { true })
        run() // the first sync of the new folder
        assertEquals("the show with the same id stays", setOf("movie:1", "tv:2"), onTv())
        assertEquals(setOf("movie:1", "movie:2", "tv:2"), onTrakt.toSet())
        assertEquals(emptyList<String>(), writes)
    }

    @Test fun anEarlierPendingAdultAddDoesNotBringTheTitleBack() {
        seed()
        online = false
        assertEquals(true, sync().toggle(item(7), main))
        assertEquals(false, sync().toggle(kids(7), main))
        online = true
        run()
        run()
        assertEquals("only the adult's add is sent", listOf("add movie:7"), writes)
        assertFalse("movie:7" in onTv())
    }

    @Test fun aFailedRemovalKeepsThePriorState() {
        seed()
        val blocker = blockWrites()
        assertNull(sync().toggle(kids(2), main))
        assertTrue("movie:2" in onTv())
        assertFalse(store.isKeptOut(2, "movie"))
        assertTrue(blocker.deleteRecursively())
        onTrakt -= "movie:2" // no marker: the TV still follows an adult's later removal and re-add
        run()
        onTrakt += "movie:2"
        run()
        assertTrue("movie:2" in onTv())
    }

    @Test fun aFailedReAddKeepsTheMarker() {
        seed()
        sync().toggle(kids(2), main)
        val blocker = blockWrites()
        assertNull(sync().toggle(item(2), main))
        assertTrue(store.isKeptOut(2, "movie"))
        assertTrue(blocker.deleteRecursively())
        store = newStore()
        run()
        assertFalse("movie:2" in onTv())
        assertEquals(emptyList<String>(), writes)
    }

    @Test fun anExplicitReAddClearsTheMarker() {
        seed()
        sync().toggle(kids(2), main)
        assertEquals(true, sync().toggle(item(2), main))
        assertFalse(store.isKeptOut(2, "movie"))
        store = newStore()
        run()
        assertTrue("movie:2" in onTv())
    }

    @Test fun anAdultRemovalLeavesNoMarker() {
        seed()
        assertEquals(false, sync().toggle(item(2), main))
        assertFalse(store.isKeptOut(2, "movie"))
        run()
        assertEquals(listOf("remove movie:2"), writes)
        onTrakt += "movie:2" // added again on the phone
        run()
        assertTrue("movie:2" in onTv())
    }
}
