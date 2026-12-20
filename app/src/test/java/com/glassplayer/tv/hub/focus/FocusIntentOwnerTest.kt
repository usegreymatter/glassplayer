package com.glassplayer.tv.hub.focus

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusIntentOwnerTest {
    private val job = Job()
    private val scope = CoroutineScope(Dispatchers.Unconfined + job)

    @After
    fun tearDown() = job.cancel()

    @Test
    fun staleRequestCannotStealFocus() {
        val frames = ManualFrames()
        val owner = FocusIntentOwner(scope) { frames.await() }
        val log = ArrayList<String>()
        var aAttached = false
        owner.request { run({ aAttached }, { log += "A" }, { false }) }
        owner.request { run({ true }, { log += "B" }, { false }) }
        aAttached = true
        frames.tick()
        assertEquals(listOf("B"), log)
    }

    @Test
    fun cancelDropsPendingIntent() {
        val frames = ManualFrames()
        val owner = FocusIntentOwner(scope) { frames.await() }
        var calls = 0
        var attached = false
        owner.request { run({ attached }, { calls++ }, { false }) }
        owner.cancel()
        attached = true
        frames.tick()
        assertEquals(0, calls)
    }

    @Test
    fun attemptsAreBounded() {
        var frames = 0
        val owner = FocusIntentOwner(scope) { frames++ }
        var result: Boolean? = null
        var calls = 0
        owner.request { result = run({ false }, { calls++ }, { false }, attempts = 4) }
        assertEquals(false, result)
        assertEquals(4, frames)
        assertEquals(0, calls)
    }

    @Test
    fun stopsOnceFocusIsAlreadyThere() {
        var frames = 0
        val owner = FocusIntentOwner(scope) { frames++ }
        var result: Boolean? = null
        var calls = 0
        owner.request { result = run({ false }, { calls++ }, { frames >= 2 }) }
        assertEquals(true, result)
        assertEquals(0, calls)
        assertEquals(2, frames)
    }

    @Test
    fun supersededIntentDoesNotRequestAfterFrame() {
        var attached = false
        lateinit var owner: FocusIntentOwner
        owner = FocusIntentOwner(scope) {
            attached = true // node attaches while the frame is awaited ...
            owner.cancel() // ... but the intent is superseded in the same frame
        }
        var result: Boolean? = null
        var calls = 0
        owner.request { result = run({ attached }, { calls++ }, { false }) }
        assertEquals(false, result)
        assertEquals(0, calls)
    }

    @Test
    fun isAttachedFalseThenTrueRequestsExactlyOnce() {
        var frames = 0
        var attached = false
        val owner = FocusIntentOwner(scope) { frames++; attached = true }
        var result: Boolean? = null
        var calls = 0
        owner.request { result = run({ attached }, { calls++ }, { false }) }
        assertTrue(result == true)
        assertEquals(1, calls)
        assertEquals(1, frames)
        assertFalse(owner.isLive(owner.currentToken - 1))
    }
}
