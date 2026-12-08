package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.TmdbClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stress and edge-case tests for TMDB transparent PNG logo selection ([TmdbClient.selectBestLogoPath])
 * and [MediaItemMeta.logoUrl].
 */
class CinematicLogoStressTest {

    private fun logoJson(
        filePath: String?,
        lang: Any? = "en",
        aspectRatio: Double? = 2.5,
        voteAverage: Double = 5.0,
        voteCount: Int = 10,
        width: Int? = null,
        height: Int? = null
    ): JSONObject = JSONObject().apply {
        if (filePath != null) put("file_path", filePath) else put("file_path", JSONObject.NULL)
        if (lang != null) put("iso_639_1", lang) else put("iso_639_1", JSONObject.NULL)
        if (aspectRatio != null) put("aspect_ratio", aspectRatio)
        put("vote_average", voteAverage)
        put("vote_count", voteCount)
        if (width != null) put("width", width)
        if (height != null) put("height", height)
    }

    @Test
    fun selectBestLogoPath_skipsSvgAndSelectsEnglishPng() {
        val logos = JSONArray().apply {
            put(logoJson("/best_vector.svg", lang = "en", aspectRatio = 3.0, voteAverage = 9.9, voteCount = 500))
            put(logoJson("/uppercase_vector.SVG", lang = "en", aspectRatio = 3.2, voteAverage = 10.0, voteCount = 999))
            put(logoJson("/english_png.png", lang = "en", aspectRatio = 2.4, voteAverage = 5.5, voteCount = 12))
        }

        assertEquals("/english_png.png", TmdbClient.selectBestLogoPath(logos))

        val onlySvgs = JSONArray().apply {
            put(logoJson("/only_one.svg", lang = "en", aspectRatio = 2.5, voteAverage = 8.0, voteCount = 40))
            put(logoJson("/only_two.SVG", lang = null, aspectRatio = 2.8, voteAverage = 9.0, voteCount = 80))
        }
        assertNull(TmdbClient.selectBestLogoPath(onlySvgs))
    }

    @Test
    fun selectBestLogoPath_prefersEnglishOverNullOverForeign() {
        val withEnglish = JSONArray().apply {
            put(logoJson("/french.png", lang = "fr", aspectRatio = 2.8, voteAverage = 9.8, voteCount = 200))
            put(logoJson("/neutral.png", lang = null, aspectRatio = 2.6, voteAverage = 8.5, voteCount = 150))
            put(logoJson("/english.png", lang = "en", aspectRatio = 2.0, voteAverage = 4.2, voteCount = 5))
        }
        assertEquals("/english.png", TmdbClient.selectBestLogoPath(withEnglish))

        val withoutEnglish = JSONArray().apply {
            put(logoJson("/french.png", lang = "fr", aspectRatio = 2.8, voteAverage = 9.8, voteCount = 200))
            put(logoJson("/blank_lang.png", lang = "", aspectRatio = 2.4, voteAverage = 6.0, voteCount = 15))
            put(logoJson("/null_lang.png", lang = null, aspectRatio = 2.4, voteAverage = 7.5, voteCount = 20))
        }
        assertEquals("/null_lang.png", TmdbClient.selectBestLogoPath(withoutEnglish))

        val foreignOnly = JSONArray().apply {
            put(logoJson("/jp.png", lang = "ja", aspectRatio = 2.2, voteAverage = 6.5, voteCount = 30))
            put(logoJson("/fr.png", lang = "fr", aspectRatio = 2.5, voteAverage = 8.1, voteCount = 25))
        }
        assertEquals("/fr.png", TmdbClient.selectBestLogoPath(foreignOnly))
    }

    @Test
    fun selectBestLogoPath_prefersWideHorizontalOverNarrowSquare() {
        val logos = JSONArray().apply {
            put(logoJson("/square_high_vote.png", lang = "en", aspectRatio = 1.0, voteAverage = 9.5, voteCount = 300))
            put(logoJson("/vertical_logo.png", lang = "en", aspectRatio = 0.75, voteAverage = 9.9, voteCount = 400))
            put(logoJson("/wide_cinematic.png", lang = "en", aspectRatio = 2.6, voteAverage = 5.2, voteCount = 8))
        }
        assertEquals("/wide_cinematic.png", TmdbClient.selectBestLogoPath(logos))

        val computedFromDimensions = JSONArray().apply {
            put(logoJson("/square_dim.png", lang = "en", aspectRatio = null, voteAverage = 9.0, voteCount = 100, width = 500, height = 500))
            put(logoJson("/wide_dim.png", lang = "en", aspectRatio = null, voteAverage = 5.0, voteCount = 10, width = 800, height = 250))
        }
        assertEquals("/wide_dim.png", TmdbClient.selectBestLogoPath(computedFromDimensions))
    }

