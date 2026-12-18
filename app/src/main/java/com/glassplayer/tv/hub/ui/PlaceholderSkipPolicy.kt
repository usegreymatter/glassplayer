package com.glassplayer.tv.hub.ui

/** At most this many automatic version switches per playback launch before the viewer chooses. */
internal const val MAX_PLACEHOLDER_AUTO_SKIPS = 2

/** Total time the automatic switching may take, from the first placeholder detection. */
internal const val PLACEHOLDER_SKIP_DEADLINE_MS = 15_000L

internal enum class SkipDecision { TRY_NEXT, ASK_VIEWER }

/**
 * Pure decision for the placeholder auto-skip: keep trying only while skips remain, time remains and
 * an untried version exists. Otherwise the viewer gets a plain choice.
 */
internal fun decidePlaceholderSkip(
    skipsUsed: Int,
    elapsedMs: Long,
    untriedCount: Int,
    maxSkips: Int = MAX_PLACEHOLDER_AUTO_SKIPS,
    deadlineMs: Long = PLACEHOLDER_SKIP_DEADLINE_MS
): SkipDecision =
    if (untriedCount <= 0 || skipsUsed >= maxSkips || elapsedMs >= deadlineMs) {
        SkipDecision.ASK_VIEWER
    } else {
        SkipDecision.TRY_NEXT
    }

/** Time left of the skip deadline, never negative. */
internal fun remainingSkipMs(elapsedMs: Long, deadlineMs: Long = PLACEHOLDER_SKIP_DEADLINE_MS): Long =
    (deadlineMs - elapsedMs).coerceAtLeast(0L)
