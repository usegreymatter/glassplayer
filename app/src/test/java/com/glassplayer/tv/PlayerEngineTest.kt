package com.glassplayer.tv

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class PlayerEngineTest {
    @Test fun dialogueBoostLiftsQuietPcmAndSoftLimitsBothPeakPolarities() {
        val processor = DialogueBoostAudioProcessor().apply {
            enabled = true
            configure(AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
            flush()
        }
        fun stereoFrame(amplitude: Int): Pair<Int, Int> {
            val input = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
            input.putShort(amplitude.toShort()).putShort((-amplitude).toShort()).flip()
            processor.queueInput(input)
            assertFalse(input.hasRemaining())
            val output = processor.output
            assertEquals(4, output.remaining())
            return output.short.toInt() to output.short.toInt()
        }
        assertEquals(0 to 0, stereoFrame(0))
        val quiet = stereoFrame(512)
        assertTrue(quiet.first in 970..1024)
        assertEquals(-quiet.first, quiet.second)
        val transient = stereoFrame(32767)
        assertTrue(transient.first in 1..32766)
        assertEquals(-transient.first, transient.second)
        repeat(960) { stereoFrame(32767) }
        val sustained = stereoFrame(32767)
        assertTrue(sustained.first in 1 until transient.first)
        assertEquals(-sustained.first, sustained.second)
    }

    @Test fun dialogueBoostBypassesDisabledAndUnsupportedFormats() {
        val processor = DialogueBoostAudioProcessor()
        assertEquals(AudioFormat.NOT_SET, processor.configure(AudioFormat(48000, 2, C.ENCODING_PCM_16BIT)))
        assertFalse(processor.isActive)
        processor.enabled = true
        assertEquals(AudioFormat.NOT_SET, processor.configure(AudioFormat(48000, 2, C.ENCODING_PCM_FLOAT)))
        assertFalse(processor.isActive)
    }

    @Test fun dialogueBoostIgnoresTrailingPartialFrame() {
        val processor = DialogueBoostAudioProcessor().apply {
            enabled = true
            configure(AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
            flush()
        }
        // 6 bytes = 1 full stereo 16-bit frame (4 bytes) + 2 trailing bytes
        val input = ByteBuffer.allocateDirect(6).order(ByteOrder.nativeOrder())
        input.putShort(512).putShort(-512).putShort(123).flip()
        processor.queueInput(input)
        assertEquals(2, input.remaining())
        val output = processor.output
        assertEquals(4, output.remaining())
    }

    @Test fun audioSettingAvailabilityMatchesEngineSupport() {
        assertTrue(PlayerSetting.AUDIO_PASSTHROUGH in MEDIA3_SETTINGS)
        assertTrue(PlayerSetting.AUDIO_PASSTHROUGH in MPV_SETTINGS)
        assertTrue(PlayerSetting.DIALOGUE_BOOST in MEDIA3_SETTINGS)
        assertFalse(PlayerSetting.DIALOGUE_BOOST in MPV_SETTINGS)
    }

    @Test fun cleansReleaseNames() {
        for (tag in listOf("MULTI", "TRUEFRENCH", "VFF", "VOSTFR", "10bit", "DDP5.1", "Atmos")) {
            assertEquals("Up", cleanTitle("Up.$tag.mkv"))
        }
        assertEquals("Atmosphere", cleanTitle("Atmosphere.mp4"))
        assertEquals("", cleanTitle("https://example.org/token"))
    }

    @Test fun filtersAliasesAndKeepsExternalTracks() {
        val english = MediaTrack(1, "sub", "", "eng", "")
        val french = english.copy(id = 2, lang = "fra")
        val external = french.copy(id = 3, external = true)
        assertEquals(listOf(english, external), filterTracksByLanguage(listOf(english, french, external), setOf("en")))
        assertEquals(listOf(french), filterTracksByLanguage(listOf(french), setOf("en")))
    }

    @Test fun togglesAndClearsLanguages() {
        val picks = toggledLanguages(setOf("en"), "ar")
        assertEquals(setOf("en", "ar"), picks)
        assertEquals(setOf("ar"), toggledLanguages(picks, "en"))
        assertTrue(toggledLanguages(picks, null).isEmpty())
        assertEquals(picks, toggledLanguages(picks, "unknown"))
    }

    @Test fun formatsLanguageFilter() {
        assertEquals("All Languages", formatLanguageFilter(emptySet(), java.util.Locale.US))
        assertEquals("English · Arabic", formatLanguageFilter(setOf("ar", "en"), java.util.Locale.US))
        assertEquals("English · Arabic \u2066+2\u2069", formatLanguageFilter(setOf("ar", "en", "fr", "es"), java.util.Locale.US))
    }

    @Test fun parsesContentDisposition() {
        assertEquals("Movie; Part 2.mkv", MkvProbe.dispositionFilename("attachment; filename=\"Movie; Part 2.mkv\""))
        assertEquals("Café+A.mkv", MkvProbe.dispositionFilename("attachment; filename=a.mkv; filename*=UTF-8''Caf%C3%A9+A.mkv"))
        assertEquals("plain.mkv", MkvProbe.dispositionFilename("attachment; filename*=UTF-8''%ZZ; filename=plain.mkv"))
        assertNull(MkvProbe.dispositionFilename(null))
    }

    private fun hevcVideo(selected: Boolean = true) = VideoTrackProbe(
        sampleMimeType = MimeTypes.VIDEO_H265,
        codecs = "hvc1.2.4.L150.B0",
        supported = true,
        selected = selected
    )

    private fun dvVideo(codecs: String, selected: Boolean = true) = VideoTrackProbe(
        sampleMimeType = MimeTypes.VIDEO_DOLBY_VISION,
        codecs = codecs,
        supported = true,
        selected = selected
    )

    private fun audioTrack(
        lang: String,
        supported: Boolean,
        label: String? = null,
        roleFlags: Int = 0
    ) = AudioTrackProbe(
        language = lang,
        label = label,
        roleFlags = roleFlags,
        supported = supported
    )

    private fun reason(
        video: List<VideoTrackProbe>,
        audio: List<AudioTrackProbe> = emptyList(),
        langs: Set<String> = emptySet(),
        display: Boolean = false,
        decoder: Boolean = true
    ) = unsupportedMediaReason(
        video, audio, langs,
        displaySupportsDolbyVision = { display },
        decoders = DecoderCapability { _, _, _ -> decoder }
    )

    @Test fun onlyDolbyVisionProfile5HandsOffToMpvOnNonDvDisplay() {
        for (codecs in listOf("dvhe.05.06", "dvh1.05.09")) {
            assertNotNull("P5 must hand off on non-DV display: $codecs", reason(listOf(dvVideo(codecs)), display = false))
            assertNull("P5 plays natively on DV display+decoder: $codecs", reason(listOf(dvVideo(codecs)), display = true))
        }
        // P7/P8 play via the HEVC base layer on non-DV displays.
        for (codecs in listOf("dvhe.07.06", "dvh1.07.06", "dvhe.08.06", "dvh1.08.04")) {
            assertNull("HEVC base expected for $codecs", reason(listOf(dvVideo(codecs)), display = false))
        }
    }

    @Test fun adaptiveVideoChecksSelectedTrackForDolbyVisionFallback() {
        val hdr10Selected = listOf(dvVideo("dvhe.05.06", selected = false), hevcVideo(selected = true))
        assertNull(reason(hdr10Selected, display = false))

        val dvSelected = listOf(dvVideo("dvh1.05.06", selected = true), hevcVideo(selected = false))
        assertNotNull(reason(dvSelected, display = false))
        val p7Selected = listOf(dvVideo("dvhe.07.06", selected = true), hevcVideo(selected = false))
        assertNull(reason(p7Selected, display = false))
    }

    @Test fun unsupportedPreferredAudioTriggersFallbackEvenWithOtherSupportedTracks() {
        val video = listOf(hevcVideo())

        val engTrueHdPlusFrenchAc3 = listOf(
            audioTrack("eng", supported = false),
            audioTrack("fra", supported = true)
        )
        assertNotNull(reason(video, engTrueHdPlusFrenchAc3))

        val engTrueHdPlusRoleCommentary = listOf(
            audioTrack("eng", supported = false),
            audioTrack("eng", supported = true, roleFlags = C.ROLE_FLAG_COMMENTARY)
        )
        assertNotNull(reason(video, engTrueHdPlusRoleCommentary))

        val engTrueHdPlusLabelCommentary = listOf(
            audioTrack("eng", supported = false),
            audioTrack("eng", supported = true, label = "Director's Commentary")
        )
        assertNotNull(reason(video, engTrueHdPlusLabelCommentary))

        val engTrueHdPlusEngAc3 = listOf(
            audioTrack("eng", supported = false),
            audioTrack("eng", supported = true)
        )
        assertNull(reason(video, engTrueHdPlusEngAc3))

        val jpnTrueHdPlusEngDub = listOf(
            audioTrack("jpn", supported = false),
            audioTrack("eng", supported = true)
        )
        assertNotNull(reason(video, jpnTrueHdPlusEngDub, setOf("ja")))
        assertNull(reason(video, jpnTrueHdPlusEngDub))

        val jpnOnlyAc3 = listOf(audioTrack("jpn", supported = true))
        assertNull(reason(video, jpnOnlyAc3))

        val dtsOnly = listOf(audioTrack("eng", supported = false))
        assertEquals("no supported audio decoder", reason(video, dtsOnly))
    }

    @Test fun skipSegmentMatchesIntroAndRecapKeywords() {
        val introTitles = listOf("Intro", "OPENING", "OP", "Title Sequence", "Main Title", "Main Titles", "Opening Credits")
        for (title in introTitles) {
            val chapters = listOf(
                MediaChapter(0, title, 10.0),
                MediaChapter(1, "Act 1", 100.0)
            )
            val seg = findActiveSkipSegment(chapters, positionMs = 25_000L)
            assertNotNull("Expected match for '$title'", seg)
            assertEquals(SkipSegmentKind.INTRO, seg!!.kind)
            assertEquals("Skip Intro →", seg.kind.label)
            assertEquals(10_000L, seg.startMs)
            assertEquals(100_000L, seg.endMs)
        }

        val recapTitles = listOf("Recap", "Previously", "Previously On", "Season 1 Recap")
        for (title in recapTitles) {
            val chapters = listOf(
                MediaChapter(0, title, 0.0),
                MediaChapter(1, "Episode Start", 45.0)
            )
            val seg = findActiveSkipSegment(chapters, positionMs = 5_000L)
            assertNotNull("Expected match for '$title'", seg)
            assertEquals(SkipSegmentKind.RECAP, seg!!.kind)
            assertEquals("Skip Recap →", seg.kind.label)
            assertEquals(45_000L, seg.endMs)
        }

        val nonMatching = listOf("Chapter 1", "Top Gun", "Stop the Press", "Introduction", "Prologue", "Credits")
        for (title in nonMatching) {
            val chapters = listOf(
                MediaChapter(0, title, 0.0),
                MediaChapter(1, "Next", 60.0)
            )
            assertNull("Expected no match for '$title'", findActiveSkipSegment(chapters, positionMs = 10_000L))
        }
    }

    @Test fun skipSegmentRejectsTooShortOrTooLongChapters() {
        // 5-second chapter -> rejected
        val fiveSec = listOf(MediaChapter(0, "Intro", 0.0), MediaChapter(1, "Act 1", 5.0))
        assertNull(findActiveSkipSegment(fiveSec, positionMs = 1_000L))

        // 14.999s chapter -> rejected
        val justUnderMin = listOf(MediaChapter(0, "Intro", 0.0), MediaChapter(1, "Act 1", 14.999))
        assertNull(findActiveSkipSegment(justUnderMin, positionMs = 1_000L))

        // Exact 15s chapter -> accepted
        val exactMin = listOf(MediaChapter(0, "Intro", 0.0), MediaChapter(1, "Act 1", 15.0))
        assertNotNull(findActiveSkipSegment(exactMin, positionMs = 0L))

        // Exact 210s chapter -> accepted
        val exactMax = listOf(MediaChapter(0, "Opening", 0.0), MediaChapter(1, "Act 1", 210.0))
        assertNotNull(findActiveSkipSegment(exactMax, positionMs = 100_000L))

        // 210.001s chapter -> rejected
        val justOverMax = listOf(MediaChapter(0, "Opening", 0.0), MediaChapter(1, "Act 1", 210.001))
        assertNull(findActiveSkipSegment(justOverMax, positionMs = 100_000L))

        // 10-minute chapter -> rejected
        val tenMin = listOf(MediaChapter(0, "Previously On", 0.0), MediaChapter(1, "Act 1", 600.0))
        assertNull(findActiveSkipSegment(tenMin, positionMs = 30_000L))
    }

    @Test fun skipSegmentEnforcesPositionWindowBoundaries() {
        val chapters = listOf(
            MediaChapter(0, "Cold Open", 0.0),
            MediaChapter(1, "Intro", 60.0),
            MediaChapter(2, "Act 1", 150.0)
        )
        // Before startMs (60_000)
        assertNull(findActiveSkipSegment(chapters, positionMs = 59_999L))
        // Exactly at startMs
        val atStart = findActiveSkipSegment(chapters, positionMs = 60_000L)
        assertNotNull(atStart)
        assertEquals(1, atStart!!.chapterIndex)
        assertEquals(150_000L, atStart.endMs)
        // Exactly at endMs - 2000ms (148_000)
        assertNotNull(findActiveSkipSegment(chapters, positionMs = 148_000L))
        // 1ms past endMs - 2000ms (148_001) -> disappears
        assertNull(findActiveSkipSegment(chapters, positionMs = 148_001L))
        // At endMs (150_000) -> disappears
        assertNull(findActiveSkipSegment(chapters, positionMs = 150_000L))
        // Empty chapters or negative position -> null
        assertNull(findActiveSkipSegment(emptyList(), positionMs = 10_000L))
        assertNull(findActiveSkipSegment(chapters, positionMs = -1L))
    }

    @Test fun skipSegmentSupportsExternalFallbackChapterPriorityAndUniqueIds() {
        val externalIntro = SkippableSegment(
            chapterIndex = -1,
            title = "IntroDB Intro",
            kind = SkipSegmentKind.INTRO,
            startMs = 30_000L,
            endMs = 90_000L
        )
        val externalRecap = SkippableSegment(
            chapterIndex = -1,
            title = "IntroDB Recap",
            kind = SkipSegmentKind.RECAP,
            startMs = 0L,
            endMs = 25_000L
        )
        assertEquals("INTRO:30000:90000", externalIntro.id)
        assertEquals("RECAP:0:25000", externalRecap.id)
        assertNotEquals(externalIntro.id, externalRecap.id)

        // Fallback to external segments when chapters are empty
        val matched = findActiveSkipSegment(
            chapters = emptyList(),
            positionMs = 45_000L,
            externalSegments = listOf(externalRecap, externalIntro)
        )
        assertEquals(externalIntro, matched)

        // Respects [startMs, endMs - 2000L] boundary on external segments
        assertEquals(externalIntro, findActiveSkipSegment(emptyList(), positionMs = 30_000L, externalSegments = listOf(externalIntro)))
        assertEquals(externalIntro, findActiveSkipSegment(emptyList(), positionMs = 88_000L, externalSegments = listOf(externalIntro)))
        assertNull(findActiveSkipSegment(emptyList(), positionMs = 88_001L, externalSegments = listOf(externalIntro)))
        assertNull(findActiveSkipSegment(emptyList(), positionMs = 29_999L, externalSegments = listOf(externalIntro)))

        // Chapter match takes priority over overlapping external segment
        val chapters = listOf(
            MediaChapter(0, "Opening", 25.0),
            MediaChapter(1, "Act 1", 100.0)
        )
        val chapterPreferred = findActiveSkipSegment(
            chapters = chapters,
            positionMs = 45_000L,
            externalSegments = listOf(externalIntro)
        )
        assertNotNull(chapterPreferred)
        assertEquals(0, chapterPreferred!!.chapterIndex)
        assertEquals("Opening", chapterPreferred.title)
        assertEquals("INTRO:25000:100000", chapterPreferred.id)
    }

    @Test fun playbackSpeedsAreMonotonicallyOrdered() {
        assertEquals(listOf(0.75, 1.0, 1.25, 1.5, 2.0), PLAYBACK_SPEEDS)
        assertEquals(PLAYBACK_SPEEDS.sorted(), PLAYBACK_SPEEDS)
    }

    @Test fun rebufferTrackerTriggersOnThreeRebuffersWithinWindow() {
        val tracker = RebufferTracker(windowMs = 60_000L, threshold = 3)
        assertFalse(tracker.recordRebuffer(10_000L))
        assertFalse(tracker.recordRebuffer(30_000L))
        assertTrue(tracker.recordRebuffer(70_000L)) // 70_000 - 10_000 == 60_000 (within window)
    }

    @Test fun rebufferTrackerExpiresEventsOlderThanWindow() {
        val tracker = RebufferTracker(windowMs = 60_000L, threshold = 3)
        assertFalse(tracker.recordRebuffer(10_000L))
        assertFalse(tracker.recordRebuffer(40_000L))
        // 70_001L is >60s after 10_000L, so the first rebuffer expires -> only 2 in window
        assertFalse(tracker.recordRebuffer(70_001L))
        // Adding a 3rd within 60s of 40_000L triggers
        assertTrue(tracker.recordRebuffer(99_000L))
    }

    @Test fun rebufferTrackerIgnoresSeekAndStartupGraceWindows() {
        val tracker = RebufferTracker(windowMs = 60_000L, threshold = 3)
        tracker.recordPlaybackStart(1_000L)
        // Within 5_000ms of startup -> ignored
        assertFalse(tracker.recordRebuffer(1_500L))
        assertFalse(tracker.recordRebuffer(3_000L))
        assertFalse(tracker.recordRebuffer(6_000L))

        // After startup grace window -> counted
        assertFalse(tracker.recordRebuffer(10_000L))
        assertFalse(tracker.recordRebuffer(20_000L))

        // User seek at 25_000L -> rebuffers through 30_000L ignored
        tracker.recordUserSeek(25_000L)
        assertFalse(tracker.recordRebuffer(25_500L))
        assertFalse(tracker.recordRebuffer(30_000L))

        // Rebuffer after seek grace window -> 3rd valid event triggers
        assertTrue(tracker.recordRebuffer(30_001L))

        // New playback start clears prior timestamps
        tracker.recordPlaybackStart(40_000L)
        assertFalse(tracker.recordRebuffer(50_000L))
        assertFalse(tracker.recordRebuffer(55_000L))
    }

    @Test fun sleepTimerModeCyclesForwardAndBackward() {
        assertEquals("Off", SleepTimerMode.OFF.label)
        assertNull(SleepTimerMode.OFF.durationMs)
        assertEquals("30 min", SleepTimerMode.MIN_30.label)
        assertEquals(30 * 60_000L, SleepTimerMode.MIN_30.durationMs)
        assertEquals("60 min", SleepTimerMode.MIN_60.label)
        assertEquals(60 * 60_000L, SleepTimerMode.MIN_60.durationMs)
        assertEquals("End of Episode", SleepTimerMode.END_OF_EPISODE.label)
        assertNull(SleepTimerMode.END_OF_EPISODE.durationMs)

        // Forward cycling
        assertEquals(SleepTimerMode.MIN_30, SleepTimerMode.OFF.next())
        assertEquals(SleepTimerMode.MIN_60, SleepTimerMode.MIN_30.next())
        assertEquals(SleepTimerMode.END_OF_EPISODE, SleepTimerMode.MIN_60.next())
        assertEquals(SleepTimerMode.OFF, SleepTimerMode.END_OF_EPISODE.next())

        // Backward cycling
        assertEquals(SleepTimerMode.END_OF_EPISODE, SleepTimerMode.OFF.previous())
        assertEquals(SleepTimerMode.MIN_60, SleepTimerMode.END_OF_EPISODE.previous())
        assertEquals(SleepTimerMode.MIN_30, SleepTimerMode.MIN_60.previous())
        assertEquals(SleepTimerMode.OFF, SleepTimerMode.MIN_30.previous())
    }

    @Test fun nightModeAndSleepTimerAvailableOnBothEngines() {
        assertTrue(PlayerSetting.NIGHT_MODE in MEDIA3_SETTINGS)
        assertTrue(PlayerSetting.NIGHT_MODE in MPV_SETTINGS)
        assertTrue(PlayerSetting.SLEEP_TIMER in MEDIA3_SETTINGS)
        assertTrue(PlayerSetting.SLEEP_TIMER in MPV_SETTINGS)
        assertEquals("#EBECE5D8", NIGHT_MODE_SUB_COLOR_HEX)
        assertEquals(0xEBECE5D8.toInt(), NIGHT_MODE_SUB_COLOR_INT)
    }

    @Test fun normalizeCinemaFrameRateSnapsStandardRatesAndRejectsInvalid() {
        assertEquals(23.976f, normalizeCinemaFrameRate(23.976f)!!, 0.0001f)
        assertEquals(23.976f, normalizeCinemaFrameRate(23.98f)!!, 0.0001f)
        assertEquals(24.0f, normalizeCinemaFrameRate(24.0f)!!, 0.0001f)
        assertEquals(25.0f, normalizeCinemaFrameRate(25.0f)!!, 0.0001f)
        assertEquals(29.97f, normalizeCinemaFrameRate(29.97f)!!, 0.0001f)
        assertEquals(59.94f, normalizeCinemaFrameRate(59.94f)!!, 0.0001f)
        assertEquals(48.0f, normalizeCinemaFrameRate(48.0f)!!, 0.0001f)
        assertEquals(60.0f, normalizeCinemaFrameRate(60.0f)!!, 0.0001f)

        assertNull(normalizeCinemaFrameRate(0f))
        assertNull(normalizeCinemaFrameRate(-1f))
        assertNull(normalizeCinemaFrameRate(Float.NaN))
        assertNull(normalizeCinemaFrameRate(Float.POSITIVE_INFINITY))
        assertNull(normalizeCinemaFrameRate(14.9f))
        assertNull(normalizeCinemaFrameRate(200f))

        assertEquals("23.98p", formatCinemaFrameRateBadge(23.976f))
        assertEquals("24p", formatCinemaFrameRateBadge(24.0f))
        assertEquals("25p", formatCinemaFrameRateBadge(25.0f))
        assertEquals("", formatCinemaFrameRateBadge(0f))
    }

    @Test fun parseGlassDeepLinkParsesMovieAndTvAndRejectsInvalid() {
        assertEquals("movie" to 157336, parseGlassDeepLink("glassplayer://detail/movie/157336"))
        assertEquals("tv" to 95396, parseGlassDeepLink("glassplayer://detail/tv/95396"))
        assertEquals("tv" to 95396, parseGlassDeepLink("glassplayer://detail/tv/95396?source=watchnext"))
        assertEquals("movie" to 42, parseGlassDeepLink("GLASSPLAYER://DETAIL/MOVIE/42/"))

        assertNull(parseGlassDeepLink(null))
        assertNull(parseGlassDeepLink(""))
        assertNull(parseGlassDeepLink("https://example.com/detail/movie/157336"))
        assertNull(parseGlassDeepLink("glassplayer://play/movie/157336"))
        assertNull(parseGlassDeepLink("glassplayer://detail/anime/157336"))
        assertNull(parseGlassDeepLink("glassplayer://detail/movie/abc"))
        assertNull(parseGlassDeepLink("glassplayer://detail/movie/0"))
        assertNull(parseGlassDeepLink("glassplayer://detail/movie/-5"))
        assertNull(parseGlassDeepLink("glassplayer://detail/movie"))
        assertNull(parseGlassDeepLink("glassplayer://detail/movie/157336/extra"))
    }

    @Test fun computeTapSyncDelaySecHandlesOffsetsClampingAndRounding() {
        // Positive offset: spoken after cue start -> delay subtitles forward
        assertEquals(1.2, computeTapSyncDelaySec(cueStartSec = 100.0, currentPlaybackPosSec = 101.24), 0.0001)
        assertEquals(1.3, computeTapSyncDelaySec(cueStartSec = 100.0, currentPlaybackPosSec = 101.26), 0.0001)

        // Negative offset: spoken before cue start -> pull subtitles earlier
        assertEquals(-2.4, computeTapSyncDelaySec(cueStartSec = 50.0, currentPlaybackPosSec = 47.62), 0.0001)
        assertEquals(-2.5, computeTapSyncDelaySec(cueStartSec = 50.0, currentPlaybackPosSec = 47.54), 0.0001)

        // Clamp to ±30.0s
        assertEquals(30.0, computeTapSyncDelaySec(cueStartSec = 10.0, currentPlaybackPosSec = 75.0), 0.0001)
        assertEquals(-30.0, computeTapSyncDelaySec(cueStartSec = 100.0, currentPlaybackPosSec = 40.0), 0.0001)

        // Zero and near-zero normalized (no -0.0)
        assertEquals(0.0, computeTapSyncDelaySec(cueStartSec = 20.0, currentPlaybackPosSec = 20.0), 0.0001)
        assertEquals(0.0, computeTapSyncDelaySec(cueStartSec = 20.0, currentPlaybackPosSec = 19.98), 0.0001)

        // Non-finite inputs -> 0.0
        assertEquals(0.0, computeTapSyncDelaySec(Double.NaN, 10.0), 0.0001)
        assertEquals(0.0, computeTapSyncDelaySec(10.0, Double.POSITIVE_INFINITY), 0.0001)
    }

    @Test fun effectiveChaptersPrefersEmbeddedAndFallsBackToAiChapters() {
        val embedded = listOf(MediaChapter(0, "Opening", 0.0), MediaChapter(1, "Act 1", 90.0))
        val ai = listOf(MediaChapter(0, "AI Scene 1", 0.0), MediaChapter(1, "AI Climax", 3600.0))

        assertEquals(embedded, effectiveChapters(embedded, ai))
        assertEquals(embedded, effectiveChapters(embedded, emptyList()))
        assertEquals(ai, effectiveChapters(emptyList(), ai))
        assertTrue(effectiveChapters(emptyList(), emptyList()).isEmpty())
    }

    @Test fun tempSubtitleSelectionAndLanguagePresenceMatchAliases() {
        val forcedEn = MediaTrack(1, "sub", "English Forced", "eng", "srt", forced = true)
        val fullEn = MediaTrack(2, "sub", "English", "eng", "srt", forced = false)
        val ar = MediaTrack(3, "sub", "Arabic", "ara", "srt", forced = false)

        assertEquals(fullEn, pickBestSubtitleTrackForTemp(listOf(forcedEn, fullEn, ar), "en"))
        assertEquals(ar, pickBestSubtitleTrackForTemp(listOf(forcedEn, fullEn, ar), "ar"))
        assertEquals(fullEn, pickBestSubtitleTrackForTemp(listOf(forcedEn, fullEn, ar), "fr"))
        assertEquals(forcedEn, pickBestSubtitleTrackForTemp(listOf(forcedEn), "fr"))
        assertNull(pickBestSubtitleTrackForTemp(emptyList(), "en"))

        assertTrue(hasSubtitleTrackForLanguage(listOf(forcedEn, ar), "en"))
        assertTrue(hasSubtitleTrackForLanguage(listOf(forcedEn, ar), "ar"))
        assertFalse(hasSubtitleTrackForLanguage(listOf(forcedEn, ar), "es"))
        assertFalse(hasSubtitleTrackForLanguage(emptyList(), "en"))
    }
}
