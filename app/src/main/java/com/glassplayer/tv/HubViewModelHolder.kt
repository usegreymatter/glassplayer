package com.glassplayer.tv

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * Single owner of a heavyweight object's lifetime (the Hub view model): it builds it, publishes it,
 * and is the only thing that ever closes it. Composition merely observes [state].
 *
 * The internal scope is never cancelled, so a build that has finished can never be dropped
 * unclosed; [destroy] is the only teardown path and closes the value exactly once, including
 * when it lands after a build that was still in flight.
 */
class HubViewModelHolder<T : Any>(
    private val factory: () -> T,
    private val close: (T) -> Unit,
    private val buildContext: CoroutineContext = Dispatchers.Default,
    private val fallbackContext: CoroutineContext = Dispatchers.Main,
    private val onBuildFailed: (Throwable) -> Unit = {}
) {
    private val scope = CoroutineScope(SupervisorJob() + buildContext)
    private val lock = Any()
    private val _state = MutableStateFlow<T?>(null)
    private var started = false
    private var destroyed = false

    val state: StateFlow<T?> get() = _state
    val current: T? get() = _state.value

    /** Starts the build once. Returns null if already started or destroyed. */
    fun start(): Job? {
        synchronized(lock) {
            if (started || destroyed) return null
            started = true
        }
        return scope.launch {
            if (isDestroyed()) return@launch
            val built = try {
                factory()
            } catch (e: Throwable) {
                onBuildFailed(e)
                if (isDestroyed()) return@launch
                withContext(fallbackContext) { factory() }
            }
            publish(built)
        }
    }

    private fun isDestroyed(): Boolean = synchronized(lock) { destroyed }

    private fun publish(built: T) {
        val closeNow = synchronized(lock) {
            if (destroyed) {
                true
            } else {
                _state.value = built
                false
            }
        }
        if (closeNow) close(built)
    }

    /** Idempotent. Closes the published value (or the in-flight build once it lands) exactly once. */
    fun destroy() {
        val value = synchronized(lock) {
            if (destroyed) return
            destroyed = true
            val v = _state.value
            _state.value = null
            v
        }
        if (value != null) close(value)
    }
}
