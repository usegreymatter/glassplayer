package com.glassplayer.tv

import com.glassplayer.tv.hub.data.PassthroughMode

/**
 * One definition of "passthrough active" (the resolved bitstream set is non-empty) and the
 * Dialogue Boost / Late-Night rules built on it. Used by the engines' state, the sheets and MainActivity.
 */
internal object AudioDspGate {
    fun passthroughActive(resolved: Set<String>): Boolean = resolved.isNotEmpty()

    /**
     * PCM-only DSP (Dialogue Boost, Late-Night gain) cannot run while the user's explicit ON mode is
     * bitstreaming. AUTO is never blocked: it drops to PCM and rebuilds the sink instead.
     */
    fun dspBlocked(mode: PassthroughMode, resolved: Set<String>): Boolean =
        mode == PassthroughMode.ON && passthroughActive(resolved)

    /**
     * Whether toggling Late-Night needs an engine restart so the new sink matches.
     * [resolvedBefore]/[resolvedAfter] are the resolver outputs with Late-Night off/on (or on/off).
     */
    fun lateNightNeedsRestart(
        isMedia3: Boolean,
        mode: PassthroughMode,
        dialogueBoost: Boolean,
        resolvedBefore: Set<String>,
        resolvedAfter: Set<String>
    ): Boolean = when {
        dspBlocked(mode, resolvedBefore) -> false // sink stays bitstream; only Dim Subs applies
        resolvedBefore != resolvedAfter -> true // AUTO flips between bitstream and PCM
        isMedia3 && !dialogueBoost -> true // the DSP processor flag is read when the sink is built
        else -> false
    }
}
