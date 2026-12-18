package com.glassplayer.tv.hub.focus

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source guard: app code moves focus only through [SafeFocus], never with a direct `requestFocus()`. */
class SafeFocusSourceGuardTest {
    private val root = listOf(File("src/main/java/com/glassplayer/tv"), File("app/src/main/java/com/glassplayer/tv"))
        .firstOrNull { it.isDirectory } ?: error("Could not locate sources from ${File(".").absolutePath}")

    private val directCall = Regex("\\brequestFocus\\b")

    /** "path:line" of every direct call outside comment lines. */
    private fun offenders(files: List<File>): List<String> = files.flatMap { file ->
        assertTrue("guarded file is missing: ${file.path}", file.isFile)
        file.readLines().mapIndexedNotNull { i, line ->
            val code = line.trim()
            val comment = code.startsWith("*") || code.startsWith("//") || code.startsWith("/*")
            if (!comment && directCall.containsMatchIn(code)) "${file.relativeTo(root).invariantSeparatorsPath}:${i + 1}" else null
        }
    }

    @Test
    fun noUiSourceCallsRequestFocusDirectly() {
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "SafeFocus.kt" }.toList()
        assertTrue("no sources scanned", files.size > 50)
        assertTrue("UI files must be in the scan", files.any { it.name == "HubSettingsScreen.kt" })
        assertEquals(emptyList<String>(), offenders(files))
    }
}
