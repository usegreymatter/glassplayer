package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RatingStoreTest {

    @get:Rule val tmp = TemporaryFolder()

    private var now = 1_000_000L
    private val file by lazy { File(tmp.root, "ratings.json") }
    private fun store() = RatingStore(file) { now }

    @Test
    fun `found rating lives thirty days and survives a restart`() {
        val evidence = RatingEvidence("R", listOf("Horror"))
        store().put("movie", 5, evidence)
        now += RatingStore.FOUND_TTL_MS - 1
        assertEquals(evidence, store().get("movie", 5))
        assertNull(store().get("tv", 5))
        now += 1
        assertNull(store().get("movie", 5))
    }

    @Test
    fun `no rating lives three days`() {
        val evidence = RatingEvidence(null, listOf("Family"))
        val store = store()
        store.put("tv", 7, evidence)
        now += RatingStore.NONE_TTL_MS - 1
        assertEquals(evidence, store.get("tv", 7))
        now += 1
        assertNull(store.get("tv", 7))
    }

    @Test
    fun `entry from the future is not trusted`() {
        val store = store()
        store.put("movie", 5, RatingEvidence("PG", emptyList()))
        now -= 1
        assertNull(store.get("movie", 5))
    }

    @Test
    fun `corrupt or unreadable file is no evidence and can be rewritten`() {
        val bad = listOf(
            "not json",
            """{"movie:5":{"c":"PG","g":[""",
            """{"movie:5":{"c":"G13","g":[],"at":1000000}}""",
            """{"movie:5":{"g":[],"at":1000000}}"""
        )
        for (text in bad) {
            file.writeText(text)
            assertNull(text, store().get("movie", 5))
        }
        store().put("movie", 5, RatingEvidence("PG", emptyList()))
        assertEquals("PG", store().get("movie", 5)?.certification)
        assertNull(RatingStore(tmp.newFolder("dir")) { now }.get("movie", 5))
    }
}
