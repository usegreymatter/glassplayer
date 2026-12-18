package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.ui.MAX_PLACEHOLDER_AUTO_SKIPS
import com.glassplayer.tv.hub.ui.PLACEHOLDER_SKIP_DEADLINE_MS
import com.glassplayer.tv.hub.ui.SkipDecision
import com.glassplayer.tv.hub.ui.decidePlaceholderSkip
import com.glassplayer.tv.hub.ui.remainingSkipMs
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaceholderSkipPolicyTest {

    @Test
    fun limits_areTwoSkipsAndFifteenSeconds() {
        assertEquals(2, MAX_PLACEHOLDER_AUTO_SKIPS)
        assertEquals(15_000L, PLACEHOLDER_SKIP_DEADLINE_MS)
    }

    @Test
    fun firstTwoSkipsAreAllowed_thirdAsksTheViewer() {
        assertEquals(SkipDecision.TRY_NEXT, decidePlaceholderSkip(skipsUsed = 0, elapsedMs = 0L, untriedCount = 5))
        assertEquals(SkipDecision.TRY_NEXT, decidePlaceholderSkip(skipsUsed = 1, elapsedMs = 4_000L, untriedCount = 4))
        assertEquals(SkipDecision.ASK_VIEWER, decidePlaceholderSkip(skipsUsed = 2, elapsedMs = 6_000L, untriedCount = 3))
        // The old cap of 5 can never come back through a larger count
        assertEquals(SkipDecision.ASK_VIEWER, decidePlaceholderSkip(skipsUsed = 5, elapsedMs = 0L, untriedCount = 9))
    }

    @Test
    fun deadlineEndsTheLoop_evenWithSkipsLeft() {
        assertEquals(SkipDecision.TRY_NEXT, decidePlaceholderSkip(0, PLACEHOLDER_SKIP_DEADLINE_MS - 1L, 3))
        assertEquals(SkipDecision.ASK_VIEWER, decidePlaceholderSkip(0, PLACEHOLDER_SKIP_DEADLINE_MS, 3))
        assertEquals(SkipDecision.ASK_VIEWER, decidePlaceholderSkip(1, PLACEHOLDER_SKIP_DEADLINE_MS + 10_000L, 3))
    }

    @Test
    fun nothingLeftToTry_asksTheViewer() {
        assertEquals(SkipDecision.ASK_VIEWER, decidePlaceholderSkip(0, 0L, 0))
    }

    @Test
    fun remainingBudgetShrinksAndNeverGoesNegative() {
        assertEquals(15_000L, remainingSkipMs(0L))
        assertEquals(9_000L, remainingSkipMs(6_000L))
        assertEquals(0L, remainingSkipMs(20_000L))
    }
}
