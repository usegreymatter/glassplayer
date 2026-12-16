package com.glassplayer.tv

import android.view.Surface
import com.glassplayer.tv.hub.data.DisplayCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class PlaybackHardeningTest {

    private fun source(name: String): String =
        listOf("src/main/java/com/glassplayer/tv/$name", "app/src/main/java/com/glassplayer/tv/$name")
            .map(::File).first { it.exists() }.readText()

    /**
     * Mirrors MPVLib: the event thread dispatches while holding the observer-list monitor and its
     * callback takes the engine lock; removeObserver needs that monitor and destroy joins the thread.
     */
    @Test
    fun nativeTeardown_completesWhileEventThreadIsInsideACallback() {
        val engineLock = Any()
        val observers = Any()
        val dispatching = CountDownLatch(1)
        val claimed = CountDownLatch(1)

        val eventThread = thread(isDaemon = true) {
            synchronized(observers) {
                dispatching.countDown()
                claimed.await()
                synchronized(engineLock) { }
            }
        }
        assertTrue(dispatching.await(2, TimeUnit.SECONDS))

        val steps = mutableListOf<String>()
        val teardown = thread(isDaemon = true) {
            runNativeTeardown(
                lock = engineLock,
                claim = { claimed.countDown(); true },
                removeObserver = { synchronized(observers) { steps += "removeObserver" } },
                detachSurface = { steps += "detach" },
                destroy = { eventThread.join(); steps += "destroy" }
            )
        }
        teardown.join(5_000)

        assertFalse("teardown deadlocked against the event thread", teardown.isAlive)
        assertEquals(listOf("removeObserver", "detach", "destroy"), steps)
    }

    @Test
    fun nativeTeardown_runsNoStepUnderTheEngineLock() {
        val engineLock = Any()
        val heldDuring = mutableListOf<Boolean>()
        val probe = { heldDuring += Thread.holdsLock(engineLock); Unit }

        runNativeTeardown(engineLock, claim = { true }, removeObserver = probe, detachSurface = probe, destroy = probe)

        assertEquals(listOf(false, false, false), heldDuring)
    }

    @Test
    fun nativeTeardown_secondReleaseIsANoOp() {
        var alive = true
        var destroys = 0
        repeat(2) {
            runNativeTeardown(
                lock = Any(),
                claim = { alive.also { alive = false } },
                removeObserver = {},
                detachSurface = {},
                destroy = { destroys++ }
            )
        }
        assertEquals(1, destroys)
    }

    @Test
    fun nativeTeardown_failingDetachStillDestroys() {
        var destroyed = false
        val errors = mutableListOf<Throwable>()

        runNativeTeardown(
            lock = Any(),
            claim = { true },
            removeObserver = {},
            detachSurface = { error("surface already gone") },
            destroy = { destroyed = true },
            onError = { errors += it }
        )

        assertTrue(destroyed)
        assertEquals(1, errors.size)
    }

    @Test
    fun keepScreenOn_onlyWhileActivelyPlaying() {
        assertTrue(shouldKeepScreenOn(isPaused = false, hasEnded = false, errorMessage = null))
        assertFalse(shouldKeepScreenOn(isPaused = true, hasEnded = false, errorMessage = null))
        assertFalse(shouldKeepScreenOn(isPaused = false, hasEnded = true, errorMessage = null))
        assertFalse(shouldKeepScreenOn(isPaused = false, hasEnded = false, errorMessage = "Playback error"))
    }

    @Test
    fun mainActivity_doesNotHoldTheScreenOnForMenus() {
        val onCreate = source("MainActivity.kt")
            .substringAfter("override fun onCreate(").substringBefore("\n    }")
        assertFalse(onCreate.contains("FLAG_KEEP_SCREEN_ON"))
    }

    @Test
    fun frameRate_playerEngineIsTheSingleOwner() {
        val main = source("MainActivity.kt")
        assertFalse(main.contains("applySurfaceFrameRate"))
        assertFalse(main.contains("resetSurfaceFrameRate"))
    }

    @Test
    fun frameRate_defaultStaysSeamlessOnly() {
        assertEquals(Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS, CINEMA_FRAME_RATE_CHANGE_STRATEGY)
        assertFalse(source("PlayerEngine.kt").contains("Surface.CHANGE_FRAME_RATE_ALWAYS"))
    }

    @Test
    fun media3ForwardBuffer_isCappedAt160MiBOn4GbClassDevices() {
        fun effectiveMiB(totalRamMb: Long): Int {
            val budget = DisplayCapabilities.computeMemoryBudgetFromTotalRam(totalRamMb, isLowRamDevice = false)
            return Media3Engine.computeTargetBufferBytes(512L * 1024 * 1024)
                .coerceAtMost(budget.media3BufferMiB * 1024 * 1024) / (1024 * 1024)
        }
        assertEquals(160, effectiveMiB(3_800L)) // Google TV Streamer reports under its nominal 4 GB
        assertEquals(160, effectiveMiB(4_096L))
        assertEquals(224, effectiveMiB(8_192L))
    }
}
