package com.glassplayer.tv

import com.glassplayer.tv.hub.voice.VoiceWords
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class D6R4WordingTest {
    private fun strings(dir: String): Map<String, String> {
        val file = listOf(File("src/main/res/$dir"), File("app/src/main/res/$dir"))
            .first { it.isDirectory }.resolve("strings_d6_r4.xml")
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }
            .associate { it.getAttribute("name") to it.textContent }
    }

    /** Resolves the Android escapes these files use. */
    private fun unescape(raw: String): String = raw.removeSurrounding("\"")
        .replace("\\u2066", "\u2066").replace("\\u2068", "\u2068").replace("\\u2069", "\u2069")
        .replace("\\'", "'").replace("\\\"", "\"")

    @Test
    fun arabicKeepsEveryLatinTokenIsolated() {
        val isolated = Regex("[\u2066\u2068][^\u2069]*\u2069")
        val format = Regex("""%\d\$[sd]""")
        val loose = strings("values-ar").filterValues { raw ->
            unescape(raw).replace(isolated, "").replace(format, "").any { it in 'A'..'Z' || it in 'a'..'z' }
        }
        assertEquals(emptyMap<String, String>(), loose)
    }

    @Test
    fun voiceDefaultsMatchTheEnglishResources() {
        val en = strings("values").mapValues { unescape(it.value) }
        fun res(key: String, arg: Any) = en.getValue(key).replace("%1\$s", "$arg").replace("%1\$d", "$arg")
        val words = VoiceWords()

        assertEquals(en["voice_bad_choice"], words.badChoice)
        assertEquals(en["voice_heard_nothing"], words.heardNothing)
        assertEquals(en["voice_control_hint"], words.controlHint)
        assertEquals(en["voice_what_to_play"], words.whatToPlay)
        assertEquals(en["voice_scene_needs_movie"], words.sceneNeedsMovie)
        assertEquals(en["voice_recap_which"], words.recapWhich)
        assertEquals(en["voice_ask_needs_movie"], words.askNeedsMovie)
        assertEquals(en["voice_replay_needs_video"], words.replayNeedsVideo)
        assertEquals(en["voice_animated"], words.animated)
        assertEquals(res("voice_not_found", "Dune"), words.notFound("Dune"))
        assertEquals(res("voice_which_one", 3), words.whichOne(3))
        assertEquals(res("voice_recap_failed", "Dune"), words.recapFailed("Dune"))
        assertEquals(res("voice_answer_failed", "Dune"), words.answerFailed("Dune"))
    }

    @Test
    fun voiceCandidatesAreIsolatedOneByOne() {
        assertFalse(strings("values-ar").getValue("voice_multiple_matches").contains("\\u2068%2\$s"))
        val source = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
            .resolve("com/glassplayer/tv/hub/ui/VoiceWordsRes.kt").readText()
        assertTrue(source.contains("""{ "\u2068${'$'}it\u2069" }"""))
    }

    @Test
    fun providerNamesShownToTheUserGoThroughTheLocalisedHelper() {
        val source = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
            .resolve("com/glassplayer/tv/hub/ui/HubViewModelVoiceAndAi.kt").readText()
        assertFalse(source.contains("provider?.displayName"))
        assertTrue(source.contains("providerName(it)"))
    }
}
