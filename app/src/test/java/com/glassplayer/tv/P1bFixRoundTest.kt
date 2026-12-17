package com.glassplayer.tv

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class P1bFixRoundTest {

    // R1
    @Test
    fun exitProbe_handoffUsesNewEngine() {
        val a = Any(); val b = Any()
        val probe = EngineExitProbe<Any>()
        assertNull(probe.read { 1L to 2L })
        probe.attach(a)
        probe.attach(b)
        probe.capture(a, 5L, 6L) // stale engine ignored
        assertEquals(900L to 1000L, probe.read { if (it === b) 900L to 1000L else 0L to 0L })
        probe.capture(b, 950L, 1000L)
        assertEquals(950L to 1000L, probe.read { 0L to 0L })
    }

    // 4d
    @Test
    fun placeholderHelper_flagsShortLiveDurationOnly() {
        assertTrue(liveDurationIsPlaceholder(true, 120, 10_000L))
        assertFalse(liveDurationIsPlaceholder(true, 120, 0L))
        assertFalse(liveDurationIsPlaceholder(true, 120, 7_200_000L))
        assertFalse(liveDurationIsPlaceholder(true, 10, 10_000L)) // short expected runtime
    }

    // R2
    @Test
    fun retry_stopsWhenHandled_andGivesUpWhenNot() = runBlocking {
        var calls = 0
        assertTrue(retryScrobbleUntilHandled(5, 1L) { ++calls >= 3 })
        assertEquals(3, calls)
        calls = 0
        assertFalse(retryScrobbleUntilHandled(4, 1L) { calls++; false })
        assertEquals(4, calls)
    }

    // 4a
    @Test
    fun queue_survivesTaskOwnCancellation_butStopsOnScopeCancel() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val q = SerialTaskQueue(scope, Dispatchers.Default)
        val done = CompletableDeferred<Boolean>()
        q.submit { throw CancellationException("x") }
        q.submit { done.complete(true) }
        assertTrue(withTimeout(5_000) { done.await() })
        scope.cancel()
        kotlinx.coroutines.delay(200)
        val after = CompletableDeferred<Boolean>()
        q.submit { after.complete(true) }
        kotlinx.coroutines.delay(200)
        assertFalse(after.isCompleted)
    }
}
