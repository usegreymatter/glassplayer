package com.glassplayer.tv.hub.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TraktSessionTest {
    @get:Rule val limit: Timeout = Timeout.seconds(30)

    private class Store(private var tokens: TraktTokens?) : TraktTokenStore {
        @Synchronized override fun load() = tokens
        @Synchronized override fun save(tokens: TraktTokens) { this.tokens = tokens }
        @Synchronized override fun clear() { tokens = null }
    }

    private val auth = MockWebServer()
    private val api = MockWebServer()
    private val now = 1_000L
    private val renewed = """{"access_token":"a2","refresh_token":"r2","expires_in":7776000}"""

    @Before fun up() { auth.start(); api.start() }
    @After fun down() { auth.shutdown(); api.shutdown() }

    private fun reply(body: String = "[]", code: Int = 200) = MockResponse().setResponseCode(code).setBody(body)
    private fun MockWebServer.route(handler: (RecordedRequest) -> MockResponse) {
        dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = handler(request) }
    }
    private fun MockWebServer.base() = url("/").toString().trimEnd('/')
    private val client by lazy { TraktClient(baseUrl = api.base(), authBaseUrl = auth.base()) }
    private fun fresh() = Store(TraktTokens("a1", "r1", 10_000_000_000L))
    private fun session(store: TraktTokenStore, secret: String? = null) =
        TraktSession(client, store, clientId = { "cid" }, clientSecret = { secret }, now = { now })
    private suspend fun TraktSession.pull() = authedCall { client.pullPlaybackProgress("cid", it) }

    @Test fun validTokenIsUsedAsIs() = runBlocking {
        api.route { reply() }
        session(fresh()).pull()
        assertEquals("Bearer a1", api.takeRequest().getHeader("Authorization"))
        assertEquals(0, auth.requestCount)
    }

    @Test fun noTokensMeansSignedOutAndTokensNeverPrint() = runBlocking {
        var ran = false
        val e = runCatching { session(Store(null)).authedCall { ran = true } }.exceptionOrNull()
        assertTrue("expected TraktSignedOutException, got $e", e is TraktSignedOutException)
        assertFalse("block must not run", ran)
        val text = TraktTokens("secretA", "secretR", 1L).toString()
        assertFalse("toString reveals a token", text.contains("secretA") || text.contains("secretR"))
    }

    @Test fun expiringTokenIsRenewedFirst() = runBlocking {
        for (secret in listOf(null, "sss")) {
            auth.route { reply(renewed) }
            api.route { reply() }
            val store = Store(TraktTokens("a1", "r1", now + 299_000L))
            session(store, secret).pull()
            assertEquals("Bearer a2", api.takeRequest().getHeader("Authorization"))
            val sent = JSONObject(auth.takeRequest().body.readUtf8())
            assertEquals("r1", sent.getString("refresh_token"))
            assertEquals("cid", sent.getString("client_id"))
            assertEquals(secret ?: "", sent.optString("client_secret"))
            assertEquals("r2", store.load()?.refreshToken)
            assertEquals(now + 7_776_000_000L, store.load()?.expiresAtMs)
        }
    }

    @Test fun rejectedTokenIsRenewedOnceAndRetriedOnce() = runBlocking {
        auth.route { reply(renewed) }
        api.route { if (it.getHeader("Authorization") == "Bearer a1") reply(code = 401) else reply() }
        session(fresh()).pull()
        assertEquals(1, auth.requestCount)
        assertEquals(2, api.requestCount)
    }

    @Test fun secondRejectionReachesTheCaller() = runBlocking {
        auth.route { reply(renewed) }
        api.route { reply(code = 401) }
        val store = fresh()
        val e = runCatching { session(store).pull() }.exceptionOrNull()
        assertEquals("expected TraktException 401, got $e", 401, (e as? TraktException)?.httpCode)
        assertEquals("renew exactly once", 1, auth.requestCount)
        assertEquals("two attempts only", 2, api.requestCount)
        assertEquals("tokens must be kept", "r2", store.load()?.refreshToken)
        api.route { reply(code = 500) }
        val other = runCatching { session(store).pull() }.exceptionOrNull()
        assertEquals(500, (other as? TraktException)?.httpCode)
        assertEquals("a 500 must not renew", 1, auth.requestCount)
    }

    @Test fun concurrentRejectionsRenewExactlyOnce() = runBlocking {
        val rejected = CountDownLatch(3)
        auth.route { reply(renewed) }
        api.route {
            if (it.getHeader("Authorization") == "Bearer a1") {
                rejected.countDown(); rejected.await(5, TimeUnit.SECONDS); reply(code = 401)
            } else reply()
        }
        val session = session(fresh())
        List(3) { async(Dispatchers.IO) { session.pull() } }.awaitAll()
        assertEquals("a refresh token works only once", 1, auth.requestCount)
    }

    @Test fun refusedRenewalSignsOut() = runBlocking {
        for (status in listOf(400, 401)) {
            api.route { reply(code = 401) }
            auth.route { reply("""{"error":"invalid_grant"}""", status) }
            val store = fresh()
            val e = runCatching { session(store).pull() }.exceptionOrNull()
            assertTrue("HTTP $status: expected TraktSignedOutException, got $e", e is TraktSignedOutException)
            assertNull("tokens must be cleared", store.load())
        }
    }

    @Test fun temporaryRenewalFailureKeepsTokens() = runBlocking {
        api.route { reply(code = 401) }
        for (answer in listOf(reply(code = 503), MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))) {
            auth.route { answer }
            val store = fresh()
            val e = runCatching { session(store).pull() }.exceptionOrNull()
            assertNotNull("the failure must reach the caller", e)
            assertFalse("a temporary failure is not a sign-out", e is TraktSignedOutException)
            assertEquals("r1", store.load()?.refreshToken)
        }
    }

    @Test fun exclusiveWaitsForARenewal() = runBlocking {
        val sent = CountDownLatch(1)
        val answer = CountDownLatch(1)
        api.route { reply() }
        auth.route { sent.countDown(); answer.await(5, TimeUnit.SECONDS); reply(renewed) }
        val store = Store(TraktTokens("a1", "r1", now))
        val session = session(store)
        val caller = launch(Dispatchers.IO) { runCatching { session.pull() } }
        assertTrue(sent.await(5, TimeUnit.SECONDS))
        val signOut = async(Dispatchers.IO) { session.exclusive { store.clear(); "done" } }
        kotlinx.coroutines.delay(300)
        assertFalse("exclusive must wait for the renewal", signOut.isCompleted)
        answer.countDown()
        assertEquals("done", signOut.await())
        caller.join()
        assertNull("the renewal wrote tokens after exclusive", store.load())
    }

    @Test fun scrobbleReportsOnlyA401() = runBlocking {
        val entry = WatchProgressEntry(tmdbId = 603, mediaType = "movie", title = "x", positionMs = 1L, durationMs = 2L)
        api.route { reply("{}", 201) }
        assertTrue(client.scrobble("pause", entry, "cid", "a1"))
        api.route { reply(code = 500) }
        assertFalse("other failures still return false", client.scrobble("pause", entry, "cid", "a1"))
        api.route { reply(code = 401) }
        val e = runCatching { client.scrobble("pause", entry, "cid", "a1") }.exceptionOrNull()
        assertEquals("a 401 must be thrown, got $e", 401, (e as? TraktException)?.httpCode)
    }

    @Test fun cancelledCallerStillStoresTheNewTokens() = runBlocking {
        val sent = CountDownLatch(1)
        val answer = CountDownLatch(1)
        api.route { reply(code = 401) }
        auth.route { sent.countDown(); answer.await(5, TimeUnit.SECONDS); reply(renewed) }
        val store = fresh()
        val session = session(store)
        val caller = launch(Dispatchers.IO) { runCatching { session.pull() } }
        assertTrue(sent.await(5, TimeUnit.SECONDS))
        caller.cancel()
        answer.countDown()
        caller.join()
        assertEquals("r2", store.load()?.refreshToken)
    }
}
