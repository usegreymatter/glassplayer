package com.glassplayer.tv.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LazyDeckQueueTest {
    private val order = listOf("a", "b")
    private val items = mutableSetOf<String>()
    private var settled = emptyMap<String, Int>()
    private val requests = mutableListOf<String>()

    private fun LazyDeckQueue.run(): LazyDeckQueue {
        val next = step(order, { it in items }, { settled[it] ?: 0 })
        next.inFlight?.takeIf { it != inFlight }?.let(requests::add)
        return next
    }

    @Test fun twoEmptyRows_oneRequestEach_noPingPong() {
        var q = LazyDeckQueue().want("b").want("a").run()
        assertEquals(listOf("a"), requests) // row order, one in flight
        q = q.run()
        assertEquals(listOf("a"), requests)
        settled = settled.countSettled("a") // finished empty
        q = q.run()
        assertEquals(listOf("a", "b"), requests)
        assertTrue(q.needsRetry("a"))
        settled = settled.countSettled("b")
        repeat(10) { q = q.run() }
        // Rows leaving and re-entering the screen do not ask again either.
        q = q.drop("a").drop("b").want("a").want("b").run()
        assertEquals(listOf("a", "b"), requests)
        assertTrue(q.needsRetry("a") && q.needsRetry("b"))
        assertNull(q.inFlight)
    }

    @Test fun retry_isQueuedBehindTheInFlightDeck() {
        var q = LazyDeckQueue().want("a").run()
        settled = settled.countSettled("a")
        q = q.want("b").run()
        q = q.retry("a").run()
        assertEquals(listOf("a", "b"), requests)
        assertFalse(q.needsRetry("a"))
        settled = settled.countSettled("b")
        q = q.run()
        assertEquals(listOf("a", "b", "a"), requests)
    }

    @Test fun abandonedLoad_releasesTheSlotAndOffersRetry() {
        var q = LazyDeckQueue().want("a").want("b").run()
        q = q.abandon("a").run()
        assertEquals(listOf("a", "b"), requests)
        assertTrue(q.needsRetry("a"))
    }

    @Test fun loadedDeckLoadsAgainOnlyAfterItsItemsAreCleared() {
        var q = LazyDeckQueue().want("a").run()
        items += "a"
        q = q.run()
        assertNull(q.inFlight)
        assertFalse(q.needsRetry("a"))
        items.clear()
        q = q.run()
        assertEquals(listOf("a", "a"), requests)
    }
}
