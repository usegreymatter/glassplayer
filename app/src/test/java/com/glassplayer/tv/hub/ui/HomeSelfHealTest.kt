package com.glassplayer.tv.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeSelfHealTest {
    private class FakeScheduler : HealScheduler {
        val delays = mutableListOf<Long>()
        var pending: (() -> Unit)? = null

        override fun postDelayed(delayMs: Long, task: () -> Unit) {
            delays += delayMs
            pending = task
        }

        override fun cancel() {
            pending = null
        }

        fun run() {
            val task = pending
            pending = null
            task?.invoke()
        }
    }

    private val scheduler = FakeScheduler()
    private var needsHeal = true
    private var refreshes = 0
    private var exhausted = false
    private val heal = HomeSelfHeal(
        needsHeal = { needsHeal },
        refresh = { refreshes++ },
        scheduler = scheduler,
        onExhaustedChanged = { exhausted = it }
    )

    private fun fail() {
        heal.onRefreshStarted()
        heal.onRefreshResult(failed = true)
    }

    @Test
    fun `network available after a failure refreshes exactly once`() {
        fail()
        heal.trigger()
        assertEquals(1, refreshes)
        assertEquals(null, scheduler.pending)
    }

    @Test
    fun `good catalog never refreshes on trigger or resume`() {
        needsHeal = false
        heal.trigger()
        heal.onScreen(true)
        assertEquals(0, refreshes)
    }

    @Test
    fun `concurrent triggers share one refresh`() {
        repeat(5) { heal.trigger() }
        heal.onScreen(true)
        assertEquals(1, refreshes)
    }

    @Test
    fun `backoff grows then holds at one minute`() {
        repeat(5) { fail() }
        assertEquals(listOf(2000L, 5000L, 15000L, 60000L, 60000L), scheduler.delays)
    }

    @Test
    fun `exhausted on the fourth failure and cleared by success`() {
        repeat(3) { fail() }
        assertFalse(exhausted)
        fail()
        assertTrue(exhausted)
        heal.onRefreshStarted()
        heal.onRefreshResult(failed = false)
        assertFalse(exhausted)
        assertEquals(null, scheduler.pending)
        fail()
        assertEquals(2000L, scheduler.delays.last())
    }

    @Test
    fun `screen off stops retries and screen on retries once`() {
        fail()
        heal.onScreen(false)
        assertEquals(null, scheduler.pending)
        heal.trigger()
        assertEquals(0, refreshes)
        heal.onScreen(true)
        heal.trigger()
        assertEquals(1, refreshes)
    }

    @Test
    fun `a failure while the screen is off schedules nothing`() {
        heal.onScreen(false)
        fail()
        assertTrue(scheduler.delays.isEmpty())
    }

    @Test
    fun `timer refreshes only while still needed`() {
        fail()
        needsHeal = false
        scheduler.run()
        assertEquals(0, refreshes)
        needsHeal = true
        fail()
        scheduler.run()
        assertEquals(1, refreshes)
    }
}
