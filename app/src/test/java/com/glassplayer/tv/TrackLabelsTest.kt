package com.glassplayer.tv

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class TrackLabelsTest {
    private fun track(id: Int, lang: String = "en", title: String = "", channels: Int = 0, codec: String = "srt") =
        MediaTrack(id = id, type = "sub", title = title, lang = lang, codec = codec, channels = channels)

    private fun labels(vararg tracks: MediaTrack, locale: Locale = Locale.US, words: TrackWords = TrackWords()) =
        trackLabels(tracks.toList(), locale, words).values.toList()

    @Test
    fun `full language names follow the UI language`() {
        val tracks = arrayOf(track(1, "eng"), track(2, "fre"), track(3, "ara"))
        assertEquals(listOf("English", "French", "Arabic"), labels(*tracks))
        assertEquals(listOf("الإنجليزية", "الفرنسية", "العربية"), labels(*tracks, locale = Locale.forLanguageTag("ar")))
    }

    @Test
    fun `Arabic differentiators use the Arabic words`() {
        val arabic = TrackWords(sdh = "لضعاف السمع", forced = "إجبارية")
        assertEquals(
            listOf("العربية", "العربية ، لضعاف السمع", "العربية ، إجبارية"),
            labels(
                track(1, "ar"), track(2, "ar").copy(sdh = true), track(3, "ar").copy(forced = true),
                locale = Locale.forLanguageTag("ar"), words = arabic
            )
        )
    }

    @Test
    fun `shared names get SDH, Forced or Commentary from flags or titles`() {
        assertEquals(
            listOf("English", "English · SDH", "English · Forced", "English · Commentary"),
            labels(track(1), track(2, title = "English SDH"), track(3).copy(forced = true), track(4, title = "Director Commentary"))
        )
    }

    @Test
    fun `channel layout separates tracks only when it differs`() {
        assertEquals(listOf("English · 5.1", "English · Stereo"), labels(track(1, channels = 6), track(2, channels = 2)))
        assertEquals(
            listOf("English", "English · 2"),
            labels(track(1, channels = 6, codec = "eac3"), track(2, channels = 6, codec = "ac3"))
        )
    }

    @Test
    fun `unnamed tracks never expose codecs, codes or file titles`() {
        assertEquals(
            listOf("Track 1", "Track 2", "English"),
            labels(track(1, "und", title = "External 1"), track(2, "", title = "EAC3 5.1"), track(3, "", title = "English"))
        )
        // Regression: these titles are also ISO 639 codes and must not be read as languages.
        assertEquals(
            listOf("Track 1", "Track 2", "Track 3"),
            labels(track(1, "", title = "SRT"), track(2, "", title = "SDH"), track(3, "", title = "sub"))
        )
    }

    @Test
    fun `identical tracks collapse and the selected copy stays`() {
        val first = track(1, "eng")
        val selectedTwin = track(2, "en").copy(selected = true)
        val sdh = track(3).copy(sdh = true)
        assertEquals(listOf(selectedTwin, sdh), dedupeTracks(listOf(first, selectedTwin, sdh)))
    }

    @Test
    fun `tracks that differ in any detail are kept`() {
        val tracks = listOf(track(1), track(2, codec = "ass"), track(3, title = "Signs"), track(4).copy(external = true))
        assertEquals(tracks, dedupeTracks(tracks))
    }

    @Test
    fun `the player pill equals the menu entry`() {
        val tracks = listOf(track(1), track(2).copy(sdh = true, selected = true))
        assertEquals(
            trackLabels(tracks, Locale.US)[2],
            hudTrackChoice(tracks, "Off", inLocale = Locale.US)
        )
    }
}
