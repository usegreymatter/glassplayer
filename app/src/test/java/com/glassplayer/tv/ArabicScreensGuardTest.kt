package com.glassplayer.tv

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phone-setup pane, phone QR pop-up and Who's Watching: no hardcoded English, every string key has Arabic. */
class ArabicScreensGuardTest {
    private fun main(rel: String): String =
        listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.exists() }.readText()

    private fun ui(name: String): String = main("java/com/glassplayer/tv/hub/ui/$name")

    private fun region(src: String, from: String, to: String): String {
        val start = src.indexOf(from)
        val end = src.indexOf(to, start + from.length)
        assertTrue("markers $from .. $to", start >= 0 && end > start)
        return src.substring(start, end)
    }

    private fun screens(): Map<String, String> = mapOf(
        "phone pane" to region(ui("HubSettingsScreen.kt"), "private fun SetupQrPane", "private fun ProfilesPinPane"),
        "phone header" to ui("SettingsPhoneHeader.kt"),
        "reset link row" to ui("SettingsPhoneLink.kt"),
        "source chips" to ui("SettingsSourceChips.kt"),
        "QR card" to region(ui("HubTheme.kt"), "fun QrCodeCard", "private fun generateQrImageBitmap"),
        "QR pop-up" to ui("HubTheme.kt").substring(ui("HubTheme.kt").indexOf("fun OrderMagnetQrModal")),
        "who's watching" to ui("HubProfileScreen.kt"),
        "profile tiles" to ui("ProfileTiles.kt"),
        "PIN lockout" to ui("PinLockoutText.kt"),
        "still watching" to main("java/com/glassplayer/tv/StillWatchingCard.kt")
    )

    private fun keys(src: String) = Regex("""R\.string\.(\w+)""").findAll(src).map { it.groupValues[1] }.toSet()

    /** Every string name in every XML file of [dir] (strings live in more than one file), repeats included. */
    private fun defined(dir: String): List<String> =
        listOf(File("src/main/res/$dir"), File("app/src/main/res/$dir")).first { it.isDirectory }
            .listFiles { f -> f.extension == "xml" }.orEmpty().flatMap { file ->
                Regex("""<string name="(\w+)"""").findAll(file.readText()).map { it.groupValues[1] }.toList()
            }

    @Test fun everyKeyUsedByTheseScreens_existsInEnglishAndArabic() {
        // The pane's sidebar title and subtitle live in SettingsSidebar.
        val used = screens().values.flatMap { keys(it) }.toSet() + setOf("settings_cat_phone", "settings_cat_phone_sub")
        assertTrue("scan found too few keys: $used", used.size > 40)
        assertEquals("missing in values", emptySet<String>(), used - defined("values").toSet())
        assertEquals("missing in values-ar", emptySet<String>(), used - defined("values-ar").toSet())
    }

    @Test fun theseScreens_haveNoHardcodedLabels() {
        screens().forEach { (name, raw) ->
            // The brand wordmark is intentionally untranslated; allow only that exact literal, only on Who's Watching.
            val src = if (name == "who's watching") raw.replace("text = \"GLASSPLAYER\"", "text = BRAND") else raw
            assertEquals(name, emptyList<String>(), findLiteralLabels(src) + findPositionalLiterals(src))
        }
        val english = Regex("""(\?:|->|else|\)\s*)\s*"[A-Z][a-z]+ [^"]*"""")
        listOf("phone pane", "QR pop-up", "who's watching").forEach { name ->
            assertEquals(name, emptyList<String>(), english.findAll(screens().getValue(name)).map { it.value }.toList())
        }
    }

    @Test fun stringKeys_areNotDeclaredTwice() {
        for (dir in listOf("values", "values-ar")) {
            val all = defined(dir)
            assertEquals(dir, emptyList<String>(), all.groupBy { it }.filterValues { it.size > 1 }.keys.toList())
        }
    }
}
