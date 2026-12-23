package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The player's subtitle state is tied to the playback it was produced for. HubViewModel cannot be
 * built in a unit test, so this checks the wiring in source; PlaybackBoundTest covers the binding.
 */
class Batch4SubtitleBindingTest {

    private fun uiDir(): File = "java/com/glassplayer/tv/hub/ui"
        .let { rel -> listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.isDirectory } }

    private fun ui(name: String): String = File(uiDir(), name).readText()

    private fun body(file: String, signature: String, end: String = "\n}\n"): String {
        val src = ui(file)
        val start = src.indexOf(signature)
        assertTrue("$signature missing", start >= 0)
        return src.substring(start, src.indexOf(end, start))
    }

    private val playback = "HubViewModelPlayback.kt"
    private val voice = "HubViewModelVoiceAndAi.kt"

    private fun sourceLines(): List<String> = uiDir().listFiles { f -> f.extension == "kt" }!!
        .flatMap { it.readLines() }

    @Test fun everyStoredSubtitlePathCarriesItsPlayback() {
        val write = Regex("""activePlayerSrtPath\s*=(?!=)""")
        val unbound = sourceLines().filter { line ->
            write.containsMatchIn(line) && "ForPlayback" !in line &&
                !line.substringAfter(write.find(line)!!.value).trim().startsWith("null")
        }
        assertEquals(emptyList<String>(), unbound)
        val keep = body(voice, "fun HubViewModel.keepPlayerSubtitle(")
        assertTrue("a write without a playback is refused", "playbackId == null ||" in keep)
    }

    @Test fun theSubtitlePathIsOnlyReadForAPlayback() {
        val name = Regex("""\bactivePlayerSrtPath\b""")
        val rawReads = sourceLines()
            .map { it.substringBefore("//") }
            .filter { name.containsMatchIn(it) }
            .filterNot { Regex("""activePlayerSrtPath\s*(=(?!=)|:)""").containsMatchIn(it) }
            .filterNot { "activePlayerSrtPath.valueFor(" in it }
        assertEquals(emptyList<String>(), rawReads)
    }

    @Test fun navigationBindsTheSubtitleAfterThePlaybackIdExists() {
        val navigate = body("HubViewModel.kt", "fun navigateTo(target: HubRoute)", "\n    }\n")
        val bind = navigate.indexOf("playbackGeneration.bind(")
        assertTrue(bind >= 0 && navigate.indexOf("bindPlayerState(it)") > bind)
        val state = body("PlaybackBound.kt", "fun HubViewModel.bindPlayerState(")
        assertTrue(state, "ForPlayback(session.playbackId, it)" in state)
        val launch = body(playback, "fun HubViewModel.resolveAndLaunch(")
        assertFalse("no path is stored before there is an id", "activePlayerSrtPath = subFile" in launch)
    }

    @Test fun onlineCandidatesBelongToTheSearchedPlayback() {
        val search = body(playback, "fun HubViewModel.searchOnlineSubtitlesForActiveSession(")
        val guard = search.indexOf("if (!keepOnlineSubtitles(session.playbackId, candidates)) return@launch")
        assertTrue("a late result must not fill the list", guard >= 0)
        assertTrue(search.indexOf("_onlineSubtitles.value =") > guard)
        val pick = body(playback, "fun HubViewModel.downloadOnlineSubtitleImpl(")
        assertTrue(pick, "onlineSubtitleCandidates.valueFor(session?.playbackId)" in pick)
        val bound = body("PlaybackBound.kt", "fun HubViewModel.bindPlayerState(")
        assertTrue(bound, "dropPlaybackState(" in bound)
        val handoff = body("PlaybackBound.kt", "fun HubViewModel.dropPlaybackState(")
        for (reset in listOf("onlineSubtitlesJob?.cancel()", "onlineSubtitleCandidates = null", "_onlineSubtitles.value = emptyList()")) {
            assertTrue(reset, reset in handoff)
        }
    }

    /** The handoff cancels introDbJob, so the new playback's fetch has to start after it. */
    @Test fun theIntroFetchStartsAfterTheHandoff() {
        val launch = body(playback, "fun HubViewModel.resolveAndLaunch(")
        val handoff = launch.indexOf("navigateTo(HubRoute.Player(session))")
        assertTrue(handoff >= 0 && launch.indexOf("fetchExternalSkipSegmentsAsync(") > handoff)
    }

    @Test fun aRefusedAutoFetchReturnsNothing() {
        val fetch = body(playback, "fun HubViewModel.autoFetchPreferredSubtitleImpl(")
        assertTrue(fetch, "if (!keepPlayerSubtitle(file.absolutePath, session.playbackId)) return null" in fetch)
    }

    @Test fun aStaleVoiceRetryIsDroppedWithItsSubtitle() {
        val retry = body(voice, "fun HubViewModel.retryVoiceCapture()")
        assertTrue(retry, "lastVoiceRetry.valueFor(onScreenSession()?.playbackId)" in retry)
        assertFalse("retry must not hand a stored path back in", "srtPath" in retry)
        assertFalse(retry, "activePlayerChapters" in retry)
        val fallback = body(voice, "fun HubViewModel.handleFallbackSpeechTranscript(")
        assertTrue(fallback, "lastVoiceRetry.valueFor(" in fallback)
    }

    @Test fun aReplacedSessionGetsNoSubtitleFile() {
        val ensure = body(playback, "fun HubViewModel.ensureActiveSrtFile(")
        val gone = ensure.indexOf("if (isPlaybackReplaced(session?.playbackId)) return null")
        assertTrue("replaced session reads nothing", gone >= 0 && gone < ensure.indexOf("val existing"))
        assertTrue(ensure, "playerSubtitlePath(session?.playbackId)" in ensure)
        assertTrue(
            "a refused late download is not returned",
            "session == null || keepPlayerSubtitle(it.absolutePath, session.playbackId)" in ensure
        )
    }
}
