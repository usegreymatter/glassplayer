package com.glassplayer.tv.hub.policy

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerAdmitTest {
    private val adult = UserProfile(id = "a", name = "Adult")
    private val kid = UserProfile(id = "k", name = "Kid", isKids = true)

    private fun movie(id: Int, vararg genres: String, cert: String? = null) =
        MediaItemMeta(tmdbId = id, mediaType = "movie", title = "M$id", genres = genres.toList(), certification = cert)

    @Test
    fun kidsRawUnratedAnimation_isDropped() {
        val unratedAnimation = movie(1, "Animation")
        assertEquals(emptyList<MediaItemMeta>(), admit(listOf(unratedAnimation), kid, AdmitSource.RAW))
    }

    @Test
    fun kidsCappedG_isKept_butCappedUnratedAnimationIsDropped() {
        val g = movie(2, "Animation", cert = "G")
        val unratedAnimation = movie(3, "Animation")
        assertEquals(listOf(2),admit(listOf(g, unratedAnimation), kid, AdmitSource.CAPPED).map { it.tmdbId })
    }

    @Test
    fun kidsRawKnownAllowedRating_isKept_pg13AndRDropped() {
        val pool = listOf(movie(4, "Family", cert = "PG"), movie(5, "Drama", cert = "PG-13"), movie(6, "Drama", cert = "R"))
        assertEquals(listOf(4), admit(pool, kid, AdmitSource.RAW).map { it.tmdbId })
        assertEquals(listOf(4), admit(pool, kid, AdmitSource.CAPPED).map { it.tmdbId })
    }

    @Test
    fun kidsBlockedGenreIsDroppedWhateverTheSource() {
        val horrorG = movie(7, "Horror", cert = "G")
        assertEquals(emptyList<MediaItemMeta>(), admit(listOf(horrorG), kid, AdmitSource.CAPPED))
        assertEquals(emptyList<MediaItemMeta>(), admit(listOf(horrorG), kid, AdmitSource.RAW))
    }

    @Test
    fun adultsPassThroughUntouched_forBothSources() {
        val pool = listOf(movie(1, "Horror", cert = "R"), movie(2), movie(3, "Animation"))
        assertEquals(pool, admit(pool, adult, AdmitSource.RAW))
        assertEquals(pool, admit(pool, adult, AdmitSource.CAPPED))
    }

    @Test
    fun admitEntries_kidsNeedKnownAllowedMeta_adultsKeepAll() {
        val known = mapOf(1 to movie(1, "Animation", cert = "G"), 2 to movie(2, "Drama", cert = "R"))
        val ids = listOf(1, 2, 3) // 3 has no known meta
        assertEquals(listOf(1), admitEntries(ids, kid) { known[it] })
        assertEquals(ids, admitEntries(ids, adult) { known[it] })
    }
}
