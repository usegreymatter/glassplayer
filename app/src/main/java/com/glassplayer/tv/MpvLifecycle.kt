package com.glassplayer.tv

import com.glassplayer.tv.hub.data.FlightRecorder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Runs native lifecycle calls (create, surface, destroy) one at a time on a [NativeEventWorker], so a
 * caller never blocks in native code and a new instance is only created after the old destroy ran.
 * A watchdog reports an op that is still running after [stallMs]; it cannot interrupt it.
 */
internal class MpvLifecycleOwner(
    threadName: String = "GlassPlayerMpvLifecycle",
    private val stallMs: Long = 5_000,
    private val onStall: (op: String, afterMs: Long) -> Unit,
    private val worker: NativeEventWorker = NativeEventWorker(threadName),
    private val watchdog: ScheduledExecutorService = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "$threadName-watchdog").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
) {
    /** Never blocks the caller. Returns false once the owner has been shut down. */
    fun post(name: String, onError: (Throwable) -> Unit = {}, op: () -> Unit): Boolean = worker.post(onError) {
        // Timed from when the op starts, not from when it was queued
        val alarm = watchdog.schedule(Runnable { onStall(name, stallMs) }, stallMs, TimeUnit.MILLISECONDS)
        try {
            op()
        } finally {
            alarm.cancel(false)
        }
    }

    /**
     * Waits up to [timeoutMs] for [op]; returns [fallback] on timeout or failure and never throws.
     * A timed-out op is not cancelled: it still runs in its queued turn. Do not call from an op.
     */
    fun <T> call(name: String, timeoutMs: Long, fallback: T, op: () -> T): T {
        val result = CompletableFuture<T>()
        val accepted = post(name, onError = { result.completeExceptionally(it) }) { result.complete(op()) }
        if (!accepted) return fallback
        return try {
            result.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            onStall(name, timeoutMs)
            fallback
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            fallback
        } catch (_: ExecutionException) {
            fallback
        }
    }

    /** Stops accepting work without waiting; already accepted ops still run, still watched. */
    fun shutdown() {
        worker.post { watchdog.shutdown() }
        worker.shutdown()
    }
}

/** The process-wide owner: MPVLib is a singleton, so every engine shares one queue. */
internal object MpvLifecycle {
    val shared by lazy {
        MpvLifecycleOwner(onStall = { op, ms ->
            FlightRecorder.playback(
                "mpv_lifecycle_stall",
                "op=$op still running or queued after ${ms}ms; UI kept alive",
                FlightRecorder.Level.WARN
            )
        })
    }
}
