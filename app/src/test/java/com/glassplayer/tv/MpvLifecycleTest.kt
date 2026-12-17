package com.glassplayer.tv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.thread

/** F3: native MPV lifecycle calls run on one owner thread, so the main thread never blocks in them. */
class MpvLifecycleTest {

    /** Stands in for the MPVLib singleton: records the order, thread and number of live handles. */
    private class FakeNative {
        val ops = CopyOnWriteArrayList<String>()
        val threads = CopyOnWriteArrayList<Thread>()
        private val live = AtomicInteger()
        val doubleCreates = AtomicInteger()

        private fun record(op: String) {
            ops += op
            threads += Thread.currentThread()
        }

        fun create() {
            if (live.getAndIncrement() != 0) doubleCreates.incrementAndGet()
            record("create")
        }
        fun attach() = record("attach")
        fun detach() = record("detach")
        fun audioAdd() = record("audioAdd")
        fun destroy(whileDestroying: () -> Unit = {}) {
            whileDestroying()
            live.decrementAndGet()
            record("destroy")
        }
    }

    private val stalls = CopyOnWriteArrayList<String>()
    private val owners = mutableListOf<MpvLifecycleOwner>()
    private val latches = mutableListOf<CountDownLatch>()

    private fun owner(stallMs: Long = 5_000, onStall: (String) -> Unit = {}) =
        MpvLifecycleOwner(stallMs = stallMs, onStall = { op, _ -> stalls += op; onStall(op) })
            .also { owners += it }

    /** A native call that does not return until the test releases it. */
    private fun stuck() = CountDownLatch(1).also { latches += it }

    private fun flush(owner: MpvLifecycleOwner) {
        assertTrue(owner.call("flush", 2_000, false) { true })
    }

    @After
    fun releaseEverything() {
        latches.forEach { it.countDown() }
        owners.forEach { it.shutdown() }
    }

    @Test
    fun opsRunInPostedOrderOffTheCallerThread() {
        val native = FakeNative()
        val owner = owner()

        owner.post("create") { native.create() }
        owner.post("attach") { native.attach() }
        owner.post("audioAdd") { native.audioAdd() }
        owner.post("detach") { native.detach() }
        owner.post("destroy") { native.destroy() }
        flush(owner)

        assertEquals(listOf("create", "attach", "audioAdd", "detach", "destroy"), native.ops.toList())
        assertEquals(1, native.threads.distinct().size)
        assertNotSame(Thread.currentThread(), native.threads.first())
    }

    @Test
    fun postReturnsWhileAnEarlierOpIsStalled() {
        val owner = owner()
        val release = stuck()
        owner.post("destroy") { release.await() }
        val returned = CountDownLatch(1)

        thread(isDaemon = true) {
            owner.post("create") {}
            returned.countDown()
        }

        assertTrue("post blocked the caller", returned.await(1, TimeUnit.SECONDS))
    }

    @Test
    fun createPostedAfterASlowDestroyWaitsForIt() {
        val native = FakeNative()
        val owner = owner()
        val destroying = CountDownLatch(1)
        val release = stuck()
        owner.post("create") { native.create() }
        owner.post("destroy") {
            native.destroy {
                destroying.countDown()
                release.await()
            }
        }
        owner.post("create") { native.create() }

        assertTrue(destroying.await(2, TimeUnit.SECONDS))
        assertEquals(listOf("create"), native.ops.toList())
        release.countDown()
        flush(owner)

        assertEquals(listOf("create", "destroy", "create"), native.ops.toList())
        assertEquals("two live handles", 0, native.doubleCreates.get())
    }

    @Test
    fun aStalledOpIsReportedOnceAndLaterOpsStillRun() {
        val native = FakeNative()
        val reported = CountDownLatch(1)
        val owner = owner(stallMs = 30) { reported.countDown() }
        val release = stuck()
        owner.post("destroy") { release.await() }
        owner.post("create") { native.create() }

        assertTrue(reported.await(2, TimeUnit.SECONDS))
        assertTrue(native.ops.isEmpty())
        release.countDown()
        flush(owner)

        assertEquals(listOf("destroy"), stalls.toList())
        assertEquals(listOf("create"), native.ops.toList())
    }

    @Test
    fun aFailingOpDoesNotStopTheQueue() {
        val owner = owner()
        val failed = AtomicBoolean(false)

        owner.post("attach", onError = { failed.set(true) }) { error("surface gone") }
        flush(owner)

        assertTrue(failed.get())
    }

