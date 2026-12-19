package com.glassplayer.phone

import com.glassplayer.phone.auth.AuthRepository
import com.glassplayer.phone.auth.TokenStore
import com.glassplayer.phone.auth.Tokens
import com.glassplayer.phone.data.LibraryRepository
import com.glassplayer.phone.data.TmdbApi
import com.glassplayer.tv.hub.data.TraktClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.util.concurrent.TimeUnit

class InMemoryTokenStore(private var tokens: Tokens? = null) : TokenStore {
    @Synchronized override fun load() = tokens

    @Synchronized override fun save(tokens: Tokens) {
        this.tokens = tokens
    }

    @Synchronized override fun clear() {
        tokens = null
    }
}

const val NEW_TOKENS = """{"access_token":"a2","refresh_token":"r2","expires_in":7776000}"""

fun reply(body: String = "{}", code: Int = 200): MockResponse =
    MockResponse().setResponseCode(code).setBody(body)

fun MockWebServer.route(handler: (RecordedRequest) -> MockResponse) {
    dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest) = handler(request)
    }
}

fun MockWebServer.next(): RecordedRequest =
    takeRequest(5, TimeUnit.SECONDS) ?: throw AssertionError("no request reached the server")

fun MockWebServer.base(): String = url("/").toString().trimEnd('/')

/** Three fake hosts and the real classes on top of them. Time only moves when sign-in pauses. */
class TestBackend(
    tokens: Tokens? = Tokens("a1", "r1", 10_000_000_000L),
    val config: AppConfig = AppConfig("cid", "key")
) : AutoCloseable {
    val authServer = MockWebServer().apply { start() }
    val apiServer = MockWebServer().apply { start() }
    val tmdbServer = MockWebServer().apply { start() }
    var nowMs = 1_000L
    val pauses = mutableListOf<Long>()
    val store = InMemoryTokenStore(tokens)
    val trakt = TraktClient(baseUrl = apiServer.base(), authBaseUrl = authServer.base())
    val auth = AuthRepository(config, store, trakt, now = { nowMs }, pause = { pauses += it; nowMs += it })
    val tmdb = TmdbApi(config.tmdbKey, baseUrl = tmdbServer.base(), language = { "ar-SA" })
    val library = LibraryRepository(config.traktClientId, trakt, auth, tmdb)

    override fun close() {
        authServer.shutdown()
        apiServer.shutdown()
        tmdbServer.shutdown()
    }
}
