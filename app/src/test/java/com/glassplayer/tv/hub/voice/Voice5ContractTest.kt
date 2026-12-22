package com.glassplayer.tv.hub.voice

import android.media.AudioDeviceInfo
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.ui.CatalogSearchPlan
import com.glassplayer.tv.hub.ui.TranscriptRoute
import com.glassplayer.tv.hub.ui.curatedTitles
import com.glassplayer.tv.hub.ui.planCatalogSearch
import com.glassplayer.tv.hub.ui.planTranscriptRoute
import com.glassplayer.tv.hub.ui.simpleTitleQuery
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The new functions and wiring of the 5-point voice fix. */
class Voice5ContractTest {

    private fun source(rel: String) =
        listOf(File("src/main/java/com/glassplayer/tv/hub/$rel"), File("app/src/main/java/com/glassplayer/tv/hub/$rel"))
            .first { it.isFile }.readText()

    @Test fun p3_simpleTitleQueryTable() {
        mapOf(
            "Show me the Pirates of the Caribbean movies." to "Pirates of the Caribbean",
            "show me The Bear" to "The Bear",
            "look up Dune Part Two" to "Dune Part Two",
            "Interstellar" to "Interstellar"
        ).forEach { (said, title) ->
            assertEquals(said, title, simpleTitleQuery(said))
            assertEquals("again: $title", title, simpleTitleQuery(title))
        }
        listOf(
            "", "  ", "play Dune", "movies like Dune", "something funny", "show me korean movies", "show me horror shows",
            "movies with Cillian Murphy", "the second one", "what should I watch tonight", "volume up", "شغل فيلم",
            "a heist film set in Rome", "best sci-fi movies", "one two three four five six seven eight nine"
        ).forEach { assertNull(it, simpleTitleQuery(it)) }
    }

    @Test fun p3_typedLeadInsSearchTheTitleOnly() {
        assertEquals(CatalogSearchPlan.Titles("The Bear"), planCatalogSearch("show me The Bear", hasTmdbKey = true))
        assertEquals(CatalogSearchPlan.Titles("Batman"), planCatalogSearch("Batman movies", hasTmdbKey = true))
    }

    @Test fun p3_aFollowUpIsNeverReadAsATitle() {
        fun route(followUp: Boolean) = planTranscriptRoute(
            "Moana", false, false, false, openAiUsable = true, hasTmdbKey = true, followUp = followUp
        )
        assertEquals(TranscriptRoute.Search("Moana", "Moana"), route(false))
        assertEquals(TranscriptRoute.SmartBrain, route(true))
        assertTrue(source("ui/HubViewModelVoiceAndAi.kt").contains("followUp = voiceController.awaitingFollowUp"))
    }

    private fun candidate(title: String) =
        VoiceMediaCandidate(tmdbId = 1, title = title, year = 2016, mediaType = MediaKind.MOVIE, popularity = 90.0, voteCount = 9_000)

    private fun controller(clock: () -> Long) = VoiceSessionController(
        intentClient = object : VoiceIntentClient {
            override suspend fun parseIntent(
                transcript: String,
                conversationHistory: List<ConversationTurn>,
                activeMovieContext: ActiveMovieContext?,
                candidates: List<VoiceMediaCandidate>
            ): VoiceIntent = VoiceIntent.PlayTitle(query = "Arrival")
        },
        delegate = object : VoiceHubDelegate {
            override suspend fun searchTitles(query: String, mediaType: MediaKind, yearHint: Int?, animatedHint: Boolean?) =
                listOf(candidate("Arrival"))
            override suspend fun findSimilar(referenceTitle: String, filters: RecommendationFilters, curatedTitles: List<String>) =
                emptyList<VoiceMediaCandidate>()
            override suspend fun discoverByProvider(providerName: String, genre: String?, maxRuntimeMin: Int?, minYear: Int?, mediaType: MediaKind) =
                emptyList<VoiceMediaCandidate>()
        },
        clockMs = clock
    )

    @Test fun p3_awaitingFollowUpEndsWithTheSession() = runBlocking {
        var now = 1_000L
        val controller = controller { now }
        assertFalse(controller.awaitingFollowUp)
        controller.handleTranscript("Arrival")
        controller.startListening()
        assertTrue(controller.awaitingFollowUp)
        now += 60_000L
        assertFalse(controller.awaitingFollowUp)
        now = 200_000L
        controller.handleTranscript("Arrival")
        controller.reset()
        assertFalse(controller.awaitingFollowUp)
    }

    private val films = listOf(
        MediaItemMeta(tmdbId = 1, mediaType = "movie", title = "A"),
        MediaItemMeta(tmdbId = 2, mediaType = "movie", title = "B")
    )

