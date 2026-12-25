package com.glassplayer.tv

import android.app.Application
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MpvHandoffAndGateTest {

    @Test
    fun mpvEnginePreservesHandoffPositionDuringPreLoadWindow() {
        val app = RuntimeEnvironment.getApplication()
        val handoffMs = 2_745_000L // 45m 45s into playback
        val engine = MpvEngine(
            context = app,
            request = MediaRequest(url = "https://cdn.example.invalid/movie.mkv", title = "Dune: Part Two"),
            startHandoff = EngineHandoff(
                positionMs = handoffMs,
                playbackSpeed = 1.25,
                isPaused = false,
                subDelaySec = 0.4,
                audioDelaySec = -0.15
            )
        )
        try {
            assertEquals("state.positionSec must be seeded from handoff", 2745.0, engine.state.value.positionSec, 0.001)
            assertEquals("getPositionMs must preserve handoff before load", handoffMs, engine.getPositionMs())
            assertEquals("handoff() must preserve positionMs before load", handoffMs, engine.handoff().positionMs)

            // A pre-load user seek overrides the initial handoff without touching uninitialized JNI
            engine.seekAbsolute(3_100.0)
            assertEquals(3_100_000L, engine.getPositionMs())
            assertEquals(3_100_000L, engine.handoff().positionMs)

            // Pre-init / post-release JNI mutators must be non-blocking no-ops (no UnsatisfiedLinkError)
            engine.setPaused(true)
            engine.togglePlayPause()
            engine.seekRelative(10.0)
            engine.setPlaybackSpeed(2.0)
            engine.adjustSubDelay(0.2)
        } finally {
            engine.release()
        }
    }

    @Test
    fun resolveMpvPositionMsTransitionsFromHandoffToLiveTimePos() {
        // 1. Pre-load window before any time-pos arrives
        assertEquals(
            1_800_000L,
            resolveMpvPositionMs(
                handoffPositionMs = 1_800_000L,
                pendingSeekSec = null,
                fileLoaded = false,
                latestPosSec = -1.0,
                statePositionSec = 1800.0
            )
        )

        // 2. Spurious 0.0 before MPV_EVENT_FILE_LOADED must not wipe mid-movie handoff
        assertEquals(
            1_800_000L,
            resolveMpvPositionMs(
                handoffPositionMs = 1_800_000L,
                pendingSeekSec = null,
                fileLoaded = false,
                latestPosSec = 0.0,
                statePositionSec = 1800.0
            )
        )

        // 3. Post-load before first time-pos tick still preserves seeded position
        assertEquals(
            1_800_000L,
            resolveMpvPositionMs(
                handoffPositionMs = 1_800_000L,
                pendingSeekSec = null,
                fileLoaded = true,
                latestPosSec = -1.0,
                statePositionSec = 1800.0
            )
        )

        // 4. Live playback post-load uses latestPosSec, including legitimate seek to 00:00
        assertEquals(
            1_805_500L,
            resolveMpvPositionMs(
                handoffPositionMs = 1_800_000L,
                pendingSeekSec = null,
                fileLoaded = true,
                latestPosSec = 1805.5,
                statePositionSec = 1805.0
            )
        )
        assertEquals(
            0L,
            resolveMpvPositionMs(
                handoffPositionMs = 1_800_000L,
                pendingSeekSec = null,
                fileLoaded = true,
                latestPosSec = 0.0,
                statePositionSec = 0.0
            )
        )
    }

    @Test
    fun tryWithNativeGateSerializesAgainstDestroyAndNeverBlocksWhenDestroyOwnsWriteLock() {
        val gate = ReentrantReadWriteLock()
        val alive = AtomicBoolean(true)
        val inMutator = CountDownLatch(1)
        val releaseMutator = CountDownLatch(1)
        val destroyEntered = AtomicBoolean(false)
        val destroyDone = CountDownLatch(1)

        // Reader enters JNI mutator first
        val mutatorThread = thread(isDaemon = true) {
            val ran = tryWithNativeGate(gate, { alive.get() }) {
                inMutator.countDown()
                releaseMutator.await(5, TimeUnit.SECONDS)
            }
            assertTrue(ran)
        }
        assertTrue(inMutator.await(2, TimeUnit.SECONDS))

        // Destroy starts on lifecycle thread: must wait until reader exits native code
        val lifecycleThread = thread(isDaemon = true) {
            runOwnedDestroy(
                gate = gate,
                destroy = {
                    destroyEntered.set(true)
                    alive.set(false)
                }
            )
            destroyDone.countDown()
        }

        Thread.sleep(60)
        assertFalse("MPVLib.destroy() ran while main-thread JNI mutator still held readLock", destroyEntered.get())

        // While destroy is queued on writeLock (or holding it), a new main-thread tryWithNativeGate must NOT block
        val lateCalls = AtomicInteger(0)
        val startNs = System.nanoTime()
        tryWithNativeGate(gate, { alive.get() }) { lateCalls.incrementAndGet() }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("tryWithNativeGate blocked caller (${elapsedMs}ms)", elapsedMs < 250L)

        // Release active reader -> destroy completes -> post-destroy mutators return false without running
        releaseMutator.countDown()
        assertTrue(destroyDone.await(2, TimeUnit.SECONDS))
        mutatorThread.join(2_000)
        lifecycleThread.join(2_000)
        assertTrue(destroyEntered.get())

        val ranAfterDestroy = tryWithNativeGate(gate, { alive.get() }) { lateCalls.incrementAndGet() }
        assertFalse(ranAfterDestroy)
        assertEquals(0, lateCalls.get())
    }
}
