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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Two first syncs at once: the late one must not replace the backup of the original TV list. */
class TvWatchlistSyncFirstRunTest {
    @get:Rule val folder = TemporaryFolder()

    private val onTrakt = sortedSetOf<String>()
    private val refused = "movie:1"
    private var during: () -> Unit = {}

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val path = request.url.encodedPath
        val text = request.body?.let { b -> Buffer().also(b::writeTo).readUtf8() }.orEmpty()
        var code = 200
        var body = "{}"
        if (request.method == "POST") {
            val key = (if ("\"movies\"" in text) "movie:" else "tv:") + Regex("\"tmdb\":(\\d+)").find(text)!!.groupValues[1]
            if (path.endsWith("/remove")) onTrakt -= key else if (key == refused) code = 404 else onTrakt += key
        } else {
            val (type, field) = if (path.endsWith("/movies")) "movie" to "movie" else "tv" to "show"
            body = onTrakt.filter { it.startsWith("$type:") }.joinToString(",", "[", "]") {
                val id = it.substringAfter(':')
                """{"$field":{"title":"Title $id","ids":{"tmdb":$id}}}"""
            }
        }
        // Runs after the reply is built, so the caller of this request gets the list as it was before.
        during()
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fake")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()

    private val trakt = TraktClient(http, "http://trakt.test", "http://trakt.test")
    private val caller = object : TraktCaller {
        override suspend fun <T> authedCall(block: suspend (String) -> T): T = block("at")
    }
    private val store by lazy { WatchProgressStore(File(folder.root, "p.json"), http, trakt) }
    private val dir by lazy { File(folder.root, "sync") }

    private fun run() = runBlocking { TvWatchlistSync(store, dir, trakt, caller) { "client" }.run() }
    private fun item(id: Int) = WatchlistItem(tmdbId = id, mediaType = "movie", title = "TV $id")

    @Test fun aSecondFirstSyncDoesNotOverwriteTheBackup() {
        store.addToWatchlist(item(1))
        store.addToWatchlist(item(2))
        var other: Int? = null
        during = {
            during = {}
            other = run() // the whole first sync, while the outer run waits for its pull
        }
        assertNotNull(run())
        assertNotNull("the inner run finished", other)
        assertEquals("the refused title left the TV", listOf(2), store.getWatchlist().map { it.tmdbId })
        val backup = File(dir, "watchlist_before_sync.json")
        assertEquals(setOf(1, 2), WatchProgressStore.decodeWatchlistJson(backup.readText()).map { it.tmdbId }.toSet())
    }
}
