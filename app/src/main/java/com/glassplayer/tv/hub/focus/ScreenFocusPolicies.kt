package com.glassplayer.tv.hub.focus

/** Where a Detail page puts focus when it opens. One decision, made once, so Play and Versions never race. */
internal enum class DetailStart { PLAY, SOURCES }

/** What the Detail page knows about its sources while it waits to focus the Versions list. */
internal enum class SourcesWait { ROWS, SETTLED_EMPTY, PENDING }

internal enum class SourcesOutcome { FOCUSED, NOTHING_TO_FOCUS, SUPERSEDED }

internal object DetailFocusPolicy {
    /** Opening on Versions (focusSourcesOnOpen / returning from the player) means Play is never requested at all. */
    fun start(sourcesRequested: Boolean): DetailStart = if (sourcesRequested) DetailStart.SOURCES else DetailStart.PLAY

    /** The Versions entry row may take focus only while the section is still open (closing it cancels the intent too). */
    fun mayFocusSourcesEntry(showSources: Boolean): Boolean = showSources

    /** Rows exist, or the page finished loading with nothing to show, or it is still loading. */
    fun sourcesWait(
        hasRows: Boolean,
        loadingDetails: Boolean,
        loadingStreams: Boolean,
        detailsLoaded: Boolean,
        isTv: Boolean,
        hasEpisodes: Boolean
    ): SourcesWait = when {
        hasRows -> SourcesWait.ROWS
        !loadingDetails && !loadingStreams && detailsLoaded && (!isTv || hasEpisodes) -> SourcesWait.SETTLED_EMPTY
        else -> SourcesWait.PENDING
    }
}

/**
 * The "open Versions" intent: scroll to the section ONCE, wait (the caller bounds the wait) until the sources settle,
 * then focus the entry row. Every state flip while it waits is just a re-read, never another scroll or another request.
 * A superseded/cancelled intent (the viewer pressed a key, another screen intent took over) leaves focus untouched.
 */
internal suspend fun FocusIntentScope.focusSources(
    scrollToSection: suspend () -> Unit,
    awaitSettled: suspend () -> SourcesWait,
    focusEntry: suspend (FocusIntentScope) -> Unit
): SourcesOutcome {
    scrollToSection()
    if (!live) return SourcesOutcome.SUPERSEDED
    val settled = awaitSettled()
    if (!live) return SourcesOutcome.SUPERSEDED
    if (settled != SourcesWait.ROWS) return SourcesOutcome.NOTHING_TO_FOCUS
    focusEntry(this)
    return if (live) SourcesOutcome.FOCUSED else SourcesOutcome.SUPERSEDED
}

internal object HomeEntryFocusPolicy {
    /**
     * Entry-focus requests (rows finished loading, a placeholder was replaced, no rows -> top capsule) bump the shared
     * owner's epoch and move focus. While an overlay (surprise pick, quick menu, screensaver) is up they must not run:
     * they would cancel the overlay's own intent and steal focus behind it. The overlay's dismiss restores focus.
     */
    fun mayRequestEntryFocus(overlayOpen: Boolean): Boolean = !overlayOpen

    fun mayEnterRows(overlayOpen: Boolean): Boolean = mayRequestEntryFocus(overlayOpen)
}

internal object HomeFocusPolicy {
    /** Rows keep owning focus only while no overlay (quick menu, surprise pick, screensaver) sits on top of them. */
    fun rowsStillOwnFocus(rowsOwn: Boolean, overlayOpen: Boolean): Boolean = rowsOwn && !overlayOpen

    /** After the row set changed: pull focus back down to the rows only if they owned it and nothing covers them. */
    fun refocusRowsAfterDeckChange(rowsOwn: Boolean, overlayOpen: Boolean): Boolean = rowsStillOwnFocus(rowsOwn, overlayOpen)
}
