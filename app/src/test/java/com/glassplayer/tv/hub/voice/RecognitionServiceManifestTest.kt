package com.glassplayer.tv.hub.voice

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognitionServiceManifestTest {
    @Test
    fun manifestQueriesRecognitionService() {
        val xml = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
            .first { it.isFile }.readText()
        val queries = xml.substringAfter("<queries>").substringBefore("</queries>")
        assertTrue(queries.contains("<action android:name=\"android.speech.RecognitionService\" />"))
    }
}
