package com.glassplayer.tv.hub.ui

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsRowValuesTest {
    private val base = SettingsLandingState(hdrModeKey = "auto", subtitleLangCode = "en", activeProfileName = "Sam", appVersion = "8.9.15")

    @Test
    fun pictureAndSound_isAutomaticUnlessHdrIsForced() {
        assertEquals(SettingsRowValue.Automatic, settingsRowValue(SettingsCategory.PICTURE_SOUND, base, Locale.US))
        assertEquals(SettingsRowValue.Automatic, settingsRowValue(SettingsCategory.PICTURE_SOUND, base.copy(hdrModeKey = ""), Locale.US))
        assertEquals(SettingsRowValue.Text("SDR"), settingsRowValue(SettingsCategory.PICTURE_SOUND, base.copy(hdrModeKey = "sdr"), Locale.US))
    }

    @Test
    fun subtitles_showLanguageNameOrOff() {
        assertEquals(SettingsRowValue.Text("English"), settingsRowValue(SettingsCategory.SUBTITLES_LANG, base, Locale.US))
        assertEquals(SettingsRowValue.Text("Arabic"), settingsRowValue(SettingsCategory.SUBTITLES_LANG, base.copy(subtitleLangCode = "ara"), Locale.US))
        assertEquals(SettingsRowValue.Off, settingsRowValue(SettingsCategory.SUBTITLES_LANG, base.copy(subtitleLangCode = "off"), Locale.US))
        assertEquals(SettingsRowValue.Off, settingsRowValue(SettingsCategory.SUBTITLES_LANG, base.copy(subtitleLangCode = ""), Locale.US))
    }

    @Test
    fun profilesAndHelp_showNameAndVersion_othersShowNothing() {
        assertEquals(SettingsRowValue.Text("Sam"), settingsRowValue(SettingsCategory.PROFILES_PIN, base))
        assertNull(settingsRowValue(SettingsCategory.PROFILES_PIN, base.copy(activeProfileName = null)))
        assertEquals(SettingsRowValue.Text("8.9.15"), settingsRowValue(SettingsCategory.HELP, base))
        assertNull(settingsRowValue(SettingsCategory.HELP, base.copy(appVersion = " ")))
        assertNull(settingsRowValue(SettingsCategory.ACCOUNTS_ADDONS, base))
        assertNull(settingsRowValue(SettingsCategory.SETUP_QR, base))
    }
}
