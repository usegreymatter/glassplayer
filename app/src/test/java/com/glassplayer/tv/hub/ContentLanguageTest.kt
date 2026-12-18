package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.CinemetaFallback
import com.glassplayer.tv.hub.data.ContentLanguage
import com.glassplayer.tv.hub.data.TmdbClient
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Root cause: TMDB requests had no `language` parameter (original/default-language titles reached the
 * UI) and the response caches were keyed by path+params only, so one language's body served another.
 * Fixtures use example titles only.
 */
class ContentLanguageTest {
    private val requests = CopyOnWriteArrayList<Pair<String, Map<String, String>>>()
    private lateinit var server: ServerSocket
    private val running = AtomicBoolean(true)
    private var lang = "en-US"

    private val tmdbBody = """{"results":[{"id":1,"title":"Example Title","original_title":"Titulo Ejemplo","release_date":"2001-01-01"}]}"""
    private val cinemetaBody = """{"metas":[{"imdb_id":"tt0000001","name":"Example Title","type":"movie"}]}"""

    @Before
    fun start() {
        server = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress("127.0.0.1", 0)) }
        running.set(true)
        Thread {
            while (running.get()) {
                val sock = try { server.accept() } catch (_: Throwable) { break }
                Thread {
                    sock.use { c ->
                        runCatching {
                            c.soTimeout = 5000
                            val rd = c.getInputStream().bufferedReader(StandardCharsets.ISO_8859_1)
                            val target = rd.readLine()?.split(' ')?.getOrNull(1) ?: return@use
                            val headers = HashMap<String, String>()
                            while (true) {
                                val line = rd.readLine() ?: break
                                if (line.isEmpty()) break
                                headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':').trim()
                            }
                            requests += target to headers
                            val body = (if (target.startsWith("/catalog")) cinemetaBody else tmdbBody)
                                .toByteArray(StandardCharsets.UTF_8)
                            val head = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                            c.getOutputStream().run { write(head.toByteArray()); write(body); flush() }
                        }
                    }
                }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
    }

    @After
    fun stop() {
        running.set(false)
        runCatching { server.close() }
    }

    private fun base() = "http://127.0.0.1:${server.localPort}"
    private fun tmdb() = TmdbClient(
        apiKeyProvider = { "TEST_KEY" }, baseUrl = base(), cinemetaBaseUrl = base(), languageProvider = { lang }
    )

    @Test
    fun tag_mapsAppLocaleToEnOrAr_otherwiseEnglish() {
        assertEquals("ar", ContentLanguage.tag(Locale("ar", "SA")))
        assertEquals("en-US", ContentLanguage.tag(Locale.ENGLISH))
        assertEquals("en-US", ContentLanguage.tag(Locale("es", "ES")))
    }

    @Test
    fun withLanguage_addsParam_butNeverOverridesCaller() {
        assertEquals("ar", ContentLanguage.withLanguage(mapOf("page" to "1"), "ar")["language"])
        assertEquals("fr", ContentLanguage.withLanguage(mapOf("language" to "fr"), "ar")["language"])
    }

    @Test
    fun tmdbRequests_carryLanguageParam() = runBlocking {
        tmdb().popular("movie")
        val q = requests.single { it.first.startsWith("/movie/popular") }.first
        assertTrue(q, Regex("[?&]language=en-US(&|$)").containsMatchIn(q))
    }

    @Test
    fun tmdbCache_isKeyedByLanguage_soArabicDoesNotServeEnglishBody() = runBlocking {
        val client = tmdb()
        client.popular("movie")
        lang = "ar"
        client.popular("movie")
        val langs = requests.filter { it.first.startsWith("/movie/popular") }
            .map { Regex("language=([^&]+)").find(it.first)!!.groupValues[1] }
        assertEquals(listOf("en-US", "ar"), langs)
        lang = "ar"
        client.popular("movie") // now cached for ar: no third network call
        assertEquals(2, requests.count { it.first.startsWith("/movie/popular") })
    }

    @Test
    fun title_fallsBackToOriginal_whenLocalizedTitleBlank() = runBlocking {
        val client = tmdb()
        val parsed = client.parseResultsArray(
            org.json.JSONArray("""[{"id":2,"title":"","original_title":"Titulo Ejemplo","release_date":"2001-01-01"}]"""),
            defaultMediaType = "movie"
        )
        assertEquals("Titulo Ejemplo", parsed.single().title)
    }

    @Test
    fun cinemetaRequests_carryLanguageHeader() {
        val c = CinemetaFallback(baseUrl = base(), languageProvider = { "ar" })
        c.trending("movie")
        assertEquals("ar", requests.single { it.first.startsWith("/catalog") }.second["accept-language"])
    }

    @Test
    fun cinemetaEpisodeCache_isKeyedByLanguage() {
        var l = "en-US"
        val c = CinemetaFallback(baseUrl = base(), languageProvider = { l })
        val en = c.episodesKey("tt0000001")
        l = "ar"
        assertTrue(en != c.episodesKey("tt0000001"))
    }
}
