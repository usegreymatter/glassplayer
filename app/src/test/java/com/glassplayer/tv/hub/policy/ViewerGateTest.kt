package com.glassplayer.tv.hub.policy

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerGateTest {
    private val kid = UserProfile(id = "k", name = "Kid", isKids = true)
    private val adult = UserProfile(id = "a", name = "Adult")

    private fun item(cert: String?, vararg genres: String, type: String = "movie") =
        MediaItemMeta(tmdbId = 1, mediaType = type, title = "T", genres = genres.toList(), certification = cert)

    @Test
    fun kidsAllowedRatings() {
        listOf("G", "PG", "pg", " TV-Y ", "TV-Y7", "TV-Y7-FV", "TV-G", "TV-PG").forEach {
            assertTrue("$it", isAllowedForViewer(item(it, "Comedy"), kid))
        }
    }

    @Test
    fun kidsBlockedRatings() {
        listOf("PG-13", "R", "NC-17", "TV-14", "TV-MA", "X", "garbage").forEach {
            assertFalse("$it", isAllowedForViewer(item(it, "Animation", "Family"), kid))
        }
    }

    @Test
    fun unratedFailsClosedUnlessAnimationFamilyOrKids() {
        assertFalse(isAllowedForViewer(item(null, "Action"), kid))
        assertFalse(isAllowedForViewer(item("", "Comedy"), kid))
        assertFalse(isAllowedForViewer(item("NR"), kid))
        assertTrue(isAllowedForViewer(item(null, "Animation"), kid))
        assertTrue(isAllowedForViewer(item("NR", "Family"), kid))
        assertTrue(isAllowedForViewer(item(null, "Kids", type = "tv"), kid))
    }

    @Test
    fun horrorThrillerCrimeWarNeverReachKids_evenWhenRatedPg() {
        listOf("Horror", "Thriller", "Crime", "War").forEach {
            assertFalse(it, isAllowedForViewer(item("PG", it), kid))
            assertFalse(it, isAllowedForViewer(item(null, "Animation", it), kid))
        }
    }

    @Test
    fun strictMode_kidsNeedAKnownAllowedRating_adultsUnchanged() {
        assertFalse(ViewerGate.isAllowedStrict(item(null, "Animation"), kid))
        assertFalse(ViewerGate.isAllowedStrict(item("NR", "Family"), kid))
        assertFalse(ViewerGate.isAllowedStrict(item("R", "Animation"), kid))
        assertFalse(ViewerGate.isAllowedStrict(item("PG", "Horror"), kid))
        assertTrue(ViewerGate.isAllowedStrict(item("PG", "Animation"), kid))
        assertTrue(ViewerGate.isAllowedStrict(item("TV-Y7", "Kids", type = "tv"), kid))
        assertTrue(ViewerGate.isAllowedStrict(item(null, "Action"), adult))
    }

    @Test
    fun adultsSeeEverything() {
        assertTrue(isAllowedForViewer(item("R", "Horror"), adult))
        assertTrue(isAllowedForViewer(item("TV-MA", "Thriller", type = "tv"), adult))
        assertTrue(isAllowedForViewer(item(null), adult))
        assertEquals(true, ViewerGate.isAllowed(item(null), adult))
    }
}
