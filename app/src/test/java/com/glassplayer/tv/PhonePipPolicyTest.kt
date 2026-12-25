package com.glassplayer.tv

import android.app.Application
import android.os.Build
import android.util.Rational
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhonePipPolicyTest {

    @Test
    fun splitScreenAndPipDoNotPauseVisiblePlaybackOnActivityPause() {
        assertTrue("normal phone backgrounding must pause", shouldPauseOnActivityPause(inPip = false, inMultiWindowMode = false))
        assertFalse("split-screen / foldable focus shift must keep video playing", shouldPauseOnActivityPause(inPip = false, inMultiWindowMode = true))
        assertFalse("PiP transition must keep video playing", shouldPauseOnActivityPause(inPip = true, inMultiWindowMode = false))
        assertFalse("PiP inside multi-window must keep video playing", shouldPauseOnActivityPause(inPip = true, inMultiWindowMode = true))
    }

    @Test
    fun clampPipAspectRatioKeepsEveryDimensionInsideAndroidFrameworkBounds() {
        // Missing / uninitialized dimensions fall back to 16:9
        assertEquals(16 to 9, clampPipAspectRatio(0, 0))
        assertEquals(16 to 9, clampPipAspectRatio(-1920, 1080))

        // Standard 16:9 and 4:3 reduce cleanly
        assertEquals(16 to 9, clampPipAspectRatio(1920, 1080))
        assertEquals(4 to 3, clampPipAspectRatio(1440, 1080))

        // 2.40:1 (3840x1600) and ultra-wide rips clamp to 239:100 (<= 2.39) so PictureInPictureParams never throws
        assertEquals(239 to 100, clampPipAspectRatio(3840, 1600))
        assertEquals(239 to 100, clampPipAspectRatio(5120, 1080))

        // Extreme portrait clips clamp to 4185:10000 (>= 0.418410)
        assertEquals(4185 to 10_000, clampPipAspectRatio(300, 1600))

        val samples = listOf(
            0 to 0, 1920 to 1080, 3840 to 1608, 3840 to 1600,
            5120 to 1080, 1080 to 1920, 300 to 1600, 1440 to 1080
        )
        for ((w, h) in samples) {
            val (num, den) = clampPipAspectRatio(w, h)
            val f = Rational(num, den).toFloat()
            assertTrue("ratio $num/$den ($f) below Android min 0.418410 for ${w}x$h", f >= 0.418410f)
            assertTrue("ratio $num/$den ($f) above Android max 2.390000 for ${w}x$h", f <= 2.390000f)
        }
    }

    @Test
    fun buildPipParamsEnablesSeamlessAutoEnterOnApi31OnlyWhenActivelyPlayingOnPhone() {
        val playingCinema = PlayerUiState(
            isPaused = false,
            hasEnded = false,
            durationSec = 7200.0,
            videoWidth = 3840,
            videoHeight = 1600
        )
        val pausedCinema = playingCinema.copy(isPaused = true)
        val errorState = playingCinema.copy(errorMessage = "Network lost")

        // TV never builds phone PiP params
        assertNull(buildPipParams(playingCinema, isTv = true, sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE))

        // Active phone playback on API 34: clamped 2.39 aspect + auto-enter enabled
        val activeParams = buildPipParams(playingCinema, isTv = false, sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        assertNotNull(activeParams)
        assertEquals(Rational(239, 100), activeParams!!.aspectRatio)
        assertTrue(activeParams.isAutoEnterEnabled)
        assertTrue(activeParams.isSeamlessResizeEnabled)

        // Paused, errored, or exited (null) state disables auto-enter so swiping Home from Hub/paused does not enter PiP
        val pausedParams = buildPipParams(pausedCinema, isTv = false, sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        assertFalse(pausedParams!!.isAutoEnterEnabled)

        val erroredParams = buildPipParams(errorState, isTv = false, sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        assertFalse(erroredParams!!.isAutoEnterEnabled)

        val idleParams = buildPipParams(null, isTv = false, sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        assertFalse(idleParams!!.isAutoEnterEnabled)
        assertEquals(Rational(16, 9), idleParams.aspectRatio)
    }
}
