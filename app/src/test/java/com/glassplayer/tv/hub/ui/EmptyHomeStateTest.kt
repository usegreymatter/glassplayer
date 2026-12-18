package com.glassplayer.tv.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class EmptyHomeStateTest {
    @Test fun kidsNeverGetTheAdultMessage() {
        assertEquals(EmptyHome.KIDS, emptyHomeState(kidsViewer = true, hasRows = false, isLoading = false))
    }

    @Test fun adultWithNothingGetsACalmMessage() {
        assertEquals(EmptyHome.GENERAL, emptyHomeState(kidsViewer = false, hasRows = false, isLoading = false))
    }

    @Test fun loadingOrContentShowsNoMessage() {
        assertEquals(EmptyHome.NONE, emptyHomeState(kidsViewer = false, hasRows = false, isLoading = true))
        assertEquals(EmptyHome.NONE, emptyHomeState(kidsViewer = true, hasRows = true, isLoading = false))
    }
}
