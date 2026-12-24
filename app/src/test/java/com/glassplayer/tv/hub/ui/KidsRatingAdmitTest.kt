package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.FakeRatingTmdb
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RatingLookup
import com.glassplayer.tv.hub.data.RatingStore
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.data.ratingJson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class KidsRatingAdmitTest {

    @get:Rule val tmp = TemporaryFolder()

    private val server = FakeRatingTmdb()
    private val admit by lazy {
        KidsRatingAdmit(RatingLookup(server.client(), RatingStore(File(tmp.root, "ratings.json"))))
    }
    private val kid = UserProfile(id = "k", name = "Kid", isKids = true)
    private val adult = UserProfile(id = "a", name = "Adult")

    private fun item(id: Int, certification: String? = null, genres: List<String> = emptyList()) =
        MediaItemMeta(tmdbId = id, mediaType = "movie", title = "t$id", genres = genres, certification = certification)

    @Test
    fun `adult gets the same list and causes no requests`() = runBlocking {
        val items = listOf(item(1, "R"), item(2))
        assertSame(items, admit.rated(items, adult))
        assertSame(items, admit.ratedFromStore(items, adult))
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun `evidence overwrites a supplied allowance`() = runBlocking {
        server.body = { id, type -> ratingJson(type, id, "US" to "R") }
        assertEquals("R", admit.rated(listOf(item(11, "PG")), kid).single().certification)
    }

    @Test
    fun `a supplied refusal is never turned into permission`() = runBlocking {
        for ((index, label) in listOf("R", "PG-13", "TV-14", "U").withIndex()) {
            val out = admit.rated(listOf(item(20 + index, label)), kid).single()
            assertEquals(label, out.certification)
        }
    }

    @Test
    fun `no evidence clears a supplied or old value`() = runBlocking {
        server.code = 500
        val out = admit.rated(listOf(item(31, "PG"), item(0, "G"), item(-5, "TV-Y")), kid)
        out.forEach { assertNull(it.title, it.certification) }
        server.code = 200
        server.body = { id, type -> ratingJson(type, id) }
        assertNull(admit.rated(listOf(item(32, "PG")), kid).single().certification)
    }

    @Test
    fun `genres are the union of both sources`() = runBlocking {
        server.body = { id, type -> ratingJson(type, id, "US" to "G", genres = listOf("Horror", "Family")) }
        val out = admit.rated(listOf(item(41, genres = listOf("Family", "Comedy"))), kid).single()
        assertEquals(listOf("Family", "Comedy", "Horror"), out.genres)
    }

    @Test
    fun `store variant uses stored evidence and never the network`() = runBlocking {
        assertNull(admit.ratedFromStore(listOf(item(51, "PG")), kid).single().certification)
        assertTrue(server.requests.isEmpty())
        admit.rated(listOf(item(51)), kid)
        assertEquals("PG", admit.ratedFromStore(listOf(item(51)), kid).single().certification)
        assertEquals(1, server.requests.size)
    }
}
