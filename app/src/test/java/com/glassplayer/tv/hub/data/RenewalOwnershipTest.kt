package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The answer to a renewal belongs to the login the renewal started under, not to the one there now. */
class RenewalOwnershipTest {
    @get:Rule val limit: Timeout = Timeout.seconds(30)

    private val trakt = FakeTrakt()
    private val disk = FakeLogin(expiresAtMs = FakeLogin.NOW + 1_000L)
    private val login = coldStart()
    private val refusals = AtomicInteger()
    private val session = TvTraktSession(
        trakt = trakt.client,
        loadCredentials = login::load,
        store = login.tokenStore { refusals.incrementAndGet() },
        now = { FakeLogin.NOW },
        loginGeneration = { login.generation },
        renewal = login.renewal
    )
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val renewing = CountDownLatch(1)
    private val release = CountDownLatch(1)

    @After fun down() {
        release.countDown()
        background.cancel()
    }

    /** A new owner over the same disk, with no memory of the old one. */
    private fun coldStart() = TraktLogin(
        read = { disk.creds },
        write = { access, refresh, expiresAtMs -> disk.save(access, refresh, expiresAtMs); true },
        erase = { disk.clear(); true },
        state = TraktLoginState(),
        now = { FakeLogin.NOW }
    )

    private fun join(vararg jobs: Job) = runBlocking { withTimeout(10_000) { jobs.forEach { it.join() } } }

    /** Starts a call whose renewal stays unanswered until [release]. Trakt then answers [status]. */
    private fun startRenewal(status: Int): Job {
        trakt.renewStatus = status
        trakt.before = {
            if (it == "POST /oauth/token") {
                renewing.countDown()
                release.await(20, TimeUnit.SECONDS)
            }
        }
        val call = background.launch { runCatching { session.call { } } }
        assertTrue("never reached", renewing.await(10, TimeUnit.SECONDS))
        return call
    }

    private fun disconnect(): Job = login.disconnect(background, session, showDisconnected = {}, refresh = {})

    private fun assertNewLoginKept() {
        assertEquals("b1", login.load().traktAccessToken)
        assertEquals("rb", login.load().traktRefreshToken)
        val restarted = coldStart().load()
        assertEquals("b1", restarted.traktAccessToken)
        assertEquals("rb", restarted.traktRefreshToken)
    }

    @Test fun aLateRefusalKeepsTheSignInThatFollowedADisconnect() {
        val call = startRenewal(401)
        val job = disconnect()
        val generation = login.generation // Connect starts
        val signIn = background.async {
            session.exclusive { login.saveSignIn(generation, "b1", "rb", 7_776_000L) }
        }

        release.countDown()

        assertTrue("the new sign-in must be accepted", runBlocking { withTimeout(10_000) { signIn.await() } })
        join(call, job)
        assertNewLoginKept()
        assertEquals("a refusal of the old login is not news", 0, refusals.get())
    }

    @Test fun aLateRenewalWritesNothingOverTheNewLogin() {
        val call = startRenewal(200)
        val job = disconnect()
        // Saved without the session mutex, so the new login is in place before the old answer arrives.
        assertTrue(login.saveSignIn(login.generation, "b1", "rb", 7_776_000L))
        val generation = login.generation

        release.countDown()

        join(call, job)
        assertEquals(generation, login.generation)
        assertNewLoginKept()
    }

    @Test fun aRefusalOfTheCurrentLoginStillSignsOut() {
        val before = login.generation
        val call = startRenewal(401)

        release.countDown()

        join(call)
        assertNotEquals(before, login.generation)
        assertNull(login.load().traktAccessToken)
        assertNull(disk.creds.traktAccessToken)
        assertNull(disk.creds.traktRefreshToken)
        assertEquals(1, refusals.get())
    }
}
