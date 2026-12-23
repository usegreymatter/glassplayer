package com.glassplayer.tv.hub.data

import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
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

/** The sync state belongs to one login: a sync for the previous account can never touch the next one. */
class TvWatchlistSyncAccountTest {
    @get:Rule val folder = TemporaryFolder()

    /** One list per login, chosen by the token of the request, as on the real service. */
    private val lists = mutableMapOf<String, MutableSet<String>>()
    private val writes = mutableListOf<String>()
    @Volatile private var generation = 0L
    private var online = true
    private var during: (String) -> Unit = {}

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val path = request.url.encodedPath
        val text = request.body?.let { b -> Buffer().also(b::writeTo).readUtf8() }.orEmpty()
        val login = request.header("Authorization")!!.removePrefix("Bearer ")
        during(path)
        val list = lists.getOrPut(login) { sortedSetOf() }
        var body = "{}"
        if (online && request.method == "POST") {
            val key = (if ("\"movies\"" in text) "movie:" else "tv:") + Regex("\"tmdb\":(\\d+)").find(text)!!.groupValues[1]
            if (path.endsWith("/remove")) list -= key else list += key
            writes += login + (if (path.endsWith("/remove")) " remove " else " add ") + key
        } else if (online) {
            val (type, field) = if (path.endsWith("/movies")) "movie" to "movie" else "tv" to "show"
            body = list.filter { it.startsWith("$type:") }.joinToString(",", "[", "]") {
                val id = it.substringAfter(':')
                """{"$field":{"title":"Title $id","ids":{"tmdb":$id}}}"""
            }
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (online) 200 else 503).message("fake")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()

    private val trakt = TraktClient(http, "http://trakt.test", "http://trakt.test")
    private val caller = object : TraktCaller {
        override suspend fun <T> authedCall(block: suspend (String) -> T): T = block("login$generation")
    }
    private val store by lazy { WatchProgressStore(File(folder.root, "p.json"), http, trakt) }
    private val dir by lazy { File(folder.root, "sync") }
    private val main = ProfileStore.DEFAULT_PROFILE_ID

    private fun sync() = TvWatchlistSync(store, dir, trakt, caller, { generation }) { "client" }
    private fun run() = runBlocking { sync().run() }
    private fun item(id: Int, type: String = "movie") = WatchlistItem(tmdbId = id, mediaType = type, title = "TV $id")
    private fun onTv() = store.getWatchlist().map { "${it.mediaType}:${it.tmdbId}" }.toSet()
    private fun ids(file: File) = WatchProgressStore.decodeWatchlistJson(file.readText()).map { it.tmdbId }.toSet()

    /** A sign-in to an account whose list is [list]. */
    private fun signIn(vararg list: String) {
        lists["login${generation + 1}"] = list.toSortedSet()
        assertTrue(sync().newSignIn { generation++; true })
    }

    /** Account A knows titles 1 to 3; the removals of [ids] are still waiting. */
    private fun accountAWithUnsentRemovals(vararg ids: Int) {
        (1..3).forEach { store.addToWatchlist(item(it)) }
        assertNotNull(run())
        online = false
        ids.forEach { sync().toggle(item(it), main) }
        assertNull(run())
        online = true
        writes.clear()
    }

    @Test fun anotherAccountStartsWithAFreshFirstSync() {
        accountAWithUnsentRemovals(1)
        signIn("movie:1")
        assertNotNull(run())
        assertEquals("nothing is removed from B", setOf("login1 add movie:2", "login1 add movie:3"), writes.toSet())
        assertEquals(setOf("movie:1", "movie:2", "movie:3"), lists["login1"])
        assertEquals(setOf("movie:1", "movie:2", "movie:3"), onTv())
        assertEquals("A's backup is kept", setOf(1, 2, 3), ids(File(dir, "watchlist_before_sync.json")))
        assertEquals(setOf(2, 3), ids(File(dir, "link-1/watchlist_before_sync.json")))
    }

    /** What is left when an old sync finishes writing its file just after the new sign-in. */
    @Test fun aLateFileOfTheOldAccountIsNeverSentToTheNewOne() {
        accountAWithUnsentRemovals(1, 2)
        val late = dir.walk().single { it.name == "taps.json" }
        val text = late.readText()
        assertTrue(text, "movie:2" in text)
        signIn("movie:1", "movie:2")
        late.parentFile!!.mkdirs()
        late.writeText(text)
        assertNotNull(run())
        assertEquals(setOf("movie:1", "movie:2", "movie:3"), lists["login1"])
        assertFalse(writes.toString(), writes.any { "login1 remove" in it })
    }

