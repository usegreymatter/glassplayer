package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.hub.versions.VersionTestFixtures.vi
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** tv4 polish r4: the "Simple view" chevron follows the reading direction; the Arabic separator never reads as a zero. */
class ArabicSeparatorAndChevronTest {
    private fun source(relative: String): String =
        listOf(File("src/main/java/com/glassplayer/tv/$relative"), File("app/src/main/java/com/glassplayer/tv/$relative"))
            .firstOrNull { it.exists() }?.readText() ?: error("Could not locate $relative")

    /** Dot-like glyphs that sit next to an Arabic-Indic digit and read as part of the number (zero is a dot: U+0660). */
    private val digitLookalikes =
        "\u00B7\u2022\u2024\u2027\u2219\u22C5\u2981\u25CF\u25E6\u2E31\u0387\u30FB\uFF65\u002E\u066B\u066C\u0660\u06F0"

    // ---- RTL back chevron ----

    @Test
    fun englishBackChevronStaysTheLeftGuillemet() {
        assertEquals("\u2039", VersionsText.backChevron(LabelLang.EN))
    }

    @Test
    fun arabicBackChevronPointsRight() {
        assertEquals("\u203A", VersionsText.backChevron(LabelLang.AR))
    }

    @Test
    fun simpleViewChipAsksTheLanguageAwareChevron() {
        val views = source("hub/versions/VersionsRowViews.kt")
        assertTrue(views.contains("VersionsText.backChevron(panel.env.lang)"))
        assertFalse(views.contains("VersionsText.BACK_CHEVRON +"))
    }

    // ---- Arabic list separator ----

    @Test
    fun englishSeparatorIsByteIdenticalToTheOldLiteral() {
        assertEquals(" \u00B7 ", listSeparator(LabelLang.EN))
        assertArrayEquals(" \u00B7 ".toByteArray(Charsets.UTF_8), listSeparator(LabelLang.EN).toByteArray(Charsets.UTF_8))
    }

    @Test
    fun arabicSeparatorHasNoMiddleDot() {
        assertFalse(listSeparator(LabelLang.AR).contains('\u00B7'))
    }

    @Test
    fun arabicSeparatorIsNotAnythingThatLooksLikeADigit() {
        val visible = listSeparator(LabelLang.AR).trim()
        assertTrue("separator needs a visible mark", visible.isNotEmpty())
        for (c in visible) {
            assertFalse("U+%04X is digit-like".format(c.code), c in digitLookalikes)
            assertFalse("U+%04X is a digit".format(c.code), Character.isDigit(c))
            assertFalse("U+%04X is a letter".format(c.code), Character.isLetter(c))
        }
    }

    @Test
    fun arabicSeparatorKeepsItsSpacesSoPartsDoNotRunTogether() {
        val sep = listSeparator(LabelLang.AR)
        assertTrue(sep.first().isWhitespace() && sep.last().isWhitespace())
    }

    @Test
    fun joinedArabicMetaLineHasNoMiddleDotNextToTheDigits() {
        val sep = listSeparator(LabelLang.AR)
        val line = "كوميديا" + sep + "أفلام" + sep + "٢٤ عنوانًا"
        assertFalse(line.contains('\u00B7'))
        assertFalse(joinMeta(listOf("كوميديا", "أفلام", "٢٤ عنوانًا"), LabelLang.AR).contains('\u00B7'))
    }

    @Test
    fun joinedEnglishMetaLineIsUnchanged() {
        assertEquals("Comedy \u00B7 Movies \u00B7 24 titles", joinMeta(listOf("Comedy", "Movies", "24 titles"), LabelLang.EN))
        assertEquals("Comedy", joinMeta(listOf("Comedy"), LabelLang.EN))
    }

    @Test
    fun versionsHeaderSummaryUsesTheLanguageSeparator() {
        val items = listOf(vi("a"), vi("b"))
        assertEquals("2 versions \u00B7 2 ready to play", VersionsText.headerSummary(items, LabelLang.EN))
        assertFalse(VersionsText.headerSummary(items, LabelLang.AR).contains('\u00B7'))
    }

    @Test
    fun searchCountLineAndVersionsSummaryNoLongerHardCodeTheDot() {
        val results = source("hub/ui/SearchResults.kt")
        val heading = results.substringAfter("fun searchHeading(").substringBefore("\n}\n")
        assertFalse(heading.contains(" \u00B7 "))
        assertTrue(heading.contains("joinMeta("))
        val text = source("hub/versions/VersionsText.kt")
        val summary = text.substringAfter("fun headerSummary(").substringBefore("\n    }\n")
        assertFalse(summary.contains(" \u00B7 "))
        assertTrue(summary.contains("joinMeta("))
    }
}
