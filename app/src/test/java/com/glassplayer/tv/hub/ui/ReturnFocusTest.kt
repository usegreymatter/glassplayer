package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReturnFocusTest {

    private fun item(id: Int, type: String = "movie") = MediaItemMeta(tmdbId = id, mediaType = type, title = "t$id")

    @Test
    fun savedKey_isReadOnce() {
        val store = ReturnFocus()
        store.save("library", "movie_2")
        assertEquals("movie_2", store.take("library"))
        assertNull(store.take("library"))
    }

    @Test
    fun reachingHome_dropsSubScreensButKeepsContinueWatching() {
        val store = ReturnFocus()
        store.save("settings", "PICTURE_SOUND")
        store.save(ReturnFocus.HOME_CONTINUE_WATCHING, "spatial_cw_x")
        store.clearSubScreens()
        assertNull(store.take("settings"))
        assertEquals("spatial_cw_x", store.take(ReturnFocus.HOME_CONTINUE_WATCHING))
    }

    @Test
    fun index_followsTheItemThroughAReorder_andIsMinusOneWhenGone() {
        val items = listOf(item(1), item(2), item(2, "tv"))
        val saved = items[2].returnKey
        assertEquals(2, returnIndex(items, saved))
        assertEquals(0, returnIndex(items.reversed(), saved))
        assertEquals(-1, returnIndex(items.dropLast(1), saved))
        assertEquals(-1, returnIndex(items, null))
    }
}
