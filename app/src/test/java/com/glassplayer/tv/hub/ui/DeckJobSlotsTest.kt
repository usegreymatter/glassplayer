package com.glassplayer.tv.hub.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckJobSlotsTest {
    @Test
    fun preloadStart_neverCancelsAnActiveUserLoad() = runBlocking<Unit> {
        val slots = DeckJobSlots()
        val gate = CompletableDeferred<Unit>()
        val user = slots.launch(this, preload = false) { gate.await() }
        val pre = slots.launch(this, preload = true) { gate.await() }
        assertTrue("user load must survive a preload start", user.isActive)
        assertTrue(pre.isActive)
        gate.complete(Unit)
    }

    @Test
    fun userStart_cancelsOnlyThePreviousUserJob_notPreload() = runBlocking<Unit> {
        val slots = DeckJobSlots()
        val gate = CompletableDeferred<Unit>()
        val firstUser = slots.launch(this, preload = false) { gate.await() }
        val pre = slots.launch(this, preload = true) { gate.await() }
        val secondUser = slots.launch(this, preload = false) { gate.await() }
        assertTrue("previous user job replaced", firstUser.isCancelled)
        assertTrue("preload untouched by user start", pre.isActive)
        assertTrue(secondUser.isActive)
        gate.complete(Unit)
    }

    @Test
    fun preloadStart_cancelsOnlyThePreviousPreload_andCancelAllStopsBoth() = runBlocking<Unit> {
        val slots = DeckJobSlots()
        val gate = CompletableDeferred<Unit>()
        val user = slots.launch(this, preload = false) { gate.await() }
        val pre1 = slots.launch(this, preload = true) { gate.await() }
        val pre2 = slots.launch(this, preload = true) { gate.await() }
        assertTrue(pre1.isCancelled)
        assertFalse(user.isCancelled)
        slots.cancelAll()
        assertTrue(user.isCancelled && pre2.isCancelled)
    }
}
