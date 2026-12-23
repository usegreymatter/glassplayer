package com.glassplayer.tv.hub.data

import com.glassplayer.tv.SerialTaskQueue
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

/** Work queued or running under one login never reaches the next one. */
class TraktQueuedWriteFenceTest {
    @get:Rule val limit: Timeout = Timeout(60, TimeUnit.SECONDS)
    @get:Rule val folder = TemporaryFolder()

    private val trakt = FakeTrakt()
    private val memory = FakeLogin()
    private var generation = 0L
    private val session = TvTraktSession(
        trakt = trakt.client, loadCredentials = { memory.creds }, saveTokens = memory::save,
        clearTokens = memory::clear, now = { FakeLogin.NOW }, loginGeneration = { generation }
    )
    private val store by lazy { WatchProgressStore(File(folder.root, "p.json"), trakt.http, trakt.client) }
    private val entry = WatchProgressEntry(tmdbId = 603, mediaType = "movie", title = "x", positionMs = 1L, durationMs = 2L)

    /** Disconnect, then sign-in B, whose token Trakt accepts. */
    private fun switchToB() {
        generation += 2
        memory.save("b1", "rb", 10_000_000_000L)
        trakt.validToken = "b1"
    }

    /** Submits [write] behind a held task, switches the login, then lets the queue run. */
    private fun afterSwitch(write: suspend (submittedUnder: Long) -> Unit) = runBlocking {
        val scope = CoroutineScope(Job())
        val queue = SerialTaskQueue(scope, Dispatchers.Unconfined)
        val held = CompletableDeferred<Unit>()
        val done = CompletableDeferred<Unit>()
        val submittedUnder = generation
        queue.submit { held.await() }
        queue.submit { write(submittedUnder) }
        queue.submit { done.complete(Unit) }
        switchToB()
        held.complete(Unit)
        done.await()
        scope.cancel()
    }

    @Test fun aQueuedRemovalNeverRunsAgainstTheNextLogin() {
        afterSwitch { login ->
            session.callOrNull(login) { store.trakt.removePlayback(603, "movie", it) }
        }
        assertEquals(emptyList<String>(), trakt.seen.toList())
    }

    @Test fun aQueuedScrobbleNeverRunsAgainstTheNextLogin() {
        afterSwitch { login ->
            session.callOrNull(login) { store.scrobbleToTrakt("pause", entry, it) }
        }
        assertEquals(emptyList<String>(), trakt.seen.toList())
    }

    @Test fun aRejectedRequestIsNotRetriedOnceTheLoginChanged() = runBlocking {
        trakt.validToken = "other" // A's request is answered with 401
        trakt.before = { if (generation == 0L) switchToB() }

        val result = runCatching { session.call { store.scrobbleToTrakt("pause", entry, it) } }

        assertTrue(result.exceptionOrNull() is TraktSignedOutException)
        assertEquals(listOf("POST /scrobble/pause"), trakt.seen.toList())
    }

    @Test fun aLoginChangeDuringARenewalStopsTheRequest() = runBlocking {
        memory.save("a1", "r1", FakeLogin.NOW + 1_000L)
        trakt.before = { if (it == "POST /oauth/token") generation++ }
        var requested = false

        val result = runCatching { session.call { requested = true } }

        assertTrue(result.exceptionOrNull() is TraktSignedOutException)
        assertTrue(!requested)
        assertEquals(listOf("POST /oauth/token"), trakt.seen.toList())
    }
}
