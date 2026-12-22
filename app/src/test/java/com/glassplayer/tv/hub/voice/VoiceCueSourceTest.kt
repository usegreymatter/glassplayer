package com.glassplayer.tv.hub.voice

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source-scan gates: the mic cue is worded in both languages and speech-to-text outcomes are coded. */
class VoiceCueSourceTest {

    private fun source(rel: String): String =
        listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.isFile }.readText()

    @Test
    fun micCueStringsExistInEnglishAndArabic() {
        for (dir in listOf("values", "values-ar")) {
            val xml = source("res/$dir/strings_d6_home.xml")
            for (name in listOf("home_voice_connecting", "home_voice_speak_now")) {
                assertTrue("$dir is missing $name", xml.contains("<string name=\"$name\">"))
            }
        }
    }

    @Test
    fun speechToTextOutcomesHaveTheirOwnCodes() {
        val src = source("java/com/glassplayer/tv/hub/ui/HubViewModelVoiceAndAi.kt")
        for (code in listOf("stt_failed", "stt_failed_fallback", "blank_transcript")) {
            assertTrue("missing outcome $code", src.contains("\"$code\""))
        }
    }
}
