package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.CinemetaFallback
import com.glassplayer.tv.hub.data.ContentLanguage
import com.glassplayer.tv.hub.data.GenreCatalog
import com.glassplayer.tv.hub.data.GenreNames
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.StreamingProvider
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.data.TmdbDiskCache
import com.glassplayer.tv.hub.data.arabicDiscover
import com.glassplayer.tv.hub.data.kidsDiscover
import com.glassplayer.tv.hub.policy.ViewerGate
import com.glassplayer.tv.hub.data.HomeCacheSnapshot
import com.glassplayer.tv.hub.ui.decodeHomeCacheJson
import com.glassplayer.tv.hub.ui.encodeHomeCacheJson
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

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
    @Volatile private var genreDelayMs = 0L

    @get:Rule val tmp = TemporaryFolder()

    /** Path prefixes answered with HTTP 500, and per-prefix body overrides. */
    private val failing = CopyOnWriteArrayList<String>()
    private val bodies = java.util.concurrent.ConcurrentHashMap<String, String>()

    private val tmdbBody = """{"results":[{"id":1,"title":"Example Title","original_title":"Titulo Ejemplo","release_date":"2001-01-01"}]}"""
    private val genreBody = """{"genres":[{"id":99,"name":"Example Genre"}]}"""
    private val cinemetaBody ="""{"metas":[{"imdb_id":"tt0000001","name":"Example Title","type":"movie"}]}"""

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
                            if (target.startsWith("/genre/")) Thread.sleep(genreDelayMs)
                            val body = (bodies.entries.firstOrNull { target.startsWith(it.key) }?.value ?: when {
                                target.startsWith("/catalog") -> cinemetaBody
                                target.startsWith("/genre/") -> genreBody
                                else -> tmdbBody
                            }).toByteArray(StandardCharsets.UTF_8)
                            val status = if (failing.any { target.startsWith(it) }) "500 Error" else "200 OK"
                            val head = "HTTP/1.1 $status\r\nContent-Type: application/json\r\n" +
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
        GenreNames.clearForTest()
    }

    private fun genreRequests() = requests.count { it.first.startsWith("/genre/") }

    private val darkItem =
        """{"id":8,"media_type":"movie","title":"Dark","original_title":"Dark","original_language":"de","release_date":"2001-01-01"}"""

    private val foreignItem = """{"id":9,"media_type":"movie","title":"En nombre de otro",
        "original_title":"En nombre de otro","original_language":"es","release_date":"2001-01-01"}"""

    @Test
    fun pickTitle_nonStrictKeepsForeignTitle_strictRejectsIt() {
        val foreign = "En nombre de otro"
        assertEquals(foreign, ContentLanguage.pickTitle(foreign, foreign, "es", "en-US", strict = false))
        assertEquals(foreign, ContentLanguage.pickTitle("", foreign, "ES", "en-US", strict = false))
        assertNull(ContentLanguage.pickTitle(foreign, foreign, "es", "en-US", strict = true))
        assertNull(ContentLanguage.pickTitle(foreign, foreign, "ES", "en-US", strict = true))
    }

    @Test
    fun passiveRows_keepSameSpellingTitle_dropNonEnglishOne() {
        for (tag in listOf("en-US", "ar")) {
            lang = tag
            assertEquals("Dark", ContentLanguage.pickTitle("Dark", "Dark", "de", tag))
            assertEquals("Dark", ContentLanguage.pickTitle("", "Dark", "DE", tag))
            assertNull(ContentLanguage.pickTitle("En nombre de otro", "En nombre de otro", "es", tag))
            val rows = tmdb().parseResultsArray(
                org.json.JSONArray("[$darkItem,$foreignItem]"), defaultMediaType = "movie"
            )
            assertEquals(listOf("Dark"), rows.map { it.title })
        }
    }

    @Test
    fun pickTitle_strictJudgesScriptAndDiacritics() {
        for (tag in listOf("en-US", "ar")) {
            assertNull(ContentLanguage.pickTitle("Éxample", "Éxample", "es", tag))
            assertNull(ContentLanguage.pickTitle("Пример", "Пример", "ru", tag))
        }
        assertNull(ContentLanguage.pickTitle("مثال", "مثال", "fa", "en-US"))
        assertEquals("مثال", ContentLanguage.pickTitle("مثال", "مثال", "fa", "ar"))
    }

    @Test
    fun cachedResponses_neverTriggerAGenreFetch() = runBlocking {
        lang = "ar"
        failing += "/genre/"
        var now = 0L
        val client = tmdb().also { it.genreCatalog.clock = { now } }
        client.popular("movie")
        assertEquals(2, genreRequests())
        now += 3_600_000L // far outside any backoff: only the cache can prevent a fetch
        client.popular("movie")
        assertEquals(2, genreRequests())
    }

    @Test
    fun diskCachedResponses_hydrateGenresFromDiskCachedLists() = runBlocking {
        lang = "ar"
        bodies["/movie/popular"] = """{"results":[{"id":1,"title":"Example Title","genre_ids":[99]}]}"""
        val disk = TmdbDiskCache(tmp.newFolder())
        fun client() = TmdbClient(
            apiKeyProvider = { "TEST_KEY" }, baseUrl = base(), cinemetaBaseUrl = base(),
            diskCache = disk, languageProvider = { lang }
        )
        client().popular("movie")
        assertEquals(2, genreRequests())
        val sent = requests.size
        val rows = client().popular("movie") // fresh client: empty memory cache and catalog, all from disk
        assertEquals(sent, requests.size)
        assertEquals(listOf("Example Genre"), rows.single().genres)
    }

    @Test
    fun pickTitle_strictKeepsTitlesMadeOfEnglishTokens() {
        for (tag in listOf("en-US", "ar")) {
            for ((title, language) in listOf("Dark" to "de", "Die Now" to "ko", "Sin" to "ko", "The Con" to "ko", "LA 92" to "es")) {
                assertEquals(title, ContentLanguage.pickTitle(title, title, language, tag))
            }
            assertNull(ContentLanguage.pickTitle("En nombre de otro", "En nombre de otro", "es", tag))
        }
    }

    @Test
    fun concurrentLoads_fetchEachGenreListOnce() = runBlocking {
        lang = "ar"
        genreDelayMs = 300
        val client = tmdb()
        coroutineScope { (1..6).map { async { client.popular("movie", page = it) } }.awaitAll() }
        assertEquals(1, requests.count { it.first.startsWith("/genre/movie/list") })
        assertEquals(1, requests.count { it.first.startsWith("/genre/tv/list") })
    }

    @Test
    fun genreCatalog_isSingleFlightPerLanguage() = runBlocking {
        val catalog = GenreCatalog()
        val gate = CompletableDeferred<Unit>()
        val paths = CopyOnWriteArrayList<String>()
        val fetch: suspend (String, Map<String, String>) -> JSONObject = { path, _ ->
            paths += path
            gate.await()
            JSONObject(genreBody)
        }
        val jobs = List(5) { launch(start = CoroutineStart.UNDISPATCHED) { catalog.ensure("ar", fetch) } }
        gate.complete(Unit)
        jobs.joinAll()
        assertEquals(listOf("/genre/movie/list", "/genre/tv/list"), paths.toList())
    }

    @Test
    fun genreCatalog_cancelledOwnerDoesNotHangWaiters() = runBlocking {
        val catalog = GenreCatalog()
        val owner = launch(start = CoroutineStart.UNDISPATCHED) { catalog.ensure("ar") { _, _ -> awaitCancellation() } }
        val waiter = launch(start = CoroutineStart.UNDISPATCHED) { catalog.ensure("ar") { _, _ -> JSONObject(genreBody) } }
        owner.cancel()
        withTimeout(2_000) { waiter.join() }
    }

    private fun genresOfRow(client: TmdbClient, id: Int) = client.parseResultsArray(
        org.json.JSONArray("""[{"id":6,"title":"Example Title","genre_ids":[$id]}]"""),
        defaultMediaType = "movie"
    ).single().genres

    @Test
    fun failedGenreLists_retryWithBackoff_thenLocalize() = runBlocking {
        lang = "ar"
        failing += "/genre/"
        var now = 0L
        val client = tmdb().also { it.genreCatalog.clock = { now } }
        client.popular("movie", page = 1)
        assertEquals(2, genreRequests())
        now = 15_000L
        client.popular("movie", page = 2)
        assertEquals(4, genreRequests())
        now = 30_000L // the delay has doubled to 30s, so 15s later is still too early
        client.popular("movie", page = 3)
        assertEquals(4, genreRequests())
        assertEquals(listOf("Documentary"), genresOfRow(client, 99))
        failing.clear()
        now = 45_000L
        client.popular("movie", page = 4)
        assertEquals(6, genreRequests())
        assertEquals(listOf("Example Genre"), genresOfRow(client, 99))
    }

    @Test
    fun partialGenreFailure_retriesOnlyTheMissingList() = runBlocking {
        lang = "ar"
        failing += "/genre/tv/"
        bodies["/genre/tv/"] = """{"genres":[{"id":10762,"name":"Example Kids"}]}"""
        var now = 0L
        val client = tmdb().also { it.genreCatalog.clock = { now } }
        client.popular("movie", page = 1)
        failing.clear()
        now = 15_000L
        client.popular("movie", page = 2)
        assertEquals(1, requests.count { it.first.startsWith("/genre/movie/list") })
        assertEquals(2, requests.count { it.first.startsWith("/genre/tv/list") })
        assertEquals(listOf("Example Genre"), genresOfRow(client, 99))
        assertEquals(listOf("Example Kids"), genresOfRow(client, 10762))
    }

    @Test
    fun discoverByProvider_explicitOriginalLanguageIsNotFiltered() = runBlocking {
        bodies["/discover"] = """{"results":[$foreignItem]}"""
        val client = tmdb()
        assertTrue(client.discoverByProvider(StreamingProvider.ALL).isEmpty())
        val asked = client.discoverByProvider(StreamingProvider.ALL, withOriginalLanguage = "es")
        assertEquals("En nombre de otro", asked.single().title)
    }

    @Test
    fun pickTitle_treatsLiteralNullAsBlank() {
        assertEquals("Dark", ContentLanguage.pickTitle("null", "Dark", "de", "en-US", strict = false))
        assertEquals("Dark", ContentLanguage.pickTitle("Dark", "null", "null", "en-US"))
        assertNull(ContentLanguage.pickTitle("null", "null", "null", "en-US", strict = false))
    }

    @Test
    fun parseResultsArray_strictByDefault_keepsForeignTitleWhenNotStrict() {
        val arr = org.json.JSONArray("[$foreignItem]")
        assertTrue(tmdb().parseResultsArray(arr, defaultMediaType = "movie").isEmpty())
        val kept = tmdb().parseResultsArray(arr, defaultMediaType = "movie", strict = false)
        assertEquals("En nombre de otro", kept.single().title)
    }

    @Test
    fun requestedItemsKeepForeignTitles_passiveRowsDropThem() = runBlocking {
        val results = """{"results":[$foreignItem],"parts":[$foreignItem],"movie_results":[$foreignItem]}"""
        val foreign = "En nombre de otro"
        for (path in listOf("/search/multi", "/collection", "/find", "/discover", "/movie/popular")) bodies[path] = results
        val client = tmdb()
        assertTrue(client.popular("movie").isEmpty())
        assertTrue(client.discoverByGenre("movie", 18).isEmpty())
        assertTrue(client.kidsDiscover("movie").isEmpty())
        assertEquals(foreign, client.searchMulti("nombre").single().title)
        assertEquals(foreign, client.getCollection(5)?.parts?.single()?.title)
        assertEquals(foreign, client.findByImdbId("tt0000009")?.title)
        assertTrue(client.arabicDiscover().any { it.title == foreign })
        assertEquals(foreign, client.kidsDiscover("movie", originalLanguage = "ar").single().title)
    }

    @Test
    fun english_issuesNoGenreListRequest() = runBlocking {
        tmdb().popular("movie")
        assertEquals(0, genreRequests())
    }

    @Test
    fun failedGenreLists_areNotRefetchedWithinTheRetryWindow() = runBlocking {
        lang = "ar"
        failing += "/genre/"
        val client = tmdb()
        client.popular("movie", page = 1)
        assertEquals(2, genreRequests())
        client.popular("movie", page = 2)
        assertEquals(2, genreRequests())
    }

    @Test
    fun oneFailedGenreList_keepsTheOtherOne() = runBlocking {
        lang = "ar"
        failing += "/genre/tv/"
        val client = tmdb()
        client.popular("movie")
        val row = client.parseResultsArray(
            org.json.JSONArray("""[{"id":6,"title":"Example Title","genre_ids":[99]}]"""),
            defaultMediaType = "movie"
        ).single()
        assertEquals(listOf("Example Genre"), row.genres)
        assertEquals("Documentary", GenreNames.canonical("Example Genre"))
    }

    @Test
    fun kidsGate_blocksLocalizedHorrorFromDetails_whenGenreListsFail() = runBlocking {
        GenreNames.clearForTest()
        lang = "ar"
        failing += "/genre/"
        bodies["/movie/1"] = """{"id":1,"title":"Example Title","genres":[{"id":27,"name":"رعب"}]}"""
        // An allowed rating, so only the genre can block it.
        val item = tmdb().movieDetails(1).meta.copy(certification = "PG")
        assertFalse(ViewerGate.isAllowedForKids(item))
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
    fun pickTitle_rejectsUntranslatedForeignTitle() {
        for (tag in listOf("en-US", "ar")) {
            assertNull(ContentLanguage.pickTitle("En nombre de otro", "En nombre de otro", "es", tag))
            assertNull(ContentLanguage.pickTitle("", "En nombre de otro", "es", tag))
        }
    }

    @Test
    fun pickTitle_keepsTranslatedEnglishAndUiLanguageTitles() {
        assertEquals("Example Title", ContentLanguage.pickTitle("Example Title", "Titulo Ejemplo", "es", "en-US"))
        assertEquals("Example Title", ContentLanguage.pickTitle("", "Example Title", "en", "ar"))
        assertEquals("مثال", ContentLanguage.pickTitle("مثال", "مثال", "ar", "ar"))
        assertEquals("مثال", ContentLanguage.pickTitle("", "مثال", "ar", "ar"))
    }

    @Test
    fun parseResultsArray_dropsUntranslatedForeignItem_keepsTranslated() {
        val parsed = tmdb().parseResultsArray(
            org.json.JSONArray(
                """[{"id":3,"media_type":"movie","title":"En nombre de otro","original_title":"En nombre de otro","original_language":"es"},
                    {"id":4,"media_type":"tv","name":"Example Show","original_name":"Serie Ejemplo","original_language":"es"},
                    {"id":5,"media_type":"movie","title":"Example Title","original_title":"Titulo Ejemplo","original_language":"es"}]"""
            ),
            defaultMediaType = null
        )
        assertEquals(listOf(4, 5), parsed.map { it.tmdbId })
    }

    @Test
    fun trendingDiscoverDetailAndGenreRequests_carryUiLanguage() = runBlocking {
        lang = "ar"
        val client = tmdb()
        client.trending("movie")
        client.discoverByGenre("movie", 99)
        client.movieDetails(1)
        for (path in listOf("/trending/movie/week", "/discover/movie", "/movie/1", "/genre/movie/list", "/genre/tv/list")) {
            val hits = requests.map { it.first }.filter { it.substringBefore('?') == path }
            assertTrue(path, hits.isNotEmpty() && hits.all { Regex("[?&]language=ar(&|$)").containsMatchIn(it) })
        }
        assertEquals(1, requests.count { it.first.startsWith("/genre/movie/list") })
    }

    @Test
    fun listRowGenres_useTheUiLanguage_andStillMapBackToEnglish() = runBlocking {
        lang = "ar"
        val client = tmdb()
        client.popular("movie") // loads the genre names
        val row = client.parseResultsArray(
            org.json.JSONArray("""[{"id":6,"title":"Example Title","genre_ids":[99]}]"""),
            defaultMediaType = "movie"
        ).single()
        assertEquals(listOf("Example Genre"), row.genres)
        assertEquals("Documentary", GenreNames.canonical(row.genres.single()))
    }

    @Test
    fun kidsGate_blocksLocalizedHorror() {
        GenreNames.learn(mapOf(27 to "رعب"))
        val item = MediaItemMeta(
            tmdbId = 7, mediaType = "movie", title = "Example Title", genres = listOf("رعب"), certification = "PG"
        )
        assertFalse(ViewerGate.isAllowedForKids(item))
    }

    @Test
    fun homeCache_isDiscardedAfterALanguageSwitch() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val raw = encodeHomeCacheJson(HomeCacheSnapshot(movies = emptyList(), shows = emptyList(), cachedAtMs = 1L))
            assertNotNull(decodeHomeCacheJson(raw))
            Locale.setDefault(Locale("ar"))
            assertNull(decodeHomeCacheJson(raw))
        } finally {
            Locale.setDefault(before)
        }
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