    @Test
    fun callReturnsTheResultOrTheFallbackAndNeverThrows() {
        val native = FakeNative()
        val owner = owner()

        assertEquals("ok", owner.call("audioAdd", 2_000, "fallback") { native.audioAdd(); "ok" })
        assertEquals("fallback", owner.call("audioAdd", 2_000, "fallback") { error("rejected") })
        assertTrue(stalls.isEmpty())

        val release = stuck()
        assertEquals("fallback", owner.call("audioAdd", 50, "fallback") { release.await(); "late" })
        assertEquals(listOf("audioAdd"), stalls.toList())

        release.countDown()
        flush(owner)
        owner.shutdown()
        assertEquals("fallback", owner.call("audioAdd", 50, "fallback") { "late" })
        assertFalse(owner.post("attach") {})
    }

    // ── MpvEngine source shape ──────────────────────────────────────────────

    private fun engineSource(): String =
        listOf("src/main/java/com/glassplayer/tv/MpvEngine.kt", "app/src/main/java/com/glassplayer/tv/MpvEngine.kt")
            .map(::File).first { it.exists() }.readText()

    /** The brace block that opens at or after [from]. */
    private fun block(src: String, from: Int): String {
        val open = src.indexOf('{', from)
        var depth = 0
        var end = open
        do {
            if (src[end] == '{') depth++ else if (src[end] == '}') depth--
            end++
        } while (depth > 0)
        return src.substring(open, end)
    }

    private fun body(signature: String): String {
        val src = engineSource()
        val at = src.indexOf(signature)
        assertTrue("missing $signature", at >= 0)
        // Parameter lists here hold no braces, so the first brace opens the body
        return block(src, at)
    }

    private fun lockedBlocks(body: String): List<String> =
        Regex("""synchronized\(mpvLock\) \{""").findAll(body).map { block(body, it.range.first) }.toList()

    // Direct calls and the engine's helpers that make them
    private val nativeCalls = listOf("MPVLib.", "SurfaceNative(", "AudioNative(", "setProp(")

    @Test
    fun surfaceAndReleasePathsMakeNoNativeCallOnTheCaller() {
        for (signature in listOf(
            "override fun attachSurface(", "override fun detachSurface(", "fun recoverVideoSurface(",
            "override fun onSurfaceSizeChanged(", "override fun release("
        )) {
            val body = body(signature)
            assertFalse("$signature calls MPVLib", body.contains("MPVLib."))
            // Native helpers may only appear after the op has been posted
            val inline = body.substringBefore("MpvLifecycle.shared.post(")
            nativeCalls.forEach { assertFalse("$signature runs $it inline", inline.contains(it)) }
            for (locked in lockedBlocks(body)) {
                nativeCalls.forEach { assertFalse("$signature holds mpvLock over $it", locked.contains(it)) }
            }
        }
    }

    @Test
    fun initAndExternalAudioDoNotHoldMpvLockAcrossNative() {
        val init = body("private fun initMpv(")
        assertTrue(init.contains("MPVLib.create("))
        for (locked in lockedBlocks(init)) {
            nativeCalls.forEach { assertFalse("initMpv holds mpvLock over $it", locked.contains(it)) }
        }

        val external = body("override fun attachExternalAudio(")
        assertTrue(external.contains("MpvLifecycle.shared.call("))
        assertFalse(external.contains("synchronized("))
        assertFalse(external.contains("MPVLib."))
        assertFalse(body("private fun attachExternalAudioNative(").contains("synchronized("))
    }

    @Test
    fun createAndDestroyGoThroughTheLifecycleOwner() {
        assertTrue(body("override fun attachSurface(").contains("MpvLifecycle.shared.post(\"create\""))
        val teardown = body("private fun tearDownNative()")
        assertTrue(teardown.indexOf("MpvLifecycle.shared.post(\"destroy\"") in 0 until teardown.indexOf("runNativeTeardown("))
        // Destroy stays inside the queued op: nothing may hand it to another thread
        assertTrue(teardown.contains("runOwnedDestroy("))
        assertFalse(teardown.contains("GATE_WAIT_MS"))
        assertFalse(teardown.contains("runGatedDestroy"))
    }

