package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hub uses the one watchlist sync. Reads source: HubViewModel cannot be built in a unit test. */
class TvWatchlistWiringTest {

    private fun ui(name: String) = "java/com/glassplayer/tv/hub/ui/$name"
        .let { rel -> listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.isFile }.readText() }

    private val hub = ui("HubViewModel.kt")
    private val trakt = ui("HubViewModelTrakt.kt")

    private fun body(src: String, signature: String, end: String): String {
        val start = src.indexOf(signature)
        assertTrue("$signature missing", start >= 0)
        return src.substring(start, src.indexOf(end, start))
    }

    @Test fun everyTapGoesThroughTheSync() {
        val toggle = body(hub, "fun toggleWatchlist(item: WatchlistItem)", "\n    }\n")
        assertTrue(toggle, "watchlistSync.toggle(item, writeProfileId, login)" in toggle)
        assertTrue(toggle, "syncWatchlist(" in toggle)
        for (old in listOf("watchProgressStore.addToWatchlist(", "watchProgressStore.removeFromWatchlist(")) {
            assertFalse(old, old in hub)
            assertFalse(old, old in trakt)
        }
    }

    @Test fun oneFunctionRunsTheSyncAndShowsTheResult() {
        val sync = body(trakt, "suspend fun HubViewModel.syncWatchlist(", "\n}\n")
        assertTrue(sync, "watchlistSync.run(login)" in sync)
        assertTrue(sync, "profileGeneration.get() != gen" in sync)
        assertTrue(sync, "_watchlist.value =" in sync)
    }

    @Test fun everyFollowUpSyncCarriesTheLoginItWasAskedUnder() {
        for (src in listOf(hub, trakt)) assertFalse("syncWatchlist()" in src)
        assertTrue("syncWatchlist(login)" in body(hub, "fun toggleWatchlist(item: WatchlistItem)", "\n    }\n"))
        assertTrue("callOrNull(login)" in body(hub, "traktSyncJob = scope.launch(Dispatchers.IO)", "isLoadingHome = true"))
    }

    @Test fun syncNowReportsAFailedWatchlist() {
        val now = body(trakt, "suspend fun HubViewModel.syncTraktNowImpl(", "\n}\n")
        val progress = now.indexOf("pullTraktPlaybackProgress(")
        val list = now.indexOf("syncWatchlist(")
        assertTrue("progress first: it explains a missing login", progress in 0 until list)
        assertFalse(now, "pullTraktWatchlist(" in now)
        assertTrue(now, "IOException(" in now)
    }

    @Test fun openingHomeSyncsTheWatchlist() {
        val at = hub.indexOf("traktSyncJob = scope.launch(Dispatchers.IO)")
        assertTrue(at >= 0)
        val job = hub.substring(at, hub.indexOf("isLoadingHome = true", at))
        val list = job.indexOf("syncWatchlist(")
        assertTrue("before the progress pull, which can end the job early", list in 0 until job.indexOf("pullTraktPlaybackProgress("))
    }
}