    @Test fun aRunningSyncStopsAtASignIn() {
        accountAWithUnsentRemovals(1, 2)
        during = {
            during = {}
            signIn("movie:1", "movie:2")
        }
        assertNull(run())
        assertEquals("only the request already under way, to A", listOf("login0 remove movie:1"), writes)
        assertNotNull(run())
        assertFalse(writes.toString(), writes.any { "login1 remove" in it })
    }

    @Test fun aRunningSyncNeverDropsATapMadeForTheNewAccount() {
        accountAWithUnsentRemovals(1)
        during = {
            during = {}
            signIn("movie:1", "movie:2", "movie:3")
            assertEquals(true, sync().toggle(item(1), main))
            assertEquals(false, sync().toggle(item(1), main)) // the same word as A's waiting tap
        }
        assertNull(run())
        assertNotNull(run())
        assertEquals(setOf("movie:2", "movie:3"), lists["login1"])
        assertEquals(setOf("movie:2", "movie:3"), onTv())
    }

    @Test fun aTapFromBeforeTheSignInIsNeverRecordedForTheNewAccount() {
        store.addToWatchlist(item(1))
        assertNotNull(run())
        val atTap = generation // A taps remove; the write runs only after B has signed in
        signIn("movie:1")

        assertEquals(false, sync().toggle(item(1), main, atTap))
        assertEquals(emptySet<String>(), onTv())
        assertNotNull(run())

        assertEquals(setOf("movie:1"), lists["login1"])
        assertEquals(setOf("movie:1"), onTv())
        assertFalse(writes.toString(), writes.any { "login1 remove" in it })
    }

    @Test fun anAddFromBeforeTheSignInNeverReachesTheNewAccount() {
        val atTap = generation // A taps add; the write runs after B signed in, before B's first sync
        signIn("movie:1")

        assertNull(sync().toggle(item(2), main, atTap))
        assertNotNull(run())

        assertEquals(setOf("movie:1"), lists["login1"])
        assertEquals(setOf("movie:1"), onTv())
        assertEquals(emptyList<String>(), writes)
    }

    @Test fun aTapOnOneStoreNeverLandsInTheFolderAnotherIsSigningIn() {
        store.addToWatchlist(item(1))
        assertNotNull(run())
        // A second ViewModel: its own store over the same files.
        val other = WatchProgressStore(File(folder.root, "p.json"), http, trakt)
        val otherSync = TvWatchlistSync(other, dir, trakt, caller, { generation }) { "client" }
        lists["login1"] = sortedSetOf("movie:1")
        val atTap = generation
        val saving = CountDownLatch(1)
        val release = CountDownLatch(1)
        val signIn = thread {
            otherSync.newSignIn {
                saving.countDown() // the new folder exists, the generation has not moved yet
                release.await(10, TimeUnit.SECONDS)
                generation++
                true
            }
        }
        assertTrue(saving.await(10, TimeUnit.SECONDS))
        val tap = thread { sync().toggle(item(1), main, atTap) }
        tap.join(500) // it has to wait for the sign-in
        release.countDown()
        signIn.join(10_000)
        tap.join(10_000)

        assertNotNull(run())
        assertEquals(setOf("movie:1"), lists["login1"])
        assertFalse(writes.toString(), writes.any { "login1 remove" in it })
    }

    @Test fun aSyncAskedForByADeadLoginSendsNothing() {
        store.addToWatchlist(item(1))
        val atTap = generation // the follow-up of A's tap starts only after B signed in
        signIn("movie:9")
        var requests = 0
        during = { requests++ }

        assertNull(runBlocking { sync().run(atTap) })

        assertEquals(0, requests)
        assertEquals(setOf("movie:1"), onTv())
    }

    @Test fun aRefusedOrFailedSignInChangesNothing() {
        accountAWithUnsentRemovals(1)
        val before = dir.walk().map { it.path }.toSet()
        assertFalse(sync().newSignIn { false })
        try {
            sync().newSignIn { throw IOException("disk full") }
        } catch (e: IOException) {
            assertEquals("disk full", e.message)
        }
        assertEquals(before, dir.walk().map { it.path }.toSet())
        assertNotNull(run())
        assertEquals("the waiting tap still goes out", listOf("login0 remove movie:1"), writes)
    }

    @Test fun everySignInGetsItsOwnFolder() {
        accountAWithUnsentRemovals(1)
        repeat(11) { signIn("movie:1") } // past 9, so names are compared as numbers
        assertNotNull(run())
        assertTrue(File(dir, "link-11/watchlist_before_sync.json").isFile)
        assertTrue("movie:1" in lists.getValue("login11"))
    }

    @Test fun aTitleTraktCannotHoldStaysOnTheTv() {
        store.addToWatchlist(item(5, "collection"))
        store.addToWatchlist(item(6))
        assertNotNull(run())
        assertNotNull(run())
        assertEquals(setOf("collection:5", "movie:6"), onTv())
        assertEquals(listOf("login0 add movie:6"), writes)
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
