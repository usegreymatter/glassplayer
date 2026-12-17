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
        fun submit(u: String) = submitBackdropPrefetch(scheduler, u, true, false, bad) { url, onError ->
            urls += url; errors += onError
            H().also { handles += it }
        }
    }

    private fun w1280(n: Int) = "https://image.tmdb.org/t/p/w1280/$n.jpg"
    private fun w1920(n: Int) = "https://image.tmdb.org/t/p/w1920/$n.jpg"

    @Test
    fun fallbackGoesThroughScheduler_andIsDeduped() {
        val r = Rig()
        r.submit(w1280(1))
        assertEquals(listOf(w1920(1)), r.urls)
        r.handles[0].cancel()            // Coil disposes the failed primary
        r.errors[0]!!.invoke()           // primary failed -> fallback
        assertEquals(w1280(1), r.urls[1])
        assertEquals(1, r.scheduler.activeCount())
        r.errors[0]!!.invoke()           // duplicate error callback: deduped, no 2nd fallback
        r.submit(w1280(1))               // same URL submitted again: deduped
        assertEquals(2, r.urls.size)
        assertTrue(r.bad.contains(w1920(1)))
    }

    @Test
    fun fallbackRespectsInFlightCap() {
        val r = Rig(max = 3)
        (1..3).forEach { r.submit(w1280(it)) }
        r.handles[0].cancel()
        r.errors[0]!!.invoke()           // fallback for #1 is the 4th request
        assertTrue(r.scheduler.activeCount() <= 3)
        r.errors[1]!!.invoke()           // active fallbacks keep evicting oldest, never exceed cap
        r.errors[2]!!.invoke()
        assertTrue(r.scheduler.activeCount() <= 3)
    }

    @Test
    fun fallbackIsCancellable() {
        val r = Rig()
        r.submit(w1280(1))
        r.handles[0].cancel()
        r.errors[0]!!.invoke()
        val fb = r.handles[1]
        assertFalse(fb.cancelled)
        r.scheduler.cancelAll()
        assertTrue(fb.cancelled)
        assertEquals(0, r.scheduler.activeCount())
    }

    @Test
    fun fallbackHasNoFurtherFallback() {
        val r = Rig()
        r.submit(w1280(1))
        r.handles[0].cancel()
        r.errors[0]!!.invoke()
        assertEquals(null, r.errors[1])  // w1280 request: no listener -> no loop
    }
}
