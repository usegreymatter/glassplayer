package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LoginSafetyTest {
    @get:Rule val limit: Timeout = Timeout(60, TimeUnit.SECONDS)
    private val trakt = FakeTrakt()
    private val login = FakeLogin()
    private val session = TvTraktSession(
        trakt = trakt.client, loadCredentials = { login.creds }, saveTokens = login::save, clearTokens = login::clear, now = { FakeLogin.NOW }
    )

    @Test fun signingOutDuringARenewalSticks() = runBlocking {
        login.creds = login.creds.copy(traktTokenExpiresAtMs = FakeLogin.NOW + 1_000L)
        val renewing = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        trakt.before = { if (it == "POST /oauth/token") { renewing.complete(Unit); release.await(20, TimeUnit.SECONDS) } }
        val call = launch(Dispatchers.IO) { runCatching { session.call { } } }
        withTimeout(20_000) { renewing.await() }
        val signOut = async(Dispatchers.IO) { session.exclusive { login.clear(); "done" } }
        delay(300)
        assertFalse("exclusive must wait for the renewal", signOut.isCompleted)
        release.countDown()
        assertEquals("done", signOut.await())
        call.join()
        assertNull("the renewal must not sign the TV back in", login.creds.traktAccessToken)
    }

    @Test fun refusedRenewalGivesNullInsteadOfCrashing() = runBlocking {
        login.creds = login.creds.copy(traktTokenExpiresAtMs = FakeLogin.NOW + 1_000L)
        trakt.renewStatus = 400
        assertNull(session.callOrNull { "ran" })
        assertNull("a signed-out TV gives null too", session.callOrNull { "ran" })
        assertNull(login.creds.traktAccessToken)
    }

    @Test fun otherFailuresGiveNullAndKeepTheLogin() = runBlocking {
        assertNull(session.callOrNull<String> { throw java.io.IOException("offline") })
        assertNull(session.callOrNull<String> { throw org.json.JSONException("bad reply") })
        assertEquals("a1", login.creds.traktAccessToken)
        assertEquals("fine", session.callOrNull { "fine" })
    }

    @Test fun aRejectedTokenIsStillRenewedAndRetried() = runBlocking {
        trakt.validToken = "other"
        val used = mutableListOf<String?>()
        val result = session.callOrNull { used += it.traktAccessToken; trakt.client.pullPlaybackProgress(it) }
        assertEquals(emptyList<WatchProgressEntry>(), result)
        assertEquals(listOf<String?>("a1", "a2"), used)
    }

    @Test fun cancellationIsNotSwallowed() = runBlocking {
        try {
            session.callOrNull<String> { throw CancellationException("stop") }
            fail("CancellationException must be rethrown")
        } catch (e: CancellationException) {
            assertTrue(e.message.orEmpty().contains("stop"))
        }
    }
}
