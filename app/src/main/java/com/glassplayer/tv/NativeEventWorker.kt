package com.glassplayer.tv

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Serial off-load for native event callbacks. A synchronous libmpv getter issued on the libmpv event
 * thread can wait forever for that same thread to drain events, so callbacks only [post] and return.
 */
internal class NativeEventWorker(
    threadName: String = "GlassPlayerMpvEvents",
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread(task, threadName).apply { isDaemon = true }
    }
) {
    /** Never blocks the caller. Returns false once the worker has been shut down. */
    fun post(onError: (Throwable) -> Unit = {}, block: () -> Unit): Boolean = try {
        executor.execute { runCatching(block).onFailure(onError) }
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    /** Stops accepting work without waiting; already accepted jobs still run. */
    fun shutdown() = executor.shutdown()

    /** Stops accepting work and waits up to [timeoutMs] for accepted jobs; true if all finished. */
    fun shutdownAndAwait(timeoutMs: Long): Boolean {
        executor.shutdown()
        return try {
            executor.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }
}

/** Collapses a burst of [request] calls into a single queued run of [task] on [worker]. */
internal class CoalescedTask(
    private val worker: NativeEventWorker,
    private val task: () -> Unit
) {
    private val pending = AtomicBoolean(false)

    fun request() {
        if (!pending.compareAndSet(false, true)) return
        val accepted = worker.post {
            // Cleared before running so a change that lands mid-run queues one more pass
            pending.set(false)
            task()
        }
        if (!accepted) pending.set(false)
    }
}
