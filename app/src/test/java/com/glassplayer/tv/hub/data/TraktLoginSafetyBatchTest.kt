package com.glassplayer.tv.hub.data

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

/** Failed commits, one owner per process, and the login generation fence. */
class TraktLoginSafetyBatchTest {
    @get:Rule val limit: Timeout = Timeout(60, TimeUnit.SECONDS)
    @get:Rule val folder = TemporaryFolder()

    private val trakt = FakeTrakt()

    /** Like SharedPreferences: what is held changes even when the commit to disk fails. */
    private val memory = FakeLogin()
    @Volatile private var onDisk: HubCredentials = memory.creds
    @Volatile private var commits = true
    @Volatile private var duringWrite: () -> Unit = {}
    private var clock = FakeLogin.NOW

    private fun commit(): Boolean {
        if (commits) onDisk = memory.creds
        return commits
    }

    private fun owner(state: TraktLoginState) = TraktLogin(
        read = { memory.creds },
        write = { access, refresh, expiresAt ->
            memory.save(access, refresh, expiresAt)
            duringWrite()
            commit()
        },
        erase = { memory.clear(); commit() },
        state = state,
        now = { clock }
    )

    private fun session(login: TraktLogin) = TvTraktSession(
        trakt = trakt.client,
        loadCredentials = login::load,
        saveTokens = login::saveRenewed,
        clearTokens = login::clearRefused,
        now = { FakeLogin.NOW },
        loginGeneration = { login.generation },
        renewal = login.renewal,
        retryStore = { login.retryPending() }
    )

    private fun expireSoon() {
        memory.creds = memory.creds.copy(traktTokenExpiresAtMs = FakeLogin.NOW + 1_000L)
        onDisk = memory.creds
    }

    @Test fun aSignInThatDoesNotReachDiskIsNotASignIn() {
        val login = owner(TraktLoginState())
        commits = false

        assertFalse(login.saveSignIn(login.generation, "b1", "rb", 7_776_000L))

        assertNull(login.load().traktAccessToken)
        assertNull(memory.creds.traktAccessToken)
        assertNull(memory.creds.traktRefreshToken)
    }

    @Test fun anUncommittedSignInTokenIsNeverShown() {
        memory.clear()
        val login = owner(TraktLoginState())
        var seen: String? = "unread"
        duringWrite = { seen = login.load().traktAccessToken }

        assertTrue(login.saveSignIn(login.generation, "b1", "rb", 7_776_000L))

        assertNull(seen)
        assertEquals("b1", login.load().traktAccessToken)
    }

    @Test fun aRenewalThatDoesNotReachDiskStaysAndIsSavedLaterWithItsOwnExpiry() = runBlocking {
        expireSoon()
        val login = owner(TraktLoginState())
        val session = session(login)
        commits = false

        assertEquals("a2", session.call { it.traktAccessToken })
        assertEquals("a2", login.load().traktAccessToken)
        assertEquals("a1", onDisk.traktAccessToken)
        val expiry = login.load().traktTokenExpiresAtMs

        commits = true
        clock += 3_600_000L
        session.call { }

        assertEquals("a2", onDisk.traktAccessToken)
        assertEquals("r2", onDisk.traktRefreshToken)
        assertEquals(expiry, onDisk.traktTokenExpiresAtMs)
    }

    @Test fun aFailedEraseIsReportedThenRetried() = runBlocking {
        val login = owner(TraktLoginState())
        val session = session(login)
        commits = false
        var reported = false

        login.disconnect(this, session, showDisconnected = {}, refresh = {}, eraseFailed = { reported = true }).join()

        assertTrue(reported)
        assertNull(login.load().traktAccessToken)
        assertEquals("a1", onDisk.traktAccessToken)
        commits = true
        runCatching { session.call { } }
        assertNull(onDisk.traktAccessToken)
        assertNull(onDisk.traktRefreshToken)
    }

    @Test fun aRefusedRenewalWhoseEraseFailsIsErasedLater() = runBlocking {
        expireSoon()
        val login = owner(TraktLoginState())
        val session = session(login)
        trakt.renewStatus = 400
        commits = false
        runCatching { session.call { } }
        assertNull(login.load().traktAccessToken)

        commits = true
        runCatching { session.call { } }

        assertNull(onDisk.traktAccessToken)
    }

