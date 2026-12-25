package com.glassplayer.tv

import android.content.pm.ActivityInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.glassplayer.tv.hub.ui.HubSafeArea
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PhonePlaybackSystemPolicyTest {
    @get:Rule(order = 0)
    val hostActivity = ComposeHostActivityRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    @Test
    fun resolveSystemBarModeCoversEveryCombination() {
        for (playback in listOf(false, true)) {
            for (pip in listOf(false, true)) {
                assertEquals(
                    "TV must always stay immersive (playback=$playback, pip=$pip)",
                    SystemBarMode.IMMERSIVE_HIDDEN,
                    resolveSystemBarMode(isTv = true, isPlaybackActive = playback, isInPipMode = pip)
                )
            }
        }

        // Phone Hub (not playing) shows normal edge-to-edge bars.
        assertEquals(
            SystemBarMode.NORMAL_EDGE_TO_EDGE,
            resolveSystemBarMode(isTv = false, isPlaybackActive = false, isInPipMode = false)
        )
        assertEquals(
            SystemBarMode.NORMAL_EDGE_TO_EDGE,
            resolveSystemBarMode(isTv = false, isPlaybackActive = false, isInPipMode = true)
        )
        // Active non-PiP phone playback hides bars immersively.
        assertEquals(
            SystemBarMode.IMMERSIVE_HIDDEN,
            resolveSystemBarMode(isTv = false, isPlaybackActive = true, isInPipMode = false)
        )
        // Phone playback in PiP restores normal bars.
        assertEquals(
            SystemBarMode.NORMAL_EDGE_TO_EDGE,
            resolveSystemBarMode(isTv = false, isPlaybackActive = true, isInPipMode = true)
        )
    }

    @Test
    fun resolveOrientationModeAndActivityMappingCoverEveryCombination() {
        for (playback in listOf(false, true)) {
            for (locked in listOf(false, true)) {
                assertEquals(
                    PlaybackOrientationMode.UNSPECIFIED,
                    resolveOrientationMode(isTv = true, isPlaybackActive = playback, isOrientationLocked = locked)
                )
            }
        }

        for (locked in listOf(false, true)) {
            assertEquals(
                PlaybackOrientationMode.UNSPECIFIED,
                resolveOrientationMode(isTv = false, isPlaybackActive = false, isOrientationLocked = locked)
            )
        }

        assertEquals(
            PlaybackOrientationMode.SENSOR_LANDSCAPE,
            resolveOrientationMode(isTv = false, isPlaybackActive = true, isOrientationLocked = false)
        )
        assertEquals(
            PlaybackOrientationMode.LOCKED_LANDSCAPE,
            resolveOrientationMode(isTv = false, isPlaybackActive = true, isOrientationLocked = true)
        )

        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            toActivityOrientation(PlaybackOrientationMode.UNSPECIFIED)
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            toActivityOrientation(PlaybackOrientationMode.SENSOR_LANDSCAPE)
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE,
            toActivityOrientation(PlaybackOrientationMode.LOCKED_LANDSCAPE)
        )
    }

    @Test
    fun statusBarIconsFollowThemeInHubAndForceLightIconsDuringImmersivePlayback() {
        assertTrue(resolveHubLightStatusIcons("oled", autoDayNight = false, hourOfDay = 12))
        assertTrue(resolveHubLightStatusIcons("glass", autoDayNight = false, hourOfDay = 12))
        assertTrue(resolveHubLightStatusIcons("warm", autoDayNight = false, hourOfDay = 12))
        assertFalse(resolveHubLightStatusIcons("daylight", autoDayNight = false, hourOfDay = 12))
        assertFalse(resolveHubLightStatusIcons("oled", autoDayNight = true, hourOfDay = 12))
        assertTrue(resolveHubLightStatusIcons("daylight", autoDayNight = true, hourOfDay = 22))

        // Hub / PiP (NORMAL_EDGE_TO_EDGE) uses dark icons on Daylight Paper and light icons on dark themes.
        assertFalse(shouldUseLightSystemBarIcons(SystemBarMode.NORMAL_EDGE_TO_EDGE, lightStatusIcons = false))
        assertTrue(shouldUseLightSystemBarIcons(SystemBarMode.NORMAL_EDGE_TO_EDGE, lightStatusIcons = true))

        // Immersive playback/TV ALWAYS forces light (white) transient icons, even when Daylight Paper is active.
        assertTrue(shouldUseLightSystemBarIcons(SystemBarMode.IMMERSIVE_HIDDEN, lightStatusIcons = false))
        assertTrue(shouldUseLightSystemBarIcons(SystemBarMode.IMMERSIVE_HIDDEN, lightStatusIcons = true))
    }

    @Test
    fun orientationLockButtonOffsetsBelowCompactHudTitleAndTogglesCleanly() {
        assertTrue(
            "compact width must clear the 3-line compact title/year/facts block",
            phoneOrientationLockTopPadding(isCompactWidth = true) >= 88.dp
        )
        assertEquals(
            HubSafeArea.Vertical + 44.dp,
            phoneOrientationLockTopPadding(isCompactWidth = false)
        )
        assertEquals(16.dp, phoneOrientationLockEndPadding(isCompactWidth = true))
        assertEquals(HubSafeArea.Horizontal, phoneOrientationLockEndPadding(isCompactWidth = false))

        var locked by mutableStateOf(false)
        compose.setContent {
            PhoneOrientationLockButton(
                locked = locked,
                onToggle = { locked = !locked }
            )
        }
        compose.onNodeWithContentDescription("Lock").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(locked) }
        compose.onNodeWithContentDescription("Unlock").assertIsDisplayed().performClick()
        compose.runOnIdle { assertFalse(locked) }
    }
}
