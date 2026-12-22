package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.MediaRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** A scene jump asked for in one title never moves the title that replaced it. */
class Batch2SceneJumpTest {

    private val playback = PlaybackGeneration()
    private val first = playback.bind(null, title("a"))
    private var onScreen: HubPlaybackSession? = first
    private val steps = mutableListOf<String>()

    private fun title(name: String) =
        HubPlaybackSession(request = MediaRequest(url = "https://cdn.example/$name.mkv", title = name))

    private fun playNext() {
        onScreen = playback.bind(first, title("b"))
    }

    private suspend fun jump(during: String = "", scene: String? = "scene", change: () -> Unit = {}) = jumpToPendingScene(
        fetchSubtitle = {
            steps += "fetch"
            if (during == "fetch") change()
        },
        findScene = {
            steps += "find"
            if (during == "find") change()
            scene
        },
        stillPlaying = { !playbackReplaced(first.playbackId, onScreen) },
        land = { steps += "land $it" }
    )

    @Test fun landsWhileTheTitleIsStillPlaying() = runBlocking {
        jump()
        assertEquals(listOf("fetch", "find", "land scene"), steps)
    }

    @Test fun stopsWhenTheNextTitleStartsDuringTheSubtitleFetch() = runBlocking {
        jump(during = "fetch") { playNext() }
        assertEquals(listOf("fetch"), steps)
    }

    @Test fun doesNotLandWhenTheNextTitleStartsDuringTheSearch() = runBlocking {
        jump(during = "find") { playNext() }
        assertEquals(listOf("fetch", "find"), steps)
    }

    @Test fun doesNotLandAfterLeavingThePlayer() = runBlocking {
        jump(during = "find") { onScreen = null }
        assertEquals(listOf("fetch", "find"), steps)
    }

    @Test fun doesNothingWhenNoSceneIsFound() = runBlocking {
        jump(scene = null)
        assertEquals(listOf("fetch", "find"), steps)
    }
}
