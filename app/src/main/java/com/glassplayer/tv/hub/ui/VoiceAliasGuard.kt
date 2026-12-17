package com.glassplayer.tv.hub.ui

enum class VoiceAliasDecision { START, DEFER_UNTIL_RESUMED, DROP }

/**
 * Pure guard for the exported `.VoiceLauncherActivity` alias. Any app can fire that intent, so
 * capture starts only when the activity is actually in the foreground, the profile picker is
 * not blocking, and the launch is not a duplicate. A launch that arrives before the activity
 * resumes is deferred briefly instead of started. The Star-button ACTION_MAIN path in
 * `MainActivity.onNewIntent` does not use this guard.
 */
object VoiceAliasGuard {
    const val DEBOUNCE_MS = 600L
    const val DEFER_TTL_MS = 3_000L

    fun decide(
        isForeground: Boolean,
        pickerLocked: Boolean,
        nowMs: Long,
        lastStartMs: Long?
    ): VoiceAliasDecision = when {
        pickerLocked -> VoiceAliasDecision.DROP
        lastStartMs != null && nowMs - lastStartMs < DEBOUNCE_MS -> VoiceAliasDecision.DROP
        !isForeground -> VoiceAliasDecision.DEFER_UNTIL_RESUMED
        else -> VoiceAliasDecision.START
    }

    /**
     * Final check at the actual launch boundary (inside the posted runnable). A request is stale
     * if the activity paused (epoch bumped), another launch claimed the shared debounce stamp,
     * the picker opened, or the activity is no longer RESUMED.
     */
    fun shouldLaunchAtBoundary(
        isResumed: Boolean,
        pickerLocked: Boolean,
        requestEpoch: Int,
        currentEpoch: Int,
        requestStampMs: Long,
        currentStampMs: Long
    ): Boolean = isResumed && !pickerLocked && requestEpoch == currentEpoch && requestStampMs == currentStampMs

    /** A deferred launch is honoured on resume only if it is recent. */
    fun isDeferredFresh(deferredAtMs: Long, nowMs: Long): Boolean =
        nowMs - deferredAtMs in 0..DEFER_TTL_MS
}
