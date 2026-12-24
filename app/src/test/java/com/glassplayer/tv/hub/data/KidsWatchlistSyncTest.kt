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

/** A title a Kids viewer saved stays on the TV for good, and a save that fails changes nothing. */
class KidsWatchlistSyncTest {
    @get:Rule val folder = TemporaryFolder()

    private val onTrakt = sortedSetOf<String>()
    private val writes = mutableListOf<String>()

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val path = request.url.encodedPath
        val text = request.body?.let { b -> Buffer().also(b::writeTo).readUtf8() }.orEmpty()
        var body = "{}"
        if (request.method == "POST") {
            val key = (if ("\"movies\"" in text) "movie:" else "tv:") + Regex("\"tmdb\":(\\d+)").find(text)!!.groupValues[1]
            if (path.endsWith("/remove")) onTrakt -= key else onTrakt += key
            writes += (if (path.endsWith("/remove")) "remove " else "add ") + key
        } else {
            val (type, field) = if (path.endsWith("/movies")) "movie" to "movie" else "tv" to "show"
            body = onTrakt.filter { it.startsWith("$type:") }.joinToString(",", "[", "]") {
                val id = it.substringAfter(':')
                """{"$field":{"title":"Title $id","ids":{"tmdb":$id}}}"""
            }
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fake")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()

    private val trakt = TraktClient(http, "http://trakt.test", "http://trakt.test")
    private val caller = object : TraktCaller {
        override suspend fun <T> authedCall(block: suspend (String) -> T): T = block("at")
    }
    private lateinit var store: WatchProgressStore

    @Before fun createStore() {
        store = newStore()
    }

    private val dir by lazy { File(folder.root, "sync") }
    private val main = ProfileStore.DEFAULT_PROFILE_ID
    private val saved by lazy { File(folder.root, "hub_watchlist.json") }

    private fun newStore() = WatchProgressStore(File(folder.root, "p.json"), http, trakt)
    private fun sync() = TvWatchlistSync(store, dir, trakt, caller) { "client" }
    private fun run() = runBlocking { sync().run() }
    private fun item(id: Int, type: String = "movie") = WatchlistItem(tmdbId = id, mediaType = type, title = "TV $id")
    private fun kids(id: Int, type: String = "movie") = item(id, type).copy(localOnly = true)
    private fun onTv() = store.getWatchlist().map { "${it.mediaType}:${it.tmdbId}" }.toSet()
    private fun marked(id: Int) = store.getWatchlist().single { it.tmdbId == id }.localOnly

    /** A non-empty directory in the temporary file's place: the save cannot be written. */
    private fun blockSaves(): File = File(folder.root, "hub_watchlist.json.tmp").also {
        assertTrue(it.mkdirs())
        File(it, "keep").writeText("x")
    }

    @Test fun aKidsAddSurvivesARestartAndANewSignInAndIsNeverSent() {
        assertEquals(true, sync().toggle(kids(1), main))
        assertEquals(true, sync().toggle(kids(2, "tv"), main))
        store = newStore()
        assertTrue(marked(1))
        assertTrue(sync().newSignIn { true })
        assertNotNull(run()) // the first sync of this login
        assertNotNull(run()) // and a later one
        assertEquals(emptyList<String>(), writes)
        assertEquals(setOf("movie:1", "tv:2"), onTv())
        assertTrue(marked(1))
    }

    @Test fun theFirstSyncSendsOnlyTheAdultTitles() {
        store.addToWatchlist(kids(1))
        store.addToWatchlist(item(2))
        onTrakt += "movie:9"
        assertNotNull(run())
        assertEquals(listOf("add movie:2"), writes)
        assertEquals(setOf("movie:1", "movie:2", "movie:9"), onTv())
    }

    @Test fun anAdultRemovalOfAKidsTitleStaysRemovedAndAnAdultAddSyncs() {
        sync().toggle(kids(1), main)
        onTrakt += "movie:1" // also saved from the phone
        assertNotNull(run())
        assertEquals(false, sync().toggle(item(1), main))
        assertNotNull(run())
        assertNotNull(run())
        assertEquals(emptySet<String>(), onTv())
        assertFalse("movie:1" in onTrakt)
        writes.clear()
        assertEquals(true, sync().toggle(item(1), main))
        assertFalse(marked(1))
        assertNotNull(run())
        assertEquals(listOf("add movie:1"), writes)
    }

    @Test fun aKidsRemovalIsNotSent() {
        onTrakt += "movie:1"
        assertNotNull(run())
        assertEquals(false, sync().toggle(kids(1), main))
        assertNotNull(run())
        assertEquals(emptyList<String>(), writes)
        assertTrue("movie:1" in onTrakt)
    }

    @Test fun aRefusedWriteChangesNothing() {
        assertNull(sync().toggle(kids(1), main) { false })
        assertFalse(saved.exists())
        assertEquals(emptySet<String>(), onTv())
        sync().toggle(item(2), main)
        assertNull(sync().toggle(item(2), main) { false })
        assertEquals(setOf("movie:2"), onTv())
    }

    @Test fun aSaveThatCannotBeWrittenKeepsTheOldFileAndRecordsNothing() {
        assertNotNull(run())
        store.addToWatchlist(item(1))
        val before = saved.readText()
        val block = blockSaves()
        assertFalse(store.addToWatchlist(item(2)))
        assertFalse(store.removeFromWatchlist(1, "movie"))
        assertNull(sync().toggle(item(3), main))
        assertNull(sync().toggle(item(1), main))
        assertEquals(before, saved.readText())
        assertEquals(setOf("movie:1"), onTv())
        assertTrue(block.deleteRecursively())
        assertNotNull(run())
        assertEquals("no tap was recorded for a failed save", emptyList<String>(), writes)
    }

    @Test fun aFailedRenameNeverOverwritesTheTargetDirectly() {
        store.addToWatchlist(item(1))
        assertTrue(saved.delete())
        assertTrue(saved.mkdirs())
        File(saved, "keep").writeText("x")
        assertFalse(store.addToWatchlist(item(2)))
        assertTrue(saved.isDirectory)
        assertEquals(setOf("movie:1"), onTv())
        assertFalse(File(folder.root, "hub_watchlist.json.tmp").exists())
    }

    @Test fun olderFilesReadAsNotMarkedAndAdultEntriesAreWrittenAsBefore() {
        val old = """[{"tmdbId":1,"mediaType":"movie","title":"A","posterPath":null,"year":"2001","addedAt":5}]"""
        val read = WatchProgressStore.decodeWatchlistJson(old)
        assertFalse(read.single().localOnly)
        assertEquals(old, WatchProgressStore.encodeWatchlistJson(read))
        val kept = WatchProgressStore.encodeWatchlistJson(listOf(read.single().copy(localOnly = true)))
        assertTrue(WatchProgressStore.decodeWatchlistJson(kept).single().localOnly)
    }
}
