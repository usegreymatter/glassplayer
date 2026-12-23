package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Disconnect against everything that can still write or publish the old login. */
class TraktLoginTest {
    @get:Rule val limit: Timeout = Timeout.seconds(30)

    private val trakt = FakeTrakt()
    private val disk = FakeLogin()
    @Volatile private var beforeWrite: () -> Unit = {}

    private val login = TraktLogin(
        read = { disk.creds },
        write = { access, refresh, expiresAtMs -> beforeWrite(); disk.save(access, refresh, expiresAtMs); true },
        erase = { disk.clear(); true },
        now = { FakeLogin.NOW }
    )
    private val session = TvTraktSession(
        trakt = trakt.client,
        loadCredentials = login::load,
        saveTokens = login::saveRenewed,
        clearTokens = login::clearRefused,
        now = { FakeLogin.NOW },
        loginGeneration = { login.generation }
    )

    @Volatile private var screen = disk.creds

    private val mainThread = Executors.newSingleThreadExecutor()
    private val main = CoroutineScope(SupervisorJob() + mainThread.asCoroutineDispatcher())
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After fun down() {
        main.cancel()
        background.cancel()
        mainThread.shutdownNow()
    }

    private fun <T> onMain(block: () -> T): T = mainThread.submit(Callable { block() }).get(5, TimeUnit.SECONDS)

    private fun publish(): Unit = onMain { screen = login.overlay(disk.creds) }

    private fun disconnect(): Job = onMain {
        login.disconnect(
            scope = main,
            session = session,
            showDisconnected = {
                screen = screen.copy(traktAccessToken = null, traktRefreshToken = null, traktTokenExpiresAtMs = 0L)
            },
            refresh = { screen = login.overlay(disk.creds) },
            io = Dispatchers.IO
        )
    }

    private fun join(vararg jobs: Job) = runBlocking { withTimeout(10_000) { jobs.forEach { it.join() } } }

    private fun <T> result(deferred: Deferred<T>): T = runBlocking { withTimeout(10_000) { deferred.await() } }

    private fun signIn(generation: Long, access: String = "b1"): Boolean = runBlocking {
        withTimeout(10_000) { session.exclusive { login.saveSignIn(generation, access, "rb", 7_776_000L) } }
    }

    private fun expireSoon() {
        disk.creds = disk.creds.copy(traktTokenExpiresAtMs = FakeLogin.NOW + 1_000L)
    }

    private fun startCall(): Job = background.launch { runCatching { session.call { } } }

    /** Holds the renewal request open until the returned latch is released. */
    private fun holdRenewal(renewing: CountDownLatch): CountDownLatch {
        val release = CountDownLatch(1)
        trakt.before = {
            if (it == "POST /oauth/token") {
                renewing.countDown()
                release.await(20, TimeUnit.SECONDS)
            }
        }
        return release
    }

    /** Holds the next disk write open until the returned latch is released. */
    private fun holdWrite(writing: CountDownLatch): CountDownLatch {
        val release = CountDownLatch(1)
        beforeWrite = {
            writing.countDown()
            release.await(20, TimeUnit.SECONDS)
        }
        return release
    }

    private fun await(latch: CountDownLatch) = assertTrue("never reached", latch.await(10, TimeUnit.SECONDS))

