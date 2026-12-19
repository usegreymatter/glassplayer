package com.glassplayer.phone

import com.glassplayer.phone.auth.Tokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SessionTest {
    @Test
    fun twoConcurrent401sRefreshExactlyOnce() = runBlocking {
        TestBackend().use { b ->
            val bothRejected = CountDownLatch(2)
            b.apiServer.route {
                if (it.getHeader("Authorization") == "Bearer a1") {
                    bothRejected.countDown()
                    bothRejected.await(5, TimeUnit.SECONDS)
                    reply(code = 401)
                } else {
                    reply("[]")
                }
            }
            b.authServer.route { reply(NEW_TOKENS) }

            val calls = List(2) { async(Dispatchers.IO) { b.library.continueWatching() } }.awaitAll()

            assertEquals(2, calls.size)
            assertEquals(1, b.authServer.requestCount)
            val refresh = b.authServer.next()
            assertEquals("/oauth/token", refresh.path)
            assertFalse(JSONObject(refresh.body.readUtf8()).has("client_secret"))
            assertEquals(4, b.apiServer.requestCount)
            assertEquals("r2", b.store.load()?.refreshToken)
        }
    }

    @Test
    fun rejectedRefreshClearsTokens() = runBlocking {
        for (status in listOf(400, 401)) {
            TestBackend().use { b ->
                b.apiServer.route { reply(code = 401) }
                b.authServer.route { reply("""{"error":"invalid_grant"}""", status) }
                val failure = runCatching { b.library.continueWatching() }.exceptionOrNull()
                assertTrue(failure is SignedOutException)
                assertNull(b.store.load())
                assertFalse(b.auth.signedIn.value)
            }
        }
    }

    @Test
    fun serverErrorOnRefreshKeepsTokens() = runBlocking {
        TestBackend().use { b ->
            b.apiServer.route { reply(code = 401) }
            b.authServer.route { reply(code = 503) }
            assertTrue(runCatching { b.library.continueWatching() }.isFailure)
            assertEquals("r1", b.store.load()?.refreshToken)
        }
    }

    @Test
    fun tokenCloseToExpiryIsRefreshedBeforeUse() = runBlocking {
        TestBackend(tokens = Tokens("a1", "r1", 60_000L)).use { b ->
            b.authServer.route { reply(NEW_TOKENS) }
            b.apiServer.route { reply("[]") }
            b.library.continueWatching()
            assertEquals("Bearer a2", b.apiServer.next().getHeader("Authorization"))
            assertEquals(1, b.authServer.requestCount)
        }
    }

    @Test
    fun cancellingTheCallerDuringRefreshStillStoresTheNewPair() = runBlocking {
        TestBackend().use { b ->
            val sent = CountDownLatch(1)
            val answer = CountDownLatch(1)
            b.apiServer.route { reply(code = 401) }
            b.authServer.route {
                sent.countDown()
                answer.await(5, TimeUnit.SECONDS)
                reply(NEW_TOKENS)
            }
            val caller = launch(Dispatchers.IO) { b.library.continueWatching() }
            assertTrue(sent.await(5, TimeUnit.SECONDS))
            caller.cancel()
            answer.countDown()
            caller.join()
            assertEquals("r2", b.store.load()?.refreshToken)
        }
    }

    @Test
    fun signOutClearsEvenWhenRevokeFails() = runBlocking {
        TestBackend().use { b ->
            b.authServer.enqueue(reply(code = 500))
            b.auth.signOut()
            assertEquals("/oauth/revoke", b.authServer.next().path)
            assertNull(b.store.load())
            assertFalse(b.auth.signedIn.value)
        }
    }

    @Test
    fun tokensDoNotPrint() {
        assertEquals("Tokens(redacted)", Tokens("a1", "r1", 0L).toString())
    }
}
