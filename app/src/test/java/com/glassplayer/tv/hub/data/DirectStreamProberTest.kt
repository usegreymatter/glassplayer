package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectStreamProberTest {

    @Test
    fun isLikelyDebridProxyUrl_identifiesProxiesAndSkipsDirectCdnAndLan() {
        assertTrue(DirectStreamProber.isLikelyDebridProxyUrl("https://comet.elfhosted.com/playback/abc123"))
        assertTrue(DirectStreamProber.isLikelyDebridProxyUrl("https://mediafusion.elfhosted.com/stream/xyz"))
        assertTrue(DirectStreamProber.isLikelyDebridProxyUrl("https://torrentio.strem.fun/resolve/realdebrid/abc"))
        assertTrue(DirectStreamProber.isLikelyDebridProxyUrl("https://stremthru.13377001.xyz/v0/store/playback/1"))

        assertFalse(DirectStreamProber.isLikelyDebridProxyUrl("https://sgp1.download.real-debrid.com/d/ABC/Burnt.2015.mkv"))
        assertFalse(DirectStreamProber.isLikelyDebridProxyUrl("http://192.168.4.50:8780/stream/123.mkv"))
        assertFalse(DirectStreamProber.isLikelyDebridProxyUrl("http://localhost:8080/movie.mp4"))
        assertFalse(DirectStreamProber.isLikelyDebridProxyUrl("file:///sdcard/movie.mkv"))
    }

    @Test
    fun isPlaceholderRedirectUrl_catchesUncachedErrorPaths() {
        assertTrue(DirectStreamProber.isPlaceholderRedirectUrl("https://comet.elfhosted.com/static/not_cached.mp4"))
        assertTrue(DirectStreamProber.isPlaceholderRedirectUrl("https://mediafusion.elfhosted.com/download_in_progress.mp4"))
        assertTrue(DirectStreamProber.isPlaceholderRedirectUrl("https://proxy.example.com/not-ready.mp4"))
        assertFalse(DirectStreamProber.isPlaceholderRedirectUrl("https://sgp1.download.real-debrid.com/d/XYZ/Burnt.2015.1080p.BluRay.mkv"))
    }

    @Test
    fun parseTotalLengthBytes_prefersContentRangeTotalOverSingleByteBody() {
        assertEquals(1_482_910L, DirectStreamProber.parseTotalLengthBytes("bytes 0-0/1482910", 1L))
        assertEquals(11_918_534_246L, DirectStreamProber.parseTotalLengthBytes("bytes 0-0/11918534246", 1L))
        assertEquals(5_000_000L, DirectStreamProber.parseTotalLengthBytes(null, 5_000_000L))
        assertNull(DirectStreamProber.parseTotalLengthBytes(null, -1L))
    }

    @Test
    fun isSuspectedPlaceholderResponse_flagsTinyProxyVideoButAllowsRealMoviesAndHls() {
        // ElfHosted 10s "Title isn't ready yet" MP4 (~1.4 MB) -> placeholder
        assertTrue(
            DirectStreamProber.isSuspectedPlaceholderResponse(
                finalUrl = "https://comet.elfhosted.com/playback/abc",
                httpCode = 206,
                contentType = "video/mp4",
                totalBytes = 1_482_910L
            )
        )
        // Real 11.1 GB movie -> ready
        assertFalse(
            DirectStreamProber.isSuspectedPlaceholderResponse(
                finalUrl = "https://sgp1.download.real-debrid.com/d/XYZ/Burnt.mkv",
                httpCode = 206,
                contentType = "video/x-matroska",
                totalBytes = 11_918_534_246L
            )
        )
        // Small HLS playlist -> NEVER falsely flagged
        assertFalse(
            DirectStreamProber.isSuspectedPlaceholderResponse(
                finalUrl = "https://proxy.example.com/stream/master.m3u8",
                httpCode = 200,
                contentType = "application/vnd.apple.mpegurl",
                totalBytes = 2_048L
            )
        )
        // HTTP 503 error -> skip
        assertTrue(
            DirectStreamProber.isSuspectedPlaceholderResponse(
                finalUrl = "https://comet.elfhosted.com/playback/abc",
                httpCode = 503,
                contentType = "text/plain",
                totalBytes = null
            )
        )
    }

    @Test
    fun selectBestCloudTmdbMatch_picksMatchingTypeAndYear() {
        val parsedMovie = parseReleaseFilename("Burnt.2015.1080p.BluRay.x264.mkv")
        val tvCandidate = MediaItemMeta(tmdbId = 1, mediaType = "tv", title = "Burnt", year = 2015)
        val wrongYearMovie = MediaItemMeta(tmdbId = 2, mediaType = "movie", title = "Burnt", year = 2001)
        val rightMovie = MediaItemMeta(tmdbId = 295964, mediaType = "movie", title = "Burnt", year = 2015)

        val pickedMovie = selectBestCloudTmdbMatch(parsedMovie, listOf(tvCandidate, wrongYearMovie, rightMovie))
        assertEquals(295964, pickedMovie?.tmdbId)

        val parsedTv = parseReleaseFilename("Severance.S02E05.2160p.WEB-DL.DDP5.1.Atmos.mkv")
        val movieCand = MediaItemMeta(tmdbId = 10, mediaType = "movie", title = "Severance", year = 2006)
        val tvCand = MediaItemMeta(tmdbId = 95396, mediaType = "tv", title = "Severance", year = 2022)

        val pickedTv = selectBestCloudTmdbMatch(parsedTv, listOf(movieCand, tvCand))
        assertEquals(95396, pickedTv?.tmdbId)
    }

    @Test
    fun uncachedProxyLabel_showsCachingInsteadOfInstant() {
        val uncachedStream = ScraperStream(
            infoHash = "",
            title = "⏳ Burnt.2015.1080p.BluRay.mkv",
            resolution = "1080p",
            source = "Comet",
            directUrl = "https://comet.elfhosted.com/playback/123"
        )
        assertTrue(StreamRanker.isExplicitlyUncachedProxy(uncachedStream))
        val ranked = StreamRanker.scoreStream(uncachedStream)
        val (primary, _) = formatStreamHeadline(ranked, tvSupportsDv = false)
        assertTrue("Expected 'Caching' label, got: $primary", primary.contains("Caching"))
        assertFalse("Should not show 'Instant' for uncached proxy: $primary", primary.contains("Instant"))
    }

    @Test
    fun elfHostedTwoMinuteSlate_isDetectedAsPlaceholder() {
        assertTrue(
            com.glassplayer.tv.isSuspectedDebridPlaceholderClip(
                isMovie = true,
                expectedRuntimeMin = 100,
                loadedDurationSec = 120.0,
                videoWidth = 1280
            )
        )
        assertFalse(
            com.glassplayer.tv.isSuspectedDebridPlaceholderClip(
                isMovie = true,
                expectedRuntimeMin = 100,
                loadedDurationSec = 6000.0,
                videoWidth = 1920
            )
        )
    }

    @Test
    fun formatStreamHeadline_replacesAudioJargonWithPlainEnglish() {
        val stream = ScraperStream(
            infoHash = "abc123",
            title = "Burnt.2015.1080p.BluRay.DTS-HD.MA.mkv",
            resolution = "1080p",
            audioTag = "DTS-HD MA",
            sizeBytes = 22_900_000_000L,
            source = "Comet"
        )
        val ranked = StreamRanker.scoreStream(stream)
        val (_, secondary) = formatStreamHeadline(ranked, tvSupportsDv = false)
        assertTrue("Expected plain-English audio label, got: $secondary", secondary.contains("Lossless Surround"))
        assertFalse("Should not leak raw DTS-HD MA jargon: $secondary", secondary.contains("DTS-HD"))
    }

    @Test
    fun findReadyCloudTorrentForMedia_picksLargestReadyMatchAndIgnoresErrors() {
        val meta = MediaItemMeta(tmdbId = 295964, mediaType = "movie", title = "Burnt", year = 2015)
        val torrents = listOf(
            RdTorrent(
                id = "err1",
                filename = "Burnt.2015.2160p.REMUX.mkv",
                hash = "aaa",
                bytes = 50_000_000_000L,
                status = "error",
                progress = 0.0,
                links = listOf("https://real-debrid.com/d/err")
            ),
            RdTorrent(
                id = "dl1",
                filename = "Burnt.2015.1080p.REMUX.mkv",
                hash = "bbb",
                bytes = 22_000_000_000L,
                status = "downloading",
                progress = 15.0,
                links = emptyList()
            ),
            RdTorrent(
                id = "ok1",
                filename = "Burnt.2015.1080p.BluRay.x264.mkv",
                hash = "ccc",
                bytes = 11_000_000_000L,
                status = "downloaded",
                progress = 100.0,
                links = listOf("https://real-debrid.com/d/ok1")
            )
        )
        val match = findReadyCloudTorrentForMedia(meta, torrents)
        assertEquals("ok1", match?.id)
    }

    @Test
    fun serviceHealthChecker_normalizesManifestUrl() {
        assertEquals(
            "https://addon.example.com/manifest.json",
            ServiceHealthChecker.normalizeManifestUrl("https://addon.example.com/")
        )
        assertEquals(
            "https://addon.example.com/manifest.json",
            ServiceHealthChecker.normalizeManifestUrl("https://addon.example.com/manifest.json")
        )
    }

    @Test
    fun openSubtitlesMovieHasher_computesDeterministic16CharHexAndRejectsTinyFiles() {
        val zeros = ByteArray(OpenSubtitlesMovieHasher.HASH_CHUNK_BYTES)
        assertEquals(
            "0000000000010000",
            OpenSubtitlesMovieHasher.computeFromChunks(65_536L, zeros, zeros)
        )
        assertNull(OpenSubtitlesMovieHasher.computeFromChunks(1024L, zeros, zeros))

        val head = ByteArray(OpenSubtitlesMovieHasher.HASH_CHUNK_BYTES) { 1 }
        val tail = ByteArray(OpenSubtitlesMovieHasher.HASH_CHUNK_BYTES) { 2 }
        val hash = OpenSubtitlesMovieHasher.computeFromChunks(10_000_000_000L, head, tail)
        assertEquals(16, hash?.length)
    }
}
