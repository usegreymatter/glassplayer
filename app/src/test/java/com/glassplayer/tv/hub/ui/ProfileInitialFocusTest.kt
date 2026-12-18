package com.glassplayer.tv.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProfileInitialFocusTest {
    @Test
    fun focusesLastUsedProfile() {
        assertEquals("b", initialProfileFocusId(listOf("a", "b", "c"), "b"))
    }

    @Test
    fun fallsBackToFirstWhenActiveMissing() {
        assertEquals("a", initialProfileFocusId(listOf("a", "b"), "zzz"))
        assertNull(initialProfileFocusId(emptyList(), "a"))
    }
}
