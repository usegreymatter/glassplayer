package com.glassplayer.tv.hub.focus

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * ONE focus-intent owner per screen.
 *
 * Root cause it removes: several independent LaunchedEffects/retry loops each called SafeFocus on the same screen with
 * no single owner or ordering, so late/stale requests stole focus. Rule: every [request] bumps [epoch] and cancels the
 * previous job; an intent holds the [FocusIntentScope.token] it was born with and may only touch focus while that token
 * is still [isLive], checked before every attempt and after every awaited frame. [cancel] = "someone else owns focus now"
 * (the viewer moved focus themselves, or an overlay opened).
 *
 * Initial focus, restore-after-Back/modal and source focus of a screen all go through its owner; a screen file never
 * moves focus from an effect itself (FocusOwnerSourceGuardTest).
 */
@Stable
class FocusIntentOwner(
    private val scope: CoroutineScope,
    internal val awaitFrame: suspend () -> Unit = { withFrameNanos { } }
) {
    @Volatile
    var epoch: Int = 0
        private set
    private var job: Job? = null

    val currentToken: Int get() = epoch

    fun isLive(token: Int): Boolean = token == epoch

    /** Supersedes any earlier intent and runs [block] as the new one; safe from effects, key handlers, BackHandler. */
    @Synchronized
    fun request(block: suspend FocusIntentScope.() -> Unit): Int {
        val token = ++epoch
        job?.cancel()
        job = scope.launch { FocusIntentScope(this@FocusIntentOwner, token).block() }
        return token
    }

    fun request(target: SafeFocusTarget, attempts: Int = SafeFocus.DEFAULT_ATTEMPTS): Int = request { focus(target, attempts) }
    fun request(requester: FocusRequester, attempts: Int = SafeFocus.DEFAULT_ATTEMPTS): Int = request { focus(requester, attempts) }

    /** Drops any pending intent (viewer / another control / an overlay took focus). */
    @Synchronized
    fun cancel() {
        epoch++
        job?.cancel()
        job = null
    }
}

/** How a [FocusIntentScope.confirm] ended. Only [FOCUSED] means the node reported focus. */
enum class Landing { FOCUSED, REQUESTED, NEVER_ATTACHED, SUPERSEDED }

class FocusIntentScope(private val owner: FocusIntentOwner, val token: Int) {
    val live: Boolean get() = owner.isLive(token)

    suspend fun focus(
        target: SafeFocusTarget,
        attempts: Int = SafeFocus.DEFAULT_ATTEMPTS,
        alreadyThere: () -> Boolean = { false }
    ): Boolean = run({ target.attached }, { SafeFocus.requestOrThrow(target.requester) }, alreadyThere, attempts)

    suspend fun focus(
        requester: FocusRequester,
        attempts: Int = SafeFocus.DEFAULT_ATTEMPTS,
        alreadyThere: () -> Boolean = { false }
    ): Boolean = run({ true }, { SafeFocus.requestOrThrow(requester) }, alreadyThere, attempts)

    /** Bounded loop, one awaited frame per miss; a superseded intent returns false without touching focus. */
    internal suspend fun run(
        attached: () -> Boolean,
        request: () -> Unit,
        alreadyThere: () -> Boolean,
        attempts: Int = SafeFocus.DEFAULT_ATTEMPTS
    ): Boolean {
        repeat(attempts.coerceAtLeast(1)) {
            if (!live) return false
            if (alreadyThere()) return true
            if (attached()) {
                try {
                    request()
                    return true
                } catch (ignored: IllegalStateException) {
                    // node vanished between the check and the call: wait one frame
                }
            }
            owner.awaitFrame()
            if (!live) return false
        }
        return false
    }

    /**
     * Ask, then confirm by observation: a request made while a lazy row is still composing is silently lost, so ask
     * again (one awaited frame apart, at most [attempts] times) until [isFocused]. Stops the moment the intent is
     * superseded or cancelled, so a retry can never pull focus back from wherever the viewer went.
     */
    internal suspend fun confirm(
        request: () -> Unit,
        isFocused: () -> Boolean,
        attempts: Int = CONFIRM_ATTEMPTS
    ): Landing {
        var asked = false
        repeat(attempts.coerceAtLeast(1)) {
            if (!live) return Landing.SUPERSEDED
            if (isFocused()) return Landing.FOCUSED
            try {
                request()
                asked = true
            } catch (ignored: IllegalStateException) {
                // not attached yet: wait one frame
            }
            owner.awaitFrame()
        }
        return when {
            !live -> Landing.SUPERSEDED
            isFocused() -> Landing.FOCUSED
            asked -> Landing.REQUESTED
            else -> Landing.NEVER_ATTACHED
        }
    }

    internal companion object {
        const val CONFIRM_ATTEMPTS = 12
    }
}

/**
 * Entering a lazy list's row: scroll it into the list once, ask for [requestEntry] until the row reports focus, and use
 * [requestAnchor] only when the entry node never attached at all (never because focus merely landed late or moved on).
 */
internal suspend fun FocusIntentScope.enterRow(
    scroll: suspend () -> Unit,
    requestEntry: () -> Unit,
    requestAnchor: () -> Unit,
    rowHasFocus: () -> Boolean,
    attempts: Int = FocusIntentScope.CONFIRM_ATTEMPTS
): Landing {
    scroll()
    val landing = confirm(requestEntry, rowHasFocus, attempts)
    if (landing == Landing.NEVER_ATTACHED && live) run({ true }, requestAnchor, { false }, attempts = 1)
    return landing
}

@Composable
fun rememberFocusIntentOwner(): FocusIntentOwner {
    val scope = rememberCoroutineScope()
    return remember(scope) { FocusIntentOwner(scope) }
}
