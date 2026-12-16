package com.glassplayer.tv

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
