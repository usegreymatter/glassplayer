package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.voice.LocalVoiceCommand
import com.glassplayer.tv.hub.voice.LocalVoiceCommandParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V78VoiceSimilarSearchTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/$relativePath"),
            File("app/src/main/$relativePath")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    private fun movie(
        id: Int,
        title: String,
        genres: List<String> = listOf("Sci-Fi", "Drama"),
        year: Int? = 2014,
        rating: Double = 8.0,
        mediaType: String = "movie"
    ): MediaItemMeta = MediaItemMeta(
        tmdbId = id,
        mediaType = mediaType,
        title = title,
        year = year,
        rating = rating,
        genres = genres
    )

    @Test
    fun rankSimilarTitles_excludesSelfWrongMediaTypeAndLowRatedNoise() {
        val source = movie(
            id = 157336,
            title = "Interstellar",
            genres = listOf("Science Fiction", "Adventure", "Drama"),
            year = 2014,
            rating = 8.4
        )
        val selfDuplicate = source.copy()
        val wrongMediaType = movie(
            id = 66732,
            title = "Stranger Things",
            genres = listOf("Sci-Fi", "Drama"),
            year = 2016,
            rating = 8.6,
            mediaType = "tv"
        )
        val lowRatedNoise = movie(
            id = 999001,
            title = "Low Budget Space Filler",
            genres = listOf("Sci-Fi", "Adventure"),
            year = 2015,
            rating = 4.9
        )
        val validMatch = movie(
            id = 329865,
            title = "Arrival",
            genres = listOf("Sci-Fi", "Drama"),
            year = 2016,
            rating = 7.9
        )

        val ranked = TmdbClient.rankSimilarTitles(
            source = source,
            recommendations = listOf(selfDuplicate, wrongMediaType, lowRatedNoise, validMatch)
        )

        assertEquals(listOf(validMatch.tmdbId), ranked.map { it.tmdbId })
    }

    @Test
    fun rankSimilarTitles_penalizesZeroGenreOverlapAndBoostsSharedGenresDirectorAndRecs() {
        val source = movie(
            id = 157336,
            title = "Interstellar",
            genres = listOf("Science Fiction", "Adventure", "Drama"),
            year = 2014,
            rating = 8.4
        )

        val nolanTopRec = movie(
            id = 27205,
            title = "Inception",
            genres = listOf("Sci-Fi", "Adventure", "Action"),
            year = 2010,
            rating = 8.4
        )
        val strongGenreRec = movie(
            id = 286217,
            title = "The Martian",
            genres = listOf("Sci-Fi", "Adventure", "Drama"),
            year = 2015,
            rating = 7.7
        )
        val zeroGenreMismatchRec = movie(
            id = 888111,
            title = "Random RomCom",
            genres = listOf("Comedy", "Romance"),
            year = 2016,
            rating = 7.4
        )
        val directorFallback = movie(
            id = 1124,
            title = "The Prestige",
            genres = listOf("Drama", "Mystery", "Sci-Fi"),
            year = 2006,
            rating = 8.2
        )
        val weakFallback = movie(
            id = 777222,
            title = "Distant Action Fallback",
            genres = listOf("Action"),
            year = 1985,
            rating = 6.2
        )

        val ranked = TmdbClient.rankSimilarTitles(
            source = source,
            recommendations = listOf(zeroGenreMismatchRec, strongGenreRec, nolanTopRec),
            fallbackPool = listOf(weakFallback, directorFallback, nolanTopRec), // duplicate nolanTopRec must dedup
            directorMatches = listOf(nolanTopRec, directorFallback),
            limit = 10
        )

        val ids = ranked.map { it.tmdbId }
        assertEquals("Duplicate tmdbIds must be deduplicated", ids.distinct().size, ids.size)
        assertEquals("Collaborative rec + shared genres + director match must rank #1", nolanTopRec.tmdbId, ids[0])
        assertEquals("Collaborative rec with 3 shared genres must rank #2", strongGenreRec.tmdbId, ids[1])
        assertTrue(
            "Director match with shared genres must outrank zero-genre-overlap mismatch",
            ids.indexOf(directorFallback.tmdbId) < ids.indexOf(zeroGenreMismatchRec.tmdbId)
        )
        assertTrue(
            "Strong genre rec must outrank weak fallback item",
            ids.indexOf(strongGenreRec.tmdbId) < ids.indexOf(weakFallback.tmdbId)
        )
    }

    @Test
    fun localVoiceCommandParser_resolvesPlainTitlesAndPrefixesCleanly() {
        assertEquals(
            LocalVoiceCommand.SearchQuery("Interstellar"),
            LocalVoiceCommandParser.parse("Interstellar", isInPlayer = false, hasOpenAiKey = false)
        )
        assertEquals(
            LocalVoiceCommand.SearchQuery("Dune"),
            LocalVoiceCommandParser.parse("Dune.", isInPlayer = false, hasOpenAiKey = false)
        )
        assertEquals(
            LocalVoiceCommand.SearchQuery("Severance"),
            LocalVoiceCommandParser.parse("show me Severance", isInPlayer = false, hasOpenAiKey = false)
        )
        assertEquals(
            LocalVoiceCommand.SearchQuery("The Bear"),
            LocalVoiceCommandParser.parse("find me The Bear", isInPlayer = false, hasOpenAiKey = false)
        )
        assertEquals(
            LocalVoiceCommand.PlayTitle("Interstellar"),
            LocalVoiceCommandParser.parse("play Interstellar", isInPlayer = false, hasOpenAiKey = false)
        )
        assertEquals(
            LocalVoiceCommand.PlayTitle("Dune"),
            LocalVoiceCommandParser.parse("watch Dune", isInPlayer = false, hasOpenAiKey = false)
        )
    }

    @Test
    fun sourceInvariants_voiceRemoteKeysAndLuxurySearchBackdropPresent() {
        // The key tables live in VoiceShortcutKeys.kt; the NavHost must still call the guard.
        val navHostSource = readAppSource("java/com/glassplayer/tv/hub/ui/GlassHubNavHost.kt") + "\n" +
            readAppSource("java/com/glassplayer/tv/hub/ui/VoiceShortcutKeys.kt")
        assertTrue(
            "GlassHubNavHost.kt must handle KEYCODE_STAR for voice launch",
            navHostSource.contains("KEYCODE_STAR")
        )
        assertTrue(
            "GlassHubNavHost.kt must handle KEYCODE_VOICE_ASSIST for voice launch",
            navHostSource.contains("KEYCODE_VOICE_ASSIST")
        )
        assertTrue(
            "GlassHubNavHost.kt must guard shortcut keys when text input is active",
            navHostSource.contains("shouldHandleVoiceShortcutKey")
        )

        val searchSource = readAppSource("java/com/glassplayer/tv/hub/ui/HubSearchScreen.kt")
        assertTrue(
            "HubSearchScreen.kt must render movie-matched ambient glow via resolveMovieAmbientGlow",
            searchSource.contains("resolveMovieAmbientGlow")
        )
        assertTrue(
            "HubSearchScreen.kt must render a living w1280 backdrop",
            searchSource.contains(""""w1280"""")
        )
        val nonCommentSearchSource = searchSource
            .lineSequence()
            .filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }
            .joinToString("\n")
        assertFalse(
            "HubSearchScreen.kt must not use expensive Modifier.blur() on Android TV",
            nonCommentSearchSource.contains("Modifier.blur(")
        )
    }
}
