package com.glassplayer.tv

import androidx.compose.runtime.mutableStateOf
import com.glassplayer.tv.hub.versions.LabelLang
import com.glassplayer.tv.hub.voice.SceneCandidate
import com.glassplayer.tv.hub.voice.SceneJumpResolver
import com.glassplayer.tv.hub.voice.SceneMatcherClient
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class KidsPresentationTest {

    private val words = KidsWords("Video", "Chapter %1\$d", "Cannot play")
    private val release = "Some Movie.2024.2160p.WEB-DL-GRP.mkv"
    private val chapters = listOf(
        MediaChapter(0, "Opening with GRP", 0.0),
        MediaChapter(1, "Docking sequence", 90.0)
    )

    private fun track(id: Int, title: String, external: Boolean = false) =
        MediaTrack(id, "audio", title, "en", "aac", channels = 2, external = external)

    private val raw = PlayerUiState(
        title = release,
        durationSec = 3600.0,
        chapters = chapters,
        audioTracks = listOf(track(1, release), track(2, "Director Commentary GRP"), track(3, release, true)),
        subtitleTracks = listOf(track(4, "GRP SDH"), track(5, "GRP forced")),
        errorMessage = "Failed to open $release"
    )

    @Test
    fun `adults get the same instance, also after a kids view`() {
        val request = MediaRequest("https://example.invalid/v", release, externalAudioLabel = release)
        val before = request.copy()
        assertSame(raw, raw.presentedFor(false, "Some Movie", words))
        raw.presentedFor(true, "Some Movie", words)
        assertSame(raw, raw.presentedFor(false, "Some Movie", words))
        assertEquals(before, request)
        assertSame(chapters, shownChapters(false, chapters, words::chapter))
    }

    @Test
    fun `kids title comes only from the catalogue`() {
        assertEquals("1917", raw.presentedFor(true, "1917", words).title)
        assertEquals("M", raw.presentedFor(true, "M", words).title)
        assertEquals("Some Movie", raw.presentedFor(true, "Some Movie", words).title)
        assertEquals("Video", raw.presentedFor(true, null, words).title)
        assertNull(kidsCatalogTitle(null, "S1", "E2", "Pilot", LabelLang.EN))
        val episode = kidsCatalogTitle("Some Show", "S1", "E2", "Pilot", LabelLang.EN)!!
        assertTrue(episode, episode.startsWith("Some Show") && "S1 E2" in episode && episode.endsWith("Pilot"))
    }

    @Test
    fun `track titles lose file names and keep what tells tracks apart`() {
        val shown = raw.presentedFor(true, null, words)
        assertEquals(listOf("", "Commentary", ""), shown.audioTracks.map { it.title })
        assertEquals(listOf("SDH", "Forced"), shown.subtitleTracks.map { it.title })
        assertEquals(raw.audioTracks.map { it.id }, shown.audioTracks.map { it.id })
        assertEquals(trackLabels(raw.audioTracks, Locale.US), trackLabels(shown.audioTracks, Locale.US))
        assertEquals(trackLabels(raw.subtitleTracks, Locale.US), trackLabels(shown.subtitleTracks, Locale.US))
    }

    @Test
    fun `error text is neutral only when there is one`() {
        assertEquals("Cannot play", raw.presentedFor(true, null, words).errorMessage)
        assertNull(raw.copy(errorMessage = null).presentedFor(true, null, words).errorMessage)
        assertEquals("  ", raw.copy(errorMessage = "  ").presentedFor(true, null, words).errorMessage)
    }

    @Test
    fun `shown chapters are numbered while skip detection reads the raw ones`() {
        val shown = raw.presentedFor(true, null, words)
        assertSame(raw.chapters, shown.chapters)
        val segment = findActiveSkipSegment(shown.chapters, 5_000L, 3_600_000L)
        assertEquals(SkipSegmentKind.INTRO, segment?.kind)
        val named = shownChapters(true, effectiveChapters(emptyList(), chapters), words::chapter)
        assertEquals(listOf("Chapter 1", "Chapter 2"), named.map { it.title })
        assertEquals(chapters.map { it.timeSec }, named.map { it.timeSec })
        assertEquals(chapters.map { it.index }, named.map { it.index })
    }

    @Test
    fun `callbacks read the viewer when called`() {
        val kids = mutableStateOf(false)
        val presented = PresentedPlayback(raw, kids, "Some Movie", words)
        assertEquals(release, presented.outgoing(release))
        assertSame(chapters, presented.chapters(chapters))
        assertEquals(release, presented.shown(release, "Audio 1"))
        kids.value = true
        assertEquals("Some Movie", presented.outgoing(release))
        assertEquals(listOf("Chapter 1", "Chapter 2"), presented.chapters(chapters).map { it.title })
        assertEquals("Audio 1", presented.shown(release, "Audio 1"))
    }

    @Test
    fun `launch title has no file name for kids`() {
        assertEquals("Video", launchFallbackTitle(true, "Video", release, release))
        assertEquals(release, launchFallbackTitle(false, "Video", "GlassPlayer", release))
    }

    @Test
    fun `scene matcher never receives raw names for kids`() {
        assertEquals(listOf(chapters.map { it.title }), matcherInput(kids = false) { "Chapter $it" })
        // Retained adult chapters after a toggle. Arabic labels reach the matcher, so this is not vacuous.
        assertEquals(listOf(listOf("الفصل 1", "الفصل 2")), matcherInput(kids = true) { "الفصل $it" })
        // English "Chapter N" is generic and dropped by the resolver.
        assertEquals(emptyList<List<String>>(), matcherInput(kids = true) { "Chapter $it" })
    }

    private fun matcherInput(kids: Boolean, word: (Int) -> String): List<List<String>> {
        val matcher = RecordingMatcher()
        runBlocking {
            SceneJumpResolver(matcher).resolve(
                movieTitle = "Some Movie",
                year = null,
                tmdbId = null,
                sceneQuery = "the docking",
                durationMs = 3_600_000L,
                chapters = shownChapters(kids, chapters, word)
            )
        }
        return matcher.chapterInputs
    }

    private class RecordingMatcher : SceneMatcherClient {
        val chapterInputs = mutableListOf<List<String>>()

        override suspend fun matchSceneFromChapters(
            movieTitle: String,
            year: Int?,
            sceneQuery: String,
            chapters: List<MediaChapter>
        ): List<SceneCandidate> {
            chapterInputs += chapters.map { it.title }
            return emptyList()
        }

        override suspend fun matchSceneFromTranscript(
            movieTitle: String,
            year: Int?,
            sceneQuery: String,
            compactTranscript: String,
            durationSec: Double
        ): List<SceneCandidate> = emptyList()

        override suspend fun estimateSceneFromStructure(
            movieTitle: String,
            year: Int?,
            sceneQuery: String,
            durationSec: Double
        ): List<SceneCandidate> = emptyList()
    }
}
