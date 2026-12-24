package com.glassplayer.tv.hub.ui

import android.os.Handler
import android.os.Looper
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.LanAction
import com.glassplayer.tv.hub.data.LanRefusal
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The Hub's phone gate: what it refuses, and that its Main hand-off can neither deadlock nor outlive a relock. */
@RunWith(RobolectricTestRunner::class)
class LanViewerCommitTest {

    private val opened = mutableListOf<HubViewModel>()
    private val clientField = HubHttpClient::class.java.getDeclaredField("_shared").apply { isAccessible = true }
    private lateinit var originalClient: OkHttpClient

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
        originalClient = HubHttpClient.shared
        clientField.set(HubHttpClient, OkHttpClient.Builder().addInterceptor(Interceptor {
            throw IOException("offline")
        }).build())
    }

    @After fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        clientField.set(HubHttpClient, originalClient)
        FakeAndroidKeyStore.uninstall()
    }

    private fun viewModel(): HubViewModel = HubViewModel(RuntimeEnvironment.getApplication()).also { opened += it }

    /**
     * Runs [block] on this (Main) thread. A deadlock is interrupted and fails the test instead of hanging it;
     * JUnit's own timeout would move the test off Main.
     */
    private fun <T> neverHangs(block: () -> T): T {
        val test = Thread.currentThread()
        val finished = CountDownLatch(1)
        val watchdog = thread(isDaemon = true) {
            if (!finished.await(10, TimeUnit.SECONDS)) test.interrupt()
        }
        try {
            return block()
        } finally {
            finished.countDown()
            watchdog.join()
        }
    }

    @Test fun aLockedLaunchRefusesAndTheEffectDoesNotRun() {
        val first = viewModel()
        first.profileStore.setPin(first.activeProfile.value.id, "1234") // stored only: nobody has entered it
        first.close()
        opened.remove(first)
        val locked = viewModel()
        var runs = 0

        assertEquals(LanRefusal.LOCKED, neverHangs { locked.lanViewerGate().commit { runs++ } })
        assertEquals(0, runs)
    }

    @Test fun anUnlockedAdultCommittingOnMainRunsTheEffectOnce() {
        val vm = viewModel()
        var runs = 0

        assertNull(neverHangs { vm.lanViewerGate().commit { runs++ } })
        assertEquals(1, runs)
    }

    @Test fun staleSetupIsRefusedAndKidsRefuseOrderAndSetup() {
        val vm = viewModel()
        val gate = vm.lanViewerGate()
        var runs = 0

        assertEquals(LanRefusal.STALE, neverHangs { gate.act(gate.generation() - 1, LanAction.SETUP) { runs++ } })
        assertTrue(vm.toggleProfileKidsMode(vm.activeProfile.value.id))
        // ORDER maps to PHONE_ORDER, which the Kids rule refuses.
        assertEquals(LanRefusal.KIDS, neverHangs { gate.act(gate.generation(), LanAction.ORDER) { runs++ } })
        assertEquals(0, runs)
        // SETUP maps to PHONE_SETUP_SAVE, which the Kids rule refuses.
        assertEquals(LanRefusal.KIDS, neverHangs { gate.act(gate.generation(), LanAction.SETUP) { runs++ } })
        assertEquals(0, runs)
    }

    @Test fun twoWorkersFinishAndARelockBetweenThemRefusesTheSecond() {
        val vm = viewModel()
        val main = vm.activeProfile.value.id
        val other = vm.profileStore.createProfile("Other", 0xFF000000L, false)
        vm.profileStore.setPin(main, "1234")
        assertTrue(vm.switchProfile(other.id))
        val gate = vm.lanViewerGate()
        val saveLock = Any()
        val firstHoldsLock = CountDownLatch(1)
        val finished = CountDownLatch(2)
        val runs = AtomicInteger()
        val first = AtomicReference<Result<LanRefusal?>>()
        val second = AtomicReference<Result<LanRefusal?>>()

        val a = thread(isDaemon = true) {
            first.set(runCatching {
                synchronized(saveLock) {
                    gate.commit {
                        runs.incrementAndGet()
                        // Main is held by this commit and the second worker still waits for the lock,
                        // so the relock is queued ahead of the second commit.
                        Handler(Looper.getMainLooper()).post { vm.deleteProfile(other.id) }
                        firstHoldsLock.countDown()
                    }
                }
            })
            finished.countDown()
        }
        val b = thread(isDaemon = true) {
            second.set(runCatching {
                check(firstHoldsLock.await(10, TimeUnit.SECONDS)) { "the first commit never ran" }
                synchronized(saveLock) { gate.commit { runs.incrementAndGet() } }
            })
            finished.countDown()
        }

        neverHangs {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (finished.count > 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                finished.await(10, TimeUnit.MILLISECONDS)
            }
        }
        val done = finished.count == 0L
        if (!done) {
            a.interrupt()
            b.interrupt()
        }

        assertTrue("a commit never finished", done)
        assertNull(first.get().getOrThrow())
        assertEquals(LanRefusal.LOCKED, second.get().getOrThrow())
        assertEquals(1, runs.get())
    }
}
