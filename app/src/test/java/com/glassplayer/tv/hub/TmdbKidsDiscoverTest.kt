package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.BrowseQuery
import com.glassplayer.tv.hub.data.KIDS_CAP_CERTIFICATION
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.data.browse
import com.glassplayer.tv.hub.data.kidsDiscover
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Kids "trending" must be a rating-capped /discover, never the unfiltered /trending feed. */
class TmdbKidsDiscoverTest {
    private val seen = CopyOnWriteArrayList<String>()
    private lateinit var server: ServerSocket
    private lateinit var acceptThread: Thread
    private val running = AtomicBoolean(true)
    private lateinit var tmdb: TmdbClient

    @Before
    fun start() {
        server = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress("127.0.0.1", 0))
        }
        val body = """
            {"results":[
              {"id":1,"title":"Cars","adult":false,"release_date":"2006-06-09","first_air_date":"2006-06-09","genre_ids":[16,10751],"name":"Cars"},
              {"id":2,"title":"Adult Only","adult":true,"release_date":"2010-01-01","genre_ids":[18]}
            ]}
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        running.set(true)
        acceptThread = Thread {
            while (running.get()) {
                val sock = try {
                    server.accept()
                } catch (_: Throwable) {
                    break
                }
                Thread {
                    sock.use { client ->
                        runCatching {
                            client.soTimeout = 5000
                            val input = client.getInputStream().bufferedReader(StandardCharsets.ISO_8859_1)
                            val reqLine = input.readLine() ?: return@use
                            val parts = reqLine.split(' ')
                            if (parts.size < 2) return@use
                            while (true) {
                                val line = input.readLine() ?: break
                                if (line.isEmpty()) break
                            }
                            seen += parts[1]
                            val head = "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/json\r\n" +
                                "Content-Length: ${body.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            val out = client.getOutputStream()
                            out.write(head.toByteArray(StandardCharsets.ISO_8859_1))
                            out.write(body)
                            out.flush()
                        }
                    }
                }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true; start() }
        tmdb = TmdbClient(apiKeyProvider = { "TEST_KEY" }, baseUrl = "http://127.0.0.1:${server.localPort}")
    }

    @After
    fun stop() {
        running.set(false)
        runCatching { server.close() }
    }

    @Test
    fun kidsTrendingMovies_useDiscoverWithPgCap_andStampTheCap() = runBlocking {
        val items = tmdb.trending("movie", "week", kidsMode = true)
        assertEquals(listOf("Cars"), items.map { it.title })
        assertEquals(KIDS_CAP_CERTIFICATION, items.single().certification)
        assertTrue(seen.none { it.startsWith("/trending") })
        val req = seen.single { it.startsWith("/discover/movie") }
        assertTrue(req, req.contains("certification_country=US") && Regex("certification\\.lte=PG(&|$)").containsMatchIn(req))
        assertFalse(req, req.contains("PG-13"))
    }

    @Test
    fun kidsTrendingShows_useKidsFamilyGenres_andNeverTheTrendingFeed() = runBlocking {
        tmdb.trending("tv", "week", kidsMode = true)
        assertTrue(seen.none { it.startsWith("/trending") })
        val req = seen.single { it.startsWith("/discover/tv") }
        assertTrue(req, req.contains("with_genres=10762%7C10751"))
        assertTrue(req, req.contains("without_genres="))
    }

    @Test
    fun kidsBrowse_keepsItsSort_butCannotLoosenTheSafetyParameters() = runBlocking {
        val hostile = mapOf(
            "sort_by" to "vote_average.desc", "include_adult" to "true", "without_genres" to "1",
            "certification.lte" to "R", "with_genres" to "27"
        )
        val items = tmdb.browse(BrowseQuery("movie", hostile, kidsGenres = "16"))
        assertEquals(listOf("Cars"), items.map { it.title })
        val req = seen.single { it.startsWith("/discover/movie") }
        assertTrue(req, req.contains("sort_by=vote_average.desc"))
        assertTrue(req, req.contains("include_adult=false"))
        assertTrue(req, req.contains("without_genres=27%2C53%2C80"))
        assertTrue(req, Regex("certification\\.lte=PG(&|$)").containsMatchIn(req))
        assertTrue(req, Regex("[?&]with_genres=16(&|$)").containsMatchIn(req))
    }

    @Test
    fun adultTrending_isUnchanged() = runBlocking {
        tmdb.trending("movie", "week", kidsMode = false)
        assertTrue(seen.any { it.startsWith("/trending/movie/week") })
    }

    @Test
    fun kidsArabicPicks_areCappedAndExcludedLikeEveryKidsDiscover_neverRawDiscover() = runBlocking {
        val items = tmdb.kidsDiscover("all", 1, originalLanguage = "ar")
        assertEquals(listOf("movie", "tv"), items.map { it.mediaType })
        val movie = seen.single { it.startsWith("/discover/movie") }
        assertTrue(movie, movie.contains("with_original_language=ar") && movie.contains("without_genres=") &&
            Regex("certification\\.lte=PG(&|$)").containsMatchIn(movie))
        val tv = seen.single { it.startsWith("/discover/tv") }
        assertTrue(tv, tv.contains("with_original_language=ar") && tv.contains("with_genres=10762%7C10751") && tv.contains("without_genres="))
        assertEquals(KIDS_CAP_CERTIFICATION, items.first { it.mediaType == "movie" }.certification)
    }

    @Test
    fun kidsDiscoverAll_interleavesMovieAndTv() = runBlocking {
        val items = tmdb.kidsDiscover("all")
        assertEquals(listOf("movie", "tv"), items.map { it.mediaType })
    }
}