    @Test fun aRenewalStartedByAnEarlierOwnerWritesNothingAfterALaterOneDisconnects() = runBlocking {
        expireSoon()
        val state = TraktLoginState()
        val earlier = owner(state)
        val later = owner(state)
        val renewing = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        trakt.before = {
            if (it == "POST /oauth/token") {
                renewing.complete(Unit)
                release.await(20, TimeUnit.SECONDS)
            }
        }
        val call = launch(Dispatchers.IO) { runCatching { session(earlier).call { } } }
        renewing.await()

        val signOut = later.disconnect(this, session(later), showDisconnected = {}, refresh = {})
        release.countDown()
        call.join()
        signOut.join()

        assertNull(onDisk.traktAccessToken)
        assertNull(onDisk.traktRefreshToken)
        assertNull(owner(TraktLoginState()).load().traktAccessToken) // a cold start
    }

    @Test fun twoOwnersRenewOnce() = runBlocking {
        expireSoon()
        val state = TraktLoginState()
        val renewing = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        trakt.before = {
            if (it == "POST /oauth/token") {
                renewing.complete(Unit)
                release.await(20, TimeUnit.SECONDS)
            }
        }
        val first = async(Dispatchers.IO) { session(owner(state)).call { it.traktAccessToken } }
        renewing.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) { session(owner(state)).call { it.traktAccessToken } }
        release.countDown()

        assertEquals("a2", first.await())
        assertEquals("a2", second.await())
        assertEquals(1, trakt.seen.toList().count { it == "POST /oauth/token" })
    }

    @Test fun aCallThatTheLoginLeftBehindRenewsNothing() = runBlocking {
        expireSoon()
        var generation = 0L
        val session = TvTraktSession(
            trakt = trakt.client, loadCredentials = { memory.creds }, saveTokens = memory::save,
            clearTokens = memory::clear, now = { FakeLogin.NOW }, loginGeneration = { generation }
        )
        val release = CompletableDeferred<Unit>()
        val holder = launch(start = CoroutineStart.UNDISPATCHED) { session.exclusive { release.await() } }
        val call = async(start = CoroutineStart.UNDISPATCHED) { runCatching { session.call { } } }

        generation++
        release.complete(Unit)
        holder.join()

        assertTrue(call.await().exceptionOrNull() is TraktSignedOutException)
        assertEquals(emptyList<String>(), trakt.seen.toList())
    }

    @Test fun progressPulledBeforeADisconnectIsNotWritten() {
        val login = owner(TraktLoginState())
        val store = WatchProgressStore(File(folder.root, "p.json"), trakt.http, trakt.client)
        val generation = login.generation
        val entry = WatchProgressEntry(tmdbId = 603, mediaType = "movie", title = "x", positionMs = 1L, durationMs = 2L)

        login.markDisconnected()

        assertFalse(store.upsertProgress(entry, gate = { login.ifCurrent(generation, it) }))
        assertNull(store.getEntry(603, "movie"))
    }

    @Test fun aDisconnectStopsTheWatchlistMergeBeforeItsNextWrite() = runBlocking {
        val store = WatchProgressStore(File(folder.root, "p.json"), trakt.http, trakt.client)
        trakt.watchlist += listOf("movie:1", "movie:2")
        var generation = 0L
        val caller = object : TraktCaller {
            override suspend fun <T> authedCall(block: suspend (String) -> T): T = block("a1")
        }
        val sync = TvWatchlistSync(
            store, File(folder.root, "sync"), trakt.client, caller, { generation },
            ifLogin = { login, change ->
                if (generation != login) {
                    false
                } else {
                    change()
                    generation++ // the disconnect lands right after the first write
                    true
                }
            }
        ) { "cid" }

        sync.run()

        assertEquals(1, store.getWatchlist().size)
    }

    @Test fun secretsStayOutOfToString() {
        val secret = "s3cret"
        val shown = listOf(
            HubCredentials(traktAccessToken = secret, openAiApiKey = secret, rdAccessToken = secret),
            TraktDeviceCode(secret, secret, "https://trakt.tv/activate", 600, 5),
            TraktTokenResponse(secret, secret, 1L)
        ).joinToString()

        assertFalse(shown, secret in shown)
    }
}
