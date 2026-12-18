package com.glassplayer.tv.hub.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Two independent slots for deck-load jobs. Invariant: a user-started deck load (D-pad onto a deck) is only ever
 * replaced by another user-started load, and background preload only ever replaces its own previous load. Before
 * this split they shared one job, so a preload start cancelled the deck the user was waiting for.
 * Pure (no Android) so the invariant is unit-tested with coroutines.
 */
internal class DeckJobSlots {
    var userJob: Job? = null
        private set
    var preloadJob: Job? = null
        private set

    /** Starts [block] in the user slot (cancels only the previous user job) or the preload slot (cancels only the previous preload job). */
    fun launch(scope: CoroutineScope, preload: Boolean, block: suspend CoroutineScope.() -> Unit): Job =
        if (preload) {
            preloadJob?.cancel()
            scope.launch(block = block).also { preloadJob = it }
        } else {
            userJob?.cancel()
            scope.launch(block = block).also { userJob = it }
        }

    fun cancelAll() {
        userJob?.cancel()
        preloadJob?.cancel()
    }
}
