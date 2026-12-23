package com.glassplayer.tv.hub.data

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.util.concurrent.TimeUnit

/** The TV adapter, with a fake Trakt behind OkHttp. No request leaves the process. */
class TvTraktSessionTest {
    @get:Rule val limit: Timeout = Timeout(60, TimeUnit.SECONDS)
    @get:Rule val folder = TemporaryFolder()

    private val now = 1_000_000L
    private var creds = HubCredentials(
        traktAccessToken = "a1", traktRefreshToken = "r1", traktClientId = "cid", traktClientSecret = "sss",
        traktTokenExpiresAtMs = 10_000_000_000L
    )
    private var savedExpiresAt: Long? = null
    private var cleared = false
    private val seen = mutableListOf<String>()
    private var refreshStatus = 200

    private val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val request = chain.request()
        val path = request.url.encodedPath
        val bearer = request.header("Authorization").orEmpty().removePrefix("Bearer ")
        val body = okio.Buffer().also { request.body?.writeTo(it) }.readUtf8()
        val (code, reply) = when {
            path == "/oauth/token" -> {
                seen += "renew:" + (if (body.contains("\"sss\"")) "secret" else "nosecret")
                refreshStatus to """{"access_token":"a2","refresh_token":"r2","expires_in":7776000}"""
            }
            bearer == "a2" || (bearer == "a1" && !path.contains("watchlist") && creds.traktTokenExpiresAtMs > 9_000_000_000L && !rejectOld) -> {
                seen += "$path:$bearer"; 200 to "[]"
            }
            else -> { seen += "$path:$bearer"; 401 to "" }
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("x")
            .body(reply.toResponseBody("application/json".toMediaType())).build()
    }).build()
    private var rejectOld = false

    private val trakt = TraktClient(httpClient = http)
    private val store by lazy { WatchProgressStore(File(folder.root, "p.json"), http, trakt) }
    private val session by lazy {
        TvTraktSession(
            trakt = trakt,
            loadCredentials = { creds },
            saveTokens = { access, refresh, expiresAtMs ->
                savedExpiresAt = expiresAtMs
                creds = creds.copy(traktAccessToken = access, traktRefreshToken = refresh, traktTokenExpiresAtMs = expiresAtMs)
            },
            clearTokens = { cleared = true; creds = creds.copy(traktAccessToken = null, traktRefreshToken = null, traktTokenExpiresAtMs = 0L) },
            now = { now }
        )
    }

    @Test fun expiringLoginIsRenewedBeforeTheCall() = runBlocking {
        creds = creds.copy(traktTokenExpiresAtMs = now + 60_000L)
        val used = session.call { it.traktAccessToken }
        assertEquals("a2", used)
        assertEquals(listOf("renew:secret"), seen)
        assertEquals("r2", creds.traktRefreshToken)
        assertEquals(now + 7_776_000_000L, savedExpiresAt)
    }

    @Test fun rejectedPullIsRenewedAndRetried() = runBlocking {
        rejectOld = true
        session.call { store.pullTraktPlaybackProgress(it) }
        assertEquals(listOf("/sync/playback:a1", "renew:secret", "/sync/playback:a2"), seen)
    }

    @Test fun refusedRenewalClearsTheLogin() = runBlocking {
        creds = creds.copy(traktTokenExpiresAtMs = now + 60_000L)
        refreshStatus = 400
        val e = runCatching { session.call { it.traktAccessToken } }.exceptionOrNull()
        assertTrue("expected TraktSignedOutException, got $e", e is TraktSignedOutException)
        assertTrue("clearTokens must be called", cleared)
        assertNull(creds.traktAccessToken)
    }

    @Test fun noLinkedAccountDoesNothing() = runBlocking {
        for (blank in listOf(null, "")) {
            creds = creds.copy(traktAccessToken = blank)
            var ran = false
            val e = runCatching { session.call { ran = true } }.exceptionOrNull()
            assertTrue("expected TraktSignedOutException, got $e", e is TraktSignedOutException)
            assertTrue("block must not run", !ran)
            assertEquals("nothing may be sent", emptyList<String>(), seen)
        }
    }

    /** Every TV call must end up sending the renewed token, not the rejected one. */
    @Test fun rejectedScrobbleAndRemovalUseTheRenewedToken() = runBlocking {
        rejectOld = true
        val old = creds
        val entry = WatchProgressEntry(tmdbId = 603, mediaType = "movie", title = "x", positionMs = 1L, durationMs = 2L)
        assertTrue("scrobble must succeed after the renewal", session.call { store.scrobbleToTrakt("pause", entry, it) })
        assertEquals(listOf("/scrobble/pause:a1", "renew:secret", "/scrobble/pause:a2"), seen)
        seen.clear(); creds = old
        assertEquals(0, session.call { store.trakt.removePlayback(603, "movie", it) })
        assertEquals(listOf("/sync/playback:a1", "renew:secret", "/sync/playback:a2"), seen)
    }

    /** The TV watchlist pull used to hide a 401 as an empty list, so nothing could renew. */
    @Test fun rejectedWatchlistPullIsNotHidden() = runBlocking {
        session.call { store.pullTraktWatchlist(it) }
        assertTrue("no renewal happened: $seen", "renew:secret" in seen)
        assertTrue("no retry with the new token: $seen", seen.any { it.contains("watchlist") && it.endsWith(":a2") })
    }
}
