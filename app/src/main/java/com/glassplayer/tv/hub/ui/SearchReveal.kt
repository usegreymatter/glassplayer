package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.delay

/** A query whose answer should take the focus; [explicit] = submitted or picked, not merely typed. */
internal data class RevealWatch(val query: String, val explicit: Boolean)

/** When results close the keyboard and take the focus. A null watch means: leave the focus alone. */
internal object SearchReveal {
    /** Quiet time after typed results arrive, so a slow D-pad typist keeps the keyboard. */
    const val TYPING_SETTLE_MS = 1_500L

    /** A request for [query] is running: watch it. */
    fun onPending(watch: RevealWatch?, query: String, pending: Boolean): RevealWatch? = when {
        query.isBlank() -> null
        !pending || watch?.query == query -> watch
        else -> RevealWatch(query, explicit = false)
    }

    /** Only the watched, current query's own finished answer may be revealed. */
    fun isReady(watch: RevealWatch?, query: String, resultsQuery: String, pending: Boolean, resultCount: Int): Boolean =
        watch != null && watch.query == query && resultsQuery == query && !pending && resultCount > 0

    fun delayMs(watch: RevealWatch): Long = if (watch.explicit) 0L else TYPING_SETTLE_MS

    /** An overlay (voice, filters sheet) owns the focus: nothing may be revealed behind it. */
    fun mayReveal(blocked: Boolean): Boolean = !blocked

    /** The watch to keep while [blocked]: none, so results that land behind an overlay never take the focus. */
    fun watchWhileBlocked(watch: RevealWatch?, blocked: Boolean): RevealWatch? = if (blocked) null else watch
}

internal class SearchRevealState {
    var watch by mutableStateOf<RevealWatch?>(null)

    /** The viewer submitted or picked [query]. */
    fun expect(query: String) {
        watch = RevealWatch(query, explicit = true)
    }
}

/** Runs [onReveal] once per watched query, when its results are in. */
@Composable
internal fun rememberSearchReveal(
    query: String,
    resultsQuery: String,
    pending: Boolean,
    resultCount: Int,
    blocked: Boolean = false,
    onReveal: suspend () -> Unit
): SearchRevealState {
    val reveal = remember { SearchRevealState() }
    val latestReveal by rememberUpdatedState(onReveal)
    val latestBlocked by rememberUpdatedState(blocked)
    LaunchedEffect(blocked) { reveal.watch = SearchReveal.watchWhileBlocked(reveal.watch, blocked) }
    LaunchedEffect(query, pending) {
        reveal.watch = SearchReveal.watchWhileBlocked(SearchReveal.onPending(reveal.watch, query, pending), blocked)
    }
    val ready = SearchReveal.isReady(reveal.watch, query, resultsQuery, pending, resultCount)
    LaunchedEffect(query, ready) {
        val watch = reveal.watch
        if (!ready || watch == null) return@LaunchedEffect
        delay(SearchReveal.delayMs(watch))
        if (SearchReveal.mayReveal(latestBlocked)) latestReveal()
        reveal.watch = null // last: clearing it restarts this effect
    }
    return reveal
}

/**
 * A D-pad move that reaches the app (the open keyboard keeps its own) means the viewer is focusing something else,
 * so late results must not take the focus.
 */
internal fun Modifier.cancelRevealOnNavigation(reveal: SearchRevealState): Modifier = onPreviewKeyEvent { event ->
    if (event.type == KeyEventType.KeyDown &&
        (event.key == Key.DirectionUp || event.key == Key.DirectionDown ||
            event.key == Key.DirectionLeft || event.key == Key.DirectionRight)
    ) {
        reveal.watch = null
    }
    false
}
