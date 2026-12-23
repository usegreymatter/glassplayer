package com.glassplayer.tv

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs every start and stop on one thread, in call order, so a replacement cannot start while the
 * resource it replaces still holds what both need (the LAN port).
 */
internal class SerialBackgroundStarter(
    private val executor: Executor =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "GlassPlayer-BgStart").apply { isDaemon = true }
        }
) {
    fun <T : Any> start(create: () -> T, start: (T) -> Unit, stop: (T) -> Unit): AutoCloseable {
        val closed = AtomicBoolean(false)
        var running: T? = null
        executor.execute {
            if (closed.get()) return@execute
            val resource = runCatching { create() }.getOrNull() ?: return@execute
            if (runCatching { start(resource) }.isFailure) {
                runCatching { stop(resource) }
                return@execute
            }
            if (closed.get()) runCatching { stop(resource) } else running = resource
        }
        return AutoCloseable {
            if (closed.compareAndSet(false, true)) {
                executor.execute {
                    val current = running
                    running = null
                    if (current != null) runCatching { stop(current) }
                }
            }
        }
    }

    /** Waits, up to [timeoutMs], for everything queued before this call. Cancels nothing. */
    fun awaitPending(timeoutMs: Long) {
        val reached = CountDownLatch(1)
        executor.execute { reached.countDown() }
        try {
            reached.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}

private val defaultStarter = SerialBackgroundStarter()

/**
 * Builds and starts a resource off the caller's thread. Closing stops it, including one whose
 * start only finishes after the close.
 */
internal fun <T : Any> startInBackground(
    create: () -> T,
    start: (T) -> Unit,
    stop: (T) -> Unit
): AutoCloseable = defaultStarter.start(create, start, stop)

/**
 * Waits until the starts and stops already queued by [startInBackground] have run, so a port they
 * release is free. Returns normally after [timeoutMs] even if they have not. An interrupt ends the
 * wait and stays set. Blocks the caller: never call on Main.
 */
internal fun awaitPendingBackgroundStops(timeoutMs: Long = 3_000L) = defaultStarter.awaitPending(timeoutMs)
