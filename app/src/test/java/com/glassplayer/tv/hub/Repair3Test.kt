package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.FakeLogin
import com.glassplayer.tv.hub.data.FakeTrakt
import com.glassplayer.tv.hub.data.TraktLogin
import com.glassplayer.tv.hub.data.TraktLoginState
import com.glassplayer.tv.hub.data.TraktSignedOutException
import com.glassplayer.tv.hub.data.TvTraktSession
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/** A login that moved on while the credentials were being read never reaches the operation. */
class Repair3Test {
    @get:Rule val limit: Timeout = Timeout(60, TimeUnit.SECONDS)

    private val trakt = FakeTrakt()
    private val memory = FakeLogin()

    @Test fun aDisconnectAndSignInDuringTheCredentialReadStopsTheOperation() = runBlocking {
        val login = TraktLogin(
            read = { memory.creds },
            write = { access, refresh, expiresAt -> memory.save(access, refresh, expiresAt); true },
            erase = { memory.clear(); true },
            state = TraktLoginState(),
            now = { FakeLogin.NOW }
        )
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val session = TvTraktSession(
            trakt = trakt.client,
            loadCredentials = {
                reading.countDown()
                release.await(20, TimeUnit.SECONDS)
                login.load()
            },
            store = login.tokenStore(),
            now = { FakeLogin.NOW },
            loginGeneration = { login.generation },
            renewal = login.renewal
        )
        var ran = false
        val call = async(Dispatchers.IO) { runCatching { session.call { ran = true } } }
        assertTrue(reading.await(20, TimeUnit.SECONDS))

        login.markDisconnected()
        assertTrue(login.saveSignIn(login.generation, "b1", "rb", 7_776_000L))
        release.countDown()

        assertTrue(call.await().exceptionOrNull() is TraktSignedOutException)
        assertFalse(ran)
    }
}
