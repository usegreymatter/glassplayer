package com.glassplayer.tv.hub

import com.glassplayer.tv.Media3Engine
import com.glassplayer.tv.hub.data.HubHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V74HyperSpeedStressTest {

    private fun readAppFile(relativeFromMain: String): String {
        val candidates = listOf(
            File("src/main/$relativeFromMain"),
            File("app/src/main/$relativeFromMain")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate src/main/$relativeFromMain from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun media3Engine_computePlaybackBufferConfig_standardDevice_enables12sInstantRewindAnd500msStart() {
        val config = Media3Engine.computePlaybackBufferConfig(isLowRamDevice = false)
        assertEquals(1_250, config.bufferForPlaybackMs)
        assertEquals(2_500, config.bufferForPlaybackAfterRebufferMs)
        assertEquals(12_000, config.backBufferMs)
        assertTrue(
            "Standard/high-RAM devices should retain back-buffer from keyframe for instant 0ms -10s rewind",
            config.retainBackBufferFromKeyframe
        )
        assertTrue("minBufferMs must be >= bufferForPlaybackMs", config.minBufferMs >= config.bufferForPlaybackMs)
        assertTrue("maxBufferMs must exceed minBufferMs", config.maxBufferMs > config.minBufferMs)
    }

    @Test
    fun media3Engine_computePlaybackBufferConfig_lowRamStick_capsBackBufferRamSafely() {
        val config = Media3Engine.computePlaybackBufferConfig(isLowRamDevice = true)
        assertEquals(1_250, config.bufferForPlaybackMs)
        assertEquals(2_500, config.bufferForPlaybackAfterRebufferMs)
        assertEquals(6_000, config.backBufferMs)
        assertFalse(
            "Compact/low-RAM sticks must disable keyframe retention to prevent OOM",
            config.retainBackBufferFromKeyframe
        )
        assertTrue("minBufferMs must be >= bufferForPlaybackMs", config.minBufferMs >= config.bufferForPlaybackMs)
    }

    @Test
    fun baselineProfile_existsNonEmptyAndUsesValidHrfSyntax() {
        val raw = readAppFile("baseline-prof.txt")
        val ruleLines = raw.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }

        assertTrue("baseline-prof.txt must contain ART profile rules", ruleLines.size >= 5)

        val validPrefixes = setOf('H', 'S', 'P', 'L')
        for ((idx, line) in ruleLines.withIndex()) {
            assertTrue(
                "Invalid HRF prefix on rule #$idx: $line",
                line.first() in validPrefixes
            )
            assertTrue(
                "HRF rule #$idx must reference a JVM class descriptor (L...;): $line",
                line.contains("Lcom/glassplayer/tv/") && line.contains(";")
            )
            assertFalse(
                "HRF rule #$idx must not contain raw whitespace: $line",
                line.any { it.isWhitespace() }
            )
        }
    }

    @Test
    fun glassPlayerApp_invokesBackgroundTlsPreconnectOffMainThread() {
        val appSource = readAppFile("java/com/glassplayer/tv/GlassPlayerApp.kt")
        assertTrue(
            "GlassPlayerApp.kt must call HubHttpClient.preconnectCoreHosts()",
            appSource.contains("preconnectCoreHosts()")
        )
        assertTrue(
            "GlassPlayerApp.kt must run preconnect on a daemon background thread",
            appSource.contains("isDaemon = true")
        )

        assertTrue(
            "HubHttpClient must preconnect TMDB API host",
            HubHttpClient.CORE_PRECONNECT_HOSTS.contains("https://api.themoviedb.org")
        )
        assertTrue(
            "HubHttpClient must preconnect Real-Debrid API host",
            HubHttpClient.CORE_PRECONNECT_HOSTS.contains("https://api.real-debrid.com")
        )

        val httpSource = readAppFile("java/com/glassplayer/tv/hub/data/HubHttpClient.kt")
        assertTrue(
            "HubHttpClient.preconnectCoreHosts() must use lightweight HEAD probes",
            httpSource.contains(".head()")
        )
    }

    @Test
    fun glassHubNavHost_preservesRootCollectAsStateBudgetAndOneSheetTransitions() {
        val navSource = readAppFile("java/com/glassplayer/tv/hub/ui/GlassHubNavHost.kt")
        val navStart = navSource.indexOf("fun GlassHubNavHost(")
        val homeHostStart = navSource.indexOf("private fun HomeRouteHost(")
        assertTrue("GlassHubNavHost composable must exist", navStart >= 0 && homeHostStart > navStart)

        val rootBody = navSource.substring(navStart, homeHostStart)
        val rootCollectCount = Regex("""collectAsState\s*\(""").findAll(rootBody).count()
        assertTrue(
            "GlassHubNavHost root must stay <= 3 collectAsState() calls to avoid full-tree recompositions (found $rootCollectCount)",
            rootCollectCount <= 3
        )

        assertTrue(
            "GlassHubNavHost must animate non-Player Hub transitions with AnimatedContent",
            rootBody.contains("AnimatedContent(")
        )
        assertTrue(
            "GlassHubNavHost must keep HubRoute.Player as an instant zero-delay switch",
            rootBody.contains("route as? HubRoute.Player")
        )
        assertTrue(
            "HomeRouteHost must wire onWarmHomeItem to read-only warmDetailReadOnly",
            navSource.contains("onWarmHomeItem =") && navSource.contains("viewModel.warmDetailReadOnly(")
        )
    }

    @Test
    fun homeScreens_debounceReadOnlyWarmupAt800msAndNeverMutateRealDebrid() {
        val homeSource = readAppFile("java/com/glassplayer/tv/hub/ui/HubHomeScreen.kt")
        val spatialSource = readAppFile("java/com/glassplayer/tv/hub/ui/SpatialCinemaStageHome.kt")

        for ((name, src) in listOf("HubHomeScreen.kt" to homeSource, "SpatialCinemaStageHome.kt" to spatialSource)) {
            assertTrue("$name must debounce speculative warmup with delay(800L)", src.contains("delay(800L)"))
            assertTrue("$name must expose onWarmHomeItem callback", src.contains("onWarmHomeItem"))
            assertFalse("$name must NEVER call addMagnet during hover/focus warmup", src.contains("addMagnet"))
        }
    }

    @Test
    fun mpvEngine_configuresFastFrame1AndRamSafeBackBuffer() {
        val mpvSource = readAppFile("java/com/glassplayer/tv/MpvEngine.kt")
        assertTrue(
            "MpvEngine must set cache-pause-wait to 1.5s so the first frame is pre-buffered",
            mpvSource.contains(""""cache-pause-wait", "1.5"""")
        )
        assertTrue(
            "MpvEngine must scale demuxer-max-back-bytes (16MiB compact / 24MiB standard)",
            mpvSource.contains(""""16MiB"""") && mpvSource.contains(""""24MiB"""") &&
                mpvSource.contains(""""demuxer-max-back-bytes"""")
        )
    }

    @Test
    fun minimalGlassOverlay_gatesTouchscreenHapticsAndPreservesV731Fixes() {
        val hudSource = readAppFile("java/com/glassplayer/tv/MinimalGlassOverlay.kt")
        assertTrue("MinimalGlassOverlay must read LocalHapticFeedback.current", hudSource.contains("LocalHapticFeedback.current"))
        assertTrue("MinimalGlassOverlay must gate haptics on isTouchscreenDevice", hudSource.contains("if (isTouchscreenDevice)"))
        assertTrue("MinimalGlassOverlay must use HapticFeedbackType.LongPress", hudSource.contains("HapticFeedbackType.LongPress"))
        assertTrue("MinimalGlassOverlay must use HapticFeedbackType.TextHandleMove", hudSource.contains("HapticFeedbackType.TextHandleMove"))
        assertTrue(
            "MinimalGlassOverlay must preserve v7.3.1 awaitFirstDown(requireUnconsumed = true)",
            hudSource.contains("awaitFirstDown(requireUnconsumed = true)")
        )
    }
}
