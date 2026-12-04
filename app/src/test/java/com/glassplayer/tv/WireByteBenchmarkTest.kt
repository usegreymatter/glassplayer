package com.glassplayer.tv

import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.RealDebridClient
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamScraperClient
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.voice.OpenAiVoiceClient
import com.glassplayer.tv.hub.voice.SceneJumpResolver
import com.glassplayer.tv.hub.voice.VoiceAudioCapture
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPOutputStream

/**
 * Quantitative wire-byte reduction benchmark suite measuring exact bytes transferred over
 * real local loopback HTTP servers and real ffmpeg-generated MKV files.
 */
class WireByteBenchmarkTest {

    // -------------------------------------------------------------------------
    // 1. MkvProbe: 64 KiB initial + targeted SeekHead vs 1024 KiB baseline
    // -------------------------------------------------------------------------
    @Test
    fun mkvProbeReducesWireBytesByOver87PercentOnRealFfmpegMkv() {
        val tempDir = Files.createTempDirectory("glassplayer_wire_mkv").toFile()
        try {
            val metaFile = File(tempDir, "chapters.ffmeta")
            metaFile.writeText(
                """
                ;FFMETADATA1
                title=Interstellar

                [CHAPTER]
                TIMEBASE=1/1000
                START=0
                END=2000
                title=Prologue

                [CHAPTER]
                TIMEBASE=1/1000
                START=2000
                END=5000
                title=The Docking Scene

                [CHAPTER]
                TIMEBASE=1/1000
                START=5000
                END=8000
                title=End Credits
                """.trimIndent(),
                StandardCharsets.UTF_8
            )
            val mkvFile = File(tempDir, "interstellar_bench.mkv")
            val proc = ProcessBuilder(
                "ffmpeg", "-y",
                "-f", "lavfi", "-i", "testsrc2=size=1280x720:rate=24",
                "-i", metaFile.absolutePath,
                "-map_metadata", "1",
                "-map_chapters", "1",
                "-t", "8",
                "-c:v", "mjpeg", "-q:v", "2",
                mkvFile.absolutePath
            ).redirectErrorStream(true).start()
            val ffmpegLog = proc.inputStream.bufferedReader().readText()
            val exitCode = proc.waitFor()
            assertEquals("ffmpeg must succeed: $ffmpegLog", 0, exitCode)
            val mkvBytes = mkvFile.readBytes()
            assertTrue(
                "Generated MKV should exceed 1 MiB baseline (got ${mkvBytes.size} bytes)",
                mkvBytes.size > 1_048_576
            )

            val wireBytesSent = AtomicLong(0L)
            val rangeRequests = AtomicInteger(0)

            BenchmarkHttpServer { req ->
                val range = req.headers["range"]
                if (range != null && range.startsWith("bytes=")) {
                    rangeRequests.incrementAndGet()
                    val parts = range.removePrefix("bytes=").split("-")
                    val start = parts[0].toLong().coerceAtLeast(0L).toInt()
                    val end = (parts.getOrNull(1)?.toLongOrNull() ?: (mkvBytes.size - 1L))
                        .coerceAtMost(mkvBytes.size - 1L).toInt()
                    val slice = mkvBytes.copyOfRange(start, end + 1)
                    wireBytesSent.addAndGet(slice.size.toLong())
                    HttpResp(
                        status = 206,
                        headers = mapOf(
                            "Content-Range" to "bytes $start-$end/${mkvBytes.size}",
                            "Accept-Ranges" to "bytes",
                            "Content-Disposition" to "attachment; filename=\"Interstellar.2014.2160p.mkv\""
                        ),
                        body = slice
                    )
                } else {
                    wireBytesSent.addAndGet(mkvBytes.size.toLong())
                    HttpResp(status = 200, body = mkvBytes)
                }
            }.use { server ->
                val result = MkvProbe.probe(null, "${server.baseUrl}/interstellar.mkv")
                assertNotNull("MkvProbe must parse real ffmpeg MKV", result)
                assertEquals("Interstellar", result!!.title)
                assertEquals("Interstellar.2014.2160p.mkv", result.httpFilename)
                assertEquals(3, result.chapters.size)
                assertEquals("Prologue", result.chapters[0].title)
                assertEquals("The Docking Scene", result.chapters[1].title)
                assertEquals("End Credits", result.chapters[2].title)

                val baselineBytes = 1_048_576L // Old 1 MiB HEAD_BYTES
                val measuredBytes = wireBytesSent.get()
                val reductionPct = (1.0 - measuredBytes.toDouble() / baselineBytes.toDouble()) * 100.0
                println(
                    "[WireByteBenchmark] MkvProbe: baseline=${baselineBytes / 1024} KiB -> " +
                        "measured=${measuredBytes / 1024} KiB (${rangeRequests.get()} Range reqs, " +
                        "reduction=${"%.1f".format(reductionPct)}%)"
                )
                assertTrue(
                    "MkvProbe wire bytes ($measuredBytes) must be < 132 KiB (old baseline: 1024 KiB)",
                    measuredBytes < 132L * 1024L
                )
                assertTrue(
                    "MkvProbe reduction (${"%.1f".format(reductionPct)}%) must be > 87%",
                    reductionPct > 87.0
                )
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 2. StreamScraperClient + TmdbClient: Gzip + Cache Hit + Single-Flight Dedup
    // -------------------------------------------------------------------------
    @Test
    fun scraperAndTmdbAchieveOver75PercentGzipReductionAnd100PercentCachedRepeatReduction() = runBlocking {
        val scraperPayload = buildString {
            append("""{"streams":[""")
            for (i in 1..400) {
                if (i > 1) append(',')
                val hash = String.format("%040x", i)
                append(
                    """{"name":"Torrentio\n4k HDR","title":"Interstellar.2014.2160p.UHD.BluRay.REMUX.HEVC.TrueHD.Atmos.7.1-Release$i.mkv\n👤 ${200 - (i % 150)} 💾 64.20 GB ⚙️ RARBG","infoHash":"$hash","fileIdx":0,"behaviorHints":{"filename":"Interstellar.2014.2160p.UHD.BluRay.REMUX.HEVC.TrueHD.Atmos.7.1-Release$i.mkv","videoSize":68934221824,"bingeGroup":"torrentio|4k|hdr"}}"""
                )
            }
            append("]}")
        }
        val scraperUncompressedBytes = scraperPayload.toByteArray(StandardCharsets.UTF_8)

        val tmdbPayload = buildString {
            append("""{"id":157336,"title":"Interstellar","release_date":"2014-11-05","runtime":169,"vote_average":8.4,"overview":"The adventures of a group of explorers who make use of a newly discovered wormhole to surpass the limitations on human space travel.","poster_path":"/gEU2QniE6E77NI6lCU6MxlNBvIx.jpg","backdrop_path":"/xJHokMbljvjADYdit5fK5VQsXEG.jpg","genres":[{"id":12,"name":"Adventure"},{"id":18,"name":"Drama"},{"id":878,"name":"Science Fiction"}],"external_ids":{"imdb_id":"tt0816692"},"watch/providers":{"results":{"US":{"flatrate":[{"provider_id":337,"provider_name":"Disney Plus"}]}}},"recommendations":{"results":[""")
            for (i in 1..40) {
                if (i > 1) append(',')
                append(
                    """{"id":${1000 + i},"media_type":"movie","title":"Sci-Fi Film $i","release_date":"2020-01-01","overview":"A thrilling cosmic journey through deep space and relativity featuring crew member $i.","vote_average":7.8,"poster_path":"/poster_$i.jpg","backdrop_path":"/backdrop_$i.jpg","genre_ids":[878,12,18]}"""
                )
            }
            append("""]},"similar":{"results":[""")
            for (i in 1..40) {
                if (i > 1) append(',')
                append(
                    """{"id":${2000 + i},"media_type":"movie","title":"Similar Space Epic $i","release_date":"2019-06-15","overview":"Humanity searches for a habitable exoplanet across distant galaxies in chapter $i.","vote_average":7.5,"poster_path":"/sim_poster_$i.jpg","backdrop_path":"/sim_backdrop_$i.jpg","genre_ids":[878,18]}"""
                )
            }
            append("]}}")
        }
        val tmdbUncompressedBytes = tmdbPayload.toByteArray(StandardCharsets.UTF_8)

        val scraperWireBytes = AtomicLong(0L)
        val scraperRequests = AtomicInteger(0)
        val scraperSawGzip = AtomicInteger(0)
        val tmdbWireBytes = AtomicLong(0L)
        val tmdbRequests = AtomicInteger(0)
        val tmdbSawGzip = AtomicInteger(0)

        BenchmarkHttpServer { req ->
            val acceptEncoding = req.headers["accept-encoding"].orEmpty()
            val supportsGzip = acceptEncoding.contains("gzip", ignoreCase = true)
            when {
                req.path == "/addon/stream/movie/tt0816692.json" -> {
                    scraperRequests.incrementAndGet()
                    val bodyBytes = if (supportsGzip) {
                        scraperSawGzip.incrementAndGet()
                        gzip(scraperUncompressedBytes)
                    } else {
                        scraperUncompressedBytes
                    }
                    scraperWireBytes.addAndGet(bodyBytes.size.toLong())
                    HttpResp(
                        status = 200,
                        headers = buildMap {
                            put("Content-Type", "application/json")
                            if (supportsGzip) put("Content-Encoding", "gzip")
                        },
                        body = bodyBytes
                    )
                }
                req.path.startsWith("/tmdb/movie/157336") -> {
                    tmdbRequests.incrementAndGet()
                    val bodyBytes = if (supportsGzip) {
                        tmdbSawGzip.incrementAndGet()
                        gzip(tmdbUncompressedBytes)
                    } else {
                        tmdbUncompressedBytes
                    }
                    tmdbWireBytes.addAndGet(bodyBytes.size.toLong())
                    HttpResp(
                        status = 200,
                        headers = buildMap {
                            put("Content-Type", "application/json")
                            if (supportsGzip) put("Content-Encoding", "gzip")
                        },
                        body = bodyBytes
                    )
                }
                else -> HttpResp(status = 404)
            }
        }.use { server ->
            val scraperClient = StreamScraperClient(baseUrlsProvider = { listOf("${server.baseUrl}/addon") })
            val tmdbClient = TmdbClient(apiKeyProvider = { "test_tmdb_key" }, baseUrl = "${server.baseUrl}/tmdb")

            // 1. Concurrent single-flight fetch (6 coroutines -> 1 HTTP request) + gzip
            val concurrentScraper = (1..6).map { async { scraperClient.fetchMovieStreams("tt0816692") } }.awaitAll()
            assertTrue(concurrentScraper.all { it.size == 400 })
            assertEquals("Single-flight must coalesce 6 concurrent scraper calls into 1 HTTP request", 1, scraperRequests.get())
            assertEquals("OkHttp must transparently send Accept-Encoding: gzip", 1, scraperSawGzip.get())

            val firstScraperBytes = scraperWireBytes.get()
            val scraperGzipReductionPct = (1.0 - firstScraperBytes.toDouble() / scraperUncompressedBytes.size.toDouble()) * 100.0

            // 2. Repeat visit -> 0 wire bytes (100% cache reduction)
            val repeatStreams = scraperClient.fetchMovieStreams("tt0816692")
            assertEquals(400, repeatStreams.size)
            val repeatScraperWireDelta = scraperWireBytes.get() - firstScraperBytes
            assertEquals("Cached repeat scraper fetch must send 0 wire bytes", 0L, repeatScraperWireDelta)
            assertEquals(1, scraperRequests.get())

            // 3. Concurrent TMDB detail fetch (6 coroutines -> 1 HTTP request) + gzip + cached repeat
            val concurrentTmdb = (1..6).map { async { tmdbClient.movieDetails(157336) } }.awaitAll()
            assertTrue(concurrentTmdb.all { it.meta.title == "Interstellar" && it.recommendations.size == 40 })
            assertEquals("Single-flight must coalesce 6 concurrent TMDB calls into 1 HTTP request", 1, tmdbRequests.get())
            assertEquals("OkHttp must transparently send Accept-Encoding: gzip for TMDB", 1, tmdbSawGzip.get())

            val firstTmdbBytes = tmdbWireBytes.get()
            val tmdbGzipReductionPct = (1.0 - firstTmdbBytes.toDouble() / tmdbUncompressedBytes.size.toDouble()) * 100.0
            val repeatTmdb = tmdbClient.movieDetails(157336)
            assertEquals("Interstellar", repeatTmdb.meta.title)
            assertEquals("Cached repeat TMDB fetch must send 0 wire bytes", 0L, tmdbWireBytes.get() - firstTmdbBytes)

            println(
                "[WireByteBenchmark] StreamScraperClient: uncompressed=${scraperUncompressedBytes.size} B -> " +
                    "gzip=$firstScraperBytes B (reduction=${"%.1f".format(scraperGzipReductionPct)}%), " +
                    "cached repeat=$repeatScraperWireDelta B (100.0% reduction)"
            )
            println(
                "[WireByteBenchmark] TmdbClient: uncompressed=${tmdbUncompressedBytes.size} B -> " +
                    "gzip=$firstTmdbBytes B (reduction=${"%.1f".format(tmdbGzipReductionPct)}%), " +
                    "cached repeat=0 B (100.0% reduction)"
            )

            assertTrue(
                "Scraper gzip reduction (${"%.1f".format(scraperGzipReductionPct)}%) must be > 75%",
                scraperGzipReductionPct > 75.0
            )
            assertTrue(
                "TMDB gzip reduction (${"%.1f".format(tmdbGzipReductionPct)}%) must be > 75%",
                tmdbGzipReductionPct > 75.0
            )
        }
    }

    // -------------------------------------------------------------------------
    // 3. RealDebridClient: 30s Torrents Cache + 30-Min Unrestricted Stream Cache
    // -------------------------------------------------------------------------
    @Test
    fun realDebridCachesTorrentsListAndUnrestrictedStreamsWithZeroRepeatWireBytes() = runBlocking {
        val torrentsHits = AtomicInteger(0)
        val addMagnetHits = AtomicInteger(0)
        val unrestrictHits = AtomicInteger(0)
        val deleteHits = AtomicInteger(0)

        BenchmarkHttpServer { req ->
            val path = req.path.substringBefore('?')
            when {
                path == "/rest/1.0/torrents" -> {
                    torrentsHits.incrementAndGet()
                    HttpResp(
                        status = 200,
                        body = """[{"id":"T1","filename":"Interstellar.2014.2160p.mkv","hash":"aabbcc","bytes":50000000000,"status":"downloaded","progress":100,"links":["https://rd.example/l1"]}]"""
                            .toByteArray(StandardCharsets.UTF_8)
                    )
                }
                path == "/rest/1.0/torrents/addMagnet" -> {
                    addMagnetHits.incrementAndGet()
                    HttpResp(status = 200, body = """{"id":"T_CACHED_1"}""".toByteArray(StandardCharsets.UTF_8))
                }
                path == "/rest/1.0/torrents/info/T_CACHED_1" -> {
                    HttpResp(
                        status = 200,
                        body = """{"id":"T_CACHED_1","filename":"Interstellar.2014.2160p.mkv","hash":"abcdef0123456789abcdef0123456789abcdef01","bytes":50000000000,"status":"downloaded","progress":100,"files":[{"id":1,"path":"/Interstellar.2014.2160p.mkv","bytes":50000000000,"selected":1}],"links":["https://rd.example/direct_l1"]}"""
                            .toByteArray(StandardCharsets.UTF_8)
                    )
                }
                path == "/rest/1.0/torrents/selectFiles/T_CACHED_1" -> HttpResp(status = 204)
                path.startsWith("/rest/1.0/torrents/delete/") -> {
                    deleteHits.incrementAndGet()
                    HttpResp(status = 204)
                }
                path == "/rest/1.0/unrestrict/link" -> {
                    unrestrictHits.incrementAndGet()
                    HttpResp(
                        status = 200,
                        body = """{"id":"U1","filename":"Interstellar.2014.2160p.mkv","filesize":50000000000,"download":"https://cdn.rd.example/d/Interstellar.mkv","streamable":1}"""
                            .toByteArray(StandardCharsets.UTF_8)
                    )
                }
                else -> HttpResp(status = 404)
            }
        }.use { server ->
            val fakeCreds = object : CredentialStore {
                private var c = HubCredentials(rdAccessToken = "valid_token")
                override fun getCredentials(): HubCredentials = c
                override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
                override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {
                    c = c.copy(rdAccessToken = accessToken, rdRefreshToken = refreshToken)
                }
                override fun updateFromLanConfig(
                    openAiKey: String?,
                    tmdbKey: String?,
                    subdlKey: String?,
                    openSubtitlesKey: String?,
                    scraperUrls: List<String>?,
                    watchRegion: String?
                ) {}
            }
            val rd = RealDebridClient(
                keyStore = fakeCreds,
                oauthBaseUrl = "${server.baseUrl}/oauth/v2",
                apiBaseUrl = "${server.baseUrl}/rest/1.0",
                torrentsCacheTtlMs = RealDebridClient.DEFAULT_TORRENTS_CACHE_TTL_MS
            )

            // 1. Torrents list cached for 30s -> 2nd call sends 0 requests
            assertEquals(1, rd.getTorrents().size)
            assertEquals(1, rd.getTorrents().size)
            assertEquals("Repeat getTorrents within 30s must hit cache", 1, torrentsHits.get())

            // Invalidation on deleteTorrent
            rd.deleteTorrent("T1")
            assertEquals(1, deleteHits.get())
            assertEquals(1, rd.getTorrents().size)
            assertEquals("deleteTorrent must invalidate torrents cache", 2, torrentsHits.get())

            // 2. Unrestricted stream URL cached for 30 min -> 2nd resolve sends 0 RD calls
            val stream = RankedStream(
                stream = ScraperStream(
                    infoHash = "abcdef0123456789abcdef0123456789abcdef01",
                    fileIdx = 0,
                    title = "Interstellar.2014.2160p.mkv",
                    filename = "Interstellar.2014.2160p.mkv"
                ),
                score = 100
            )
            val first = rd.resolveBestCachedStream(listOf(stream))
            val second = rd.resolveBestCachedStream(listOf(stream))
            assertEquals(first.unrestrictedLink.downloadUrl, second.unrestrictedLink.downloadUrl)
            assertEquals("Repeat resolveBestCachedStream must not repeat addMagnet", 1, addMagnetHits.get())
            assertEquals("Repeat resolveBestCachedStream must not repeat unrestrict", 1, unrestrictHits.get())

            println("[WireByteBenchmark] RealDebridClient: torrents repeat=0 B (100% reduction), stream re-resolve=0 B (100% reduction)")
        }
    }

    // -------------------------------------------------------------------------
    // 4. SceneJumpResolver: SRT Compaction (>40% fewer bytes sent to OpenAI)
    // -------------------------------------------------------------------------
    @Test
    fun sceneJumpResolverCompactsSrtPromptByOver40Percent() = runBlocking {
        val rawSrt = buildString {
            var idx = 1
            for (sec in 0 until 1200 step 10) {
                val h = sec / 3600
                val m = (sec % 3600) / 60
                val s = sec % 60
                val eSec = sec + 4
                val eh = eSec / 3600
                val em = (eSec % 3600) / 60
                val es = eSec % 60
                appendLine(idx++)
                appendLine(String.format("%02d:%02d:%02d,000 --> %02d:%02d:%02d,500", h, m, s, eh, em, es))
                appendLine("{\\an8}<i><font color=\"#ffff00\">[dramatic orchestral music intensifies]</font></i> ♪ ♫")
                appendLine("(panting heavily)   Cooper,   we   are   lining   up   the   docking   port!   [airlock hisses]")
                appendLine()
            }
        }

        val capturedPromptBytes = AtomicLong(0L)
        BenchmarkHttpServer { req ->
            capturedPromptBytes.set(req.body.size.toLong())
            HttpResp(
                status = 200,
                headers = mapOf("Content-Type" to "application/json"),
                body = """{"choices":[{"message":{"content":"{\"candidates\":[{\"label\":\"Docking\",\"timestampSec\":600,\"confidence\":0.92,\"reasoning\":\"docking dialogue\"}]}"}}]}"""
                    .toByteArray(StandardCharsets.UTF_8)
            )
        }.use { server ->
            val openAi = OpenAiVoiceClient(
                apiKeyProvider = { "sk-bench-test" },
                baseUrl = "${server.baseUrl}/v1"
            )
            val resolver = SceneJumpResolver(matcherClient = openAi)
            val hits = resolver.resolve(
                movieTitle = "Interstellar",
                year = 2014,
                tmdbId = null,
                sceneQuery = "docking scene",
                durationMs = 1_200_000L,
                srtProvider = { rawSrt }
            )
            assertEquals(1, hits.size)

            val rawBytes = rawSrt.toByteArray(StandardCharsets.UTF_8).size
            val compactedText = SceneJumpResolver.formatForLlm(
                SceneJumpResolver.compressSrtToBlocks(SceneJumpResolver.parseSrt(rawSrt)).text
            )
            val compactedBytes = compactedText.toByteArray(StandardCharsets.UTF_8).size
            val reductionPct = (1.0 - compactedBytes.toDouble() / rawBytes.toDouble()) * 100.0

            assertFalse("HTML tags must be stripped", compactedText.contains("<font"))
            assertFalse("HI square brackets must be stripped", compactedText.contains("[dramatic"))
            assertFalse("HI parentheses must be stripped", compactedText.contains("(panting"))
            assertFalse("Music notes must be stripped", compactedText.contains("♪"))
            assertTrue("Compact MM:SS prefix must be used", compactedText.startsWith("00:00 "))

            println(
                "[WireByteBenchmark] SceneJumpResolver SRT: raw=$rawBytes B -> compacted=$compactedBytes B " +
                    "(reduction=${"%.1f".format(reductionPct)}%, full HTTP JSON sent=${capturedPromptBytes.get()} B)"
            )
            assertTrue(
                "SRT compaction reduction (${"%.1f".format(reductionPct)}%) must be > 40%",
                reductionPct > 40.0
            )
        }
    }

    // -------------------------------------------------------------------------
    // 5. VoiceAudioCapture: Leading & Trailing Silence Trimming (>45% reduction)
    // -------------------------------------------------------------------------
    @Test
    fun voiceAudioCaptureSilenceTrimmingReducesUploadBytesByOver45Percent() {
        val sampleRate = VoiceAudioCapture.SAMPLE_RATE_HZ
        val leadSilenceSamples = (sampleRate * 1.5).toInt()
        val speechSamples = (sampleRate * 1.8).toInt()
        val trailSilenceSamples = (sampleRate * 1.7).toInt()
        val totalSamples = leadSilenceSamples + speechSamples + trailSilenceSamples

        val allSamples = ShortArray(totalSamples) { i ->
            when {
                i < leadSilenceSamples -> (if (i % 2 == 0) 40 else -40).toShort()
                i < leadSilenceSamples + speechSamples -> (if (i % 4 < 2) 3000 else -3000).toShort()
                else -> (if (i % 2 == 0) 35 else -35).toShort()
            }
        }

        val rawPcm = VoiceAudioCapture.shortsToLittleEndianBytes(allSamples)
        val trimmedPcm = VoiceAudioCapture.trimSilence(rawPcm, sampleRate = sampleRate)
        val rawWav = VoiceAudioCapture.encodeWav(rawPcm)
        val trimmedWav = VoiceAudioCapture.encodeWav(trimmedPcm)

        val reductionPct = (1.0 - trimmedPcm.size.toDouble() / rawPcm.size.toDouble()) * 100.0
        println(
            "[WireByteBenchmark] VoiceAudioCapture: rawPcm=${rawPcm.size} B (WAV=${rawWav.size} B) -> " +
                "trimmedPcm=${trimmedPcm.size} B (WAV=${trimmedWav.size} B, reduction=${"%.1f".format(reductionPct)}%)"
        )

        val expectedMinBytes = ((1.8 + 0.25) * sampleRate * 2).toInt()
        assertTrue("Trimmed PCM must preserve full speech + 150ms padding on each end", trimmedPcm.size >= expectedMinBytes)
        assertTrue(
            "Silence trimming reduction (${"%.1f".format(reductionPct)}%) must be > 45%",
            reductionPct > 45.0
        )
    }

    // -------------------------------------------------------------------------
    // 6. HubHttpClient Configuration Verification
    // -------------------------------------------------------------------------
    @Test
    fun hubHttpClientConfiguresHttp2ConnectionPoolAndOptionalDiskCache() {
        val tempCache = Files.createTempDirectory("glassplayer_http_cache").toFile()
        try {
            val client = HubHttpClient.init(tempCache)
            assertTrue("HubHttpClient must enable HTTP/2", okhttp3.Protocol.HTTP_2 in client.protocols)
            assertTrue("HubHttpClient must enable HTTP/1.1 fallback", okhttp3.Protocol.HTTP_1_1 in client.protocols)
            assertSame(HubHttpClient.connectionPool, client.connectionPool)
            assertNotNull("HubHttpClient disk cache must be configured after init()", client.cache)
            assertEquals(HubHttpClient.HTTP_CACHE_SIZE_BYTES, client.cache!!.maxSize())
        } finally {
            tempCache.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // Minimal Self-Contained Loopback HTTP/1.1 Server (pure java.net)
    // -------------------------------------------------------------------------
    private data class HttpReq(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: ByteArray
    )

    private data class HttpResp(
        val status: Int,
        val headers: Map<String, String> = emptyMap(),
        val body: ByteArray = ByteArray(0)
    )

    private class BenchmarkHttpServer(private val handler: (HttpReq) -> HttpResp) : Closeable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val pool = Executors.newCachedThreadPool()
        private val running = AtomicBoolean(true)

        val baseUrl: String = "http://127.0.0.1:${socket.localPort}"

        init {
            pool.execute {
                while (running.get()) {
                    val client = try {
                        socket.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    pool.execute {
                        client.use { sock ->
                            try {
                                val input = BufferedInputStream(sock.getInputStream())
                                val reqLine = readLineCrLf(input) ?: return@execute
                                val parts = reqLine.split(' ')
                                val method = parts.getOrElse(0) { "GET" }
                                val path = parts.getOrElse(1) { "/" }
                                val headers = LinkedHashMap<String, String>()
                                while (true) {
                                    val line = readLineCrLf(input) ?: break
                                    if (line.isEmpty()) break
                                    val idx = line.indexOf(':')
                                    if (idx > 0) {
                                        headers[line.substring(0, idx).trim().lowercase()] =
                                            line.substring(idx + 1).trim()
                                    }
                                }
                                val contentLen = headers["content-length"]?.toIntOrNull() ?: 0
                                val reqBody = if (contentLen > 0) {
                                    val buf = ByteArray(contentLen)
                                    var off = 0
                                    while (off < contentLen) {
                                        val r = input.read(buf, off, contentLen - off)
                                        if (r < 0) break
                                        off += r
                                    }
                                    buf
                                } else {
                                    ByteArray(0)
                                }

                                val resp = handler(HttpReq(method, path, headers, reqBody))
                                val out = sock.getOutputStream()
                                val reason = when (resp.status) {
                                    200 -> "OK"
                                    204 -> "No Content"
                                    206 -> "Partial Content"
                                    404 -> "Not Found"
                                    else -> "Status"
                                }
                                val head = buildString {
                                    append("HTTP/1.1 ${resp.status} $reason\r\n")
                                    for ((k, v) in resp.headers) {
                                        append("$k: $v\r\n")
                                    }
                                    if (resp.status != 204) {
                                        append("Content-Length: ${resp.body.size}\r\n")
                                    }
                                    append("Connection: close\r\n\r\n")
                                }
                                out.write(head.toByteArray(StandardCharsets.ISO_8859_1))
                                if (resp.status != 204 && resp.body.isNotEmpty()) {
                                    out.write(resp.body)
                                }
                                out.flush()
                            } catch (_: Throwable) {
                                // ignore client disconnects
                            }
                        }
                    }
                }
            }
        }

        private fun readLineCrLf(input: BufferedInputStream): String? {
            val baos = ByteArrayOutputStream()
            var prev = -1
            while (true) {
                val b = input.read()
                if (b < 0) {
                    return if (baos.size() == 0) null else baos.toString(StandardCharsets.ISO_8859_1.name())
                }
                if (b == '\n'.code) {
                    val arr = baos.toByteArray()
                    val len = if (prev == '\r'.code && arr.isNotEmpty()) arr.size - 1 else arr.size
                    return String(arr, 0, len, StandardCharsets.ISO_8859_1)
                }
                baos.write(b)
                prev = b
            }
        }

        override fun close() {
            running.set(false)
            runCatching { socket.close() }
            pool.shutdownNow()
        }
    }

    private fun gzip(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(input) }
        return out.toByteArray()
    }
}
