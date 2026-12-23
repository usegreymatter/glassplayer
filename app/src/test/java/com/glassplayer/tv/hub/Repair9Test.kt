package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.FakeLogin
import com.glassplayer.tv.hub.data.FakeTrakt
import com.glassplayer.tv.hub.data.TraktLogin
import com.glassplayer.tv.hub.data.TraktLoginState
import com.glassplayer.tv.hub.data.TvTraktSession
import com.glassplayer.tv.hub.data.TvWatchlistSync
import com.glassplayer.tv.hub.data.WatchProgressStore
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

/** A sync of a login that is gone neither reads nor renews the next login's token. */
class Repair9Test {
    @get:Rule val limit: Timeout = Timeout(60, TimeUnit.SECONDS)
    @get:Rule val folder = TemporaryFolder()

    private val trakt = FakeTrakt()
    private val memory = FakeLogin()

    @Test fun aSyncOfTheOldLoginRenewsNothingForTheNewOne() = runBlocking {
        val login = TraktLogin(
            read = { memory.creds },
            write = { access, refresh, expiresAt -> memory.save(access, refresh, expiresAt); true },
            erase = { memory.clear(); true },
            state = TraktLoginState(),
            now = { FakeLogin.NOW }
        )
        val session = TvTraktSession(
            trakt = trakt.client,
            loadCredentials = login::load,
            store = login.tokenStore(),
            now = { FakeLogin.NOW },
            loginGeneration = { login.generation },
            renewal = login.renewal
        )
        val store = WatchProgressStore(File(folder.root, "p.json"), trakt.http, trakt.client)
        val hold = AtomicBoolean(true)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        // The client id is read after the run's first check and before its first request.
        val sync = TvWatchlistSync(
            store, File(folder.root, "sync"), trakt.client, session, { login.generation }
        ) {
            if (hold.compareAndSet(true, false)) {
                started.countDown()
                release.await(20, TimeUnit.SECONDS)
            }
            "cid"
        }
        val old = login.generation
        val run = async(Dispatchers.IO) { sync.run(old) }
        assertTrue(started.await(20, TimeUnit.SECONDS))

        login.markDisconnected()
        // Short-lived, so that any use of it starts with a renewal.
        assertTrue(login.saveSignIn(login.generation, "b1", "rb", 60L))
        trakt.validToken = "b1"
        release.countDown()

        assertNull(run.await())
        assertEquals(emptyList<String>(), trakt.seen.toList())
    }
}
