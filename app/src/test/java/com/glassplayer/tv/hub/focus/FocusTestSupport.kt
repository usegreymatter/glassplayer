package com.glassplayer.tv.hub.focus

import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.suspendCancellableCoroutine

/** Manual frame clock for [FocusIntentOwner] tests: every awaiter suspends until [tick]; cancelled awaiters never resume. */
internal class ManualFrames {
    var count = 0
        private set
    private val waiters = ArrayList<CancellableContinuation<Unit>>()

    suspend fun await() {
        count++
        suspendCancellableCoroutine<Unit> { waiters.add(it) }
    }

    fun tick(times: Int = 1) {
        repeat(times) {
            val ready = waiters.toList()
            waiters.clear()
            ready.forEach { if (it.isActive) it.resume(Unit) }
        }
    }
}

/** Eager (Unconfined) scope so an intent runs to its first suspension inside the test's own call. */
internal class OwnerHarness {
    val job = Job()
    val scope = CoroutineScope(Dispatchers.Unconfined + job)
    val frames = ManualFrames()
    val owner = FocusIntentOwner(scope) { frames.await() }
    fun close() = job.cancel()
}
