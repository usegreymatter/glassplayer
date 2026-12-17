package com.glassplayer.tv.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImagePrefetchSchedulerTest {
    private class FakeHandle : PrefetchHandle {
        var cancelled = false
        var done = false
        override val isActive get() = !cancelled && !done
        override fun cancel() { cancelled = true }
    }

    private val handles = LinkedHashMap<String, FakeHandle>()
    private val enqueue: (String) -> PrefetchHandle = { u -> FakeHandle().also { handles[u] = it } }

    @Test
    fun submitIsBoundedAndCancelsOldestOnFastScroll() {
        val s = ImagePrefetchScheduler(maxInFlight = 2)
        listOf("a", "b", "c").forEach { s.submit(it, enqueue) }
        assertTrue(handles.getValue("a").cancelled)
        assertFalse(handles.getValue("b").cancelled)
        assertFalse(handles.getValue("c").cancelled)
        assertEquals(2, s.activeCount())
    }

    @Test
    fun duplicateActiveUrlIsNotEnqueuedTwice() {
        val s = ImagePrefetchScheduler(3)
        var calls = 0
        val counting: (String) -> PrefetchHandle = { calls++; FakeHandle() }
        s.submit("a", counting); s.submit("a", counting)
        assertEquals(1, calls)
    }

    @Test
    fun finishedRequestsFreeTheirSlot() {
        val s = ImagePrefetchScheduler(1)
        s.submit("a", enqueue)
        handles.getValue("a").done = true
        s.submit("b", enqueue)
        assertFalse(handles.getValue("a").cancelled)
        assertEquals(1, s.activeCount())
    }

    @Test
    fun replaceCancelsStaleRowAndKeepsOverlap() {
        val s = ImagePrefetchScheduler(4)
        s.replace(listOf("a", "b", "c"), enqueue)
        s.replace(listOf("b", "x", null, "", "x"), enqueue)
        assertTrue(handles.getValue("a").cancelled)
        assertTrue(handles.getValue("c").cancelled)
        assertFalse(handles.getValue("b").cancelled)
        assertEquals(2, s.activeCount())
    }

    @Test
    fun replaceIsCappedToMaxInFlight() {
        val s = ImagePrefetchScheduler(2)
        s.replace(listOf("a", "b", "c", "d"), enqueue)
        assertEquals(setOf("a", "b"), handles.keys)
    }

    @Test
    fun planPicksNeighbourDecksAndFirstPosters() {
        assertEquals(listOf(1), PrefetchPlan.adjacentDeckIndices(0, 3).filter { it == 1 })
        assertEquals(listOf(1), PrefetchPlan.adjacentDeckIndices(0, 2))
        assertEquals(listOf(3, 1), PrefetchPlan.adjacentDeckIndices(2, 4))
        assertEquals(listOf("p1", "p2"), PrefetchPlan.firstPosterUrls(listOf(null, "p1", "p1", " ", "p2", "p3"), 2).let { it })
    }
}
