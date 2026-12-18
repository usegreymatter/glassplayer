package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Who's watching" must never crash for focus: pure fallback plan + a source guard on every requestFocus. */
class ProfileFocusNeverCrashesTest {
    private fun read(relative: String): String {
        val file = listOf(File("src/main/$relative"), File("app/src/main/$relative")).firstOrNull { it.exists() }
            ?: error("Could not locate $relative from ${File(".").absolutePath}")
        return file.readText()
    }

    private fun bodyOf(src: String, fn: String): String {
        val start = src.indexOf("fun $fn(")
        assertTrue("$fn not found", start >= 0)
        var depth = 0
        var i = src.indexOf('{', start)
        val begin = i
        while (i < src.length) {
            if (src[i] == '{') depth++
            if (src[i] == '}') { depth--; if (depth == 0) return src.substring(begin, i + 1) }
            i++
        }
        error("unbalanced $fn")
    }

    @Test fun focusInitialProfileTile_focusesOnlyThroughSafeFocus() {
        val body = bodyOf(read("java/com/glassplayer/tv/hub/ui/ProfileInitialFocus.kt"), "focusInitialProfileTile")
        assertEquals("target and fallback", 2, Regex("SafeFocus\\.requestWhenAttached\\(").findAll(body).count())
        assertTrue("no raw requestFocus", !body.contains("requestFocus()"))
        // CancellationException is an IllegalStateException: a catch here could swallow it.
        assertTrue("the helper must not catch", !body.contains("catch ("))
    }

    @Test fun focusInitialProfile_inScreenHasNoRawRequestFocus() {
        val screen = read("java/com/glassplayer/tv/hub/ui/HubProfileScreen.kt")
        val start = screen.indexOf("suspend fun focusInitialProfile()")
        assertTrue(start >= 0)
        val region = screen.substring(start, screen.indexOf("LaunchedEffect", start))
        assertTrue("screen must delegate to the guarded helper", region.contains("focusInitialProfileTile("))
        assertTrue("no raw requestFocus in focusInitialProfile", !region.contains("requestFocus()"))
    }

    @Test fun fallbackIndex_isFirstVisibleTile() {
        assertEquals(2, profileFallbackFocusIndex(listOf(4, 2, 3), 6))
    }

    @Test fun fallbackIndex_ignoresNonProfileItems() {
        // index 6 is the trailing "add profile" tile when there are 6 profiles
        assertEquals(5, profileFallbackFocusIndex(listOf(5, 6), 6))
        assertNull(profileFallbackFocusIndex(listOf(6), 6))
    }

    @Test fun fallbackIndex_skipsTargetEvenWhenItIsFirstVisible() {
        assertEquals(3, profileFallbackFocusIndex(listOf(2, 3, 4), 6, targetIndex = 2))
        assertEquals(2, profileFallbackFocusIndex(listOf(2, 3, 4), 6, targetIndex = 4))
        assertEquals(2, profileFallbackFocusIndex(listOf(2), 6, targetIndex = 2)) // only tile: target itself
    }

    @Test fun fallbackIndex_nullWhenNothingVisible() {
        assertNull(profileFallbackFocusIndex(emptyList(), 3))
    }
}
