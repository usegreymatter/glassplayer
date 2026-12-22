package com.glassplayer.tv.hub.voice

import android.media.AudioDeviceInfo
import com.glassplayer.tv.hub.ui.TranscriptRoute
import com.glassplayer.tv.hub.ui.planTranscriptRoute
import com.glassplayer.tv.hub.ui.usesSmartBrainFirst
import com.glassplayer.tv.hub.voice.VoiceAudioCapture.CaptureResult
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The 5-point voice fix, using only code that existed before it: each p1-p4 fix test fails on the old build. */
class Voice5BehaviourTest {

    /** 16 samples per fake millisecond; the remote is routed from [switchAtMs]. */
    private class Mic(val switchAtMs: Long, val level: (Long) -> Int) : MicSource, CaptureClock {
        var now = 0L
        private var readUpTo = 0L
        override fun nowMs() = now
        override fun sleep(ms: Long) { now += ms }
        override fun routedDeviceType() =
            if (now >= switchAtMs) AudioDeviceInfo.TYPE_BLUETOOTH_SCO else AudioDeviceInfo.TYPE_BUILTIN_MIC
        override fun read(buf: ShortArray): Int {
            val n = minOf((now - readUpTo) * 16, buf.size.toLong()).toInt()
            for (i in 0 until n) buf[i] = level(readUpTo + i / 16).toShort()
            readUpTo += n / 16
            return n
        }
        override fun release() = Unit
        override fun recreate() = true
    }

    private var cues = 0
    private var cueAtMs = -1L

    private fun record(mic: Mic): CaptureResult =
        MicCaptureLoop(mic, mic, true, 450.0, VoiceAudioCapture.SILENCE_VAD_MS, 14_000L, 1_800L)
            .run({ true }, { false }, null, { cues++; cueAtMs = mic.now })

    private fun samples(r: CaptureResult): List<Int> {
        val wav = (r as CaptureResult.AudioWav).wavBytes
        return (44 until wav.size step 2).map { (wav[it].toInt() and 0xFF) or (wav[it + 1].toInt() shl 8) }
    }

