package com.glassplayer.tv.hub.data

import com.glassplayer.tv.hub.voice.publishFile
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SubtitleCacheTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun srtPayload(tag: String): String =
        "1\n00:00:01,000 --> 00:00:05,000\nSubtitle line for $tag with enough bytes to pass length check.\n"

    private fun zipOf(entryName: String, content: String): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry(entryName))
            zos.write(content.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return baos.toByteArray()
    }

    private fun jsonResponse(request: Request, json: String): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(json.toResponseBody("application/json".toMediaType()))
        .build()

    private fun bytesResponse(request: Request, bytes: ByteArray, contentType: String): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(bytes.toResponseBody(contentType.toMediaType()))
        .build()

    private fun newClient(cacheDir: File, handler: (Request) -> Response): SubtitleDownloadClient {
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()
        return SubtitleDownloadClient(
            cacheDir = cacheDir,
            subdlApiKeyProvider = { "test-subdl-key" },
            openSubtitlesApiKeyProvider = { "test-os-key" },
            httpClient = client
        )
    }

    private fun subdlSearchJson(id: String, lang: String, path: String, release: String = "Rel"): String =
        """{"status":true,"subtitles":[{"sd_id":"$id","lang":"$lang","url":"$path","release_name":"$release"}]}"""

    private fun osSearchJson(fileId: Int, lang: String, release: String = "Rel"): String =
        """{"data":[{"attributes":{"language":"$lang","release":"$release","files":[{"file_id":$fileId,"file_name":"sub.srt"}]}}]}"""

    // --- E1: Atomic temp+rename publish ---

    @Test
    fun publishFileHidesPartialWriteUntilAtomicRenameAndCleansTmp() {
        val dir = folder.newFolder("atomic")
        val target = File(dir, "movie_v3.srt")
        val fullContent = srtPayload("atomic-complete")
        val half = fullContent.substring(0, fullContent.length / 2)
        val rest = fullContent.substring(fullContent.length / 2)
        val midWriteLatch = CountDownLatch(1)
        val readerDoneLatch = CountDownLatch(1)
        val readerSawTarget = AtomicReference<Boolean>()
        val readerSawCached = AtomicReference<File?>()

        val reader = Thread {
            assertTrue(midWriteLatch.await(5, TimeUnit.SECONDS))
            readerSawTarget.set(target.exists())
            readerSawCached.set(SubtitleDownloadClient.findCachedSubtitle(target))
            readerDoneLatch.countDown()
        }
        reader.start()

        publishFile(target) { tmp ->
            assertNotEquals(target.canonicalPath, tmp.canonicalPath)
            tmp.writeText(half, Charsets.UTF_8)
            midWriteLatch.countDown()
            assertTrue(readerDoneLatch.await(5, TimeUnit.SECONDS))
            tmp.appendText(rest, Charsets.UTF_8)
        }
        reader.join(5_000)

        assertFalse("reader must not see partial target before rename", readerSawTarget.get())
        assertNull("findCachedSubtitle must ignore temp files", readerSawCached.get())
        assertEquals(fullContent, target.readText(Charsets.UTF_8))
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun publishFileFallsBackToNonAtomicMoveWhenAtomicUnsupported() {
        val dir = folder.newFolder("fallback")
        val target = File(dir, "movie_v3.srt")
        val attempts = mutableListOf<Boolean>()
        publishFile(target, move = { src, dst, atomic ->
            attempts += atomic
            if (atomic) throw AtomicMoveNotSupportedException(src.path, dst.path, "no atomic")
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }) { tmp ->
            tmp.writeText(srtPayload("fallback"), Charsets.UTF_8)
        }
        assertEquals(listOf(true, false), attempts)
        assertEquals(srtPayload("fallback"), target.readText(Charsets.UTF_8))
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun publishFileKeepsExistingTargetAndDeletesTmpOnFailure() {
        val dir = folder.newFolder("failure")
        val target = File(dir, "movie_v3.srt")
        val original = srtPayload("original")
        target.writeText(original, Charsets.UTF_8)

        val err = runCatching {
            publishFile(target, move = { _, _, _ -> throw IOException("move failed") }) { tmp ->
                tmp.writeText(srtPayload("replacement"), Charsets.UTF_8)
            }
        }.exceptionOrNull()

        assertTrue(err is IOException)
        assertEquals(original, target.readText(Charsets.UTF_8))
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun extractSubtitleFromZipPublishesThroughInjectedPublisher() {
        val dir = folder.newFolder("zip_atomic")
        val dest = File(dir, "movie_v3.srt")
        val zipBytes = zipOf("movie.srt", srtPayload("zip-body"))
        var publishCalls = 0
        val out = SubtitleDownloadClient.extractSubtitleFromZip(zipBytes, dest, null, null) { target, write ->
            publishCalls++
            publishFile(target, write = write)
        }
        assertEquals(1, publishCalls)
        assertNotNull(out)
        assertEquals(srtPayload("zip-body"), out!!.readText(Charsets.UTF_8))
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun downloadOpenSubtitleAndCandidateRouteThroughAtomicPublisher() = runBlocking {
        val dir = folder.newFolder("client_atomic")
        val publishCount = AtomicInteger(0)
        val client = newClient(dir) { req ->
            when {
                req.url.encodedPath.endsWith("/download") ->
                    jsonResponse(req, """{"link":"https://dl.opensubtitles.test/file.srt"}""")
                req.url.host == "dl.opensubtitles.test" ->
                    bytesResponse(req, srtPayload("os-body").toByteArray(), "text/plain")
                req.url.host == "dl.subdl.com" ->
                    bytesResponse(req, srtPayload("raw-subdl").toByteArray(), "text/plain")
                else -> error("unexpected ${req.url}")
            }
        }
        client.filePublisher = { target, write ->
            publishCount.incrementAndGet()
            publishFile(target, write = write)
        }

        val osCand = SubtitleCandidate("101", "en", "OS", "https://api.opensubtitles.com/api/v1/download", "OpenSubtitles")
        val osFile = client.downloadOpenSubtitle(osCand, "key-os")
        assertNotNull(osFile)
        assertEquals(1, publishCount.get())

        val rawCand = OnlineSubtitleCandidate("202", "Raw", "en", "SubDL", "https://dl.subdl.com/sub/202.srt")
        val rawFile = client.downloadCandidate(rawCand, "key-raw")
        assertNotNull(rawFile)
        assertEquals(2, publishCount.get())
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    // --- E4: Cache identity, language, candidate aliasing, repeat 0-byte, pruning ---

    @Test
    fun punctuationDistinctTitlesDoNotCollide() = runBlocking {
        val dir = folder.newFolder("punct")
        val client = newClient(dir) { req ->
            when {
                req.url.host == "api.subdl.com" -> {
                    val name = req.url.queryParameter("film_name").orEmpty()
                    val id = if (name == "A:B") "1" else "2"
                    jsonResponse(req, subdlSearchJson(id, "en", "/sub/$id.zip"))
                }
                req.url.host == "dl.subdl.com" -> {
                    val tag = if (req.url.encodedPath.contains("/1.zip")) "colon" else "question"
                    bytesResponse(req, zipOf("sub.srt", srtPayload(tag)), "application/zip")
                }
                else -> error("unexpected ${req.url}")
            }
        }
        val f1 = client.searchAndDownloadBestSubtitle(title = "A:B", mediaType = "movie", language = "en")
        val f2 = client.searchAndDownloadBestSubtitle(title = "A?B", mediaType = "movie", language = "en")
        assertNotNull(f1)
        assertNotNull(f2)
        assertNotEquals(f1!!.canonicalPath, f2!!.canonicalPath)
        assertTrue(f1.readText().contains("colon"))
        assertTrue(f2.readText().contains("question"))
    }

    @Test
    fun longTitlesDifferingAfter64CharsDoNotCollide() = runBlocking {
        val prefix = "A".repeat(70)
        val t1 = "${prefix}_PartOne"
        val t2 = "${prefix}_PartTwo"
        val dir = folder.newFolder("long_titles")
        val client = newClient(dir) { req ->
            when {
                req.url.host == "api.subdl.com" -> {
                    val id = if (req.url.queryParameter("film_name") == t1) "11" else "12"
                    jsonResponse(req, subdlSearchJson(id, "en", "/sub/$id.zip"))
                }
                req.url.host == "dl.subdl.com" -> {
                    val tag = if (req.url.encodedPath.contains("/11.zip")) "part-one" else "part-two"
                    bytesResponse(req, zipOf("sub.srt", srtPayload(tag)), "application/zip")
                }
                else -> error("unexpected ${req.url}")
            }
        }
        val f1 = client.searchAndDownloadBestSubtitle(title = t1, mediaType = "movie", language = "en")
        val f2 = client.searchAndDownloadBestSubtitle(title = t2, mediaType = "movie", language = "en")
        assertNotNull(f1)
        assertNotNull(f2)
        assertNotEquals(f1!!.canonicalPath, f2!!.canonicalPath)
        assertTrue(f1.readText().contains("part-one"))
        assertTrue(f2.readText().contains("part-two"))
    }

    @Test
    fun movieAndTvWithSameTmdbIdAndEpisodesDoNotCollide() = runBlocking {
        val dir = folder.newFolder("types_eps")
        val client = newClient(dir) { req ->
            when {
                req.url.host == "api.subdl.com" -> {
                    val type = req.url.queryParameter("type")
                    val ep = req.url.queryParameter("episode_number").orEmpty()
                    val s = req.url.queryParameter("season_number").orEmpty()
                    val id = "${type}_${s}_${ep}"
                    jsonResponse(req, subdlSearchJson(id, "en", "/sub/$id.zip"))
                }
                req.url.host == "dl.subdl.com" -> {
                    val tag = req.url.encodedPath.removePrefix("/sub/").removeSuffix(".zip")
                    bytesResponse(req, zipOf("sub.srt", srtPayload(tag)), "application/zip")
                }
                else -> error("unexpected ${req.url}")
            }
        }
        val movie = client.searchAndDownloadBestSubtitle(tmdbId = 550, mediaType = "movie", language = "en")
        val tvS1E1 = client.searchAndDownloadBestSubtitle(tmdbId = 550, mediaType = "tv", season = 1, episode = 1, language = "en")
        val tvS1E2 = client.searchAndDownloadBestSubtitle(tmdbId = 550, mediaType = "tv", season = 1, episode = 2, language = "en")
        val tvS2E1 = client.searchAndDownloadBestSubtitle(tmdbId = 550, mediaType = "tv", season = 2, episode = 1, language = "en")

        val paths = listOf(movie, tvS1E1, tvS1E2, tvS2E1).map { it!!.canonicalPath }.toSet()
        assertEquals("movie, s1e1, s1e2, s2e1 must all have distinct cache files", 4, paths.size)
    }

    @Test
    fun idLessOnlinePickUsesTitleNotSharedLiveKey() {
        val k1 = subtitleCacheKey(imdbId = null, tmdbId = null, title = "First Title", mediaType = "movie")
        val k2 = subtitleCacheKey(imdbId = null, tmdbId = null, title = "Second Title", mediaType = "movie")
        assertNotEquals(k1, k2)
        assertFalse(k1.equals("live", ignoreCase = true))
        assertFalse(k2.equals("live", ignoreCase = true))
    }

    @Test
    fun languageCodesNormalizeEquivalentlyAcrossProviders() = runBlocking {
        assertEquals("ar", normalizeSubtitleLang("arabic"))
        assertEquals("ar", normalizeSubtitleLang("AR"))
        assertEquals("ar", normalizeSubtitleLang("ara"))
        assertEquals("ar", normalizeSubtitleLang("ar-SA"))
        assertEquals("en", normalizeSubtitleLang("english"))
        assertEquals("en", normalizeSubtitleLang("ENG"))

        val dir = folder.newFolder("lang_norm")
        val client = newClient(dir) { req ->
            when {
                req.url.host == "api.subdl.com" -> jsonResponse(
                    req,
                    """{"status":true,"subtitles":[
                        {"sd_id":"1","lang":"arabic","url":"/sub/1.zip"},
                        {"sd_id":"2","lang":"AR","url":"/sub/2.zip"},
                        {"sd_id":"3","lang":"ara","url":"/sub/3.zip"}
                    ]}"""
                )
                req.url.host == "api.opensubtitles.com" -> jsonResponse(req, osSearchJson(7, "Arabic"))
                else -> error("unexpected ${req.url}")
            }
        }
        val subdl = client.searchSubDl(tmdbId = 10, languages = listOf("AR"))
        assertEquals(listOf("ar", "ar", "ar"), subdl.map { it.language })
        val os = client.searchOpenSubtitles(tmdbId = 10, language = "ar")
        assertEquals(listOf("ar"), os.map { it.language })
    }

    @Test
    fun englishFallbackIsNeverCachedOrServedAsArabic() = runBlocking {
        val dir = folder.newFolder("wrong_lang")
        val client = newClient(dir) { req ->
            when {
                req.url.host == "api.subdl.com" -> jsonResponse(req, subdlSearchJson("1", "en", "/sub/1.zip"))
                req.url.host == "dl.subdl.com" -> bytesResponse(req, zipOf("sub.srt", srtPayload("english-only")), "application/zip")
                req.url.host == "api.opensubtitles.com" && req.url.encodedPath.endsWith("/subtitles") ->
                    jsonResponse(req, osSearchJson(99, "english"))
                req.url.encodedPath.endsWith("/download") ->
                    jsonResponse(req, """{"link":"https://dl.os.test/99.srt"}""")
                req.url.host == "dl.os.test" ->
                    bytesResponse(req, srtPayload("english-os").toByteArray(), "text/plain")
                else -> error("unexpected ${req.url}")
            }
        }
        val best = client.searchAndDownloadBestSubtitle(tmdbId = 777, mediaType = "movie", language = "ar")
        assertNull("English candidate must never be served as Arabic", best)

        val enSubdl = SubtitleCandidate("1", "en", "Eng", "https://dl.subdl.com/sub/1.zip", "SubDL")
        val subdlFile = client.downloadSubDlZipAndExtract(enSubdl, "movie777", cacheLangOverride = "ar")
        assertNotNull(subdlFile)
        assertTrue("must be stored under delivered lang _en_", subdlFile!!.name.contains("_en_"))
        assertFalse("must not be stored under requested _ar_", subdlFile.name.contains("_ar_"))

        val enOs = SubtitleCandidate("99", "english", "EngOS", "https://api.opensubtitles.com/api/v1/download", "OpenSubtitles")
        val osFile = client.downloadOpenSubtitle(enOs, "movie777", cacheLangOverride = "ar")
        assertNotNull(osFile)
        assertTrue(osFile!!.name.contains("_en_"))
        assertFalse(osFile.name.contains("_ar_"))
    }

    @Test
    fun secondCandidateNeverReturnsFirstCachedFile() = runBlocking {
        val dir = folder.newFolder("no_alias")
        val client = newClient(dir) { req ->
            when {
                req.url.host == "dl.subdl.com" -> {
                    val tag = if (req.url.encodedPath.contains("first")) "subdl-FIRST" else "subdl-SECOND"
                    bytesResponse(req, zipOf("sub.srt", srtPayload(tag)), "application/zip")
                }
                req.url.encodedPath.endsWith("/download") -> {
                    val body = req.body!!.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }
                    val id = if (body.contains("1001")) "1001" else "1002"
                    jsonResponse(req, """{"link":"https://dl.os.test/$id.srt"}""")
                }
                req.url.host == "dl.os.test" -> {
                    val tag = if (req.url.encodedPath.contains("1001")) "os-FIRST" else "os-SECOND"
                    bytesResponse(req, srtPayload(tag).toByteArray(), "text/plain")
                }
                else -> error("unexpected ${req.url}")
            }
        }
        val s1 = client.downloadSubDlZipAndExtract(SubtitleCandidate("c1", "en", "R1", "https://dl.subdl.com/first.zip", "SubDL"), "samekey")
        val s2 = client.downloadSubDlZipAndExtract(SubtitleCandidate("c2", "en", "R2", "https://dl.subdl.com/second.zip", "SubDL"), "samekey")
        assertNotEquals(s1!!.canonicalPath, s2!!.canonicalPath)
        assertTrue(s1.readText().contains("subdl-FIRST"))
        assertTrue(s2.readText().contains("subdl-SECOND"))

        val o1 = client.downloadOpenSubtitle(SubtitleCandidate("1001", "en", "O1", "https://api.opensubtitles.com/api/v1/download", "OpenSubtitles"), "samekey")
        val o2 = client.downloadOpenSubtitle(SubtitleCandidate("1002", "en", "O2", "https://api.opensubtitles.com/api/v1/download", "OpenSubtitles"), "samekey")
        assertNotEquals(o1!!.canonicalPath, o2!!.canonicalPath)
        assertTrue(o1.readText().contains("os-FIRST"))
        assertTrue(o2.readText().contains("os-SECOND"))

        val d1 = client.downloadCandidate(OnlineSubtitleCandidate("x1", "R1", "en", "SubDL", "https://dl.subdl.com/first.zip"), "samekey")
        val d2 = client.downloadCandidate(OnlineSubtitleCandidate("x2", "R2", "en", "SubDL", "https://dl.subdl.com/second.zip"), "samekey")
        assertNotEquals(d1!!.canonicalPath, d2!!.canonicalPath)
    }

    @Test
    fun repeatLookupUsesZeroNetworkBytesAndPrunesLegacyAndTempFiles() = runBlocking {
        val dir = folder.newFolder("repeat_prune")
        val oldV2 = File(dir, "old_en_v2.srt").apply { writeText(srtPayload("old-v2")) }
        val unversioned = File(dir, "legacy.srt").apply { writeText(srtPayload("legacy")) }
        val crashTmp = File(dir, "srt-crash123.tmp").apply { writeText("partial crash bytes"); setLastModified(0L) }

        assertTrue(SubtitleDownloadClient.isVersionedCacheName("movie_v3.srt"))
        assertFalse(SubtitleDownloadClient.isVersionedCacheName("movie_v2.srt"))
        assertFalse(SubtitleDownloadClient.isVersionedCacheName("movie_v3.tmp"))

        val networkCalls = AtomicInteger(0)
        val client = newClient(dir) { req ->
            networkCalls.incrementAndGet()
            when {
                req.url.host == "api.subdl.com" -> jsonResponse(req, subdlSearchJson("55", "ar", "/sub/55.zip"))
                req.url.host == "dl.subdl.com" -> bytesResponse(req, zipOf("sub.srt", srtPayload("arabic-cached")), "application/zip")
                else -> error("unexpected ${req.url}")
            }
        }
        val first = client.searchAndDownloadBestSubtitle(imdbId = "tt9999", mediaType = "movie", language = "ar")
        assertNotNull(first)
        assertFalse("old _v2 cache must be pruned", oldV2.exists())
        assertFalse("unversioned cache must be pruned", unversioned.exists())
        assertFalse("leftover .tmp file must be pruned", crashTmp.exists())
        val callsAfterFirst = networkCalls.get()
        assertTrue(callsAfterFirst > 0)

        val second = client.searchAndDownloadBestSubtitle(imdbId = "tt9999", mediaType = "movie", language = "ar")
        assertEquals(first!!.canonicalPath, second!!.canonicalPath)
        assertEquals("repeat lookup must use 0 network requests/bytes", callsAfterFirst, networkCalls.get())
    }
}