    @Test
    fun selectBestLogoPath_ranksByVoteAverageThenVoteCount() {
        val logos = JSONArray().apply {
            put(logoJson("/avg_7_low_count.png", lang = "en", aspectRatio = 2.2, voteAverage = 7.5, voteCount = 10))
            put(logoJson("/avg_7_high_count.png", lang = "en", aspectRatio = 2.2, voteAverage = 7.5, voteCount = 85))
            put(logoJson("/avg_6_huge_count.png", lang = "en", aspectRatio = 2.8, voteAverage = 6.2, voteCount = 500))
        }
        assertEquals("/avg_7_high_count.png", TmdbClient.selectBestLogoPath(logos))
    }

    @Test
    fun selectBestLogoPath_handlesNullEmptyAndMalformedEntries() {
        assertNull(TmdbClient.selectBestLogoPath(null))
        assertNull(TmdbClient.selectBestLogoPath(JSONArray()))

        val malformed = JSONArray().apply {
            put("not-an-object")
            put(12345)
            put(JSONObject.NULL)
            put(JSONObject())
            put(logoJson(null, lang = "en"))
            put(logoJson("   ", lang = "en"))
            put(logoJson("null", lang = "en"))
            put(JSONObject().apply {
                put("file_path", "/valid_survivor.png")
                put("iso_639_1", "en")
                put("aspect_ratio", "not_a_number")
                put("vote_average", "bad_float")
            })
        }
        assertEquals("/valid_survivor.png", TmdbClient.selectBestLogoPath(malformed))
    }

    @Test
    fun selectBestLogoPath_hundredLogoBatchIsDeterministicAndFast() {
        val entries = buildList(100) {
            for (i in 0 until 100) {
                val isSvg = i % 7 == 0
                val lang: Any? = when (i % 5) {
                    0 -> "en"
                    1 -> null
                    2 -> ""
                    3 -> "fr"
                    else -> "es"
                }
                val aspect = if (i % 3 == 0) 0.95 else 1.5 + (i % 10) * 0.25
                val voteAvg = (i % 9) + 0.5
                val voteCount = (i * 7) % 120
                val ext = if (isSvg) ".svg" else ".png"
                add(
                    logoJson(
                        filePath = "/batch_logo_${i.toString().padStart(3, '0')}$ext",
                        lang = lang,
                        aspectRatio = aspect,
                        voteAverage = voteAvg,
                        voteCount = voteCount
                    )
                )
            }
        }

        val forward = JSONArray().apply { entries.forEach { put(it) } }
        val reversed = JSONArray().apply { entries.asReversed().forEach { put(it) } }
        val interleaved = JSONArray().apply {
            entries.indices.filter { it % 2 == 0 }.forEach { put(entries[it]) }
            entries.indices.filter { it % 2 == 1 }.forEach { put(entries[it]) }
        }

        val winnerForward = TmdbClient.selectBestLogoPath(forward)
        val winnerReversed = TmdbClient.selectBestLogoPath(reversed)
        val winnerInterleaved = TmdbClient.selectBestLogoPath(interleaved)

        assertTrue("Winner must be a PNG path", winnerForward != null && winnerForward.endsWith(".png"))
        assertEquals(winnerForward, winnerReversed)
        assertEquals(winnerForward, winnerInterleaved)

        val startNs = System.nanoTime()
        repeat(100) {
            assertEquals(winnerForward, TmdbClient.selectBestLogoPath(forward))
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("100x100 logo batch took too long: ${elapsedMs}ms", elapsedMs < 500L)
    }

    @Test
    fun mediaItemMeta_logoUrlDefaultAndCustomSize() {
        val withoutLogo = MediaItemMeta(tmdbId = 1, mediaType = "movie", title = "Dune")
        assertNull(withoutLogo.logoPath)
        assertNull(withoutLogo.logoUrl())

        val blankLogo = withoutLogo.copy(logoPath = "   ")
        assertNull(blankLogo.logoUrl())

        val withLogo = withoutLogo.copy(logoPath = "/dune_title.png")
        assertEquals("https://image.tmdb.org/t/p/w500/dune_title.png", withLogo.logoUrl())
        assertEquals("https://image.tmdb.org/t/p/original/dune_title.png", withLogo.logoUrl("original"))
    }
}