    @Test
    fun createWaitsForADestroyBlockedByAGateReaderEvenWhenInterrupted() {
        val native = FakeNative()
        val owner = owner()
        val gate = ReentrantReadWriteLock()
        val live = AtomicBoolean()
        val reading = CountDownLatch(1)
        val release = stuck()
        thread(isDaemon = true) {
            gate.readLock().lock()
            try {
                reading.countDown()
                release.await()
            } finally {
                gate.readLock().unlock()
            }
        }
        assertTrue(reading.await(2, TimeUnit.SECONDS))
        val interruptKept = AtomicBoolean()
        owner.post("create") { createOwnedHandle(live) { native.create() } }
        owner.post("destroy") {
            Thread.currentThread().interrupt()
            runOwnedDestroy(gate, { destroyOwnedHandle(live) { native.destroy() } })
            interruptKept.set(Thread.interrupted())
        }
        owner.post("create") { createOwnedHandle(live) { native.create() } }

        Thread.sleep(150)
        assertEquals(listOf("create"), native.ops.toList())
        release.countDown()
        flush(owner)

        assertEquals(listOf("create", "destroy", "create"), native.ops.toList())
        assertEquals("two live handles", 0, native.doubleCreates.get())
        assertTrue(interruptKept.get())
    }

    @Test
    fun aThrowingDestroyRefusesTheNextCreate() {
        val native = FakeNative()
        val live = AtomicBoolean()
        val errors = mutableListOf<Throwable>()
        assertTrue(createOwnedHandle(live) { native.create() })

        runOwnedDestroy(ReentrantReadWriteLock(), { destroyOwnedHandle(live) { error("destroy failed") } }) { errors += it }

        assertEquals(1, errors.size)
        assertFalse(createOwnedHandle(live) { native.create() })
        assertEquals(listOf("create"), native.ops.toList())
    }

    @Test
    fun aThrowingCreateLeavesNoLiveHandle() {
        val live = AtomicBoolean()
        runCatching { createOwnedHandle(live) { error("create failed") } }
        assertFalse(live.get())
    }

    @Test
    fun initReconcilesToTheNewestSurface() {
        val old = Any()
        val new = Any()
        val valid = { _: Any -> true }
        val invalid = { _: Any -> false }

        assertEquals(SurfaceFix.KEEP, reconcileSurface(old, old, valid))
        assertEquals(SurfaceFix.ATTACH_CURRENT, reconcileSurface(old, new, valid))
        assertEquals(SurfaceFix.ATTACH_CURRENT, reconcileSurface(null, new, valid))
        assertEquals(SurfaceFix.DETACH, reconcileSurface(old, null, valid))
        assertEquals(SurfaceFix.DETACH, reconcileSurface(null, null, valid))
        assertEquals(SurfaceFix.DETACH, reconcileSurface(null, new, invalid))
        assertEquals(SurfaceFix.KEEP, reconcileSurface(old, new, invalid))
    }

    @Test
    fun initPicksItsSurfaceUnderTheLockWithNoStaleFallback() {
        val init = body("private fun initMpv(")
        val afterInit = init.substringAfter("MPVLib.init()")
        assertTrue(afterInit.contains("(currentSurface ?: pendingSurface)?.takeIf { it.isValid }"))
        assertFalse(afterInit.contains("?: surface"))
        val last = lockedBlocks(init).last()
        assertTrue(last.contains("isInitialized = true"))
        assertTrue(last.contains("reconcileSurface("))
    }

    @Test
    fun timedOutExternalAudioIsCancelled() {
        val external = body("override fun attachExternalAudio(")
        assertTrue(external.indexOf("val epoch = trackChoiceEpoch.get()") in 0 until external.indexOf("MpvLifecycle.shared.call("))
        assertTrue(external.contains("cancelled.get() || trackChoiceEpoch.get() != epoch || released"))
        assertTrue(external.contains("if (!attached) cancelled.set(true)"))
    }

    @Test
    fun pendingAudioDelayIsOnlyConsumedUnderTheLock() {
        val init = body("private fun initMpv(")
        val consume = "pendingAudioDelaySec.also { pendingAudioDelaySec = null }"
        assertEquals(2, init.split(consume).size - 1)
        assertEquals(2, lockedBlocks(init).count { it.contains(consume) })
        assertEquals(2, init.split("pendingAudioDelaySec =").size - 1)
    }

    @Test
    fun streamOptionsNeverReconnectAtEndOfFile() {
        assertEquals(
            "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=5",
            MPV_STREAM_LAVF_OPTIONS
        )
        assertFalse(MPV_STREAM_LAVF_OPTIONS.contains("reconnect_at_eof"))
        assertTrue(engineSource().contains("\"stream-lavf-o\", MPV_STREAM_LAVF_OPTIONS"))
    }
}
