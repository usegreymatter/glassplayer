package com.glassplayer.tv

/**
 * One playback start (Play press -> first frame). INVARIANT: after [cancel] nothing of that start may
 * still navigate, and a repeated Back inside the exit window must not close the page behind.
 * Main-thread only.
 */
internal class PlaybackStartSession(private val nowMs: () -> Long, private val exitWindowMs: Long = EXIT_WINDOW_MS) {
    private var generation = 0
    private var exitedAt = NEVER

    fun begin(): Int {
        exitedAt = NEVER // a new start: its own Back is not a repeat of the previous exit
        return ++generation
    }

    fun current(): Int = generation
    fun isLive(token: Int) = token == generation

    /** Back/exit during or after a start. */
    fun cancel() {
        generation++
        exitedAt = nowMs()
    }

    fun swallowRepeatedBack(): Boolean = nowMs() - exitedAt < exitWindowMs

    companion object {
        const val EXIT_WINDOW_MS = 600L
        private const val NEVER = Long.MIN_VALUE / 2
    }
}

/**
 * One player's use of the [DisplayModeSwitcher]: a stale switch never touches the hold, and the hold is
 * emitted only on real transitions. Main-thread only.
 */
internal class DisplayMatchSession(
    private val switcher: DisplayModeSwitcher,
    private val emitHold: (Boolean) -> Unit
) {
    private var token = 0
    private var holding = false

    private fun hold(on: Boolean) {
        if (holding == on) return
        holding = on
        emitHold(on)
    }

    /**
     * The current evaluation no longer switches: orphan any pending switch and drop its hold. The switcher
     * forgets it too, unless [keepDeferredRestore]: with no newer vote, an owed restore must still go out.
     */
    fun abandon(keepDeferredRestore: Boolean = false) {
        token++
        if (!keepDeferredRestore) switcher.abandonPending()
        hold(false)
    }

    fun switchOut(target: Float, onOutcome: (SwitchOutcome) -> Unit) {
        val mine = ++token
        switcher.switchTo(target, onWait = { if (mine == token) hold(true) }) { outcome ->
            if (mine == token) {
                hold(false)
                onOutcome(outcome)
            }
        }
    }

    /** Leave the display: see [DisplayModeSwitcher.restore]. */
    fun exit(): Boolean {
        token++
        val restored = switcher.restore()
        hold(false)
        return restored
    }

    fun afterSettled(block: () -> Unit) = switcher.afterSettled(block)
}

/**
 * INVARIANT: the key press that opened a player sheet never reaches that sheet. Its repeats and UP are
 * swallowed, so no freshly focused row can act on it. Feed it every key event. Main-thread only.
 */
internal class SheetOpenerKeyGuard {
    private var heldKey: Int? = null
    private var wasOpen = false
    private var shown: Any? = null
    private var opener: Int? = null

    /** [sheet] tells sheets apart: one opened from another (Settings -> Versions) is guarded too. */
    fun swallows(keyCode: Int, isDown: Boolean, repeatCount: Int, sheetOpen: Boolean, sheet: Any? = null): Boolean {
        if (sheetOpen && (!wasOpen || sheet != shown)) opener = heldKey
        if (!sheetOpen) opener = null
        wasOpen = sheetOpen
        shown = sheet
        var swallow = false
        if (opener == keyCode) {
            if (isDown && repeatCount == 0) {
                opener = null
            } else {
                swallow = true
                if (!isDown) opener = null
            }
        }
        if (isDown && repeatCount == 0) heldKey = keyCode else if (!isDown && heldKey == keyCode) heldKey = null
        return swallow
    }
}
