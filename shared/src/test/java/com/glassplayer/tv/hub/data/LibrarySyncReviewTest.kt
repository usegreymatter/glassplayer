package com.glassplayer.tv.hub.data

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Review findings: a newer unlinked tap replaces a waiting one, and a failed token refresh drops no tap. */
class LibrarySyncReviewTest {
    @get:Rule val folder = TemporaryFolder()
    private val trakt = FakeTrakt()

    /** Runs on the network thread, while a request is under way. */
    private var during: (Request) -> Unit = {}
    private var refreshCode = 200
    /** Watchlist writes carrying this access token are answered with 401. */
    private var rejected: String? = null
    private var tokens = goodTokens()

    private val client = TraktClient(
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            during(request)
            when {
                request.url.encodedPath == "/oauth/token" -> reply(
                    request, refreshCode,
                    if (refreshCode == 200) """{"access_token":"fresh","refresh_token":"next","expires_in":7776000}""" else ""
                )
                request.method != "GET" && request.header("Authorization") == "Bearer $rejected" -> reply(request, 401, "")
                else -> trakt.intercept(chain)
            }
        }.build(),
        "http://trakt.test", "http://trakt.test"
    )

    private val session = TraktSession(client, object : TraktTokenStore {
        override fun load() = tokens
        override fun save(tokens: TraktTokens) { this@LibrarySyncReviewTest.tokens = tokens }
        override fun clear() = Unit
    }, clientId = { "client" })

    @After fun nothingForbiddenWasSent() = assertEquals(emptyList<String>(), trakt.forbidden)

    private fun goodTokens() = TraktTokens("access", "refresh", Long.MAX_VALUE / 2)

    private fun reply(request: Request, code: Int, body: String) = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(code).message("fake")
        .body(body.toResponseBody("application/json".toMediaType())).build()

    private fun open(linked: String? = "main") = LibrarySync(
        profileId = "main", linkedProfileId = linked, dir = folder.root,
        trakt = client, session = session, clientId = "client"
    )

    private fun LibrarySync.syncNow() = runBlocking { sync() }

    private fun start(vararg keys: String): LibrarySync {
        folder.root.listFiles()!!.forEach { it.deleteRecursively() }
        trakt.reset()
        tokens = goodTokens()
        refreshCode = 200
        rejected = null
        trakt.watchlist += keys
        return open().also { assertTrue(it.syncNow()) }
    }

    @Test fun anUnlinkedAddCancelsAWaitingRemove() {
        val s = start("movie:1", "movie:2")
        s.tapRemove("movie", 1)
        open(linked = null).tapAdd("movie", 1)
        assertEquals(setOf("movie:1", "movie:2"), s.watchlist())
        assertTrue(s.syncNow())
        assertEquals(setOf("movie:1", "movie:2"), trakt.watchlist)
    }

    @Test fun anUnlinkedRemoveCancelsAWaitingAdd() {
        val s = start("movie:1")
        s.tapAdd("movie", 3)
        open(linked = null).tapRemove("movie", 3)
        assertEquals(setOf("movie:1"), s.watchlist())
        assertTrue(s.syncNow())
        assertEquals(setOf("movie:1"), trakt.watchlist)
    }

    @Test fun aCrashBetweenTheTwoWritesNeverKeepsTheOlderTap() {
        for (olderIsAdd in listOf(false, true)) {
            val s = start("movie:1")
            val id = if (olderIsAdd) 3 else 1
            if (olderIsAdd) s.tapAdd("movie", id) else s.tapRemove("movie", id)
            // A folder where the copy belongs makes writing the copy fail.
            val copy = File(folder.root, "profile-main/watchlist.json")
            assertTrue(copy.delete() && copy.mkdirs())
            File(copy, "block").writeText("x")
            val other = open(linked = null)
            val newer = runCatching { if (olderIsAdd) other.tapRemove("movie", id) else other.tapAdd("movie", id) }
            assertTrue("setup: the copy write must fail", newer.isFailure)
            copy.deleteRecursively()
            assertTrue(open().syncNow())
            assertEquals("older add=$olderIsAdd", setOf("movie:1"), trakt.watchlist)
        }
    }

    @Test(timeout = 20_000) fun aTapCancelledWhileBeingSentDoesNotOverwriteTheNewerCopy() {
        val s = start("movie:1")
        s.tapAdd("movie", 3)
        during = {
            if (it.url.encodedPath == "/sync/watchlist") {
                during = {}
                open(linked = null).tapRemove("movie", 3)
                trakt.failure = "movies fail" // the pull fails, so the copy stays as it was left
            }
        }
        assertFalse(s.syncNow())
        assertEquals(setOf("movie:1"), s.watchlist())
    }

    @Test fun aFailedTokenRefreshKeepsEveryTap() {
        for (code in listOf(404, 422)) for (expired in listOf(true, false)) {
            val case = "refresh $code, expired=$expired"
            val s = start("movie:1", "movie:2")
            s.tapRemove("movie", 2)
            s.tapAdd("movie", 5)
            // Either the token is about to expire, or the watchlist request itself answers 401.
            if (expired) tokens = TraktTokens("access", "refresh", 0L) else rejected = "access"
            refreshCode = code
            assertFalse(case, s.syncNow())
            assertEquals(case, setOf("movie:1", "movie:5"), s.watchlist())
            assertEquals(case, setOf("movie:1", "movie:2"), trakt.watchlist)
            refreshCode = 200
            assertTrue(case, s.syncNow())
            assertEquals(case, setOf("movie:1", "movie:5"), trakt.watchlist)
        }
    }
}
