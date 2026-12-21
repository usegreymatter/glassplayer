package com.glassplayer.tv

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source-level guard: the settings panel scroll must stay the tv2 behaviour.
 * Remount after Back must not wait on layoutInfo before the first measure,
 * so the panel must not use revealItem / layoutInfo-based scrolling.
 */
class PlayerSettingsPanelScrollTest {

    private fun panelSource(): String {
        val userDir = System.getProperty("user.dir") ?: "."
        val candidates = listOf(
            "src/main/java/com/glassplayer/tv/PlayerSettingsPanel.kt",
            "app/src/main/java/com/glassplayer/tv/PlayerSettingsPanel.kt",
        ).map { File(userDir, it) }
        val file = candidates.firstOrNull { it.isFile }
            ?: error("PlayerSettingsPanel.kt not found under $userDir")
        return file.readText()
    }

    @Test
    fun usesTv2AnimateScrollToItem() {
        val src = panelSource()
        assertTrue(
            src.contains("LaunchedEffect(focusItem) { listState.animateScrollToItem((focusItem - 4).coerceAtLeast(0)) }"),
        )
    }

    @Test
    fun doesNotWaitOnLayoutInfo() {
        val src = panelSource()
        assertTrue(!src.contains("revealItem"))
        assertTrue(!src.contains("layoutInfo"))
    }
}
