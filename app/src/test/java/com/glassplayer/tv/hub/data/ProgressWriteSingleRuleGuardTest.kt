package com.glassplayer.tv.hub.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source guard: playback progress is written through ONE rule; no other writer may appear unreviewed. */
class ProgressWriteSingleRuleGuardTest {
    private fun mainRoot(): File = listOf(File("src/main/java"), File("app/src/main/java")).firstOrNull { it.isDirectory }
        ?: error("Could not locate app/src/main/java from ${File(".").absolutePath}")

    private val ui = "com/glassplayer/tv/hub/ui/"

    private fun kt() = mainRoot().walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private fun filesCalling(call: String) =
        kt().filter { f -> f.readLines().any { it.contains(call) && !it.trimStart().startsWith("//") && !it.trimStart().startsWith("*") } }
            .map { it.name }.toSet()

    @Test fun upsertProgress_onlyFromStoreRuleGatedPlaybackAndTraktMerges() {
        val allowed = setOf(
            "WatchProgressStore.kt",
            "HubViewModelPlayback.kt",       // recordPlaybackProgress, gated by shouldWriteProgress
            "HubViewModelSocialAndOps.kt",   // Trakt remote merge, gated by shouldAcceptTraktEntry
            "HubViewModel.kt"                // Trakt remote merge, gated by shouldAcceptTraktEntry
        )
        val unexpected = filesCalling("upsertProgress(") - allowed
        assertTrue("Unreviewed progress writer(s): $unexpected", unexpected.isEmpty())
    }

    @Test fun removeEntry_hasNoCallersOutsideTheStore() {
        val unexpected = filesCalling("removeEntry(") - setOf("WatchProgressStore.kt")
        assertTrue("Unreviewed removeEntry caller(s): $unexpected", unexpected.isEmpty())
    }

    @Test fun traktMergeSites_stayGatedByShouldAcceptTraktEntry() {
        listOf("HubViewModelSocialAndOps.kt", "HubViewModel.kt").forEach { name ->
            val src = File(mainRoot(), ui + name).readText()
            val at = src.indexOf("upsertProgress(")
            assertTrue("$name: upsertProgress missing", at >= 0)
            assertTrue("$name: Trakt upsert not gated", src.substring(maxOf(0, at - 600), at).contains("shouldAcceptTraktEntry"))
        }
    }

    @Test fun recordPlaybackProgress_isGatedByTheSingleRule() {
        val src = File(mainRoot(), ui + "HubViewModelPlayback.kt").readText()
        val start = src.indexOf("fun HubViewModel.recordPlaybackProgress(")
        assertTrue(start >= 0)
        val body = src.substring(start, src.indexOf("\n}\n", start))
        val gate = body.indexOf("shouldWriteProgress(")
        val write = body.indexOf("upsertProgress(")
        assertTrue("recordPlaybackProgress must call shouldWriteProgress", gate >= 0)
        assertTrue("the rule must run before the write", write > gate)
        assertEquals("exactly one write in recordPlaybackProgress", 1, Regex("upsertProgress\\(").findAll(body).count())
        assertTrue("stored bookmark must be read", body.contains("getEntry("))
        assertTrue("old ad-hoc guard must stay removed", !body.contains("session.startPosMs >") && !body.contains("resumeFraction != null"))
    }

    @Test fun watchClock_isResetAtPlayerExitAndProfileChange() {
        val src = File(mainRoot(), ui + "HubViewModel.kt").readText()
        listOf("fun cancelPlayerBackgroundJobs(", "fun switchProfile(", "fun deleteProfile(").forEach { sig ->
            val start = src.indexOf(sig)
            assertTrue("$sig missing", start >= 0)
            val end = src.indexOf("\n    }\n", start).let { if (it < 0) src.length else it }
            assertTrue("$sig must call playbackWatchClock.reset()", src.substring(start, end).contains("playbackWatchClock.reset()"))
        }
    }

    @Test fun realCallSite_passesAccumulatedWatchedTime() {
        val host = File(mainRoot(), ui + "GlassHubNavHost.kt").readText()
        val line = host.lines().first { it.contains("recordPlaybackProgress(") }
        assertTrue("nav host must pass real watched time", line.contains("watchedMs = viewModel.playbackWatchClock.watchedMs()"))
        val main = File(mainRoot(), "com/glassplayer/tv/MainActivity.kt").readText()
        assertTrue("player must feed the watch clock", main.contains("PlaybackWatchSampler("))
    }
}