    @Test fun p3_titlesDoNotWaitForTheLibrary() = runBlocking {
        val library = CompletableDeferred<Set<String>>()
        val marked = CompletableDeferred<Pair<List<MediaItemMeta>, Set<String>>>()
        val shown = withTimeout(2_000) {
            curatedTitles(this@runBlocking, false, { films }, { library.await() }, { items, keys -> marked.complete(items to keys) })
        }
        assertEquals(films, shown)
        assertFalse(marked.isCompleted)
        library.complete(setOf("movie:2"))
        assertEquals(films to setOf("movie:2"), withTimeout(2_000) { marked.await() })
    }

    @Test fun p3_onlyInCloudStillWaitsAndFilters() = runBlocking {
        var keys: Set<String>? = null
        assertEquals(listOf(films[1]), curatedTitles(this, true, { films }, { setOf("movie:2") }, { _, k -> keys = k }))
        assertEquals(setOf("movie:2"), keys)
        assertEquals(emptyList<MediaItemMeta>(), curatedTitles(this, true, { films }, { emptySet() }, { _, _ -> }))
    }

    @Test fun p3_aFailedLibraryCheckKeepsTheTitles() = runBlocking {
        for (only in listOf(true, false)) {
            val expected = if (only) emptyList<MediaItemMeta>() else films
            assertEquals(expected, curatedTitles(this, only, { films }, { throw IOException("offline") }, { _, _ -> }))
        }
        assertTrue(source("ui/HubViewModelVoiceAndAi.kt").contains("curatedTitles("))
    }

    @Test fun p4_asksToPlayTable() {
        listOf("play Dune", "Please play Dune", "can you play Dune", "watch Dune", "put on Dune", "I want to watch Dune", "شغل ديون", "ابي شغل ديون")
            .forEach { assertTrue(it, asksToPlay(it)) }
        listOf("Dune", "", "The Play That Goes Wrong", "what should I watch", "show me Dune", "playful dogs", "don't play Dune")
            .forEach { assertFalse(it, asksToPlay(it)) }
    }

    @Test fun p4_aSingleChoiceHasItsOwnPrompt() = runBlocking {
        val state = controller { 1_000L }.handleTranscript("Arrival") as VoiceSessionState.Disambiguating
        assertEquals("Play \"Arrival\"?", state.prompt)
    }

    @Test fun p5_theAttemptLineCarriesEveryStep() {
        val base = "path=openai_capture micOpenMs=1 speech=y err=none route=7 connectMs=20 peakRms=900"
        assertEquals(base, voiceAttemptLine(VoicePath.OPENAI_CAPTURE, 1L, true, null, CaptureStats(7, 20L, 900.4)))
        assertEquals(
            "$base firstAudioMs=2150 firstSpeechMs=2600 cueMs=2160 sttMs=1800",
            voiceAttemptLine(
                VoicePath.OPENAI_CAPTURE, 1L, true, null,
                CaptureStats(7, 20L, 900.4, firstAudioMs = 2_150L, firstSpeechMs = 2_600L), cueMs = 2_160L, sttMs = 1_800L
            )
        )
    }

    @Test fun p5_captureMeasuresFirstSoundAndFirstSpeech() {
        var now = 0L
        var readUpTo = 0L
        val clock = object : CaptureClock {
            override fun nowMs() = now
            override fun sleep(ms: Long) { now += ms }
        }
        val mic = object : MicSource {
            override fun routedDeviceType() =
                if (now >= 2_200) AudioDeviceInfo.TYPE_BLUETOOTH_SCO else AudioDeviceInfo.TYPE_BUILTIN_MIC
            override fun read(buf: ShortArray): Int {
                val n = minOf((now - readUpTo) * 16, buf.size.toLong()).toInt()
                for (i in 0 until n) {
                    val t = readUpTo + i / 16
                    buf[i] = (if (t in 2_200L until 3_000L) 0 else if (t in 4_000L until 5_000L) 3000 else 20).toShort()
                }
                readUpTo += n / 16
                return n
            }
            override fun release() = Unit
            override fun recreate() = true
        }
        val loop = MicCaptureLoop(mic, clock, true, 450.0, 2_000L, 14_000L, 1_800L)
        loop.run({ true }, { false }, null, null)
        assertTrue("first sound ${loop.stats.firstAudioMs}", loop.stats.firstAudioMs!! in 3_000L..3_200L)
        assertTrue("first speech ${loop.stats.firstSpeechMs}", loop.stats.firstSpeechMs!! in 4_000L..4_200L)
    }

    @Test fun p5_theViewModelRecordsCueAndTranscriptionTime() {
        val vm = source("ui/HubViewModelVoiceAndAi.kt")
        assertTrue(vm.contains("attempt.cueMs = "))
        assertTrue(vm.contains("attempt.sttMs = "))
        val report = source("ui/HubViewModelVoiceListen.kt")
        assertTrue(report.contains("attempt.cueMs") && report.contains("attempt.sttMs"))
    }
}