    private fun eventually(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition()) {
            assertTrue(what, System.nanoTime() < deadline)
            Thread.sleep(10)
        }
    }

    private fun assertErased() {
        assertNull("access token still on disk", disk.creds.traktAccessToken)
        assertNull("refresh token still on disk", disk.creds.traktRefreshToken)
    }

    private fun assertBlank(shown: HubCredentials = screen) {
        assertNull("screen still has an access token", shown.traktAccessToken)
        assertNull("screen still has a refresh token", shown.traktRefreshToken)
    }

    @Test fun disconnectDoesNotWaitForARenewal() {
        expireSoon()
        val renewing = CountDownLatch(1)
        val release = holdRenewal(renewing)
        try {
            val call = startCall()
            await(renewing)
            val job = disconnect()
            assertBlank()
            eventually("disk login not erased while the renewal is unanswered") {
                disk.creds.traktAccessToken == null && disk.creds.traktRefreshToken == null
            }
            release.countDown()
            join(call, job)
            assertErased()
            assertBlank()
        } finally {
            release.countDown()
        }
    }

    @Test fun staleReadPublishedAfterDisconnectStaysBlank() {
        val stale = disk.creds
        join(disconnect())
        assertBlank(login.overlay(stale))
    }

    @Test fun refreshDuringARenewalPublishesBlank() {
        expireSoon()
        val renewing = CountDownLatch(1)
        val release = holdRenewal(renewing)
        try {
            val call = startCall()
            await(renewing)
            val job = disconnect()
            publish()
            assertBlank()
            release.countDown()
            join(call, job)
        } finally {
            release.countDown()
        }
    }

    @Test fun newSignInSurvivesTheOldRenewal() {
        expireSoon()
        val renewing = CountDownLatch(1)
        val release = holdRenewal(renewing)
        try {
            val call = startCall()
            await(renewing)
            val job = disconnect()
            onMain { } // the disconnect coroutine has started before the sign-in is queued
            val signIn = main.async {
                session.exclusive { login.saveSignIn(login.generation, "b1", "rb", 7_776_000L) }
            }
            onMain { }
            release.countDown()
            assertTrue("the new sign-in must be accepted", result(signIn))
            join(call, job)
            assertEquals("b1", disk.creds.traktAccessToken)
            assertEquals("rb", disk.creds.traktRefreshToken)
            publish()
            assertEquals("b1", screen.traktAccessToken)
        } finally {
            release.countDown()
        }
    }

    @Test fun signInStartedBeforeDisconnectIsRejected() {
        val generation = login.generation
        join(disconnect())
        assertFalse("a sign-in from before the disconnect must be refused", signIn(generation))
        assertErased()
    }

    @Test fun disconnectDuringARenewalWriteSticks() {
        expireSoon()
        val writing = CountDownLatch(1)
        val release = holdWrite(writing)
        try {
            val call = startCall()
            await(writing)
            val job = disconnect()
            release.countDown()
            join(call, job)
            assertErased()
            assertBlank()
        } finally {
            release.countDown()
        }
    }

    @Test fun disconnectDuringASignInWriteSticks() {
        val generation = login.generation
        val writing = CountDownLatch(1)
        val release = holdWrite(writing)
        try {
            val signIn = background.async {
                session.exclusive { login.saveSignIn(generation, "b1", "rb", 7_776_000L) }
            }
            await(writing)
            val job = disconnect()
            release.countDown()
            assertFalse("the overtaken sign-in must report failure", result(signIn))
            join(job)
            assertErased()
            assertBlank()
        } finally {
            release.countDown()
        }
    }

    @Test fun rejectedCallIsNotRetriedAfterDisconnect() {
        trakt.validToken = "other"
        val renewing = CountDownLatch(1)
        val release = holdRenewal(renewing)
        try {
            val call = background.launch { runCatching { session.call { trakt.client.pullPlaybackProgress(it) } } }
            await(renewing)
            val job = disconnect()
            release.countDown()
            join(call, job)
            assertEquals(1, trakt.seen.toList().count { it == "GET /sync/playback" })
        } finally {
            release.countDown()
        }
    }

    @Test fun callNeverMovesToAnotherAccount() {
        val used = mutableListOf<String?>()
        val call = background.launch {
            runCatching {
                session.call { creds ->
                    used += creds.traktAccessToken
                    if (used.size == 1) {
                        session.exclusive {
                            login.clearRefused()
                            login.saveSignIn(login.generation, "b1", "rb", 7_776_000L)
                        }
                        throw TraktException(401, "rejected")
                    }
                }
            }
        }
        join(call)
        assertEquals(listOf<String?>("a1"), used)
        assertEquals("b1", disk.creds.traktAccessToken)
    }

    @Test fun aRefusedRenewalLeavesEarlierWorkBehind() {
        expireSoon()
        trakt.renewStatus = 400
        val before = login.generation
        var wrote = false

        join(startCall())

        assertBlank(login.load())
        assertFalse("work of the refused login must be dropped", login.ifCurrent(before) { wrote = true })
        assertFalse(wrote)
    }

    @Test fun lateEraseKeepsANewerSignIn() {
        login.markDisconnected()
        assertTrue(signIn(login.generation))
        login.eraseIfDisconnected()
        assertEquals("b1", disk.creds.traktAccessToken)
        assertEquals("rb", disk.creds.traktRefreshToken)
    }
}
