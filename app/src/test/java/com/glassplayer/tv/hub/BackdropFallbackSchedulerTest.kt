package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.ui.BoundedUrlSet
import com.glassplayer.tv.hub.ui.ImagePrefetchScheduler
import com.glassplayer.tv.hub.ui.PrefetchHandle
import com.glassplayer.tv.hub.ui.submitBackdropPrefetch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackdropFallbackSchedulerTest {
    private class H : PrefetchHandle {
        var cancelled = false
        override val isActive get() = !cancelled
        override fun cancel() { cancelled = true }
    }

    private class Rig(max: Int = 3) {
        val scheduler = ImagePrefetchScheduler(max)
        val bad = BoundedUrlSet(64)
        val urls = mutableListOf<String>()
        val handles = mutableListOf<H>()
        val errors = mutableListOf<(() -> Unit)?>()
        fun submit(u: String, fullBleed: Boolean = true) = submitBackdropPrefetch(scheduler, u, fullBleed, false, bad) { url, onError ->
            urls += url; errors += onError
            H().also { handles += it }
        }
    }

    private fun w1280(n: Int) = "https://image.tmdb.org/t/p/w1280/$n.jpg"
    private fun w1920(n: Int) = "https://image.tmdb.org/t/p/w1920/$n.jpg"

    @Test
    fun canonicalW1280GoesThroughScheduler_andIsDedupedAcrossFullBleedAndStandard() {
        val r = Rig()
        r.submit(w1280(1), fullBleed = false)
        assertEquals(listOf(w1280(1)), r.urls)
        assertEquals(1, r.scheduler.activeCount())
        // fullBleed and standard share the canonical w1280 key -> deduped to 1 request
        r.submit(w1280(1), fullBleed = true)
        r.submit(w1920(1), fullBleed = true)
        assertEquals(listOf(w1280(1)), r.urls)
        assertEquals(1, r.scheduler.activeCount())
    }

    @Test
    fun prefetchRespectsInFlightCap() {
        val r = Rig(max = 3)
        (1..5).forEach { r.submit(w1280(it)) }
        assertEquals(3, r.scheduler.activeCount())
        assertTrue(r.handles[0].cancelled)
        assertTrue(r.handles[1].cancelled)
        assertFalse(r.handles[4].cancelled)
    }

    @Test
    fun prefetchIsCancellable() {
        val r = Rig()
        r.submit(w1280(1))
        val h = r.handles[0]
        assertFalse(h.cancelled)
        r.scheduler.cancelAll()
        assertTrue(h.cancelled)
        assertEquals(0, r.scheduler.activeCount())
    }

    @Test
    fun canonicalW1280HasNoFallbackLoop() {
        val r = Rig()
        r.submit(w1280(1))
        assertEquals(null, r.errors[0])  // single canonical w1280 request: no listener -> no loop
    }
}
