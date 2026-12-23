package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.FakeLogin
import com.glassplayer.tv.hub.data.FakeTrakt
import com.glassplayer.tv.hub.data.ProfileStore
import com.glassplayer.tv.hub.data.TraktCaller
import com.glassplayer.tv.hub.data.TraktLogin
import com.glassplayer.tv.hub.data.TraktLoginState
import com.glassplayer.tv.hub.data.TvWatchlistSync
import com.glassplayer.tv.hub.data.WatchProgressStore
import com.glassplayer.tv.hub.data.WatchlistItem
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

/** An add overtaken by a disconnect between its check and its write never reaches the next login. */
class Repair8Test {
    @get:Rule val limit: Timeout = Timeout(60, TimeUnit.SECONDS)
    @get:Rule val folder = TemporaryFolder()

    private val trakt = FakeTrakt()
    private val memory = FakeLogin()

    @Test fun aDisconnectAfterTheCheckKeepsTheAddOutOfTheNextFirstSync() {
        val login = TraktLogin(
            read = { memory.creds },
            write = { access, refresh, expiresAt -> memory.save(access, refresh, expiresAt); true },
            erase = { memory.clear(); true },
            state = TraktLoginState(),
            now = { FakeLogin.NOW }
        )
        val store = WatchProgressStore(File(folder.root, "p.json"), trakt.http, trakt.client)
        val hold = AtomicBoolean(true)
        val checked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val caller = object : TraktCaller {
            override suspend fun <T> authedCall(block: suspend (String) -> T): T =
                block(login.load().traktAccessToken.orEmpty())
        }
        val sync = TvWatchlistSync(
            store, File(folder.root, "sync"), trakt.client, caller,
            loginGeneration = {
                val generation = login.generation
                if (hold.compareAndSet(true, false)) {
                    checked.countDown()
                    release.await(20, TimeUnit.SECONDS)
                }
                generation
            },
            ifLogin = { owner, change -> login.ifCurrent(owner, change) }
        ) { "cid" }
        val atTap = login.generation
        var result: Boolean? = true
        val item = WatchlistItem(tmdbId = 2, mediaType = "movie", title = "x")
        val tap = thread { result = sync.toggle(item, ProfileStore.DEFAULT_PROFILE_ID, atTap) }
        assertTrue(checked.await(20, TimeUnit.SECONDS))

        login.markDisconnected()
        release.countDown()
        tap.join(20_000)

        assertNull(result)
        assertTrue(store.getWatchlist().isEmpty())
        assertTrue(sync.newSignIn { login.saveSignIn(login.generation, "b1", "rb", 7_776_000L) })
        trakt.validToken = "b1"
        assertNotNull(runBlocking { sync.run() })
        assertTrue("movie:2" !in trakt.watchlist)
    }
}
