package com.glassplayer.tv

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Builds and starts a resource off the caller's thread. Closing stops it, including one whose
 * start only finishes after the close.
 */
internal fun <T : Any> startInBackground(
    create: () -> T,
    start: (T) -> Unit,
    stop: (T) -> Unit
): AutoCloseable {
    val lock = Any()
    var closed = false
    var running: T? = null
    CoroutineScope(Dispatchers.IO).launch {
        val resource = runCatching { create().also(start) }.getOrNull() ?: return@launch
        synchronized(lock) { if (closed) stop(resource) else running = resource }
    }
    return AutoCloseable {
        synchronized(lock) {
            closed = true
            running?.let(stop)
            running = null
        }
    }
}
