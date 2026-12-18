package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.WatchProgressEntry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Resume-label race: a slow older read must never overwrite a newer one, nor land on another season/title. */
class DetailRefreshGateTest {
    private fun meta(id: Int = 1, type: String = "tv") = MediaItemMeta(tmdbId = id, mediaType = type, title = "t")
    private fun state(season: Int = 1, m: MediaItemMeta? = meta()) = HubDetailUiState(meta = m, selectedSeason = season)
    private fun entry(pos: Long) = WatchProgressEntry(tmdbId = 1, mediaType = "tv", title = "t", positionMs = pos, durationMs = 100)

    /** Mimics the ViewModel: state starts a read (ticket), later "finishes" it and writes only if admitted. */
    private class Screen(var state: HubDetailUiState) {
        val gate = DetailRefreshGate()
        fun start() = gate.begin(state.refreshKey()!!)
        fun finish(t: DetailRefreshTicket, e: WatchProgressEntry) {
            if (gate.admits(t, state.refreshKey())) state = state.copy(resumeEntry = e)
        }
    }

    @Test fun olderSlowReadFinishingAfterNewerOne_doesNotOverwrite() {
        val s = Screen(state())
        val older = s.start()
        val newer = s.start()
        s.finish(newer, entry(90))
        s.finish(older, entry(10)) // slow read lands last
        assertEquals(90L, s.state.resumeEntry?.positionMs)
    }

    @Test fun olderReadFinishingBeforeNewer_isAlsoDropped() {
        val s = Screen(state())
        val older = s.start()
        val newer = s.start()
        s.finish(older, entry(10))
        assertNull(s.state.resumeEntry)
        s.finish(newer, entry(90))
        assertEquals(90L, s.state.resumeEntry?.positionMs)
    }

    @Test fun readForPreviousSeason_isDroppedAfterSelectSeason() {
        val s = Screen(state(season = 1))
        val t = s.start()
        s.state = s.state.withSeasonSelected(2)
        s.finish(t, entry(50))
        assertNull(s.state.resumeEntry)
    }

    @Test fun mediaTypeOrTitleMismatch_isDropped() {
        val g = DetailRefreshGate()
        val t = g.begin(state(m = meta(1, "tv")).refreshKey()!!)
        assertFalse(g.admits(t, state(m = meta(1, "movie")).refreshKey()))
        assertFalse(g.admits(t, state(m = meta(2, "tv")).refreshKey()))
        assertFalse(g.admits(t, null))
        assertTrue(g.admits(t, state(m = meta(1, "TV")).refreshKey())) // case-insensitive media type
    }

    @Test fun selectSeason_clearsResumeEntryImmediately() {
        val before = state(season = 1).copy(resumeEntry = entry(50))
        val after = before.withSeasonSelected(2)
        assertEquals(2, after.selectedSeason)
        assertNull(after.resumeEntry)
        assertTrue(after.episodeProgressMap.isEmpty())
    }

    private fun read(relative: String): String {
        val f = listOf(File("src/main/$relative"), File("app/src/main/$relative")).firstOrNull { it.exists() }
            ?: error("Could not locate $relative")
        return f.readText()
    }

    @Test fun viewModelWiring_usesGateAndSynchronousSeasonClear() {
        val vm = read("java/com/glassplayer/tv/hub/ui/HubViewModel.kt")
        assertTrue(vm.contains("detailRefreshGate.begin("))
        assertTrue(vm.contains("detailRefreshGate.admits(ticket"))
        assertTrue(vm.contains("it.withSeasonSelected(seasonNumber)"))
    }
}
