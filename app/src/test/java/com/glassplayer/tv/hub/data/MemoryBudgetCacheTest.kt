package com.glassplayer.tv.hub.data

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MemoryBudgetCacheTest {
    @Before
    @After
    fun reset() = DisplayCapabilities.resetMemoryBudgetCacheForTest()

    private val budget = DeviceMemoryBudget(coilMemBytes = 1L, mpvDemuxerMiB = 1, tierLabel = "T")

    @Test
    fun computesOnceAcrossRepeatedCalls() {
        val calls = AtomicInteger()
        val first = DisplayCapabilities.memoizedMemoryBudget { calls.incrementAndGet(); budget }
        repeat(50) { DisplayCapabilities.memoizedMemoryBudget { calls.incrementAndGet(); budget } }
        assertEquals(1, calls.get())
        assertSame(budget, first)
    }

    @Test
    fun computesOnceUnderConcurrentFirstAccess() {
        val calls = AtomicInteger()
        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        repeat(threads) {
            pool.execute {
                start.await()
                DisplayCapabilities.memoizedMemoryBudget {
                    calls.incrementAndGet()
                    Thread.sleep(20)
                    budget
                }
                done.countDown()
            }
        }
        start.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        pool.shutdownNow()
        assertEquals(1, calls.get())
    }

    @Test
    fun failedProbeIsNotCachedAndIsRetried() {
        val calls = AtomicInteger()
        assertEquals(null, DisplayCapabilities.memoizedMemoryBudget { calls.incrementAndGet(); null })
        assertEquals(null, DisplayCapabilities.memoizedMemoryBudget { calls.incrementAndGet(); null })
        assertEquals(2, calls.get())
        // A later successful probe is cached and ends further probing.
        assertSame(budget, DisplayCapabilities.memoizedMemoryBudget { calls.incrementAndGet(); budget })
        assertSame(budget, DisplayCapabilities.memoizedMemoryBudget { calls.incrementAndGet(); null })
        assertEquals(3, calls.get())
    }

    @Test
    fun publicEntryPointKeepsSignatureAndGoesThroughCache() {
        val dir = listOf(File("src/main"), File("app/src/main")).first { it.exists() }
        val src = File(dir, "java/com/glassplayer/tv/hub/data/DisplayCapabilities.kt").readText()
        assertTrue(src.contains("fun currentMemoryBudget(context: Context): DeviceMemoryBudget ="))
        assertTrue(src.contains("memoizedMemoryBudget { computeCurrentMemoryBudget(context) }"))
    }
}