    private fun source(rel: String) =
        listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.isFile }.readText()

    @Test fun p1_cueWaitsForRealSoundFromTheRemote() {
        val result = record(Mic(2_200) { t ->
            when {
                t < 2_200 -> 1028
                t < 3_000 -> 0
                t in 4_000L until 5_000L -> 3000
                else -> 20
            }
        })
        assertEquals(1, cues)
        assertTrue("cue at $cueAtMs ms, first real sound at 3000 ms", cueAtMs in 3_000L..3_200L)
        assertTrue(samples(result).count { it == 3000 } >= 16 * 950)
    }

    @Test fun p1_noCueWhenTheRemoteStaysSilent() {
        assertTrue(record(Mic(0) { 0 }) is CaptureResult.FallbackToSpeechRecognizer)
        assertEquals(0, cues)
    }

    @Test fun p1_theWaitingBarDoesNotInviteSpeech() {
        assertTrue(source("res/values/strings_d6_home.xml").contains("<string name=\"home_voice_connecting\">Wait…</string>"))
        assertTrue(source("res/values-ar/strings_d6_home.xml").contains("<string name=\"home_voice_connecting\">انتظر…</string>"))
        val bar = source("java/com/glassplayer/tv/hub/ui/VoiceOverlay.kt")
            .substringAfter("fun ListeningBar(").substringBefore("fun ProcessingBar(")
        assertTrue(Regex("""if \(micLive\)\s*\{\s*Text\([^{}]*home_voice_listening_hint""").containsMatchIn(bar))
        assertEquals(1, Regex("home_voice_listening_hint").findAll(bar).count())
    }

    @Test fun p2_aQuietStartIsKept() {
        val heard = samples(record(Mic(0) { t ->
            if (t in 1_000L until 1_800L) 200 else if (t in 1_800L until 2_800L) 3000 else 20
        }))
        assertTrue("kept ${heard.count { it == 200 } / 16} of 800 ms", heard.count { it == 200 } >= 16 * 780)
    }

    @Test fun p2_aQuietEndIsKept() {
        val heard = samples(record(Mic(0) { t ->
            if (t in 1_000L until 2_000L) 3000 else if (t in 2_000L until 2_300L) 200 else 20
        }))
        assertTrue("kept ${heard.count { it == 200 } / 16} of 300 ms", heard.count { it == 200 } >= 16 * 280)
    }

    @Test fun p2_aPauseUnderTwoSecondsDoesNotEndTheRecording() {
        assertEquals(2_000L, VoiceAudioCapture.SILENCE_VAD_MS)
        val heard = samples(record(Mic(0) { t ->
            if (t in 500L until 1_000L) 3000 else if (t in 2_800L until 3_500L) 4000 else 20
        }))
        assertTrue(heard.count { it == 4000 } >= 16 * 650)
    }

    private fun route(text: String, onSearch: Boolean = false, live: Boolean = false) =
        planTranscriptRoute(text, live, false, onSearch, openAiUsable = true, hasTmdbKey = true)

    @Test fun p3_simpleTitlesGoStraightToSearch() {
        for (onSearch in listOf(false, true)) {
            listOf(
                "Show me the Pirates of the Caribbean movies." to "pirates of the caribbean",
                "find Ratatouille" to "ratatouille",
                "search for The Bear" to "the bear",
                "Interstellar" to "interstellar",
                "Everything Everywhere All at Once" to "everything everywhere all at once"
            ).forEach { (spoken, title) ->
                val route = route(spoken, onSearch)
                assertTrue("$spoken -> $route", route is TranscriptRoute.Search)
                assertEquals(title, (route as TranscriptRoute.Search).query.lowercase())
            }
        }
        assertFalse(usesSmartBrainFirst("Everything Everywhere All at Once", smartBrain = true, hasTmdbKey = true))
        assertFalse(usesSmartBrainFirst("show me The Bear", smartBrain = true, hasTmdbKey = true))
    }

    @Test fun p3_complexRequestsStillGoToTheAi() {
        listOf(
            "movies like Interstellar", "show me the hobbit movies along with lord of the rings",
            "find me a good thriller", "play Oppenheimer", "شغل فيلم إنترستيلر"
        ).forEach { assertEquals(it, TranscriptRoute.SmartBrain, route(it)) }
        assertEquals(TranscriptRoute.SmartBrain, route("Interstellar", live = true))
    }

    private fun candidate(title: String, id: Int = 1) =
        VoiceMediaCandidate(tmdbId = id, title = title, year = 2016, mediaType = MediaKind.MOVIE, popularity = 90.0, voteCount = 9_000)

    private fun controller(heardAs: String, found: List<VoiceMediaCandidate>) = VoiceSessionController(
        intentClient = object : VoiceIntentClient {
            override suspend fun parseIntent(
                transcript: String,
                conversationHistory: List<ConversationTurn>,
                activeMovieContext: ActiveMovieContext?,
                candidates: List<VoiceMediaCandidate>
            ): VoiceIntent = VoiceIntent.PlayTitle(query = heardAs)
        },
        delegate = object : VoiceHubDelegate {
            override suspend fun searchTitles(query: String, mediaType: MediaKind, yearHint: Int?, animatedHint: Boolean?) = found
            override suspend fun findSimilar(referenceTitle: String, filters: RecommendationFilters, curatedTitles: List<String>) =
                emptyList<VoiceMediaCandidate>()
            override suspend fun discoverByProvider(providerName: String, genre: String?, maxRuntimeMin: Int?, minYear: Int?, mediaType: MediaKind) =
                emptyList<VoiceMediaCandidate>()
        }
    )

    @Test fun p4_aTitleWithoutPlayAsksFirst() = runBlocking {
        for (said in listOf("The Caribbean movie.", "what should I watch", "The Play That Goes Wrong")) {
            val controller = controller("Arrival", listOf(candidate("Arrival")))
            val state = controller.handleTranscript(said)
            assertTrue("$said -> $state", state is VoiceSessionState.Disambiguating)
            assertEquals(listOf("Arrival"), (state as VoiceSessionState.Disambiguating).candidates.map { it.title })
            assertTrue(controller.selectCandidate(0) is VoiceSessionState.ResolvedPlay)
        }
    }

    @Test fun p4_theLikelyWinnerIsOfferedFirst() = runBlocking {
        val state = controller("Arrival", listOf(candidate("The Arrival Of Something", 2), candidate("Arrival", 1)))
            .handleTranscript("Arrival")
        assertEquals(listOf(1, 2), (state as VoiceSessionState.Disambiguating).candidates.map { it.tmdbId })
    }

    @Test fun p4_askingToPlayStillPlays() = runBlocking {
        for (said in listOf("Play Arrival", "please play Arrival", "Can you play Arrival?", "watch Arrival", "شغل Arrival")) {
            val state = controller("Arrival", listOf(candidate("Arrival"))).handleTranscript(said)
            assertTrue("$said -> $state", state is VoiceSessionState.ResolvedPlay)
        }
    }
}
