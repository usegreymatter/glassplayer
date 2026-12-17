package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.thread

/** F2: a libmpv callback that calls a synchronous getter deadlocks the core and ANRs the main thread. */
class MpvEventThreadTest {

    private fun source(name: String): String =
        listOf("src/main/java/com/glassplayer/tv/$name", "app/src/main/java/com/glassplayer/tv/$name")
            .map(::File).first { it.exists() }.readText()

    /** Body of every function whose declaration contains [signature]: a brace block or `= expression`. */
    private fun bodies(src: String, signature: String): List<String> =
        generateSequence(src.indexOf(signature)) { src.indexOf(signature, it + 1) }
            .takeWhile { it >= 0 }
            .map { at ->
                val open = src.indexOf('{', at)
                val expression = src.indexOf(" = ", at)
                if (expression in at until open) {
                    src.substring(expression, src.indexOf('\n', expression))
                } else {
                    var depth = 0
                    var end = open
                    do {
                        if (src[end] == '{') depth++ else if (src[end] == '}') depth--
                        end++
                    } while (depth > 0)
                    src.substring(open, end)
                }
            }
            .toList()

    private fun flush(worker: NativeEventWorker) {
        val drained = CountDownLatch(1)
        assertTrue(worker.post { drained.countDown() })
        assertTrue(drained.await(2, TimeUnit.SECONDS))
    }

    @Test
    fun nativeEventWorker_postReturnsWhileJobBlocks_andRunsOnAnotherThread() {
        val worker = NativeEventWorker()
        val release = CountDownLatch(1) // stands in for a native getter that does not return
        val done = CountDownLatch(1)
        val jobThread = AtomicReference<Thread>()
        val accepted = AtomicBoolean(false)

        val eventThread = thread(isDaemon = true) {
            accepted.set(
                worker.post {
                    jobThread.set(Thread.currentThread())
                    release.await()
                    done.countDown()
                }
            )
        }
        eventThread.join(1_000)

        assertFalse("post blocked the event thread", eventThread.isAlive)
        assertTrue(accepted.get())
        release.countDown()
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertNotSame(eventThread, jobThread.get())
        worker.shutdownAndAwait(1_000)
    }

    @Test
    fun nativeEventWorker_runsJobsInOrder() {
        val worker = NativeEventWorker()
        val ran = mutableListOf<Int>()

        repeat(100) { i -> worker.post { ran += i } }
        flush(worker)

        assertEquals((0 until 100).toList(), ran)
        worker.shutdownAndAwait(1_000)
    }

    @Test
    fun nativeEventWorker_postAfterShutdownReturnsFalse_andShutdownAwaitsInFlightJob() {
        val worker = NativeEventWorker()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = AtomicBoolean(false)
        worker.post {
            started.countDown()
            release.await()
            finished.set(true)
        }
        assertTrue(started.await(2, TimeUnit.SECONDS))

        assertFalse("wait must time out while the job is in flight", worker.shutdownAndAwait(50))
        assertFalse(worker.post { })
        release.countDown()
        assertTrue(worker.shutdownAndAwait(2_000))
        assertTrue(finished.get())
    }

    @Test
    fun coalescedTask_collapsesBurstIntoOneRun_whileFirstIsQueued() {
        val worker = NativeEventWorker()
        val release = CountDownLatch(1)
        val runs = AtomicInteger()
        val task = CoalescedTask(worker) { runs.incrementAndGet() }
        worker.post { release.await() }

        repeat(5) { task.request() }
        release.countDown()
        flush(worker)
        assertEquals(1, runs.get())

        task.request()
        flush(worker)
        assertEquals(2, runs.get())
        worker.shutdownAndAwait(1_000)
    }

    @Test
    fun mpvEngine_callbackThreadBodies_neverCallNativeOrTakeLock() {
        val src = source("MpvEngine.kt")
        val event = bodies(src, "override fun event(")
        val properties = bodies(src, "override fun eventProperty(")

        assertEquals(1, event.size)
        assertEquals(5, properties.size)
        assertTrue(event.single().contains("nativeWorker.post"))
        for (body in event + properties) {
            for (banned in listOf("MPVLib.", "synchronized(", "refreshTracksAndMetadata()", "updateHdrBadge()")) {
                assertFalse("$banned on the mpv event thread: $body", body.contains(banned))
            }
        }
    }

    @Test
    fun mpvEngine_mainThreadGetters_haveNoLockOrNative() {
        val src = source("MpvEngine.kt")
        for (name in listOf("getPositionMs", "getDurationMs", "handoff")) {
            val body = bodies(src, "override fun $name()").single()
            assertFalse("$name takes a lock", body.contains("synchronized("))
            assertFalse("$name calls native", body.contains("MPVLib."))
        }
    }

