package com.glassplayer.tv.hub.focus

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onGloballyPositioned

/**
 * A [FocusRequester] that knows whether the node it points at is attached and placed.
 *
 * Root cause of the D4 focus crashes ("FocusRequester is not initialized"): focus was requested on a requester whose
 * node was not composed yet (lazy row off screen) or was already gone (row filtered out, mode switched). Every D4
 * focus move goes through [SafeFocus] so it can only fire on an attached node, retries across frames, and never throws.
 */
@Stable
class SafeFocusTarget(val requester: FocusRequester = FocusRequester()) {
    @Volatile
    var attached: Boolean = false
        private set

    internal fun markPlaced() {
        attached = true
    }

    internal fun markDetached() {
        attached = false
    }
}

/** Attaches [target]'s requester and tracks placement/disposal so [SafeFocus.requestWhenAttached] can wait for it. */
fun Modifier.safeFocusTarget(target: SafeFocusTarget): Modifier = composed {
    DisposableEffect(target) { onDispose { target.markDetached() } }
    Modifier.focusRequester(target.requester).onGloballyPositioned { target.markPlaced() }
}

/** The ONLY place in the app's UI code allowed to call `FocusRequester.requestFocus()` (SafeFocusSourceGuardTest). */
object SafeFocus {
    const val DEFAULT_ATTEMPTS = 6

    /** One immediate try for key and click handlers, which cannot suspend; false when the node is not attached. */
    fun requestNow(requester: FocusRequester): Boolean = try {
        requester.requestFocus()
        true
    } catch (ignored: IllegalStateException) {
        false
    }

    /**
     * The raw call for [FocusIntentOwner] intents, which own the retry/ordering themselves: throws the
     * [IllegalStateException] of a requester that is not attached, so the intent can wait one frame and ask again.
     */
    internal fun requestOrThrow(requester: FocusRequester) {
        requester.requestFocus()
    }

    /** Index clamped into `0..size-1`; 0 for an empty list, so it is always safe to hand to a "focus item N" call. */
    fun clampIndex(index: Int, size: Int): Int = if (size <= 0) 0 else index.coerceIn(0, size - 1)

    /**
     * Pure retry core: asks for focus only while [isAttached]; a thrown [IllegalStateException] (node vanished
     * between the check and the call) counts as "not yet" and the next frame is awaited. Never throws, true on success.
     */
    suspend fun requestWithRetry(
        isAttached: () -> Boolean,
        request: () -> Unit,
        awaitFrame: suspend () -> Unit,
        attempts: Int = DEFAULT_ATTEMPTS
    ): Boolean {
        repeat(attempts.coerceAtLeast(1)) {
            if (isAttached()) {
                try {
                    request()
                    return true
                } catch (ignored: IllegalStateException) {
                    // not initialized / detached right now: fall through and wait one frame
                }
            }
            awaitFrame()
        }
        return false
    }

    /** Focuses [target] once its node is placed; waits (up to [attempts] frames) while it is not composed yet. */
    suspend fun requestWhenAttached(target: SafeFocusTarget, attempts: Int = DEFAULT_ATTEMPTS): Boolean =
        requestWithRetry({ target.attached }, { target.requester.requestFocus() }, { withFrameNanos { } }, attempts)

    /** For requesters handed in by a host that cannot expose attachment: retries across frames, swallows the ISE. */
    suspend fun requestWhenAttached(requester: FocusRequester, attempts: Int = DEFAULT_ATTEMPTS): Boolean =
        requestWithRetry({ true }, { requester.requestFocus() }, { withFrameNanos { } }, attempts)
}
