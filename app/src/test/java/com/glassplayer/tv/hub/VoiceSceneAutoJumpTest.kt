package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.ui.isNaturalLanguageVoiceQuery
import com.glassplayer.tv.hub.ui.selectBestSceneCandidate
import com.glassplayer.tv.hub.ui.shouldAutoChooseBestStream
import com.glassplayer.tv.hub.voice.SceneCandidate
import com.glassplayer.tv.hub.voice.SceneSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSceneAutoJumpTest {

    @Test
    fun selectBestSceneCandidate_picksHighestConfidenceDeterministicallyRegardlessOfOrder() {
        val low = SceneCandidate(
            label = "Hornburg Arrival",
            timestampSec = 5400.0,
            confidence = 0.48,
            source = SceneSource.ESTIMATE
        )
        val medium = SceneCandidate(
            label = "Battle of Helm's Deep",
            timestampSec = 7120.0,
            confidence = 0.70,
            source = SceneSource.SUBTITLE
        )
        val high = SceneCandidate(
            label = "Aftermath of Helm's Deep",
            timestampSec = 9480.0,
            confidence = 0.91,
            source = SceneSource.CHAPTER
        )

        val fromSorted = selectBestSceneCandidate(listOf(high, medium, low))
        val fromReversed = selectBestSceneCandidate(listOf(low, medium, high))
        val fromShuffled = selectBestSceneCandidate(listOf(medium, high, low))

        assertEquals(high, fromSorted)
        assertEquals(high, fromReversed)
        assertEquals(high, fromShuffled)
    }

    @Test
    fun selectBestSceneCandidate_autoSelectsBestEvenWhenMultipleOrBelowLegacyThreshold() {
        val driftCappedBest = SceneCandidate(
            label = "After Helm's Deep",
            timestampSec = 9300.0,
            confidence = 0.70,
            source = SceneSource.SUBTITLE
        )
        val runnerUp = SceneCandidate(
            label = "Ents Attack Isengard",
            timestampSec = 9850.0,
            confidence = 0.62,
            source = SceneSource.SUBTITLE
        )

        val selected = selectBestSceneCandidate(listOf(runnerUp, driftCappedBest))
        assertNotNull(selected)
        assertEquals(driftCappedBest, selected)
        assertEquals(9300.0, selected!!.timestampSec, 0.001)
    }

    @Test
    fun selectBestSceneCandidate_breaksTiesBySourcePriorityThenEarlierTimestamp() {
        val estimate = SceneCandidate(
            label = "Estimate Match",
            timestampSec = 3000.0,
            confidence = 0.75,
            source = SceneSource.ESTIMATE
        )
        val subtitle = SceneCandidate(
            label = "Subtitle Match",
            timestampSec = 3100.0,
            confidence = 0.75,
            source = SceneSource.SUBTITLE
        )
        val chapter = SceneCandidate(
            label = "Chapter Match",
            timestampSec = 3200.0,
            confidence = 0.75,
            source = SceneSource.CHAPTER
        )

        assertEquals(chapter, selectBestSceneCandidate(listOf(estimate, subtitle, chapter)))
        assertEquals(subtitle, selectBestSceneCandidate(listOf(estimate, subtitle)))

        val laterSameSource = SceneCandidate(
            label = "Later Beat",
            timestampSec = 4200.0,
            confidence = 0.85,
            source = SceneSource.SUBTITLE
        )
        val earlierSameSource = SceneCandidate(
            label = "Earlier Beat",
            timestampSec = 4050.0,
            confidence = 0.85,
            source = SceneSource.SUBTITLE
        )
        assertEquals(
            earlierSameSource,
            selectBestSceneCandidate(listOf(laterSameSource, earlierSameSource))
        )
        assertEquals(
            earlierSameSource,
            selectBestSceneCandidate(listOf(earlierSameSource, laterSameSource))
        )
    }

    @Test
    fun selectBestSceneCandidate_returnsNullForEmptyList() {
        assertNull(selectBestSceneCandidate(emptyList()))
    }

    @Test
    fun shouldAutoChooseBestStream_returnsTrueWheneverPendingSceneQueryIsNonBlank() {
        assertTrue(
            shouldAutoChooseBestStream(
                alwaysChooseSource = true,
                forceInstant = false,
                pendingSceneQuery = "past the Battle of Helm's Deep"
            )
        )
        assertTrue(
            shouldAutoChooseBestStream(
                alwaysChooseSource = true,
                forceInstant = true,
                pendingSceneQuery = "past the Battle of Helm's Deep"
            )
        )
        assertTrue(
            shouldAutoChooseBestStream(
                alwaysChooseSource = false,
                forceInstant = false,
                pendingSceneQuery = "docking scene"
            )
        )
    }

    @Test
    fun shouldAutoChooseBestStream_respectsAlwaysChooseSourceWhenNoSceneQueryAndNotForced() {
        assertFalse(
            shouldAutoChooseBestStream(
                alwaysChooseSource = true,
                forceInstant = false,
                pendingSceneQuery = null
            )
        )
        assertFalse(
            shouldAutoChooseBestStream(
                alwaysChooseSource = true,
                forceInstant = false,
                pendingSceneQuery = "   "
            )
        )
        assertTrue(
            shouldAutoChooseBestStream(
                alwaysChooseSource = false,
                forceInstant = false,
                pendingSceneQuery = null
            )
        )
        assertTrue(
            shouldAutoChooseBestStream(
                alwaysChooseSource = true,
                forceInstant = true,
                pendingSceneQuery = null
            )
        )
    }

    @Test
    fun isNaturalLanguageVoiceQuery_recognizesPlayAndGoPastSceneRequests() {
        assertTrue(
            isNaturalLanguageVoiceQuery(
                "Play Lord of the Rings: The Two Towers and go past the Battle of Helm's Deep"
            )
        )
        assertTrue(isNaturalLanguageVoiceQuery("Play Dune and go past credits"))
    }

    @Test
    fun ambiguityGate_autoPlaysReturnOfTheKingBlockbusterOverBehindTheScenesAnd1980Special() {
        val candidates = listOf(
            com.glassplayer.tv.hub.voice.VoiceMediaCandidate(
                tmdbId = 122,
                mediaType = com.glassplayer.tv.hub.voice.MediaKind.MOVIE,
                title = "The Lord of the Rings: The Return of the King",
                year = 2003,
                popularity = 140.0,
                voteCount = 24_000
            ),
            com.glassplayer.tv.hub.voice.VoiceMediaCandidate(
                tmdbId = 1362,
                mediaType = com.glassplayer.tv.hub.voice.MediaKind.MOVIE,
                title = "The Return of the King",
                year = 1980,
                popularity = 18.0,
                voteCount = 240,
                isAnimated = true
            ),
            com.glassplayer.tv.hub.voice.VoiceMediaCandidate(
                tmdbId = 99999,
                mediaType = com.glassplayer.tv.hub.voice.MediaKind.MOVIE,
                title = "Behind the Scenes: The Lord of the Rings: The Return of the King",
                year = 2003,
                popularity = 85.0,
                voteCount = 15
            )
        )

        val decision = com.glassplayer.tv.hub.voice.VoiceSessionController.evaluateAmbiguityGate(
            query = "Lord of the Rings: The Return of the King",
            candidates = candidates
        )
        assertTrue(decision is com.glassplayer.tv.hub.voice.VoiceSessionController.GateDecision.AutoPlay)
        assertEquals(122, (decision as com.glassplayer.tv.hub.voice.VoiceSessionController.GateDecision.AutoPlay).winner.tmdbId)
    }

    @Test
    fun sceneJumpResolver_detectsAfterQueriesForExactPostMomentJump() {
        assertTrue(com.glassplayer.tv.hub.voice.SceneJumpResolver.isAfterSceneQuery("right after Gandalf hits Lord Denethor"))
        assertTrue(com.glassplayer.tv.hub.voice.SceneJumpResolver.isAfterSceneQuery("go past the Battle of Helm's Deep"))
        assertEquals(false, com.glassplayer.tv.hub.voice.SceneJumpResolver.isAfterSceneQuery("the Battle of Helm's Deep"))
    }
}
