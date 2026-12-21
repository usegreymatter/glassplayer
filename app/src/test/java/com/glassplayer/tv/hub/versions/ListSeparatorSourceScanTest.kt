package com.glassplayer.tv.hub.versions

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * tv4 polish r4 (items 5-7): no Kotlin source hard-codes the middle dot U+00B7 as a list separator. Everything that can
 * render in Arabic goes through [listSeparator] / [joinMeta] / listSeparatorFor; the only literals left are the ones
 * allowlisted below, each with the reason it never reaches an Arabic reader (English-only text, logs, file contents).
 */
class ListSeparatorSourceScanTest {
    private fun mainRoot(): File =
        listOf(File("src/main/java"), File("app/src/main/java")).firstOrNull { it.isDirectory } ?: error("Could not locate src/main/java")

    /** "path under com/glassplayer/tv::snippet of the line" -> reason. A stale entry (no matching line) fails too. */
    private val allowlist: Map<String, String> = mapOf(
        "hub/versions/VersionLabels.kt::\"\\u00B7\"" to
            "the helper itself: the English branch of listSeparator",
        "MinimalGlassOverlay.kt::.joinToString(\" · \")" to
            "Stream Stats debug panel: Latin technical tokens (codec, Mbps, drops, engine:decoder), Western digits",
        "FrameRateHud.kt::\$content · \$tv" to
            "frame-rate HUD line: Latin 'TV'/'Hz' with Western digits, an LTR technical run (Stream Stats)",
        "hub/data/PlaybackBadges.kt::\$content · TV" to
            "frame-rate badge: same Latin 'TV'/'Hz' technical run; the 'content' word is a localized template",
        "PlayerText.kt::badgeInSync: String = " to
            "English default of the word pack; Arabic comes from R.string.player_badge_output_in_sync in values-ar",
        "PlayerText.kt::leftEnds: String = " to
            "English default of the word pack; Arabic comes from the values-ar string",
        "FrameRatePolicy.kt::ON(\"on\", \"On · " to
            "English fallback key of the override enum; the screen shows R.string.player_value_frame_rate_on (values-ar fixed)",
        "hub/versions/SwitchableMapping.kt::s.title.replace(" to
            "joins the lines of a scraper stream title (Latin release text), not a localized meta line",
        "hub/voice/OpenAiVoiceClient.kt::appendLine(\"- curated_list:" to
            "English system prompt sent to the model, never rendered",
        "hub/voice/VoiceSessionController.kt::tags.joinToString(" to
            "disambiguation prompt handed to the model/voice layer (year + animated tag), not a meta line on screen",
        "hub/data/LanToolPages.kt::' · ★ '" to
            "phone web page JavaScript (year, star rating, n/total counter in Western digits), not the TV UI",
        "hub/data/FlightRecorder.kt::Flight Recorder (100% Local" to
            "header of the exported English diagnostics log file",
        "hub/data/SubtitleDownloadClient.kt::\"Exact Sync · " to
            "release label: English tag + raw Latin release filename",
        "hub/data/StreamRanker.kt::joinToString(\" · \")" to
            "English-only audio badge text of the ranker (\"Cinema Surround (Dolby Atmos) · Same cut\")",
        "hub/data/SpokenQueryHeuristics.kt::.joinToString(\" · \")" to
            "English-only genre heading built from English genre names (\"Horror · Movies · 1990s\")",
        "hub/data/ReleaseFilenameParser.kt::.joinToString(\" · \")" to
            "English-only quality badge text built from Latin release tokens",
        "hub/data/RealDebridClient.kt::Checking stream" to
            "English progress log passed to onProgress (diagnostic text)"
    )

    private fun stripTrailingComment(line: String): String {
        var quotes = 0
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (c == '\\') { i += 2; continue }
            if (c == '"') quotes++
            if (c == '/' && i + 1 < line.length && line[i + 1] == '/' && quotes % 2 == 0 && (i == 0 || line[i - 1] != ':')) {
                return line.substring(0, i)
            }
            i++
        }
        return line
    }

    private fun isCommentLine(trimmed: String): Boolean =
        trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")

    private fun hasDot(code: String): Boolean =
        code.contains('\u00B7') || code.contains("\\u00B7", ignoreCase = true)

    private data class Hit(val rel: String, val line: Int, val code: String)

    private fun scan(): List<Hit> {
        val root = File(mainRoot(), "com/glassplayer/tv")
        val hits = mutableListOf<Hit>()
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.forEach { file ->
            val rel = file.relativeTo(root).invariantSeparatorsPath
            var inBlock = false
            file.readLines().forEachIndexed { index, raw ->
                val trimmed = raw.trim()
                if (inBlock) {
                    if (trimmed.contains("*/")) inBlock = false
                    return@forEachIndexed
                }
                if (trimmed.startsWith("/*")) {
                    if (!trimmed.contains("*/")) inBlock = true
                    return@forEachIndexed
                }
                if (isCommentLine(trimmed)) return@forEachIndexed
                val code = stripTrailingComment(raw)
                if (hasDot(code)) hits += Hit(rel, index + 1, code.trim())
            }
        }
        return hits
    }

    private fun allowed(hit: Hit): Boolean =
        allowlist.keys.any { key -> key.substringBefore("::") == hit.rel && hit.code.contains(key.substringAfter("::")) }

    @Test
    fun noKotlinListSeparatorBypassesTheHelperUnlessAllowlisted() {
        val offenders = scan().filterNot(::allowed).map { "${it.rel}:${it.line}: ${it.code.take(140)}" }
        assertTrue(
            "Hard-coded U+00B7 in main Kotlin. Route it through listSeparator(lang) / joinMeta(parts, lang) / " +
                "listSeparatorFor(locale), or allowlist it (file::snippet -> reason) when it can never render in Arabic:\n" +
                offenders.joinToString("\n"),
            offenders.isEmpty()
        )
    }

    @Test
    fun everyAllowlistEntryStillMatchesALineAndStatesAReason() {
        val hits = scan()
        val stale = allowlist.keys.filter { key ->
            hits.none { it.rel == key.substringBefore("::") && it.code.contains(key.substringAfter("::")) }
        }
        assertTrue("Stale allowlist entries (the line is gone or routed): $stale", stale.isEmpty())
        assertTrue(allowlist.values.all { it.isNotBlank() })
    }
}
