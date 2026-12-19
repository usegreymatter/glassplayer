package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailActionSlotsTest {
    private fun actions(trailer: String?, startOver: Boolean, resolving: Boolean = false) =
        detailActionSlots(trailer, startOver, resolving).map { it.action }

    private val fixed = listOf(
        DetailAction.PLAY, DetailAction.VERSIONS, DetailAction.MY_LIST, DetailAction.TRAILER, DetailAction.MORE
    )

    @Test
    fun `all fixed slots exist before anything is known`() {
        assertEquals(fixed, actions(trailer = null, startOver = false))
    }

    @Test
    fun `late trailer and resume never move an existing button`() {
        assertEquals(fixed, actions(trailer = "abc", startOver = false))
        assertEquals(fixed + DetailAction.START_OVER, actions(trailer = "abc", startOver = true))
    }

    @Test
    fun `trailer is disabled until a key is known`() {
        fun enabled(key: String?) =
            detailActionSlots(key, false, false).single { it.action == DetailAction.TRAILER }.enabled
        assertFalse(enabled(null))
        assertFalse(enabled(" "))
        assertTrue(enabled("abc"))
    }

    @Test
    fun `resolving hides only start over`() {
        assertEquals(fixed, actions(trailer = "abc", startOver = true, resolving = true))
    }

    @Test
    fun `collection row sits below the cast row`() {
        val src = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
            .resolve("java/com/glassplayer/tv/hub/ui/HubDetailScreen.kt").readText()
        val cast = src.lastIndexOf("item(key = \"cast_row\")")
        val collection = src.indexOf("item(key = \"collection_row\")")
        val similar = src.indexOf("item(key = \"similar_row\")")
        assertTrue(cast in 0 until collection)
        assertTrue(collection < similar)
    }
}
