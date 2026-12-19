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
        heal.onRefreshResult(heal.onRefreshStarted(), failed = true)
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
        heal.onRefreshResult(heal.onRefreshStarted(), failed = false)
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

    @Test
    fun `a stale attempt cannot report a result`() {
        val old = heal.onRefreshStarted()
        val latest = heal.onRefreshStarted()
        heal.onRefreshResult(old, failed = true)
        heal.trigger()
        assertTrue(scheduler.delays.isEmpty())
        assertEquals(0, refreshes)
        heal.onRefreshResult(latest, failed = true)
        assertEquals(listOf(2000L), scheduler.delays)
    }

    @Test
    fun `a cancelled attempt frees the flight without counting or scheduling`() {
        heal.onRefreshCancelled(heal.onRefreshStarted())
        assertTrue(scheduler.delays.isEmpty())
        heal.trigger()
        assertEquals(1, refreshes)
        fail()
        assertEquals(listOf(2000L), scheduler.delays)
    }

    @Test
    fun `timer driven retries re-enter and back off until exhausted`() {
        val tokens = mutableListOf<Long>()
        lateinit var h: HomeSelfHeal
        h = HomeSelfHeal({ true }, { tokens += h.onRefreshStarted() }, scheduler, { exhausted = it })
        h.trigger()
        h.trigger()
        assertEquals(1, tokens.size)
        repeat(4) {
            h.onRefreshResult(tokens.last(), failed = true)
            scheduler.run()
        }
        assertEquals(listOf(2000L, 5000L, 15000L, 60000L), scheduler.delays)
        assertEquals(5, tokens.size)
        assertTrue(exhausted)
    }

    @Test
    fun `background pauses retries and foreground retries once`() {
        fail()
        heal.onBackground()
        assertEquals(null, scheduler.pending)
        heal.trigger()
        heal.onScreen(true)
        fail()
        assertEquals(1, scheduler.delays.size)
        assertEquals(0, refreshes)
        heal.onForeground()
        assertEquals(1, refreshes)
    }

    @Test
    fun `an initially dark screen waits for screen on`() {
        val h = HomeSelfHeal({ true }, { refreshes++ }, scheduler, screenOn = false)
        h.trigger()
        assertEquals(0, refreshes)
        h.onScreen(true)
        assertEquals(1, refreshes)
    }

    @Test
    fun `close blocks later schedules and triggers`() {
        fail()
        val token = heal.onRefreshStarted()
        heal.close()
        heal.onRefreshResult(token, failed = true)
        fail()
        heal.trigger()
        heal.onForeground()
        heal.onScreen(true)
        assertEquals(1, scheduler.delays.size)
        assertEquals(null, scheduler.pending)
        assertEquals(0, refreshes)
    }

    @Test
    fun `reset forgets failures and ignores the previous attempt`() {
        repeat(4) { fail() }
        val old = heal.onRefreshStarted()
        heal.reset()
        assertFalse(exhausted)
        assertEquals(null, scheduler.pending)
        heal.onRefreshResult(old, failed = true)
        assertEquals(4, scheduler.delays.size)
        fail()
        assertEquals(2000L, scheduler.delays.last())
    }
}
