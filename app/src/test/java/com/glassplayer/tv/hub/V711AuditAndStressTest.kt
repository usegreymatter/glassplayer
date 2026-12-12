package com.glassplayer.tv.hub

import com.glassplayer.tv.MediaTrack
import com.glassplayer.tv.PlayerPrefs
import com.glassplayer.tv.canonicalPreferredAudioLang
import com.glassplayer.tv.canonicalPreferredSubtitleLang
import com.glassplayer.tv.hub.data.FamilySkipEngine
import com.glassplayer.tv.hub.data.FamilySkipRange
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.SkipAction
import com.glassplayer.tv.hub.data.SkipCategory
import com.glassplayer.tv.matchAudioTrackForLanguage
import com.glassplayer.tv.matchSubtitleTrackForLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V711AuditAndStressTest {

    // -------------------------------------------------------------------------
    // 1. Settings-Wiring & Architecture Invariant Guards
    // -------------------------------------------------------------------------

    @Test
    fun playerPrefs_constantsMatchV711Contract() {
        assertEquals(listOf(0, 16, 28), PlayerPrefs.TV_SAFE_AREA_OPTIONS)
        assertEquals("orig", PlayerPrefs.DEFAULT_AUDIO_LANG)
        assertEquals("en", PlayerPrefs.DEFAULT_SUBTITLE_LANG)
        assertTrue(PlayerPrefs.AUDIO_LANGUAGE_CODES.containsAll(setOf("orig", "en", "ar", "es", "fr")))
        assertTrue(PlayerPrefs.SUBTITLE_LANGUAGE_CODES.containsAll(setOf("off", "en", "ar", "es", "fr", "de", "tr", "hi")))
        assertEquals(15, PlayerPrefs.MIN_PANIC_SKIP_SECONDS)
        assertEquals(120, PlayerPrefs.MAX_PANIC_SKIP_SECONDS)
        assertEquals(45, PlayerPrefs.DEFAULT_PANIC_SKIP_SECONDS)
    }

    @Test
    fun sourceWiringGuard_v711SettingsAreWiredEndToEnd() {
        val srcRoot = listOf(
            File("src/main/java/com/glassplayer/tv"),
            File("app/src/main/java/com/glassplayer/tv")
        ).firstOrNull { it.exists() && it.isDirectory }
        assertNotNull("Expected main Kotlin source directory to exist", srcRoot)
        val root = srcRoot!!

        fun readSrc(relPath: String): String {
            val file = File(root, relPath)
            assertTrue("Missing expected source file: $relPath", file.exists())
            return file.readText(Charsets.UTF_8)
        }

        val settingsSrc = readSrc("hub/ui/HubSettingsScreen.kt") + "\n" +
            readSrc("hub/ui/HubSettingsPlaybackPane.kt")
        val navHostSrc = readSrc("hub/ui/GlassHubNavHost.kt")
        val mainActivitySrc = readSrc("MainActivity.kt")
        val overlaySrc = readSrc("MinimalGlassOverlay.kt")
        val runtimeEffectsSrc = readSrc("PlayerRuntimeEffects.kt")
        val lanServerSrc = readSrc("hub/data/LanConfigServer.kt")

        // tvSafeAreaDp wired end-to-end: Settings -> NavHost & MainActivity -> MinimalGlassOverlay
        assertTrue(settingsSrc.contains("tvSafeAreaDp"))
        assertTrue(navHostSrc.contains("tvSafeAreaDp"))
        assertTrue(mainActivitySrc.contains("tvSafeAreaDp"))
        assertTrue(overlaySrc.contains("tvSafeAreaDp"))

        // preferredAudioLanguage wired end-to-end: Settings -> MainActivity & PlayerRuntimeEffects
        assertTrue(settingsSrc.contains("preferredAudioLanguage"))
        assertTrue(mainActivitySrc.contains("preferredAudioLanguage"))
        assertTrue(runtimeEffectsSrc.contains("preferredAudioLanguage"))

        // familySkipListUrl wired end-to-end: LanConfigServer <-> Settings -> PlayerRuntimeEffects
        assertTrue(lanServerSrc.contains("validateFamilySkipListUrl"))
        assertTrue(settingsSrc.contains("familySkipListUrl"))
        assertTrue(settingsSrc.contains("bindFamilySkipListStorage"))
        assertTrue(runtimeEffectsSrc.contains("familySkipListUrl"))
        assertTrue(runtimeEffectsSrc.contains("validateFamilySkipListUrl"))

        // New modular files exist (v7.1.1 + v7.3.0)
        assertTrue(File(root, "PlayerSheets.kt").exists())
        assertTrue(File(root, "hub/ui/SpatialCinemaStageHome.kt").exists())
        assertTrue(File(root, "hub/ui/HubViewModelPlayback.kt").exists())
        assertTrue(File(root, "hub/ui/HubViewModelVoiceAndAi.kt").exists())
        assertTrue(File(root, "hub/ui/HubViewModelSocialAndOps.kt").exists())
        assertTrue(File(root, "hub/data/LanConfigHtmlPages.kt").exists())
        assertTrue(File(root, "hub/ui/HubDetailSections.kt").exists())
        assertTrue(File(root, "hub/ui/HubSettingsPlaybackPane.kt").exists())
    }

    // -------------------------------------------------------------------------
    // 2. FamilySkipEngine Stress Tests
    // -------------------------------------------------------------------------

    @Test
    fun familySkipEngine_malformedAndEdgeCaseEdl_neverCrashesAndFiltersBadRows() {
        val malformed = buildString {
            append("\uFEFF") // UTF-8 BOM
            appendLine("# Header comment")
            appendLine("// C++ comment")
            appendLine("; Semicolon comment")
            appendLine("")
            appendLine("   \t   ")
            appendLine("NaN 10.0 0")
            appendLine("10.0 Infinity 0")
            appendLine("-1.0 5.0 0")
            appendLine("50.0 50.0 0")     // zero-length
            appendLine("60.0 40.0 0")     // inverted
            appendLine("10.0 20.0 99")    // invalid action code
            appendLine("10.0 20.0 -1")    // negative action code
            appendLine("only_one_token")
            appendLine("10.0\t20.0")      // missing action
            appendLine("12.5\t\t18.25   0  # Tabbed skip")
            appendLine("3.0 4.5 1 # Early mute")
        }

        val ranges = FamilySkipEngine.parseEdl(malformed)
        assertEquals(2, ranges.size)
        assertEquals(3.0, ranges[0].startSec, 0.001)
        assertEquals(SkipAction.MUTE, ranges[0].action)
        assertEquals("Early mute", ranges[0].label)

        assertEquals(12.5, ranges[1].startSec, 0.001)
        assertEquals(18.25, ranges[1].endSec, 0.001)
        assertEquals(SkipAction.SKIP, ranges[1].action)
        assertEquals("Tabbed skip", ranges[1].label)
    }

    @Test
    fun familySkipEngine_1000LineEdlPerformanceAndLookup() {
        val edl = buildString {
            // Deliberately emit in reverse order to stress sorting
            for (i in 1000 downTo 1) {
                val start = i * 10.0
                val end = start + 3.5
                val action = i % 3
                appendLine("$start $end $action # Scene $i")
            }
        }

        val t0 = System.nanoTime()
        val ranges = FamilySkipEngine.parseEdl(edl)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

        assertEquals(1000, ranges.size)
        assertEquals(10.0, ranges.first().startSec, 0.001)
        assertEquals(10_000.0, ranges.last().startSec, 0.001)
        assertTrue("1000-line EDL parse took ${elapsedMs}ms (expected < 1000ms)", elapsedMs < 1000L)

        val allCats = SkipCategory.values().toSet()
        val hitFirst = FamilySkipEngine.findActiveRange(11.0, ranges, allCats)
        assertNotNull(hitFirst)
        assertEquals("Scene 1", hitFirst?.label)

        val hitMiddle = FamilySkipEngine.findActiveRange(5_001.0, ranges, allCats)
        assertNotNull(hitMiddle)
        assertEquals("Scene 500", hitMiddle?.label)

        val hitLast = FamilySkipEngine.findActiveRange(10_002.0, ranges, allCats)
        assertNotNull(hitLast)
        assertEquals("Scene 1000", hitLast?.label)

        assertNull(FamilySkipEngine.findActiveRange(15.0, ranges, allCats))
    }

    @Test
    fun familySkipEngine_overlappingRanges_respectEnabledCategories() {
        val ranges = listOf(
            FamilySkipRange(100.0, 120.0, SkipCategory.NUDITY, SkipAction.SKIP, "Explicit"),
            FamilySkipRange(105.0, 110.0, SkipCategory.PROFANITY, SkipAction.MUTE, "Profanity")
        )

        val onlyProfanity = FamilySkipEngine.findActiveRange(
            positionSec = 107.0,
            ranges = ranges,
            enabledCategories = setOf(SkipCategory.PROFANITY)
        )
        assertNotNull(onlyProfanity)
        assertEquals(SkipCategory.PROFANITY, onlyProfanity?.category)
        assertEquals(SkipAction.MUTE, onlyProfanity?.action)

        val onlyNudity = FamilySkipEngine.findActiveRange(
            positionSec = 107.0,
            ranges = ranges,
            enabledCategories = setOf(SkipCategory.NUDITY)
        )
        assertNotNull(onlyNudity)
        assertEquals(SkipCategory.NUDITY, onlyNudity?.category)
        assertEquals(SkipAction.SKIP, onlyNudity?.action)

        assertNull(
            FamilySkipEngine.findActiveRange(
                positionSec = 107.0,
                ranges = ranges,
                enabledCategories = emptySet()
            )
        )
    }

    @Test
    fun familySkipEngine_unicodeArabicSrtWithProfanityAndInvertedTimestamps() {
        val srt = """
            1
            00:00:05,000 --> 00:00:08,500
            مرحبا بكم في السينما المنزلية
            Clean Arabic line with zero profanity.

            2
            00:00:12,000 --> 00:00:15,500
            <i>يا إلهي! What the fuck is happening?</i>

            3
            00:00:30,000 --> 00:00:25,000
            Inverted timestamp with shit should be ignored.

            4
            00:00:40.000 --> 00:00:40.000
            Zero-duration cue with bitch should be ignored.

            5
            00:01:02.250 --> 00:01:04.750
            {\an8}That was total bullshit, أليس كذلك؟
        """.trimIndent()

        val ranges = FamilySkipEngine.parseSrtProfanityRanges(srt)
        assertEquals(2, ranges.size)

        assertEquals(12.0, ranges[0].startSec, 0.001)
        assertEquals(15.5, ranges[0].endSec, 0.001)
        assertEquals(SkipCategory.PROFANITY, ranges[0].category)
        assertEquals(SkipAction.MUTE, ranges[0].action)

        assertEquals(62.25, ranges[1].startSec, 0.001)
        assertEquals(64.75, ranges[1].endSec, 0.001)
        assertEquals(SkipCategory.PROFANITY, ranges[1].category)
        assertEquals(SkipAction.MUTE, ranges[1].action)
    }

    // -------------------------------------------------------------------------
    // 3. Skip-List URL HTTPS-Only & SSRF Blocking
    // -------------------------------------------------------------------------

    @Test
    fun validateFamilySkipListUrl_allowsBlankAndPublicHttps() {
        assertEquals("", LanConfigServer.validateFamilySkipListUrl(""))
        assertEquals("", LanConfigServer.validateFamilySkipListUrl("   \t  "))

        val validEdl = "https://raw.githubusercontent.com/example/skip-lists/main/movie.edl"
        assertEquals(validEdl, LanConfigServer.validateFamilySkipListUrl("  $validEdl  "))

        val validJson = "https://cdn.example.org/family/tt1375666.json?v=2"
        assertEquals(validJson, LanConfigServer.validateFamilySkipListUrl(validJson))
    }

    @Test
    fun validateFamilySkipListUrl_blocksNonHttpsAndSsrfTargets() {
        val blocked = listOf(
            "http://example.com/movie.edl",
            "file:///etc/passwd",
            "javascript:alert(1)",
            "ftp://example.com/movie.edl",
            "https://user:pass@example.com/movie.edl",
            "https://localhost/movie.edl",
            "https://localhost:8443/movie.edl",
            "https://nas.local/movie.edl",
            "https://service.internal/movie.edl",
            "https://127.0.0.1/movie.edl",
            "https://10.0.0.5/movie.edl",
            "https://172.16.0.1/movie.edl",
            "https://192.168.1.50/movie.edl",
            "https://169.254.169.254/latest/meta-data/",
            "https://100.64.0.1/movie.edl",
            "https://224.0.0.1/movie.edl",
            "https://0.0.0.0/movie.edl",
            "https://0177.0.0.1/movie.edl",
            "https://0x7f.0.0.1/movie.edl",
            "https://[::1]/movie.edl",
            "https://[fc00::1]/movie.edl",
            "https://[fd12:3456::1]/movie.edl",
            "https://[fe80::1]/movie.edl",
            "https://[::ffff:127.0.0.1]/movie.edl",
            "https://[64:ff9b::10.0.0.1]/movie.edl"
        )

        for (url in blocked) {
            assertNull("Expected skip-list URL to be rejected: $url", LanConfigServer.validateFamilySkipListUrl(url))
        }
    }

    // -------------------------------------------------------------------------
    // 4. Audio & Subtitle Language Normalization and Matching Stress Tests
    // -------------------------------------------------------------------------

    @Test
    fun languageCanonicalization_handlesIsoAliasesAndSpecialSentinels() {
        // Audio
        assertEquals("ar", canonicalPreferredAudioLang("ar"))
        assertEquals("ar", canonicalPreferredAudioLang("ara"))
        assertEquals("ar", canonicalPreferredAudioLang("  ARA "))
        assertEquals("en", canonicalPreferredAudioLang("en"))
        assertEquals("en", canonicalPreferredAudioLang("eng"))
        assertEquals("fr", canonicalPreferredAudioLang("fr"))
        assertEquals("fr", canonicalPreferredAudioLang("fra"))
        assertEquals("fr", canonicalPreferredAudioLang("fre"))
        assertEquals("es", canonicalPreferredAudioLang("spa"))
        assertNull(canonicalPreferredAudioLang("orig"))
        assertNull(canonicalPreferredAudioLang("off"))
        assertNull(canonicalPreferredAudioLang(""))
        assertNull(canonicalPreferredAudioLang(null))

        // Subtitles
        assertEquals("ar", canonicalPreferredSubtitleLang("ar"))
        assertEquals("ar", canonicalPreferredSubtitleLang("ara"))
        assertEquals("en", canonicalPreferredSubtitleLang("eng"))
        assertEquals("fr", canonicalPreferredSubtitleLang("fre"))
        assertEquals("fr", canonicalPreferredSubtitleLang("fra"))
        assertNull(canonicalPreferredSubtitleLang("off"))
        assertNull(canonicalPreferredSubtitleLang("orig"))
        assertNull(canonicalPreferredSubtitleLang("   "))
    }

    @Test
    fun matchAudioTrackForLanguage_matchesAliasesPrefersEmbeddedAndRespectsOrig() {
        val tracks = listOf(
            MediaTrack(id = 1, type = "audio", title = "English Atmos", lang = "eng", codec = "eac3", channels = 6),
            MediaTrack(id = 2, type = "audio", title = "Arabic External", lang = "ara", codec = "aac", channels = 2, external = true),
            MediaTrack(id = 3, type = "audio", title = "Arabic Dub", lang = "ara", codec = "ac3", channels = 6, external = false),
            MediaTrack(id = 4, type = "audio", title = "French TrueHD", lang = "fre", codec = "truehd", channels = 8)
        )

        // Arabic prefers embedded track #3 over external track #2
        assertEquals(3, matchAudioTrackForLanguage(tracks, "ar")?.id)
        assertEquals(3, matchAudioTrackForLanguage(tracks, "ara")?.id)

        // English matches "eng"
        assertEquals(1, matchAudioTrackForLanguage(tracks, "en")?.id)
        assertEquals(1, matchAudioTrackForLanguage(tracks, "eng")?.id)

        // French matches "fre" whether requested as "fr", "fra", or "fre"
        assertEquals(4, matchAudioTrackForLanguage(tracks, "fr")?.id)
        assertEquals(4, matchAudioTrackForLanguage(tracks, "fra")?.id)
        assertEquals(4, matchAudioTrackForLanguage(tracks, "fre")?.id)

        // "orig", blank, or empty list return null
        assertNull(matchAudioTrackForLanguage(tracks, "orig"))
        assertNull(matchAudioTrackForLanguage(tracks, ""))
        assertNull(matchAudioTrackForLanguage(emptyList(), "en"))
    }

    @Test
    fun matchSubtitleTrackForLanguage_matchesAliasesPrefersNonForcedAndRespectsOff() {
        val tracks = listOf(
            MediaTrack(id = 10, type = "sub", title = "English Forced", lang = "eng", codec = "subrip", forced = true),
            MediaTrack(id = 11, type = "sub", title = "English Full", lang = "eng", codec = "subrip", forced = false),
            MediaTrack(id = 12, type = "sub", title = "Arabic", lang = "ara", codec = "subrip", forced = false),
            MediaTrack(id = 13, type = "sub", title = "French Forced Only", lang = "fra", codec = "subrip", forced = true)
        )

        // English prefers non-forced (#11) over forced (#10)
        assertEquals(11, matchSubtitleTrackForLanguage(tracks, "en")?.id)
        assertEquals(11, matchSubtitleTrackForLanguage(tracks, "eng")?.id)

        // Arabic matches "ara"
        assertEquals(12, matchSubtitleTrackForLanguage(tracks, "ar")?.id)

        // French falls back to forced (#13) when no non-forced French track exists
        assertEquals(13, matchSubtitleTrackForLanguage(tracks, "fr")?.id)
        assertEquals(13, matchSubtitleTrackForLanguage(tracks, "fre")?.id)

        // "off", blank, or empty list return null
        assertNull(matchSubtitleTrackForLanguage(tracks, "off"))
        assertNull(matchSubtitleTrackForLanguage(tracks, "  "))
        assertNull(matchSubtitleTrackForLanguage(emptyList(), "ar"))
    }
}
