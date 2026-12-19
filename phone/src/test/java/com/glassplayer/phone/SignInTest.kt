package com.glassplayer.phone

import com.glassplayer.phone.auth.SignInError
import com.glassplayer.phone.auth.SignInState
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignInTest {
    private val code = """{"device_code":"d","user_code":"ABC","verification_url":"https://auth.trakt.tv/activate",
        "expires_in":600,"interval":5}"""

    @Test
    fun secretlessDeviceFlowPollsSlowsDownAndStoresTokens() = runBlocking {
        TestBackend(tokens = null).use { b ->
            listOf(reply(code), reply(code = 400), reply(code = 429), reply(code = 503), reply(NEW_TOKENS))
                .forEach { b.authServer.enqueue(it) }

            val states = b.auth.signIn().toList()

            assertEquals(
                listOf(
                    SignInState.Requesting,
                    SignInState.AwaitingUser("ABC", "https://auth.trakt.tv/activate"),
                    SignInState.SignedIn
                ),
                states
            )
            assertEquals(listOf(5_000L, 5_000L, 10_000L, 10_000L), b.pauses)
            assertEquals("/oauth/device/code", b.authServer.next().path)
            repeat(4) {
                val poll = b.authServer.next()
                assertEquals("/oauth/device/token", poll.path)
                assertFalse(JSONObject(poll.body.readUtf8()).has("client_secret"))
            }
            assertEquals("a2", b.store.load()?.accessToken)
            assertEquals("r2", b.store.load()?.refreshToken)
            assertTrue(b.auth.signedIn.value)
        }
    }

    @Test
    fun terminalPollStatusesStopPolling() = runBlocking {
        val cases = mapOf(
            404 to SignInError.INVALID_CODE,
            409 to SignInError.ALREADY_USED,
            410 to SignInError.EXPIRED,
            418 to SignInError.DENIED
        )
        for ((status, error) in cases) {
            TestBackend(tokens = null).use { b ->
                b.authServer.enqueue(reply(code))
                b.authServer.enqueue(reply(code = status))
                assertEquals(SignInState.Failed(error), b.auth.signIn().toList().last())
                assertEquals(2, b.authServer.requestCount)
                assertNull(b.store.load())
            }
        }
    }

    @Test
    fun pollingStopsWhenTheCodeExpires() = runBlocking {
        TestBackend(tokens = null).use { b ->
            b.authServer.route {
                if (it.path == "/oauth/device/code") {
                    reply("""{"device_code":"d","user_code":"U","expires_in":12,"interval":5}""")
                } else {
                    reply(code = 400)
                }
            }
            assertEquals(SignInState.Failed(SignInError.EXPIRED), b.auth.signIn().toList().last())
            assertEquals(3, b.authServer.requestCount) // one code request, polls at 5s and 10s
        }
    }

    @Test
    fun missingConfigMakesNoNetworkCall() = runBlocking {
        TestBackend(config = AppConfig("", "")).use { b ->
            assertFalse(b.config.isConfigured)
            assertFalse(AppConfig("cid", " ").isConfigured)
            assertEquals(
                listOf(SignInState.Failed(SignInError.NOT_CONFIGURED)),
                b.auth.signIn().toList()
            )
            assertTrue(runCatching { b.library.watchlist() }.exceptionOrNull() is NotConfiguredException)
            assertTrue(runCatching { b.tmdb.search("x") }.exceptionOrNull() is NotConfiguredException)
            assertEquals(0, b.authServer.requestCount + b.apiServer.requestCount + b.tmdbServer.requestCount)
        }
    }
}
