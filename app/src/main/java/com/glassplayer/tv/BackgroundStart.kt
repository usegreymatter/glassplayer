package com.glassplayer.tv

import java.util.concurrent.Executor
import java.util.concurrent.Executors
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
