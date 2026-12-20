package com.glassplayer.tv.hub.focus

import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behaviour of the focus-race MAJORs of the tv3 review (R1 Home, R2 Detail), driven through the real owner and the real
 * intent helpers the screens call. Root cause of all four: independent effects/retry loops requested focus on one screen
 * with no owner, token or ordering, so a stale request stole focus from a newer one.
 */
class FocusRaceMajorsTest {
    private val h = OwnerHarness()

    @After
    fun tearDown() = h.close()

    // ---- R1 StackedHomeRows:140 - entry-focus retry loop kept re-requesting after focus left the rows ----

    @Test
    fun entryRetryStopsTheMomentFocusMovesElsewhere() {
        var entryAsks = 0
        var anchorAsks = 0
        var landing: Landing? = null
        h.owner.request {
            landing = enterRow(scroll = {}, requestEntry = { entryAsks++ }, requestAnchor = { anchorAsks++ }, rowHasFocus = { false })
        }
        assertEquals(1, entryAsks)
        h.frames.tick(2)
        assertEquals(3, entryAsks)
        h.owner.cancel() // the viewer pressed UP to the top capsule
        h.frames.tick(20)
        assertEquals("no request after focus left the rows", 3, entryAsks)
        assertEquals("never falls back to the anchor behind the viewer's back", 0, anchorAsks)
        assertNull("a superseded intent never reports a landing", landing)
    }

    @Test
    fun entryRetryIsBoundedAndUsesTheAnchorOnlyWhenTheEntryNeverAttached() {
        var anchorAsks = 0
        var landing: Landing? = null
        h.owner.request {
            landing = enterRow(
                scroll = {},
                requestEntry = { throw IllegalStateException("FocusRequester is not initialized") },
                requestAnchor = { anchorAsks++ },
                rowHasFocus = { false }
            )
        }
        h.frames.tick(50)
        assertEquals(Landing.NEVER_ATTACHED, landing)
        assertEquals(FocusIntentScope.CONFIRM_ATTEMPTS, h.frames.count)
        assertEquals(1, anchorAsks)
    }

    @Test
    fun entryRetryEndsAsSoonAsTheRowReportsFocusAndDoesNotTouchTheAnchor() {
        var entryAsks = 0
        var anchorAsks = 0
        var rowFocused = false
        var landing: Landing? = null
        h.owner.request {
            landing = enterRow(scroll = {}, requestEntry = { entryAsks++ }, requestAnchor = { anchorAsks++ }, rowHasFocus = { rowFocused })
        }
        h.frames.tick()
        rowFocused = true // the row finished composing and took the request
        h.frames.tick(5)
        assertEquals(Landing.FOCUSED, landing)
        assertEquals(2, entryAsks)
        assertEquals(0, anchorAsks)
    }

    @Test
    fun anAlreadyFocusedRowIsNeverRequestedAgain() {
        var asks = 0
        h.owner.request { enterRow(scroll = {}, requestEntry = { asks++ }, requestAnchor = { asks++ }, rowHasFocus = { true }) }
        assertEquals(0, asks)
    }

    // ---- R1 SpatialCinemaStageHome:170 - rowsOwnFocus survived a modal, so a removed row pulled focus out of it ----

    @Test
    fun anOpenOverlayRevokesRowOwnershipSoARemovedRowCannotStealFocusBack() {
        var rowsOwn = true
        // quick menu opens: rows no longer own focus, whatever was waiting behind it is dropped
        rowsOwn = HomeFocusPolicy.rowsStillOwnFocus(rowsOwn, overlayOpen = true)
        h.owner.cancel()
        assertFalse(rowsOwn)
        // "Remove from Continue Watching": the dismiss restores the top bar ...
        var topAsks = 0
        val topToken = h.owner.request { run({ true }, { topAsks++ }, { false }) }
        // ... then the removal lands and the deck set shrinks
        var rowsAsks = 0
        if (HomeFocusPolicy.refocusRowsAfterDeckChange(rowsOwn, overlayOpen = false)) {
            h.owner.request { run({ true }, { rowsAsks++ }, { false }) }
        }
        assertEquals(1, topAsks)
        assertEquals("the removal must not pull focus back down into the rows", 0, rowsAsks)
        assertTrue("the top-bar restore is still the live intent", h.owner.isLive(topToken))
    }

    @Test
    fun rowsKeepOwningFocusWhenNoOverlayIsUp() {
        assertTrue(HomeFocusPolicy.refocusRowsAfterDeckChange(rowsOwn = true, overlayOpen = false))
        assertFalse(HomeFocusPolicy.refocusRowsAfterDeckChange(rowsOwn = true, overlayOpen = true))
        assertFalse(HomeFocusPolicy.refocusRowsAfterDeckChange(rowsOwn = false, overlayOpen = false))
        assertFalse(HomeFocusPolicy.refocusRowsAfterDeckChange(rowsOwn = false, overlayOpen = true))
    }

