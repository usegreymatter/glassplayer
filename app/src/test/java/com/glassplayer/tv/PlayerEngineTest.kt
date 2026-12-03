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
        assertEquals("All Languages", formatLanguageFilter(emptySet()))
        assertEquals("EN · AR", formatLanguageFilter(setOf("ar", "en")))
        assertEquals("EN · AR +2", formatLanguageFilter(setOf("ar", "en", "fr", "es")))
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

    @Test fun dolbyVisionProfile5And7FallbackOnNonDvDisplay() {
        for (codecs in listOf("dvhe.05.06", "dvh1.05.09", "dvhe.07.06", "dvh1.07.06")) {
            val video = listOf(dvVideo(codecs))
            assertNotNull(
                "Expected fallback for $codecs on non-DV display",
                unsupportedMediaReason(video, emptyList(), emptySet()) { false }
            )
            assertNull(
                "Expected Media3 on DV display for $codecs",
                unsupportedMediaReason(video, emptyList(), emptySet()) { true }
            )
        }
        val profile8 = listOf(dvVideo("dvhe.08.06"))
        assertNull(unsupportedMediaReason(profile8, emptyList(), emptySet()) { false })
    }

    @Test fun adaptiveVideoChecksSelectedTrackForDolbyVisionFallback() {
        val hdr10Selected = listOf(dvVideo("dvhe.05.06", selected = false), hevcVideo(selected = true))
        assertNull(unsupportedMediaReason(hdr10Selected, emptyList(), emptySet()) { false })

        val dvSelected = listOf(dvVideo("dvh1.05.06", selected = true), hevcVideo(selected = false))
        assertNotNull(unsupportedMediaReason(dvSelected, emptyList(), emptySet()) { false })
    }

    @Test fun unsupportedPreferredAudioTriggersFallbackEvenWithOtherSupportedTracks() {
        val video = listOf(hevcVideo())

        val engTrueHdPlusFrenchAc3 = listOf(
            audioTrack("eng", supported = false),
            audioTrack("fra", supported = true)
        )
        assertNotNull(unsupportedMediaReason(video, engTrueHdPlusFrenchAc3, emptySet()) { true })

        val engTrueHdPlusRoleCommentary = listOf(
            audioTrack("eng", supported = false),
            audioTrack("eng", supported = true, roleFlags = C.ROLE_FLAG_COMMENTARY)
        )
        assertNotNull(unsupportedMediaReason(video, engTrueHdPlusRoleCommentary, emptySet()) { true })

        val engTrueHdPlusLabelCommentary = listOf(
            audioTrack("eng", supported = false),
            audioTrack("eng", supported = true, label = "Director's Commentary")
        )
        assertNotNull(unsupportedMediaReason(video, engTrueHdPlusLabelCommentary, emptySet()) { true })

        val engTrueHdPlusEngAc3 = listOf(
            audioTrack("eng", supported = false),
            audioTrack("eng", supported = true)
        )
        assertNull(unsupportedMediaReason(video, engTrueHdPlusEngAc3, emptySet()) { true })

        val jpnTrueHdPlusEngDub = listOf(
            audioTrack("jpn", supported = false),
            audioTrack("eng", supported = true)
        )
        assertNotNull(unsupportedMediaReason(video, jpnTrueHdPlusEngDub, setOf("ja")) { true })
        assertNull(unsupportedMediaReason(video, jpnTrueHdPlusEngDub, emptySet()) { true })

        val jpnOnlyAc3 = listOf(audioTrack("jpn", supported = true))
        assertNull(unsupportedMediaReason(video, jpnOnlyAc3, emptySet()) { true })

        val dtsOnly = listOf(audioTrack("eng", supported = false))
        assertEquals("no supported audio decoder", unsupportedMediaReason(video, dtsOnly, emptySet()) { true })
    }
}
