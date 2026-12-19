package com.glassplayer.tv.hub.data

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class D10SmallFixesTest {

    private fun source(rel: String): String =
        listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.isFile }.readText()

    /** Android's optString returns "null" for JSON null; the JVM org.json does not, hence the source check too. */
    @Test
    fun jsonNullOriginalLanguageIsEmpty() {
        assertEquals("", originalLanguageOf(JSONObject("""{"original_language":null}""")))
        assertEquals("", originalLanguageOf(JSONObject("{}")))
        assertEquals("ar", originalLanguageOf(JSONObject("""{"original_language":"ar"}""")))
        listOf("TmdbClient.kt", "TmdbLocalization.kt").forEach { name ->
            val src = source("java/com/glassplayer/tv/hub/data/$name")
            assertTrue(name, !src.contains("originalLanguage = obj.optString("))
        }
    }

    @Test
    fun unchosenAudioLanguageFollowsTheUiAndAChoiceWins() {
        assertEquals("ar", resolveAudioLang(null, "ar"))
        assertEquals("en", resolveAudioLang("en", "ar"))
        assertEquals("fr", resolveAudioLang("fr", "en"))
        assertEquals("en", resolveAudioLang(null, ""))
        val store = source("java/com/glassplayer/tv/hub/data/SecureKeyStore.kt")
        assertTrue(store.contains("resolveAudioLang(storedPreferredAudioLang(), uiLanguage())"))
    }

    @Test
    fun rewordedStrings() {
        fun string(dir: String, file: String, name: String) =
            source("res/$dir/$file").substringAfter("name=\"$name\">").substringBefore("</string>")
        assertTrue(string("values", "strings_d6_settings.xml", "settings_family_sub").contains("mute swearing using subtitles"))
        assertTrue(string("values-ar", "strings_d6_settings.xml", "settings_family_sub").contains("اكتم الشتائم اعتمادًا على الترجمة"))
        val dual = string("values-ar", "strings_d6_player.xml", "player_dual_stream")
        assertTrue(dual, dual.startsWith("مزامنة الصوت البديل") && dual.contains("%1\$s"))
    }
}
