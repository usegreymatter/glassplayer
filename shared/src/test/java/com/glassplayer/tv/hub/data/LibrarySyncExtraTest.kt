package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What [TraktDataSafetyTest] does not cover: taps during a sync, refused taps, unlinked profiles, empty replies. */
class LibrarySyncExtraTest {
    @get:Rule val folder = TemporaryFolder()
    private val trakt = FakeTrakt()

    /** Runs on the network thread, while a request is under way. */
    private var during: (Request) -> Unit = {}
    private var refusedId: Int? = null
    private var refusedCode = 404
    private var refusals = 0

    private val client = TraktClient(
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            during(request)
            val text = request.body?.let { b -> Buffer().also(b::writeTo).readUtf8() }.orEmpty()
            if (refusedId != null && Regex("\"tmdb\":$refusedId\\b").containsMatchIn(text)) {
                refusals++
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(refusedCode).message("refused")
                    .body("".toResponseBody("application/json".toMediaType())).build()
            } else {
                trakt.intercept(chain)
            }
        }.build(),
        "http://trakt.test", "http://trakt.test"
    )

    @After fun nothingForbiddenWasSent() = assertEquals(emptyList<String>(), trakt.forbidden)

    private fun open(profile: String = "main", linked: String? = "main") = LibrarySync(
        profileId = profile, linkedProfileId = linked, dir = folder.root,
        trakt = client, session = trakt.session, clientId = "client"
    )

    private fun LibrarySync.syncNow() = runBlocking { sync() }

    private fun writes() = trakt.requests.filterNot { it.startsWith("GET") }

    // A tap must never wait for the network either: a lock held during a request makes this time out.
    @Test(timeout = 20_000) fun tapsMadeDuringASyncAreKept() {
        trakt.watchlist += listOf("movie:1", "movie:2")
        val s = open()
        s.syncNow()
        s.tapRemove("movie", 1)
        during = {
            if (it.url.encodedPath.endsWith("/watchlist/remove")) {
                during = {}
                s.tapAdd("movie", 5)
                s.tapRemove("movie", 2)
            }
        }
        s.syncNow()
        s.syncNow()
        assertEquals(setOf("movie:5"), trakt.watchlist)
        assertEquals(setOf("movie:5"), s.watchlist())
    }

    @Test(timeout = 20_000) fun addingATitleBackDuringItsOwnRemovalWins() {
        trakt.watchlist += "movie:1"
        val s = open()
        s.syncNow()
        s.tapRemove("movie", 1)
        during = {
            if (it.url.encodedPath.endsWith("/watchlist/remove")) {
                during = {}
                open().tapAdd("movie", 1) // another screen, same files
            }
        }
        s.syncNow()
        assertEquals(setOf("movie:1"), s.watchlist())
        s.syncNow()
        assertEquals(setOf("movie:1"), trakt.watchlist)
    }

    @Test fun aTapTraktRefusesForGoodIsDroppedAndTheRestGoOut() {
        for (code in listOf(400, 404, 422)) {
            folder.root.listFiles()!!.forEach { it.deleteRecursively() }
            trakt.reset()
            refusals = 0
            refusedId = 2
            refusedCode = code
            trakt.watchlist += listOf("movie:1", "movie:2")
            val s = open()
            s.syncNow()
            s.tapRemove("movie", 2)
            s.tapAdd("movie", 5)
            assertTrue("$code", s.syncNow())
            s.syncNow()
            assertEquals("$code", setOf("movie:1", "movie:2", "movie:5"), trakt.watchlist)
            assertEquals("$code", trakt.watchlist, s.watchlist())
            assertEquals("$code: sent once, then dropped", 1, refusals)
        }
    }

    @Test fun aTemporaryRefusalKeepsTheTap() {
        for (code in listOf(403, 420, 423, 429, 500, 503)) {
            folder.root.listFiles()!!.forEach { it.deleteRecursively() }
            trakt.reset()
            refusedId = 2
            refusedCode = code
            trakt.watchlist += listOf("movie:1", "movie:2")
            val s = open()
            s.syncNow()
            s.tapRemove("movie", 2)
            assertFalse("$code reported success", s.syncNow())
            assertEquals("$code", setOf("movie:1"), s.watchlist())
            refusedId = null
            assertTrue("$code", open().syncNow())
            assertEquals("$code", setOf("movie:1"), trakt.watchlist)
        }
    }

    @Test fun tapsOfAnUnlinkedProfileAreNeverSentLater() {
        val all = setOf("movie:1", "movie:2")
        trakt.watchlist += all
        val kids = open("kids")
        kids.tapAdd("movie", 8)
        assertEquals(setOf("movie:8"), open("kids").watchlist())
        kids.tapRemove("movie", 8)
        kids.tapRemove("movie", 1)
        kids.tapAdd("movie", 9)
        assertEquals(setOf("movie:9"), open("kids").watchlist())
        open("kids", linked = "kids").syncNow()
        assertEquals(emptyList<String>(), writes())
        assertEquals(all, trakt.watchlist)
    }

    @Test fun anEmptyApiReplyKeepsTheSavedWatchlist() {
        trakt.watchlist += listOf("movie:1", "movie:2")
        val s = open()
        assertTrue(s.syncNow())
        trakt.failure = "says empty"
        assertFalse("an empty reply must not report success", s.syncNow())
        assertEquals(setOf("movie:1", "movie:2"), s.watchlist())
        assertEquals("the copy file must stay intact", setOf("movie:1", "movie:2"), open().watchlist())
        // An empty reply is legitimate once the saved copy itself is empty.
        trakt.failure = null
        trakt.watchlist.clear()
        s.tapRemove("movie", 1)
        s.tapRemove("movie", 2)
        assertTrue(s.syncNow())
        assertEquals(emptySet<String>(), s.watchlist())
        trakt.failure = "says empty"
        assertTrue("an already empty list stays empty", s.syncNow())
    }

    @Test fun repeatedEmptyRepliesNeverWipeTheSavedCopy() {
        trakt.watchlist += listOf("tv:3", "movie:7")
        val s = open()
        assertTrue(s.syncNow())
        repeat(3) {
            trakt.failure = "says empty"
            assertFalse(s.syncNow())
            assertEquals(setOf("tv:3", "movie:7"), open().watchlist())
        }
        trakt.failure = null
        assertTrue(s.syncNow())
        assertEquals(setOf("tv:3", "movie:7"), s.watchlist())
    }

    @Test fun removingTheLastTitleByTapStillClearsTheList() {
        trakt.watchlist += "movie:1"
        val s = open()
        assertTrue(s.syncNow())
        s.tapRemove("movie", 1)
        trakt.failure = "says empty"
        assertTrue("an accepted last remove is not mistaken for a lost reply", s.syncNow())
        assertEquals(emptySet<String>(), s.watchlist())
        assertEquals(emptySet<String>(), trakt.watchlist)
    }

    @Test(timeout = 20_000) fun aCancelledSyncStopsAndKeepsTheTap() {
        trakt.watchlist += listOf("movie:1", "movie:2")
        val s = open()
        s.syncNow()
        s.tapRemove("movie", 2)
        var result: Boolean? = null
        runBlocking {
            val job = launch(start = CoroutineStart.LAZY) { result = s.sync() }
            during = { job.cancel() }
            job.join()
        }
        during = {}
        assertNull("a cancelled sync must not finish normally", result)
        assertEquals(setOf("movie:1"), open().watchlist())
        assertTrue(open().syncNow())
        assertEquals(setOf("movie:1"), trakt.watchlist)
    }
}
