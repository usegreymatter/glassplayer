package com.glassplayer.tv.hub.versions

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** tv4 r6: counts on the detail/versions surface are Western digits (LRI-isolated in Arabic), never Arabic-Indic. */
class CountNumeralsTest {
    private fun isArabicIndic(c: Char) = c in '\u0660'..'\u0669' || c in '\u06F0'..'\u06F9'

    private fun resDir(): File =
        listOf(File("src/main/res"), File("app/src/main/res")).firstOrNull { it.isDirectory } ?: error("Could not locate src/main/res")

    private fun digits(s: String) = s.filter { it.isDigit() && !isArabicIndic(it) }

    @Test
    fun arabicCountIsWesternAndIsolated() {
        val text = VersionLabels.countText(12, LabelLang.AR)
        assertTrue(text.contains("12"))
        assertFalse(text.any { isArabicIndic(it) })
        assertEquals("\u206612\u2069", text)
    }

    @Test
    fun englishCountIsPlain() {
        assertEquals("12", VersionLabels.countText(12, LabelLang.EN))
    }

    @Test
    fun versionsCountStringTakesAStringNotAnInteger() {
        for (dir in listOf("values", "values-ar")) {
            val xml = File(resDir(), "$dir/strings_d6_detail.xml").readText()
            val line = xml.lines().first { it.contains("name=\"detail_versions_count\"") }
            assertTrue("$dir: $line", line.contains("%1\$s"))
            assertFalse("$dir: $line", line.contains("%1\$d"))
        }
    }

    @Test
    fun pillCountMatchesThePanelCopiesLabelDigits() {
        val pill = VersionLabels.countText(12, LabelLang.AR)
        val panel = VersionLabels.copiesLabel(12, LabelLang.AR)
        assertEquals("12", digits(pill))
        assertEquals(digits(pill), digits(panel))
        assertFalse(panel.any { isArabicIndic(it) })
    }
}
