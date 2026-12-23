package com.glassplayer.tv

import com.glassplayer.tv.hub.data.*
import com.glassplayer.tv.hub.home.*
import com.glassplayer.tv.hub.ui.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.net.*
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.*
import java.util.zip.*

/**
 * Deterministic loopback wire-byte & startup-efficiency benchmark for the "Move Fewer Bytes" wins
 * (TMDB summaries + lazy /similar, single-tier w1280 backdrop prefetch, w342 rail/grid posters,
 * subtitle disk-cache short-circuit, and MPV cache-pause-wait deduplication).
 */
class MoveFewerBytesBenchmarkTest {

    @Test
    fun benchmark_tmdbSummaryAndDetailLazySimilar() = runBlocking {
        val wireBytes = AtomicLong(0L)
        val rawJsonBytes = AtomicLong(0L)
        val reqCount = AtomicInteger(0)
        val requestedPaths = CopyOnWriteArrayList<String>()
        fun resetCounters() {
            wireBytes.set(0L); rawJsonBytes.set(0L); reqCount.set(0); requestedPaths.clear()
        }

        LoopbackServer { req ->
            val pathOnly = req.path.substringBefore('?')
            val params = req.path.substringAfter('?', "").split('&').filter { '=' in it }.associate {
                it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
            val appendSet = params["append_to_response"].orEmpty()
                .split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            if (!pathOnly.startsWith("/tmdb/genre/")) {
                reqCount.incrementAndGet()
                requestedPaths.add(req.path)
            }
            val jsonBody = when (pathOnly) {
                "/tmdb/genre/movie/list", "/tmdb/genre/tv/list" ->
                    """{"genres":[{"id":12,"name":"Adventure"},{"id":18,"name":"Drama"},{"id":878,"name":"Science Fiction"}]}"""
                "/tmdb/movie/157336" -> buildMovieJson(157336, appendSet, 20)
                "/tmdb/movie/157336/similar" -> """{"page":1,"results":[${buildMediaItems("movie", 3000, 20)}]}"""
                "/tmdb/movie/200001" -> buildMovieJson(200001, appendSet, 5)
                "/tmdb/movie/200001/similar" -> """{"page":1,"results":[${buildMediaItems("movie", 4000, 20)}]}"""
                "/tmdb/tv/95396" -> buildTvJson(95396, appendSet, 20)
                "/tmdb/tv/95396/similar" -> """{"page":1,"results":[${buildMediaItems("tv", 5000, 20)}]}"""
                "/tmdb/tv/200002" -> buildTvJson(200002, appendSet, 4)
                "/tmdb/tv/200002/similar" -> """{"page":1,"results":[${buildMediaItems("tv", 6000, 20)}]}"""
                "/tmdb/collection/726871" -> """{"id":726871,"name":"Interstellar Collection","parts":[{"id":157336,"title":"Interstellar","release_date":"2014-11-05","poster_path":"/p1.jpg","vote_average":8.4},{"id":157337,"title":"Interstellar II","release_date":"2022-05-01","poster_path":"/p2.jpg","vote_average":8.1}]}"""
                else -> return@LoopbackServer Resp(404, body = "{}".toByteArray())
            }
            val raw = jsonBody.toByteArray(StandardCharsets.UTF_8)
            val supportsGzip = req.headers["accept-encoding"].orEmpty().contains("gzip", ignoreCase = true)
            val body = if (supportsGzip) gzip(raw) else raw
            if (!pathOnly.startsWith("/tmdb/genre/")) {
                rawJsonBytes.addAndGet(raw.size.toLong())
                wireBytes.addAndGet(body.size.toLong())
            }
            Resp(200, buildMap { put("Content-Type", "application/json"); if (supportsGzip) put("Content-Encoding", "gzip") }, body)
        }.use { server ->
            val today = LocalDate.of(2026, 12, 23)
            fun freshClient() = TmdbClient(apiKeyProvider = { "bench_key" }, baseUrl = "${server.baseUrl}/tmdb", todayProvider = { today })

            // 1a. TmdbHomeExtras.nextInSeriesAfter
            resetCounters()
            val nextRes = freshClient().nextInSeriesAfter(157336, setOf("movie:157336"))
            assertNotNull(nextRes)
            assertEquals(157337, nextRes!!.next.tmdbId)
            val nextMovieUrl = requestedPaths.first { it.startsWith("/tmdb/movie/157336") }
            assertFalse("nextInSeriesAfter must not send append_to_response: $nextMovieUrl", nextMovieUrl.contains("append_to_response"))
            println("[MoveFewerBytes] nextInSeriesAfter: reqs=${reqCount.get()} rawJson=${rawJsonBytes.get()}B gzipWire=${wireBytes.get()}B url=$nextMovieUrl")

            // 1b. HeroFacts lookup (verify HubViewModelHeroFacts.kt uses movieSummary/tvSummary)
            val heroFactsSrc = readAppFile("java/com/glassplayer/tv/hub/ui/HubViewModelHeroFacts.kt")
            val heroUsesDetails = heroFactsSrc.contains("tmdbClient.movieDetails(") || heroFactsSrc.contains("tmdbClient.tvDetails(")
            val heroUsesSummary = heroFactsSrc.contains("tmdbClient.movieSummary(") && heroFactsSrc.contains("tmdbClient.tvSummary(")
            assertTrue("HubViewModelHeroFacts must use movieSummary/tvSummary", heroUsesSummary && !heroUsesDetails)
            resetCounters()
            val heroClient = freshClient()
            val heroMovie = heroClient.movieSummary(157336).meta
            val heroTv = heroClient.tvSummary(95396).meta
            assertTrue(heroMovie.overview.isNotBlank() && heroMovie.year == 2014 && heroMovie.runtimeMin == 169 && heroMovie.genres.isNotEmpty() && heroMovie.backdropPath != null)
            assertTrue(heroTv.overview.isNotBlank() && heroTv.year == 2022 && heroTv.runtimeMin == 52 && heroTv.genres.isNotEmpty() && heroTv.backdropPath != null)
            assertTrue("movieSummary/tvSummary must not send append_to_response", requestedPaths.none { it.contains("append_to_response") })
            println("[MoveFewerBytes] heroFacts(movie+tv via movieSummary/tvSummary usesDetails=$heroUsesDetails): reqs=${reqCount.get()} rawJson=${rawJsonBytes.get()}B gzipWire=${wireBytes.get()}B")

            // 1c. Detail screen rich (20 recs >= 18): no `similar` requested
            resetCounters()
            val richMovie = freshClient().movieDetails(157336)
            assertEquals(20, richMovie.recommendations.size)
            assertEquals(1, reqCount.get())
            assertTrue(requestedPaths.none { it.contains("similar") })
            println("[MoveFewerBytes] detail.movieDetails(rich 20 recs): reqs=${reqCount.get()} rawJson=${rawJsonBytes.get()}B gzipWire=${wireBytes.get()}B paths=$requestedPaths")

            resetCounters()
            val richTv = freshClient().tvDetails(95396)
            assertEquals(20, richTv.recommendations.size)
            assertEquals(1, reqCount.get())
            assertTrue(requestedPaths.none { it.contains("similar") })
            println("[MoveFewerBytes] detail.tvDetails(rich 20 recs): reqs=${reqCount.get()} rawJson=${rawJsonBytes.get()}B gzipWire=${wireBytes.get()}B paths=$requestedPaths")

            // 1d. Detail screen sparse (< 18 recs): lazily fetches /similar to fill 18
            resetCounters()
            val sparseMovie = freshClient().movieDetails(200001)
            assertEquals(18, sparseMovie.recommendations.size)
            assertEquals(2, reqCount.get())
            assertTrue(requestedPaths.any { it.startsWith("/tmdb/movie/200001/similar") })
            println("[MoveFewerBytes] detail.movieDetails(sparse 5 recs): reqs=${reqCount.get()} rawJson=${rawJsonBytes.get()}B gzipWire=${wireBytes.get()}B paths=$requestedPaths")

            resetCounters()
            val sparseTv = freshClient().tvDetails(200002)
            assertEquals(18, sparseTv.recommendations.size)
            assertEquals(2, reqCount.get())
            assertTrue(requestedPaths.any { it.startsWith("/tmdb/tv/200002/similar") })
            println("[MoveFewerBytes] detail.tvDetails(sparse 4 recs): reqs=${reqCount.get()} rawJson=${rawJsonBytes.get()}B gzipWire=${wireBytes.get()}B paths=$requestedPaths")
        }
    }

    @Test
    fun benchmark_onWarmHomeItemBackdropPrefetchAndRam() {
        val navSrc = readAppFile("java/com/glassplayer/tv/hub/ui/GlassHubNavHost.kt")
        val warmBlock = navSrc.substringAfter("onWarmHomeItem = {").substringBefore("viewModel.warmDetailReadOnly(")
        val prefetchCallCount = Regex("""prefetchBackdrop\s*\(""").findAll(warmBlock).count()

        val scheduler = ImagePrefetchScheduler(maxInFlight = 6)
        val bad = BoundedUrlSet(64)
        val enqueuedUrls = mutableListOf<String>()
        val w1280 = "https://image.tmdb.org/t/p/w1280/interstellar_bg.jpg"
        fun dummyHandle() = object : PrefetchHandle {
            override var isActive = true
            override fun cancel() { isActive = false }
        }

        submitBackdropPrefetch(scheduler, w1280, fullBleed = false, isCompact = false, knownBad = bad) { url, _ ->
            enqueuedUrls += url; dummyHandle()
        }
        if (warmBlock.contains("fullBleed = true")) {
            submitBackdropPrefetch(scheduler, w1280, fullBleed = true, isCompact = false, knownBad = bad) { url, onErr ->
                enqueuedUrls += url
                if (url.contains("/w1920/")) onErr?.invoke()
                dummyHandle()
            }
        }

        val stdSize = standardBackdropDecodeSize(isCompact = false)
        val fbSize = fullBleedDecodeSize(isCompact = false)
        val stdRam = stdSize.width.toLong() * stdSize.height.toLong() * 4L
        val fbRam = fbSize.width.toLong() * fbSize.height.toLong() * 4L
        val combinedRam = if (stdSize == fbSize && backdropCandidates(w1280, false) == listOf(w1280)) stdRam else stdRam + fbRam
        println(
            "[MoveFewerBytes] onWarmHomeItem backdrop: navCalls=$prefetchCallCount httpReqs=${enqueuedUrls.size} " +
                "urls=$enqueuedUrls stdDecode=${stdSize.width}x${stdSize.height} fbDecode=${fbSize.width}x${fbSize.height} " +
                "argb8888Ram=${combinedRam}B (${"%.2f".format(combinedRam / 1_000_000.0)} MB)"
        )
        assertEquals(1, prefetchCallCount)
        assertEquals(listOf(w1280), enqueuedUrls)
        assertEquals(stdSize, fbSize)
        assertEquals(3_686_400L, combinedRam)
    }

    @Test
    fun benchmark_railAndGridPosterSizes() {
        val sampleMovie = MediaItemMeta(tmdbId = 1, mediaType = "movie", title = "Interstellar", posterPath = "/p.jpg")
        val sampleWl = WatchlistItem(tmdbId = 2, mediaType = "movie", title = "Dune", year = "2021", posterPath = "/d.jpg")
        val trendingCards = buildRowCards(
            SpatialDeckKind.TRENDING_MOVIES, HomeRow(HomeRowKind.TRENDING_MOVIES, "Trending", metas = listOf(sampleMovie)),
            emptyList(), emptyMap(), emptyMap(), cwSubtitle = { "" }
        )
        val libraryCards = buildRowCards(
            SpatialDeckKind.MY_LIBRARY, HomeRow(HomeRowKind.MY_LIST, "My List", watchlist = listOf(sampleWl)),
            emptyList(), emptyMap(), emptyMap(), cwSubtitle = { "" }
        )

        val railGridFiles = listOf(
            "java/com/glassplayer/tv/hub/ui/StackedRowCards.kt",
            "java/com/glassplayer/tv/hub/ui/HubHomeScreen.kt",
            "java/com/glassplayer/tv/hub/ui/HubLibraryScreen.kt",
            "java/com/glassplayer/tv/hub/ui/SearchResults.kt",
            "java/com/glassplayer/tv/hub/ui/HubDetailSections.kt",
            "java/com/glassplayer/tv/hub/ui/PosterGridScreen.kt",
            "java/com/glassplayer/tv/hub/ui/BrowsePickScreen.kt"
        )
        var w500Count = 0
        var w342Count = 0
        for (rel in railGridFiles) {
            val filtered = readAppFile(rel).lines().filterNot { it.contains("backdropUrl(\"w1280\") ?: pick.posterUrl") }.joinToString("\n")
            w500Count += Regex("""posterUrl\("w500"\)|tmdbImageUrl\([^)]*posterPath,\s*"w500"\)""").findAll(filtered).count()
            w342Count += Regex("""posterUrl\("w342"\)|tmdbImageUrl\([^)]*posterPath,\s*"w342"\)""").findAll(filtered).count()
        }
        val detailKeepsW500 = readAppFile("java/com/glassplayer/tv/hub/ui/HubDetailScreen.kt").contains("""url = meta.posterUrl("w500")""")
        println(
            "[MoveFewerBytes] rail/grid posters: trendingCardUrl=${trendingCards.single().artUrl} " +
                "libraryCardUrl=${libraryCards.single().artUrl} railGridW500Sites=$w500Count " +
                "railGridW342Sites=$w342Count detailHeroW500=$detailKeepsW500"
        )
        assertTrue("Detail hero poster must stay w500", detailKeepsW500)
        assertEquals("https://image.tmdb.org/t/p/w342/p.jpg", trendingCards.single().artUrl)
        assertEquals("https://image.tmdb.org/t/p/w342/d.jpg", libraryCards.single().artUrl)
        assertEquals("All rail/grid poster call sites must use w342", 0, w500Count)
        assertEquals(13, w342Count)
    }

    @Test
    fun benchmark_subtitleRepeatLookup() = runBlocking {
        val tempDir = Files.createTempDirectory("mfb_sub_bench").toFile()
        try {
            val srtText = "1\n00:00:01,000 --> 00:00:04,000\nWe used to look up at the sky and wonder at our place in the stars.\n\n" +
                "2\n00:00:05,000 --> 00:00:08,000\nNow we just look down and worry about our place in the dirt.\n"
            val zipBytes = makeZip("Interstellar.2014.srt" to srtText)
            val searchJson = buildString {
                append("""{"status":true,"subtitles":[""")
                for (i in 1..15) {
                    if (i > 1) append(',')
                    append("""{"sd_id":"sd_$i","lang":"English","release_name":"Interstellar.2014.2160p.BluRay.x265-GROUP$i","url":"/subtitle/$i.zip","hi":false,"rating":${9.0 - i * 0.1}}""")
                }
                append("]}")
            }.toByteArray(StandardCharsets.UTF_8)

            val searchHits = AtomicInteger(0)
            val zipHits = AtomicInteger(0)
            val wireBytes = AtomicLong(0L)
            LoopbackServer { req ->
                val pathOnly = req.path.substringBefore('?')
                when {
                    pathOnly == "/api/v1/subtitles" -> {
                        searchHits.incrementAndGet()
                        val supportsGzip = req.headers["accept-encoding"].orEmpty().contains("gzip", ignoreCase = true)
                        val body = if (supportsGzip) gzip(searchJson) else searchJson
                        wireBytes.addAndGet(body.size.toLong())
                        Resp(200, buildMap { put("Content-Type", "application/json"); if (supportsGzip) put("Content-Encoding", "gzip") }, body)
                    }
                    pathOnly.startsWith("/subtitle/") -> {
                        zipHits.incrementAndGet()
                        wireBytes.addAndGet(zipBytes.size.toLong())
                        Resp(200, mapOf("Content-Type" to "application/zip"), zipBytes)
                    }
                    else -> Resp(404)
                }
            }.use { server ->
                val client = SubtitleDownloadClient(
                    cacheDir = tempDir,
                    subdlApiKeyProvider = { "test_subdl_key" },
                    subdlApiBaseUrl = "${server.baseUrl}/api/v1/subtitles",
                    subdlDlBaseUrl = server.baseUrl
                )
                val first = client.searchAndDownloadBestSubtitle(imdbId = "tt0816692", mediaType = "movie", language = "EN")
                assertNotNull(first)
                val coldSearch = searchHits.get(); val coldZip = zipHits.get(); val coldBytes = wireBytes.get()

                val second = client.searchAndDownloadBestSubtitle(imdbId = "tt0816692", mediaType = "movie", language = "EN")
                assertNotNull(second)
                val warmSearch = searchHits.get() - coldSearch
                val warmZip = zipHits.get() - coldZip
                val warmBytes = wireBytes.get() - coldBytes
                println("[MoveFewerBytes] subtitleRepeatLookup: cold=(search=$coldSearch, zip=$coldZip, wire=${coldBytes}B) warmRepeat=(search=$warmSearch, zip=$warmZip, wire=${warmBytes}B)")
                assertEquals(0, warmSearch)
                assertEquals(0, warmZip)
                assertEquals(0L, warmBytes)
                assertEquals(first!!.absolutePath, second!!.absolutePath)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun benchmark_mpvEngineCachePauseWaitOption() {
        val optionCalls = Regex("""MPVLib\.setOptionString\(\s*"([^"]+)"\s*,\s*"([^"]+)"\s*\)""")
            .findAll(readAppFile("java/com/glassplayer/tv/MpvEngine.kt"))
            .map { it.groupValues[1] to it.groupValues[2] }.toList()
        val pauseWaits = optionCalls.filter { it.first == "cache-pause-wait" }.map { it.second }
        val readaheads = optionCalls.filter { it.first == "demuxer-readahead-secs" }.map { it.second }
        val cacheSets = optionCalls.filter { it.first == "cache" }.map { it.second }
        println("[MoveFewerBytes] MpvEngine options: cache-pause-wait=$pauseWaits (effective=${pauseWaits.lastOrNull()}) demuxer-readahead-secs=$readaheads (effective=${readaheads.lastOrNull()}) cache=$cacheSets")
        assertEquals("cache-pause-wait must be set exactly once, to the 1.5s start buffer", listOf("1.5"), pauseWaits)
        assertEquals("effective cache-pause-wait must be 1.5", "1.5", pauseWaits.lastOrNull())
        assertEquals(listOf("60"), readaheads)
        assertEquals(listOf("yes"), cacheSets)
    }

    private fun buildMovieJson(id: Int, append: Set<String>, recCount: Int): String = buildString {
        append(
            """{"id":$id,"title":"Interstellar","release_date":"2014-11-05","runtime":169,"vote_average":8.4,"imdb_id":"tt0816692",""" +
                """"overview":"A team of explorers travel through a wormhole in space in an attempt to ensure humanity's survival.",""" +
                """"poster_path":"/poster.jpg","backdrop_path":"/backdrop.jpg","original_language":"en",""" +
                """"belongs_to_collection":{"id":726871,"name":"Interstellar Collection"},""" +
                """"genres":[{"id":12,"name":"Adventure"},{"id":18,"name":"Drama"},{"id":878,"name":"Science Fiction"}]"""
        )
        appendExtraSections(append, "movie", recCount)
        append('}')
    }

    private fun buildTvJson(id: Int, append: Set<String>, recCount: Int): String = buildString {
        append(
            """{"id":$id,"name":"Severance","first_air_date":"2022-02-18","episode_run_time":[52],"vote_average":8.4,"number_of_seasons":2,""" +
                """"overview":"Mark leads a team of office workers whose memories have been surgically divided between their work and personal lives.",""" +
                """"poster_path":"/tv_poster.jpg","backdrop_path":"/tv_backdrop.jpg","original_language":"en",""" +
                """"last_episode_to_air":{"season_number":2,"episode_number":10},""" +
                """"seasons":[{"season_number":1,"name":"Season 1","episode_count":9},{"season_number":2,"name":"Season 2","episode_count":10}],""" +
                """"genres":[{"id":18,"name":"Drama"},{"id":878,"name":"Science Fiction"}]"""
        )
        appendExtraSections(append, "tv", recCount)
        append('}')
    }

    private fun StringBuilder.appendExtraSections(append: Set<String>, mediaType: String, recCount: Int) {
        if ("external_ids" in append) append(""","external_ids":{"imdb_id":"tt0816692"}""")
        if ("recommendations" in append) append(""","recommendations":{"page":1,"results":[${buildMediaItems(mediaType, 1000, recCount)}]}""")
        if ("similar" in append) append(""","similar":{"page":1,"results":[${buildMediaItems(mediaType, 2000, 20)}]}""")
        if ("watch/providers" in append) {
            val regions = listOf("US", "GB", "CA", "DE", "FR", "ES", "IT", "JP", "KR", "AU", "BR", "MX", "IN", "AE", "SA", "KW")
            append(""","watch/providers":{"results":{""")
            regions.forEachIndexed { idx, r ->
                if (idx > 0) append(',')
                append(""""$r":{"flatrate":[{"provider_id":8,"provider_name":"Netflix"},{"provider_id":337,"provider_name":"Disney Plus"}],"rent":[{"provider_id":2,"provider_name":"Apple TV"}]}""")
            }
            append("}}")
        }
        if ("credits" in append) {
            append(""","credits":{"cast":[""")
            for (i in 1..30) { if (i > 1) append(','); append("""{"id":$i,"name":"Actor Name $i","character":"Character Role $i","order":$i,"profile_path":"/actor_$i.jpg"}""") }
            append("""],"crew":[""")
            for (i in 1..20) { if (i > 1) append(','); append("""{"id":${100 + i},"name":"Crew Member $i","job":"${if (i == 1) "Director" else "Producer $i"}","department":"Directing"}""") }
            append("]}")
        }
        if ("videos" in append) {
            append(""","videos":{"results":[""")
            for (i in 1..15) { if (i > 1) append(','); append("""{"id":"v$i","key":"ytKey$i","name":"Official Trailer $i","site":"YouTube","type":"Trailer","official":true,"published_at":"2014-10-01T00:00:00.000Z"}""") }
            append("]}")
        }
        if ("images" in append) {
            append(""","images":{"backdrops":[""")
            for (i in 1..25) { if (i > 1) append(','); append("""{"aspect_ratio":1.778,"height":1080,"width":1920,"iso_639_1":null,"file_path":"/bg_$i.jpg","vote_average":5.3,"vote_count":10}""") }
            append("""],"logos":[""")
            for (i in 1..10) { if (i > 1) append(','); append("""{"aspect_ratio":3.2,"height":300,"width":960,"iso_639_1":"en","file_path":"/logo_$i.png","vote_average":5.5,"vote_count":8}""") }
            append("""],"posters":[""")
            for (i in 1..25) { if (i > 1) append(','); append("""{"aspect_ratio":0.667,"height":1500,"width":1000,"iso_639_1":"en","file_path":"/poster_$i.jpg","vote_average":5.4,"vote_count":12}""") }
            append("]}")
        }
        if ("release_dates" in append) {
            append(""","release_dates":{"results":[""")
            for (i in 1..15) { if (i > 1) append(','); append("""{"iso_3166_1":"C$i","release_dates":[{"certification":"PG-13","release_date":"2014-11-05T00:00:00.000Z","type":3}]}""") }
            append("]}")
        }
    }

    private fun buildMediaItems(mediaType: String, baseId: Int, count: Int): String = buildString {
        val titleField = if (mediaType == "tv") "name" else "title"
        val dateField = if (mediaType == "tv") "first_air_date" else "release_date"
        for (i in 1..count) {
            if (i > 1) append(',')
            append(
                """{"id":${baseId + i},"media_type":"$mediaType","$titleField":"Cosmic Title ${baseId + i}","$dateField":"2020-01-15",""" +
                    """"overview":"An expansive space exploration story across distant galaxies featuring mission specialist $i and crew.",""" +
                    """"vote_average":7.8,"poster_path":"/p_${baseId + i}.jpg","backdrop_path":"/b_${baseId + i}.jpg","genre_ids":[12,18,878],"original_language":"en"}"""
            )
        }
    }

    private fun readAppFile(rel: String) = listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.exists() }.readText()

    private fun makeZip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { bos ->
        ZipOutputStream(bos).use { zos ->
            entries.forEach { (n, t) -> zos.putNextEntry(ZipEntry(n)); zos.write(t.toByteArray(StandardCharsets.UTF_8)); zos.closeEntry() }
        }
    }.toByteArray()

    private fun gzip(input: ByteArray): ByteArray = ByteArrayOutputStream().also { GZIPOutputStream(it).use { g -> g.write(input) } }.toByteArray()

    private data class Req(val method: String, val path: String, val headers: Map<String, String>)
    private data class Resp(val status: Int, val headers: Map<String, String> = emptyMap(), val body: ByteArray = ByteArray(0))

    private class LoopbackServer(private val handler: (Req) -> Resp) : Closeable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val pool = Executors.newCachedThreadPool()
        private val running = AtomicBoolean(true)
        val baseUrl = "http://127.0.0.1:${socket.localPort}"

        init {
            pool.execute {
                while (running.get()) {
                    val client = try { socket.accept() } catch (_: Throwable) { break }
                    pool.execute {
                        client.use { sock ->
                            try {
                                val input = BufferedInputStream(sock.getInputStream())
                                val parts = (readLine(input) ?: return@execute).split(' ')
                                val headers = LinkedHashMap<String, String>()
                                while (true) {
                                    val line = readLine(input) ?: break
                                    if (line.isEmpty()) break
                                    val idx = line.indexOf(':')
                                    if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                                }
                                val resp = handler(Req(parts.getOrElse(0) { "GET" }, parts.getOrElse(1) { "/" }, headers))
                                val out = sock.getOutputStream()
                                val head = buildString {
                                    append("HTTP/1.1 ${resp.status} ${if (resp.status == 200) "OK" else "ERR"}\r\n")
                                    resp.headers.forEach { (k, v) -> append("$k: $v\r\n") }
                                    append("Content-Length: ${resp.body.size}\r\nConnection: close\r\n\r\n")
                                }
                                out.write(head.toByteArray(StandardCharsets.ISO_8859_1))
                                if (resp.body.isNotEmpty()) out.write(resp.body)
                                out.flush()
                            } catch (_: Throwable) {}
                        }
                    }
                }
            }
        }

        private fun readLine(input: BufferedInputStream): String? {
            val baos = ByteArrayOutputStream(); var prev = -1
            while (true) {
                val b = input.read()
                if (b < 0) return if (baos.size() == 0) null else baos.toString(StandardCharsets.ISO_8859_1.name())
                if (b == '\n'.code) {
                    val arr = baos.toByteArray()
                    return String(arr, 0, if (prev == '\r'.code && arr.isNotEmpty()) arr.size - 1 else arr.size, StandardCharsets.ISO_8859_1)
                }
                baos.write(b); prev = b
            }
        }

        override fun close() { running.set(false); runCatching { socket.close() }; pool.shutdownNow() }
    }
}