    // ---- R2 HubDetailScreen:129 - initial Play focus raced focusSourcesOnOpen / returnVersion ----

    @Test
    fun openingOnVersionsNeverRequestsPlayFirst() {
        assertEquals(DetailStart.SOURCES, DetailFocusPolicy.start(sourcesRequested = true))
        assertEquals(DetailStart.PLAY, DetailFocusPolicy.start(sourcesRequested = false))
    }

    @Test
    fun aPlayRequestStillWaitingForItsNodeCannotLandAfterTheVersionsIntent() {
        var playAttached = false
        val log = ArrayList<String>()
        h.owner.request { run({ playAttached }, { log += "play" }, { false }) } // Play node not placed yet
        h.owner.request { run({ true }, { log += "versions" }, { false }) } // Versions intent supersedes it
        playAttached = true // the Play node is placed afterwards
        h.frames.tick(3)
        assertEquals(listOf("versions"), log)
    }

    // ---- R2 HubDetailScreen:183 - pendingSourceFocus effect re-scrolled and stole focus on every state flip ----

    @Test
    fun versionsFocusScrollsOnceWaitsForTheSourcesThenFocusesOnce() {
        var scrolls = 0
        var focuses = 0
        val settled = CompletableDeferred<SourcesWait>()
        var outcome: SourcesOutcome? = null
        h.owner.request {
            outcome = focusSources(
                scrollToSection = { scrolls++ },
                awaitSettled = { settled.await() },
                focusEntry = { focuses++ }
            )
        }
        // loading/streams/episodes flip several times while the intent waits: nothing scrolls or focuses again
        h.frames.tick(5)
        assertEquals(1, scrolls)
        assertEquals(0, focuses)
        settled.complete(SourcesWait.ROWS)
        assertEquals(SourcesOutcome.FOCUSED, outcome)
        assertEquals(1, scrolls)
        assertEquals(1, focuses)
    }

    @Test
    fun theViewerPressingTheDpadWhileWaitingDropsTheVersionsFocus() {
        var focuses = 0
        val settled = CompletableDeferred<SourcesWait>()
        h.owner.request {
            focusSources(scrollToSection = {}, awaitSettled = { settled.await() }, focusEntry = { focuses++ })
        }
        h.owner.cancel() // DOWN to Seasons/Cast: the screen cancels the owner
        settled.complete(SourcesWait.ROWS) // streams arrive later
        assertEquals("streams arriving later must not pull focus back up", 0, focuses)
    }

    @Test
    fun aNewerIntentSupersedesTheVersionsFocus() {
        var focuses = 0
        val settled = CompletableDeferred<SourcesWait>()
        h.owner.request {
            focusSources(scrollToSection = {}, awaitSettled = { settled.await() }, focusEntry = { focuses++ })
        }
        h.owner.request { run({ true }, {}, { false }) } // e.g. Play focus while SmartPlay resolves
        settled.complete(SourcesWait.ROWS)
        assertEquals(0, focuses)
    }

    @Test
    fun settledWithNothingToShowFocusesNothingAndEndsTheIntent() {
        var focuses = 0
        var outcome: SourcesOutcome? = null
        h.owner.request {
            outcome = focusSources(scrollToSection = {}, awaitSettled = { SourcesWait.SETTLED_EMPTY }, focusEntry = { focuses++ })
        }
        assertEquals(SourcesOutcome.NOTHING_TO_FOCUS, outcome)
        assertEquals(0, focuses)
    }

    @Test
    fun sourcesWaitReadsTheSameConditionsTheOldEffectDid() {
        fun sw(rows: Boolean, loadingDetails: Boolean, loadingStreams: Boolean, details: Boolean, tv: Boolean, eps: Boolean) =
            DetailFocusPolicy.sourcesWait(rows, loadingDetails, loadingStreams, details, tv, eps)
        assertEquals(SourcesWait.ROWS, sw(true, true, true, false, true, false))
        assertEquals(SourcesWait.PENDING, sw(false, false, true, true, false, false)) // streams still loading
        assertEquals(SourcesWait.PENDING, sw(false, true, false, true, false, false)) // details still loading
        assertEquals(SourcesWait.PENDING, sw(false, false, false, false, false, false)) // details not there yet
        assertEquals(SourcesWait.PENDING, sw(false, false, false, true, true, false)) // TV without episodes yet
        assertEquals(SourcesWait.SETTLED_EMPTY, sw(false, false, false, true, true, true))
        assertEquals(SourcesWait.SETTLED_EMPTY, sw(false, false, false, true, false, false))
    }
}
