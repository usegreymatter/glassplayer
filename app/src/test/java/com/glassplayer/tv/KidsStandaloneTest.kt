package com.glassplayer.tv

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import com.glassplayer.tv.hub.data.LanAction
import com.glassplayer.tv.hub.data.LanRefusal
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.ProfileStore
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.ui.HubPlaybackSession
import com.glassplayer.tv.hub.ui.kidsAllows
import com.glassplayer.tv.hub.ui.kidsAudioLabel
import com.glassplayer.tv.hub.ui.kidsFeature
import com.glassplayer.tv.hub.ui.kidsSkipTitle
import com.glassplayer.tv.hub.ui.kidsSourceName
import com.glassplayer.tv.hub.ui.kidsSubtitleLabel
import com.glassplayer.tv.hub.ui.shownFileName
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class KidsStandaloneTest {

    @get:Rule(order = 0)
    val hostActivity = ComposeHostActivityRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private val release = "Some Movie.2024.2160p.WEB-DL-GRP.mkv"

    @Test
    fun `a toast does not survive a viewer change either way`() {
        var kids by mutableStateOf(false)
        lateinit var toast: MutableState<String?>
        compose.setContent { toast = rememberViewerToast(kids) }
        for (next in listOf(true, false)) {
            compose.runOnIdle { toast.value = release }
            compose.runOnIdle { assertEquals(release, toast.value) }
            compose.runOnIdle { kids = next }
            compose.runOnIdle { assertNull(toast.value) }
        }
    }

    @Test
    fun `reading the stored flag writes no profiles`() {
        val dir = Files.createTempDirectory("kids-standalone").toFile()
        try {
            val index = File(dir, ProfileStore.INDEX_FILE_NAME)
            assertEquals(false, storedKidsViewer(index, ProfileStore.DEFAULT_PROFILE_ID))
            assertNull(storedKidsViewer(index, "p_missing"))
            assertFalse(index.exists())

            val stored = ProfileStore.encodeProfilesJson(
                listOf(
                    UserProfile(id = "default", name = "Family", avatarColorHex = 1L),
                    UserProfile(id = "p_kid", name = "Kid", avatarColorHex = 1L, isKids = true)
                )
            )
            index.writeText(stored)
            assertEquals(true, storedKidsViewer(index, "p_kid"))
            assertEquals(false, storedKidsViewer(index, "default"))
            assertNull(storedKidsViewer(index, "p_missing"))
            assertEquals(stored, index.readText())
            assertEquals(listOf(index.name), dir.list()?.toList())

            index.writeText("not json")
            assertNull(storedKidsViewer(index, "default"))
            assertEquals("not json", index.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `standalone gate follows the hub rule for kids`() {
        val gate = StandaloneViewerGate({ true }, { false })
        assertTrue(gate.diagnosticsHidden())
        for (action in LanAction.entries) {
            val allowed = kidsAllows(action.kidsFeature())
            var ran = false
            val refusal = gate.act(gate.generation(), action) { ran = true }
            assertEquals(action.name, if (allowed) null else LanRefusal.KIDS, refusal)
            assertEquals(action.name, allowed, ran)
            // Pins what the rule opens, so widening it is noticed here.
            assertEquals(action.name, action == LanAction.PLAYER_CONTROLS, ran)
        }
    }

    @Test
    fun `standalone gate refuses every action for unknown viewers`() {
        val gate = StandaloneViewerGate({ null }, { false })
        assertTrue(gate.diagnosticsHidden())
        for (action in LanAction.entries) {
            var ran = false
            assertEquals(action.name, LanRefusal.KIDS, gate.act(gate.generation(), action) { ran = true })
            assertFalse(action.name, ran)
        }
    }

    @Test
    fun `standalone gate leaves adults alone`() {
        val gate = StandaloneViewerGate({ false }, { false })
        assertFalse(gate.diagnosticsHidden())
        for (action in LanAction.entries) {
            var ran = false
            assertNull(action.name, gate.act(gate.generation(), action) { ran = true })
            assertTrue(action.name, ran)
        }
    }

    @Test
    fun `an unmatched cloud file name never leaves for a kids viewer`() {
        val cloud = HubPlaybackSession(request = MediaRequest("https://example.invalid/v", release))
        assertEquals("Video", outgoingSessionTitle(cloud, true, "Video"))
        assertEquals(release, outgoingSessionTitle(cloud, false, "Video"))
        val matched = cloud.copy(meta = MediaItemMeta(tmdbId = 1, mediaType = "movie", title = "Some Movie"))
        assertEquals("Some Movie", outgoingSessionTitle(matched, true, "Video"))
    }

    @Test
    fun `chapter names in the voice context are numbered for kids`() {
        val raw = listOf(MediaChapter(0, "Opening GRP", 0.0), MediaChapter(1, release, 90.0))
        val presented = PresentedPlayback(
            PlayerUiState(), mutableStateOf(true), null, KidsWords("Video", "Chapter %1\$d", "Cannot play")
        )
        assertEquals(listOf("Chapter 1", "Chapter 2"), presented.chapters(raw).map { it.title })
    }

    @Test
    fun `each neutral label replaces the raw name for kids only`() {
        assertEquals("Subtitle 1 · Arabic", kidsSubtitleLabel(true, release, "Subtitle 1", "Arabic", " · "))
        assertEquals("Subtitle 1", kidsSubtitleLabel(true, release, "Subtitle 1", "", " · "))
        assertEquals(release, kidsSubtitleLabel(false, release, "Subtitle 1", "Arabic", " · "))
        assertEquals("Audio 1", kidsAudioLabel(true, release, "Audio 1"))
        assertEquals(release, kidsAudioLabel(false, release, "Audio 1"))
        assertEquals("another version", kidsSourceName(true, release, "another version"))
        assertEquals(release, kidsSourceName(false, release, "another version"))
        assertEquals("", kidsSkipTitle(true, release))
        assertEquals(release, kidsSkipTitle(false, release))
        assertNull(shownFileName(true, release))
        assertEquals(release, shownFileName(false, release))
    }
}
