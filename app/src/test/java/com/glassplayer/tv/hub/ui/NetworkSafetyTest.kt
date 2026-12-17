package com.glassplayer.tv.hub.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkSafetyTest {

    private fun newScope(unhandled: MutableList<Throwable>) = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            networkSafeExceptionHandler { _, t -> unhandled.add(t) }
    )

    @Test
    fun swallowsUnknownHostFromBareAsyncInLaunchAndScopeSurvives() = runBlocking {
        val unhandled = CopyOnWriteArrayList<Throwable>()
        val scope = newScope(unhandled)
        val job = scope.launch {
            val d = async(Dispatchers.IO) { throw UnknownHostException("offline") }
            try { d.await() } catch (_: UnknownHostException) { }
        }
        job.join()
        val ran = AtomicBoolean(false)
        scope.launch { ran.set(true) }.join()
        assertTrue(unhandled.isEmpty())
        assertTrue(ran.get())
        scope.cancel()
    }

    @Test
    fun swallowsIoExceptionWrappedAsCause() = runBlocking {
        val unhandled = CopyOnWriteArrayList<Throwable>()
        val scope = newScope(unhandled)
        scope.launch { throw RuntimeException("wrapped", UnknownHostException("offline")) }.join()
        assertTrue(unhandled.isEmpty())
        scope.cancel()
    }

    @Test
    fun forwardsNonIoExceptionToOnUnhandled() = runBlocking {
        val unhandled = CopyOnWriteArrayList<Throwable>()
        val scope = newScope(unhandled)
        scope.launch { throw IllegalStateException("real bug") }.join()
        assertEquals(1, unhandled.size)
        assertTrue(unhandled[0] is IllegalStateException)
        scope.cancel()
    }

    @Test
    fun awaitBothRethrowsToCallerAndKeepsParentAlive() = runBlocking {
        val unhandled = CopyOnWriteArrayList<Throwable>()
        val scope = newScope(unhandled)
        val offline = AtomicBoolean(false)
        val parent = scope.launch {
            try {
                awaitBoth(
                    { throw UnknownHostException("offline") },
                    { delay(20); "tv" }
                )
            } catch (_: UnknownHostException) {
                offline.set(true)
            }
        }
        parent.join()
        assertTrue(offline.get())
        assertFalse(parent.isCancelled)
        assertTrue(scope.coroutineContext[kotlinx.coroutines.Job]!!.isActive)
        assertTrue(unhandled.isEmpty())
        val ran = AtomicBoolean(false)
        scope.launch { ran.set(true) }.join()
        assertTrue(ran.get())
        joinAll()
        scope.cancel()
    }

    @Test
    fun retryFiresWhenValidatedAndNeverRetriedBefore() {
        assertTrue(shouldFireRetry(true, 10_000L, -1L, 3_000L, true))
    }

    @Test
    fun retryDoesNotFireOnUnvalidatedNetwork() {
        assertFalse(shouldFireRetry(false, 10_000L, -1L, 3_000L, true))
    }

    @Test
    fun retryThrottleWindowIsSharedAndInclusiveAtBoundary() {
        assertFalse(shouldFireRetry(true, 12_999L, 10_000L, 3_000L, true))
        assertTrue(shouldFireRetry(true, 13_000L, 10_000L, 3_000L, true))
    }

    @Test
    fun retryDoesNotFireWhenCallerDoesNotWantIt() {
        assertFalse(shouldFireRetry(true, 10_000L, -1L, 3_000L, false))
    }

    @Test
    fun retryIsEdgeTriggered_validatedToValidatedChurnDoesNotFire() {
        assertTrue(shouldFireRetry(true, 10_000L, -1L, 3_000L, true, previouslyValidated = false))
        assertFalse(shouldFireRetry(true, 20_000L, 10_000L, 3_000L, true, previouslyValidated = true))
    }

    @Test
    fun retryFiresAgainAfterLossThenValidated() {
        // lost -> wasValidated reset to false -> next validated is a fresh edge (past throttle)
        assertTrue(shouldFireRetry(true, 20_000L, 10_000L, 3_000L, true, previouslyValidated = false))
    }

    @Test
    fun retryEdgeStillThrottled() {
        assertFalse(shouldFireRetry(true, 11_000L, 10_000L, 3_000L, true, previouslyValidated = false))
    }

    @Test
    fun retryFiresAtElapsedRealtimeZeroOffsetWithoutPriorRetry() {
        assertTrue(shouldFireRetry(true, 500L, -1L, 3_000L, true))
    }
}
