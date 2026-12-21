package com.glassplayer.tv.hub.versions

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * tv4 polish r4 (items 5-7): an Arabic string never carries the middle dot U+00B7. Next to Arabic-Indic digits it reads as
 * part of the number ("٢٤٠"); the Arabic comma from [listSeparator] is the one separator Arabic uses.
 */
class ArabicResourceSeparatorTest {
    private val middleDot = '\u00B7'

    /** "values-ar/strings_x.xml:string_or_plural_name" -> why the dot stays. Empty: nothing needs it. */
    private val allowlist: Map<String, String> = emptyMap()

    private fun resDir(): File =
        listOf(File("src/main/res"), File("app/src/main/res")).firstOrNull { it.isDirectory } ?: error("Could not locate src/main/res")

    private fun arabicFiles(): List<File> =
        resDir().listFiles { f -> f.isDirectory && f.name.startsWith("values-ar") }.orEmpty()
            .flatMap { dir -> dir.listFiles { f -> f.isFile && f.extension == "xml" }.orEmpty().toList() }
            .sortedBy { it.path }

    private val resourceName = Regex("""<(?:string|plurals|string-array)\s+name="([^"]+)"""")
    private val dotForms = listOf("\u00B7", "\\u00B7", "\\u00b7", "&#183;", "&#xB7;", "&#xb7;", "&middot;")

    @Test
    fun arabicStringsNeverUseTheMiddleDot() {
        val files = arabicFiles()
        assertTrue("no values-ar*/*.xml found", files.isNotEmpty())
        val offenders = mutableListOf<String>()
        for (file in files) {
            var current = "?"
            file.readLines().forEachIndexed { index, line ->
                resourceName.find(line)?.let { current = it.groupValues[1] }
                if (dotForms.any { line.contains(it) }) {
                    val key = "${file.parentFile.name}/${file.name}:$current"
                    if (key !in allowlist) offenders += "$key (line ${index + 1})"
                }
            }
        }
        assertTrue(
            "U+00B7 in Arabic resources; use the Arabic separator \" \u060C \" (listSeparator(LabelLang.AR)), or allowlist with a reason:\n" +
                offenders.joinToString("\n"),
            offenders.isEmpty()
        )
    }

    @Test
    fun allowlistEntriesNeedAReason() {
        assertTrue(allowlist.values.all { it.isNotBlank() })
    }

    @Test
    fun theSearchHeadingAndPlayerHintUseTheHelperSeparator() {
        val sep = listSeparator(LabelLang.AR)
        assertFalse(sep.contains(middleDot))
        val home = File(resDir(), "values-ar/strings_d6_home.xml").readText()
        val player = File(resDir(), "values-ar/strings_d6_player.xml").readText()
        for (name in listOf("home_search_heading_movies", "home_search_heading_tv")) {
            val line = home.lines().first { it.contains("name=\"$name\"") }
            assertTrue("$name keeps the Arabic separator: $line", line.contains(sep))
        }
        val hintItems = player.substringAfter("<plurals name=\"player_online_results\">").substringBefore("</plurals>")
            .lines().filter { it.contains("<item") }
        assertTrue(hintItems.size == 6)
        assertTrue(hintItems.all { it.contains(sep) })
    }
}
