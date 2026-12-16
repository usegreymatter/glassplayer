package com.glassplayer.tv

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class VoiceEntryPointManifestTest {

    private val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
        .first { it.exists() }
        .let { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }

    private fun elements(tag: String): List<Element> =
        manifest.getElementsByTagName(tag).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }

    @Test
    fun onlyDetailDeepLinkIsExposedAndVoiceAliasRemains() {
        val glassHosts = elements("data")
            .filter { it.getAttribute("android:scheme") == "glassplayer" }
            .map { it.getAttribute("android:host") }
        assertEquals(listOf("detail"), glassHosts)
        assertTrue(elements("activity-alias").any { it.getAttribute("android:name") == ".VoiceLauncherActivity" })
    }

    @Test
    fun voiceLaunchIsRecognisedByAliasComponentOnly() {
        assertTrue(isVoiceLauncherComponent("com.glassplayer.tv.VoiceLauncherActivity"))
        assertFalse(isVoiceLauncherComponent("com.glassplayer.tv.MainActivity"))
        assertFalse(isVoiceLauncherComponent(null))
    }

    @Test
    fun voiceUriIsNotParsedAsADeepLink() {
        assertEquals(null, parseGlassDeepLink("glassplayer://voice"))
    }
}
