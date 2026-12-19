package com.glassplayer.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Every translatable string exists in English and Arabic, with the same placeholders. */
class StringParityTest {
    private val english = strings("values")
    private val arabic = strings("values-ar")
    private val placeholder = Regex("%(\\d+\\$)?[a-zA-Z]")

    private fun strings(folder: String): Map<String, String> {
        val file = File("src/main/res/$folder/strings.xml")
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string")
        return (0 until nodes.length)
            .map { nodes.item(it) as Element }
            .filter { it.getAttribute("translatable") != "false" }
            .associate { it.getAttribute("name") to it.textContent.trim() }
    }

    @Test
    fun bothLanguagesHaveTheSameKeys() {
        assertTrue(english.isNotEmpty())
        assertEquals("missing from Arabic", emptySet<String>(), english.keys - arabic.keys)
        assertEquals("missing from English", emptySet<String>(), arabic.keys - english.keys)
    }

    @Test
    fun noValueIsEmpty() {
        val empty = (english.filterValues { it.isEmpty() }.keys) + (arabic.filterValues { it.isEmpty() }.keys)
        assertEquals(emptySet<String>(), empty)
    }

    @Test
    fun placeholdersMatch() {
        fun of(text: String) = placeholder.findAll(text.replace("%%", "")).map { it.value }.sorted().toList()
        english.forEach { (name, text) -> assertEquals(name, of(text), of(arabic.getValue(name))) }
    }
}
