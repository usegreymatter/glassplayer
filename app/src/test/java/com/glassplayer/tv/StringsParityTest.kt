package com.glassplayer.tv

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Every translatable string and plural in values/ has Arabic, and no locale declares a name twice. */
class StringsParityTest {
    private fun res(): File =
        listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

    /** "string/name" or "plurals/name" for each entry in every XML file of [dir], repeats included. */
    private fun entries(dir: String): List<String> =
        File(res(), dir).listFiles { f -> f.extension == "xml" }.orEmpty().sortedBy { it.name }.flatMap { file ->
            val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement.childNodes
            (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }
                .filter { it.tagName == "string" || it.tagName == "plurals" }
                .filter { it.getAttribute("translatable") != "false" }
                .map { "${it.tagName}/${it.getAttribute("name")}" }
        }

    @Test
    fun everyEnglishStringHasArabic() {
        val english = entries("values")
        assertTrue("parsed too few strings: ${english.size}", english.size > 500)
        val missing = english.toSet() - entries("values-ar").toSet()
        assertEquals("missing in values-ar:\n" + missing.sorted().joinToString("\n"), emptySet<String>(), missing)
    }

    @Test
    fun noNameIsDeclaredTwiceAcrossFiles() {
        for (dir in listOf("values", "values-ar")) {
            val repeated = entries(dir).groupBy { it }.filterValues { it.size > 1 }.keys.sorted()
            assertEquals("$dir declares these twice", emptyList<String>(), repeated)
        }
    }
}
