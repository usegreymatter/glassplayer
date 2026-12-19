package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BidiStripTest {
    @Test
    fun leadingIsolatesAreIgnored() {
        assertTrue("\u2068Disney+\u2069 · أفلام".headingStartsWith("Disney+"))
        assertTrue("\u2066\u2068netflix\u2069\u2069".headingStartsWith("Netflix"))
        assertTrue("Drama · Movies".headingStartsWith("Drama"))
    }

    @Test
    fun aChipLabelCarryingItsOwnIsolatesOrSpacesStillMatches() {
        assertTrue("\u2068Disney+\u2069 · أفلام".headingStartsWith("\u2068Disney+\u2069"))
        assertTrue("Drama · Movies".headingStartsWith(" Drama "))
    }

    @Test
    fun otherLabelsDoNotMatch() {
        assertFalse("\u2068Disney+\u2069 · أفلام".headingStartsWith("Netflix"))
        assertFalse("Top \u2068Drama\u2069".headingStartsWith("Drama"))
    }

    @Test
    fun arabicSearchHeadingsIsolateTheLabelAndStillMatchTheChip() {
        val xml = listOf("src/main/res", "app/src/main/res")
            .map { File("$it/values-ar/strings_d6_home.xml") }.first { it.exists() }.readText()
        for (name in listOf("home_search_heading_movies", "home_search_heading_tv")) {
            val raw = Regex("""name="$name">([^<]*)<""").find(xml)!!.groupValues[1]
            val heading = raw.replace("\\u2068", "\u2068").replace("\\u2069", "\u2069")
                .replace("%1\$s", "Disney+")
            assertTrue(name, heading.startsWith("\u2068Disney+\u2069"))
            assertTrue(name, heading.headingStartsWith("Disney+"))
        }
    }
}
