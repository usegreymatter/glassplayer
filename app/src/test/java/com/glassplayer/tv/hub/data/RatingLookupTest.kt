package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class RatingLookupTest {

    @get:Rule val tmp = TemporaryFolder()

    private val server = FakeRatingTmdb()
    private val store by lazy { RatingStore(File(tmp.root, "ratings.json")) }
    private val lookup by lazy { RatingLookup(server.client(), store) }

    @After
    fun release() {
        server.gate?.countDown()
    }

    @Test
    fun `one request brings rating and genres and is then stored`() = runBlocking {
        server.body = { id, type -> ratingJson(type, id, "US" to "TV-MA", genres = listOf("Crime")) }
        val expected = RatingEvidence("R", listOf("Crime"))
        assertEquals(expected, lookup.lookup("tv", 9))
        assertEquals(expected, lookup.lookup("tv", 9))
        val url = server.requests.single().url
        assertEquals("/3/tv/9", url.encodedPath)
        assertEquals("content_ratings", url.queryParameter("append_to_response"))
        assertEquals("test-key", url.queryParameter("api_key"))
    }

    @Test
    fun `v4 token is sent as a header only`() = runBlocking {
        val token = "eyJ.test.token"
        RatingLookup(server.client(token), store).lookup("movie", 3)
        val request = server.requests.single()
        assertEquals("Bearer $token", request.header("Authorization"))
        assertNull(request.url.queryParameter("api_key"))
        assertEquals("release_dates", request.url.queryParameter("append_to_response"))
    }

    @Test
    fun `invalid id or media type never makes a request`() = runBlocking {
        assertNull(lookup.lookup("movie", 0))
        assertNull(lookup.lookup("movie", -4))
        assertNull(lookup.lookup("person", 4))
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun `failures and incomplete responses are not stored`() = runBlocking {
        val bad = listOf(
            "nonsense",
            "{}",
            """{"id":1,"genres":[]}""",
            """{"id":1,"release_dates":{"results":[]}}""",
            """{"id":2,"genres":[],"release_dates":{"results":[]}}""",
            """{"id":1,"genres":[{"id":27}],"release_dates":{"results":[]}}""",
            """{"id":1,"genres":[],"release_dates":{"results":[{"iso_3166_1":"US"}]}}""",
            """{"id":1,"genres":[],"release_dates":{"results":[{"iso_3166_1":"US","release_dates":[{}]}]}}"""
        )
        for (text in bad) {
            server.body = { _, _ -> text }
            assertNull(text, lookup.lookup("movie", 1))
            assertNull(text, store.get("movie", 1))
        }
        server.body = { id, type -> ratingJson(type, id, "US" to "G") }
        server.code = 500
        assertNull(lookup.lookup("movie", 1))
        assertNull(store.get("movie", 1))
        server.code = 200
        assertEquals("PG", lookup.lookup("movie", 1)?.certification)
        assertEquals(bad.size + 2, server.requests.size)
    }

    @Test
    fun `at most four requests are in flight across instances`() = runBlocking {
        val gate = CountDownLatch(1).also { server.gate = it }
        val other = RatingLookup(server.client(), store)
        val all = (101..108).map { id ->
            async(start = CoroutineStart.UNDISPATCHED) { (if (id % 2 == 0) lookup else other).lookup("movie", id) }
        }
        assertTrue(server.awaitRequests(4))
        assertFalse(server.arrived.tryAcquire(300, TimeUnit.MILLISECONDS))
        gate.countDown()
        assertEquals(8, all.awaitAll().count { it != null })
        assertEquals(8, server.requests.size)
    }

    @Test
    fun `callers share a flight and one cancelling leaves the other`() = runBlocking {
        val gate = CountDownLatch(1).also { server.gate = it }
        val first = async(start = CoroutineStart.UNDISPATCHED) { lookup.lookup("movie", 201) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { lookup.lookup("movie", 201) }
        assertTrue(server.awaitRequests(1))
        first.cancelAndJoin()
        assertFalse(server.calls.single().isCanceled())
        gate.countDown()
        assertEquals("PG", second.await()?.certification)
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `last caller cancelling cancels the request`() = runBlocking {
        val gate = CountDownLatch(1).also { server.gate = it }
        val first = async(start = CoroutineStart.UNDISPATCHED) { lookup.lookup("movie", 301) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { lookup.lookup("movie", 301) }
        assertTrue(server.awaitRequests(1))
        first.cancelAndJoin()
        second.cancelAndJoin()
        assertTrue(server.calls.single().isCanceled())
        assertNull(store.get("movie", 301))
        gate.countDown()
        assertEquals("PG", lookup.lookup("movie", 301)?.certification)
        assertEquals(2, server.requests.size)
    }
}
