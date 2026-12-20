package com.glassplayer.tv.hub.versions

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionsSafeAreaTest {
    @Test
    fun scrollKeepsFittingItemsInsideTheInset() {
        // Would land flush with the top edge: held at the inset.
        assertEquals(73f, safeScrollDistance(100f, 100f, 50f, 540f, 27f), 0.01f)
        // Would run past the bottom edge: pulled up to the bottom inset.
        assertEquals(27f, safeScrollDistance(0f, 540f - 50f, 50f, 540f, 27f), 0.01f)
        // Already inside: the platform answer is kept.
        assertEquals(40f, safeScrollDistance(40f, 200f, 50f, 540f, 27f), 0.01f)
        // Taller than the safe area: nothing to clamp to.
        assertEquals(10f, safeScrollDistance(10f, 30f, 520f, 540f, 27f), 0.01f)
    }

    @Test
    fun wholeBlockRectOnlyWhileItFitsTheSafeHeight() {
        val local = Rect(10f, 400f, 60f, 440f)
        val fits = WholeBoundsResponder().apply { size = IntSize(960, 300); safeHeight = 486f }
        assertEquals(Rect(0f, 0f, 960f, 300f), fits.calculateRectForParent(local))
        // A hero taller than the safe height must not claim the whole block: the focused child's rect is used.
        val tall = WholeBoundsResponder().apply { size = IntSize(960, 600); safeHeight = 486f }
        assertEquals(local, tall.calculateRectForParent(local))
    }

    @Test
    fun panelHostsApplyTheSafeInset() {
        val root = listOf(File("src/main/java/com/glassplayer/tv"), File("app/src/main/java/com/glassplayer/tv"))
            .first { it.isDirectory }
        val detail = File(root, "hub/ui/HubDetailScreen.kt").readText()
        assertTrue(detail.contains("contentPadding = versionsSafeContentPadding("))
        assertTrue(Regex("""DetailScrollHost\(\s*state = detailListState,""").containsMatchIn(detail))
        assertTrue(File(root, "hub/ui/DetailScrollHost.kt").readText().contains("FocusPivotScroll(state)"))
        // Version rows are items of the page list, never a second scrolling list inside it.
        assertTrue(detail.contains("versionsPanelItems(versionsPanel)"))
        assertTrue(!detail.contains("VersionsPanelList("))
        assertTrue(File(root, "PlayerSheetFrame.kt").readText().contains("tvSafeHorizontal(52.dp)"))
    }
}
