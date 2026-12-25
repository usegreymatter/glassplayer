package com.glassplayer.tv

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class NetworkAndSigningConfigTest {

    private fun locateFile(appRelative: String): File =
        listOf(File(appRelative), File("app/$appRelative")).first { it.isFile }

    @Test
    fun networkSecurityConfigPermitsLanCleartextTraffic() {
        val doc = DocumentBuilderFactory.newInstance()
            .newDocumentBuilder()
            .parse(locateFile("src/main/res/xml/network_security_config.xml"))
        val baseConfigs = doc.getElementsByTagName("base-config")
        assertEquals(1, baseConfigs.length)
        val base = baseConfigs.item(0) as Element
        assertEquals("true", base.getAttribute("cleartextTrafficPermitted"))

        val domainConfigs = doc.getElementsByTagName("domain-config")
        for (i in 0 until domainConfigs.length) {
            val el = domainConfigs.item(i) as Element
            assertFalse(el.getAttribute("cleartextTrafficPermitted") == "false")
        }
    }

    @Test
    fun releaseSigningDoesNotFallbackToDebugKey() {
        val gradleKts = locateFile("build.gradle.kts").readText()
        assertFalse(
            "Release signing must never silently fall back to the debug key",
            gradleKts.contains("signingConfigs.getByName(\"debug\")")
        )
        assertTrue(
            "Unsigned release builds must explicitly fall back to null signingConfig",
            Regex("""val\s+releaseKey\s*=[\s\S]*?\}\s*else\s+null\b""").containsMatchIn(gradleKts)
        )
    }
}
