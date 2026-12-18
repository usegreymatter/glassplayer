package com.glassplayer.tv.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProfileFocusPlanTest {
    private val ids = listOf("a", "b", "c", "d", "e", "f")

    @Test
    fun offScreenTarget_needsScrollBeforeFocus() {
        assertEquals(ProfileFocusPlan(5, needsScroll = true), profileFocusPlan(ids, "f", listOf(0, 1, 2)))
    }

    @Test
    fun visibleTarget_focusesWithoutScroll() {
        assertEquals(ProfileFocusPlan(1, needsScroll = false), profileFocusPlan(ids, "b", listOf(0, 1, 2)))
    }

    @Test
    fun emptyVisibleWindow_isTreatedAsOffScreen() {
        assertEquals(ProfileFocusPlan(0, needsScroll = true), profileFocusPlan(ids, "a", emptyList()))
    }

    @Test
    fun missingOrNullTarget_hasNoPlan() {
        assertNull(profileFocusPlan(ids, "zzz", listOf(0)))
        assertNull(profileFocusPlan(ids, null, listOf(0)))
        assertNull(profileFocusPlan(emptyList(), "a", emptyList()))
    }
}
