package com.glassplayer.tv

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Test

class HubViewModelHolderTest {

    private class Fake { val closes = AtomicInteger(0) }

    @Test
    fun destroyWhileBuildPending_closesExactlyOnce() = runBlocking {
        val gate = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val built = ArrayList<Fake>()
        val holder = HubViewModelHolder(
            factory = {
                entered.countDown()
                gate.await(10, TimeUnit.SECONDS)
                Fake().also { synchronized(built) { built.add(it) } }
            },
            close = { it.closes.incrementAndGet() },
            buildContext = Dispatchers.Default,
            fallbackContext = Dispatchers.Default
        )
        val job = holder.start()
        assertNotNull(job)
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        holder.destroy()
        gate.countDown()
        job!!.join()
        assertEquals(1, built.size)
        assertEquals(1, built[0].closes.get())
        assertNull(holder.current)
    }

    @Test
    fun destroyAfterBuild_closesOnce() = runBlocking {
        val holder = HubViewModelHolder(
            factory = { Fake() },
            close = { it.closes.incrementAndGet() },
            buildContext = Dispatchers.Default,
            fallbackContext = Dispatchers.Default
        )
        holder.start()!!.join()
        val value = holder.current
        assertNotNull(value)
        assertEquals(0, value!!.closes.get())
        holder.destroy()
        assertEquals(1, value.closes.get())
        assertNull(holder.current)
    }

    @Test
    fun factoryThrowsFirst_fallbackUsedAndPublished() = runBlocking {
        val calls = AtomicInteger(0)
        val failures = AtomicInteger(0)
        val holder = HubViewModelHolder(
            factory = {
                if (calls.incrementAndGet() == 1) throw IllegalStateException("boom")
                Fake()
            },
            close = { it.closes.incrementAndGet() },
            buildContext = Dispatchers.Default,
            fallbackContext = Dispatchers.Default,
            onBuildFailed = { failures.incrementAndGet() }
        )
        holder.start()!!.join()
        assertEquals(2, calls.get())
        assertEquals(1, failures.get())
        val value = holder.current
        assertNotNull(value)
        assertSame(value, holder.state.value)
        holder.destroy()
        assertEquals(1, value!!.closes.get())
    }

    @Test
    fun repeatedDestroyAndRestart_noDoubleCloseNoRebuild() = runBlocking {
        val calls = AtomicInteger(0)
        val holder = HubViewModelHolder(
            factory = { calls.incrementAndGet(); Fake() },
            close = { it.closes.incrementAndGet() },
            buildContext = Dispatchers.Default,
            fallbackContext = Dispatchers.Default
        )
        holder.start()!!.join()
        assertNull(holder.start())
        val value = holder.current!!
        holder.destroy()
        holder.destroy()
        assertNull(holder.start())
        assertEquals(1, value.closes.get())
        assertEquals(1, calls.get())
        assertNull(holder.current)
    }
}
