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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The sync state belongs to one login: a new sign-in starts from a fresh first sync. */
class TvWatchlistSyncAccountTest {
    @get:Rule val folder = TemporaryFolder()

    private val onTrakt = sortedSetOf<String>() // the list of the account that is signed in
    private val writes = mutableListOf<String>()
    private var generation = 0L
    private var online = true
    private var during: () -> Unit = {}

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val path = request.url.encodedPath
        val text = request.body?.let { b -> Buffer().also(b::writeTo).readUtf8() }.orEmpty()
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

    private fun sync() = TvWatchlistSync(store, dir, trakt, caller, { generation }) { "client" }
    private fun run() = runBlocking { sync().run() }
    private fun item(id: Int) = WatchlistItem(tmdbId = id, mediaType = "movie", title = "TV $id")
    private fun onTv() = store.getWatchlist().map { "${it.mediaType}:${it.tmdbId}" }.toSet()
    private fun ids(file: File) = WatchProgressStore.decodeWatchlistJson(file.readText()).map { it.tmdbId }.toSet()

    /** A sign-in to the account whose list is [list]. */
    private fun signIn(vararg list: String) {
        sync().newSignIn { generation++ }
        onTrakt.clear()
        onTrakt += list
    }

    @Test fun anotherAccountStartsWithAFreshFirstSync() {
        store.addToWatchlist(item(1))
        store.addToWatchlist(item(2))
        assertNotNull(run()) // account A
        online = false
        sync().toggle(item(1), main) // a removal that stays unsent
        assertNull(run())
        writes.clear()
        signIn("movie:1") // account B: has the removed title, lacks movie:2
        online = true
        assertNotNull(run())
        assertEquals(setOf("movie:1", "movie:2"), onTrakt.toSet())
        assertEquals("nothing is removed from B", listOf("add movie:2"), writes)
        assertEquals(setOf("movie:1", "movie:2"), onTv())
        val old = dir.listFiles()!!.single { it.name.matches(Regex("watchlist_before_sync\\.\\d+\\.json")) }
        assertEquals(setOf(1, 2), ids(old))
        assertEquals(setOf(2), ids(File(dir, "watchlist_before_sync.json")))
    }

    @Test fun aSignInDuringARunLeavesTheTvListAlone() {
        store.addToWatchlist(item(1))
        assertNotNull(run())
        during = {
            during = {}
            signIn("movie:9")
        }
        assertNull(run())
        assertEquals(setOf("movie:1"), onTv())
    }

    @Test fun theHubStoresALoginOnlyThroughANewSignIn() {
        val rel = "java/com/glassplayer/tv/hub/ui/HubViewModelTrakt.kt"
        val source = listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.isFile }.readText()
        assertTrue(Regex("watchlistSync\\.newSignIn\\s*\\{\\s*traktLogin\\.saveSignIn\\(").containsMatchIn(source))
        assertEquals(1, Regex("saveSignIn\\(").findAll(source).count())
    }
}
