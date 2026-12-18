package com.glassplayer.tv.hub.focus

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source guard: D4 code moves focus only through [SafeFocus], never with a direct `requestFocus()`. */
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
    fun versionsAndFocusCodeNeverCallRequestFocusDirectly() {
        val files = listOf("hub/versions", "hub/focus")
            .flatMap { dir -> File(root, dir).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
            .filterNot { it.name == "SafeFocus.kt" }
        assertTrue("no sources scanned", files.size > 5)
        assertEquals(emptyList<String>(), offenders(files))
    }

    @Test
    fun stackedHomeScreensNeverCallRequestFocusDirectly() {
        assertEquals(emptyList<String>(), offenders(HOME_FILES.map { File(root, it) }))
    }

    private companion object {
        val HOME_FILES = listOf("hub/ui/StackedHomeRows.kt", "hub/ui/SpatialCinemaStageHome.kt", "hub/ui/AmbientScreensaverOverlay.kt")
    }
}