    @Test
    fun mpvEngine_refreshAndHdrBadge_doNotHoldMpvLockAcrossNative() {
        val src = source("MpvEngine.kt")
        for (name in listOf("refreshTracksAndMetadata", "updateHdrBadge")) {
            val body = bodies(src, "private fun $name()").single()
            assertFalse("$name holds mpvLock", body.contains("synchronized(mpvLock)"))
        }
    }

    @Test
    fun mpvEngine_staleWorkIsGuardedByEpochsAndSequence() {
        val src = source("MpvEngine.kt")
        val refresh = bodies(src, "private fun refreshTracksAndMetadata()").single()
        val handle = bodies(src, "private fun handleEvent(").single()

        assertTrue(refresh.contains("refreshSeq.incrementAndGet()"))
        assertTrue(refresh.contains("seq < lastPublishedRefresh"))
        assertTrue(handle.contains("seekEpoch"))
        assertTrue(handle.contains("trackChoiceEpoch"))
    }

    @Test
    fun mpvEngine_frameRateIsAppliedOffTheEventThread() {
        val launched = Regex("""mainScope\.launch \{[^{}]*\}""")
        for (body in bodies(source("MpvEngine.kt"), "override fun eventProperty(")) {
            assertFalse(body.replace(launched, "").contains("applyCinemaFrameRate("))
        }
    }

    @Test
    fun mpvEngine_destroyIsGatedAgainstWorkerJobs() {
        val destroy = source("MpvEngine.kt").substringAfter("destroy = {").substringBefore("Error releasing MPV")
        assertTrue(destroy.contains("runOwnedDestroy("))
        assertTrue(destroy.contains("gate = nativeGate"))
        assertFalse(destroy.contains("shutdownAndAwait(300)"))
        val owned = source("NativeTeardown.kt").substringAfter("internal fun runOwnedDestroy(")
            .substringBefore("internal fun createOwnedHandle(")
        assertTrue(owned.contains("gate.writeLock()"))
        assertTrue(owned.contains("write.lock()"))

        // Default arguments contain braces, so bodies() cannot be used on this signature
        val helper = source("NativeTeardown.kt").substringAfter("internal fun runGatedDestroy(")
        assertTrue(helper.contains("gate.writeLock()"))
        assertTrue(helper.contains("tryLock("))
    }

    /** Holds the gate's read side on another thread, like a worker job stuck in a native getter. */
    private fun stuckReader(gate: ReentrantReadWriteLock, release: CountDownLatch): Thread {
        val held = CountDownLatch(1)
        val reader = thread(isDaemon = true) {
            gate.readLock().lock()
            try {
                held.countDown()
                release.await()
            } finally {
                gate.readLock().unlock()
            }
        }
        assertTrue(held.await(2, TimeUnit.SECONDS))
        return reader
    }

    @Test
    fun gatedDestroy_runsOnTheCallerWhenNoReaderHoldsTheGate() {
        val caller = Thread.currentThread()
        var destroyedOn: Thread? = null

        runGatedDestroy(ReentrantReadWriteLock(), 1, { 1 }, { destroyedOn = Thread.currentThread() }, tryMs = 50)

        assertEquals(caller, destroyedOn)
    }

    @Test
    fun gatedDestroy_isDeferredUntilTheStuckReaderLeaves() {
        val gate = ReentrantReadWriteLock()
        val release = CountDownLatch(1)
        val destroyed = CountDownLatch(1)
        val reader = stuckReader(gate, release)

        runGatedDestroy(gate, 1, { 1 }, { destroyed.countDown() }, tryMs = 50)

        assertEquals("destroyed under a live reader", 1L, destroyed.count)
        release.countDown()
        assertTrue(destroyed.await(2, TimeUnit.SECONDS))
        reader.join(2_000)
    }

    @Test
    fun gatedDestroy_isSkippedWhenANewerInstanceExists() {
        val gate = ReentrantReadWriteLock()
        val release = CountDownLatch(1)
        val skipped = CountDownLatch(1)
        val generation = AtomicInteger(1)
        val destroys = AtomicInteger()
        val reader = stuckReader(gate, release)

        runGatedDestroy(
            gate, 1, { generation.get() }, { destroys.incrementAndGet() },
            tryMs = 50, onSkipped = { skipped.countDown() }
        )
        generation.set(2)
        release.countDown()

        assertTrue(skipped.await(2, TimeUnit.SECONDS))
        assertEquals(0, destroys.get())
        reader.join(2_000)
    }
}
