package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source guard for the ONE age-gate choke point (`policy/ViewerAdmit.kt` `admit(...)`).
 * Root cause of the Kids-leak class: view-model code stored title lists into state straight from a fetch, and each
 * path had to remember its own filter. Invariant: every assignment that stores a list/map of MediaItemMeta (or a
 * single hero) into view-model state must be admitted in the same statement, or be a documented non-store.
 *
 * Scans the HubViewModel files in hub/ui/ and all .kt files in hub/home/. A flagged statement is fine only if one of:
 *  1. its right-hand side contains `admit(`;
 *  2. its right-hand side is a bare reset (emptyList() / emptyMap() / emptySet() / null, or MutableStateFlow(emptyList()));
 *  3. its right-hand side uses a local `val x = ... admit(` defined within the previous [LOOKBACK] lines;
 *  4. it matches an entry of [ALLOW] (each with the reason it is already-admitted / not a store).
 *
 * Fail-before proof: [flagsTheViolatingSnippet] feeds a snippet that stores raw data (the old pre-fix shape of
 * loadMoreTrending / publishHomeDeck) and asserts it IS flagged; [passesTheCompliantSnippet] asserts the admitted
 * shape passes. Reverting any fix in the scanned files makes [scannedSourcesStoreOnlyAdmittedLists] fail.
 */
class AdmitSourceGuardTest {
    private class Allow(val file: String, val rhs: Regex, val reason: String)

    private val ALLOW = listOf(
        Allow("HubViewModelHomeRows.kt", Regex("""^home\.(trendingMovies|trendingShows)$"""),
            "HomeInputs ctor: reads the already-admitted state back, no new data enters"),
        Allow("HubViewModelHomeRows.kt", Regex("""^known$"""),
            "knownMeta map is built from the admit()-ted catalog in buildHomeInputs"),
        Allow("HubViewModel.kt", Regex("""^(filtered(Movies|Shows|Picks)|nextHero)$"""),
            "hideFromDiscovery: strict subsets (filterNot hidden) of already-admitted state"),
        Allow("HubViewModel.kt", Regex("""^current\.copy\(logoPath = logoPath\)$"""),
            "hero logo update: copy of the already-admitted hero, same title"),
        Allow("HubViewModel.kt", Regex("""^newHero$"""),
            "setProviderMediaType: picks the first of already-admitted trending lists / current hero")
    )

    private val storeTargets = Regex(
        """(?<![\w])(trendingMovies|trendingShows|spatialDeckItems|providerPicks|heroMeta|recommendations|knownMeta|_tasteDnaItems\.value|_tasteDnaItems)\s*=(?![=>])"""
    )
    private val resetRhs = Regex("""^(emptyList\(\)|emptyMap\(\)|emptySet\(\)|null)[,)]?$""")

    private fun scan(fileName: String, text: String): List<String> {
        val lines = text.lines()
        val out = ArrayList<String>()
        lines.forEachIndexed { i, raw ->
            val t = raw.trim()
            if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*") || t.startsWith("import ")) return@forEachIndexed
            val m = storeTargets.find(t) ?: return@forEachIndexed
            var rhs = t.substring(m.range.last + 1).trim()
            var j = i
            while (Regex("""(\+|\?:|\(|\.|&&|\|\|)$""").containsMatchIn(rhs) && j + 1 < lines.size) { j++; rhs += " " + lines[j].trim() }
            rhs = cutAtStatementEnd(rhs)
            val bare = rhs
            val ok = "admit(" in rhs ||
                resetRhs.matches(bare) ||
                (rhs.startsWith("MutableStateFlow") && rhs.endsWith("(emptyList())")) ||
                usesAdmittedLocal(rhs, lines, i) ||
                ALLOW.any { it.file == fileName && it.rhs.containsMatchIn(rhs) }
            if (!ok) out += "$fileName:${i + 1}: ${t.take(120)}"
        }
        return out
    }

    /** The assigned expression only: stops at a top-level ',' (next named arg) or an unbalanced closer. */
    private fun cutAtStatementEnd(s: String): String {
        var depth = 0
        for ((idx, c) in s.withIndex()) {
            when (c) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> { if (depth == 0) return s.substring(0, idx).trim(); depth-- }
                ',' -> if (depth == 0) return s.substring(0, idx).trim()
            }
        }
        return s.trim()
    }

    private fun usesAdmittedLocal(rhs: String, lines: List<String>, at: Int): Boolean {
        val tokens = Regex("""[A-Za-z_]\w*""").findAll(rhs).map { it.value }.toSet()
        val from = (at - LOOKBACK).coerceAtLeast(0)
        return tokens.any { tok ->
            (from until at).any { k ->
                Regex("""\bval\s+$tok\b""").containsMatchIn(lines[k]) &&
                    lines.subList(k, (k + 4).coerceAtMost(lines.size)).any { "admit(" in it }
            }
        }
    }

    private fun root(relative: String): File =
        listOf(File("src/main/$relative"), File("app/src/main/$relative")).firstOrNull { it.exists() }
            ?: error("Could not locate $relative from ${File(".").absolutePath}")

    @Test
    fun scannedSourcesStoreOnlyAdmittedLists() {
        val files = root("java/com/glassplayer/tv/hub/ui").listFiles { f -> f.name.startsWith("HubViewModel") && f.name.endsWith(".kt") }!!.toList() +
            root("java/com/glassplayer/tv/hub/home").listFiles { f -> f.name.endsWith(".kt") }!!.toList()
        assertTrue("scanned too few files: ${files.map { it.name }}", files.size >= 6)
        val violations = files.flatMap { scan(it.name, it.readText()) }
        assertEquals("un-admitted stores of MediaItemMeta into state (use policy.admit(...)):\n" + violations.joinToString("\n"),
            emptyList<String>(), violations)
    }

    @Test
    fun flagsTheViolatingSnippet() {
        // The pre-fix shapes: raw fetch stored straight into state.
        val bad = """
            val more = tmdbClient.trending("movie", "week", 2, kidsMode = isKids)
            _homeState.update { state -> state.copy(trendingMovies = state.trendingMovies + more) }
            _homeState.update { it.copy(spatialDeckItems = it.spatialDeckItems + (key to items)) }
            _tasteDnaItems.value = resolved
        """.trimIndent()
        assertEquals(3, scan("Fake.kt", bad).size)
    }

    @Test
    fun passesTheCompliantSnippet() {
        val good = """
            val merged = admit((state.trendingMovies + more).distinctBy { it.tmdbId }, profile, AdmitSource.CAPPED)
            _homeState.update { state -> state.copy(trendingMovies = merged) }
            val admitted = admit(items, profile, deckAdmitSource(key, hasKey))
            _homeState.update { it.copy(spatialDeckItems = it.spatialDeckItems + (key to admitted)) }
            _tasteDnaItems.value = admit(resolved, profile, AdmitSource.RAW)
            _homeState.update { it.copy(providerPicks = emptyList(), isLoadingProvider = false) }
            _tasteDnaItems.value = emptyList()
        """.trimIndent()
        assertEquals(emptyList<String>(), scan("Fake.kt", good))
    }

    private companion object {
        const val LOOKBACK = 25
    }
}
