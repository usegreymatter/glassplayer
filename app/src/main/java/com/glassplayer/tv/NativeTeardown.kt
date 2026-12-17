package com.glassplayer.tv

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.thread

/**
 * Release ordering for a native player whose event thread calls back into code guarded by [lock].
 *
 * Nothing that can wait for that thread may run while [lock] is held:
 * - `MPVLib.destroy()` joins the event thread, which may be blocked on [lock] inside a callback.
 * - `MPVLib.removeObserver()` takes the observer-list monitor, which the event thread already holds
 *   while it runs a callback (and therefore while it waits for [lock]).
 *
 * So [claim] is the only work done under [lock]: it flips the engine's flags so late callbacks become
 * no-ops, and returns whether a native instance still needs tearing down (false on a second release).
 * Each step is isolated so a failing detach can never skip [destroy].
 */
internal fun runNativeTeardown(
    lock: Any,
    claim: () -> Boolean,
    removeObserver: () -> Unit,
    detachSurface: () -> Unit,
    destroy: () -> Unit,
    onError: (Throwable) -> Unit = {}
) {
    if (!synchronized(lock) { claim() }) return
    for (step in listOf(removeObserver, detachSurface, destroy)) {
        runCatching(step).onFailure(onError)
    }
}

/**
 * Like [runGatedDestroy] but never defers: blocks the caller until no reader of [gate] is left, so
 * the destroy cannot escape the caller's queue. `lock()` keeps waiting through an interrupt and
 * leaves the interrupt flag set.
 */
internal fun runOwnedDestroy(
    gate: ReentrantReadWriteLock,
    destroy: () -> Unit,
    onError: (Throwable) -> Unit = {}
) {
    val write = gate.writeLock()
    write.lock()
    try {
        runCatching(destroy).onFailure(onError)
    } finally {
        write.unlock()
    }
}

/** Creates the singleton native handle, unless [live] says the previous one was never destroyed. */
internal fun createOwnedHandle(live: AtomicBoolean, create: () -> Unit): Boolean {
    if (live.get()) return false
    create()
    live.set(true)
    return true
}

/** [live] is cleared only when [destroy] returns, so a throwing destroy never permits a create. */
internal fun destroyOwnedHandle(live: AtomicBoolean, destroy: () -> Unit) {
    destroy()
    live.set(false)
}

internal enum class SurfaceFix { KEEP, ATTACH_CURRENT, DETACH }

/** What init must do when [current] may have moved on from the surface it [attached]. */
internal fun <S : Any> reconcileSurface(attached: S?, current: S?, isValid: (S) -> Boolean): SurfaceFix = when {
    current == null -> SurfaceFix.DETACH
    current === attached -> SurfaceFix.KEEP
    isValid(current) -> SurfaceFix.ATTACH_CURRENT
    attached == null -> SurfaceFix.DETACH
    else -> SurfaceFix.KEEP
}

/**
 * Runs [destroy] only while no reader of [gate] is inside native code. Waits at most [tryMs] on the
 * caller; if a reader is still stuck, a daemon thread waits for it instead and destroys only if
 * [currentGeneration] still equals [generation], i.e. no newer native instance exists.
 */
internal fun runGatedDestroy(
    gate: ReentrantReadWriteLock,
    generation: Int,
    currentGeneration: () -> Int,
    destroy: () -> Unit,
    tryMs: Long,
    onDeferred: () -> Unit = {},
    onSkipped: () -> Unit = {},
    onError: (Throwable) -> Unit = {}
) {
    val write = gate.writeLock()
    val acquired = try {
        write.tryLock(tryMs, TimeUnit.MILLISECONDS)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }
    if (acquired) {
        try {
            destroy()
        } finally {
            write.unlock()
        }
        return
    }
    onDeferred()
    thread(isDaemon = true, name = "GlassPlayerMpvDestroy") {
        write.lock()
        try {
            if (currentGeneration() == generation) runCatching(destroy).onFailure(onError) else onSkipped()
        } finally {
            write.unlock()
        }
    }
}
