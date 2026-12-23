package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RecentSearchStore
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Invariant: profile-scoped search state is captured when a request starts and cleared on a profile switch. */
class ProfileSwitchSearchTest {

    private val mainOnly = MediaItemMeta(tmdbId = 1, mediaType = "movie", title = "Main only")
    private val other = MediaItemMeta(tmdbId = 2, mediaType = "movie", title = "Other")

    private fun slot(kind: String, hold: ProfileSearchSession.(Job) -> Unit) = kind to hold

    /** Every kind of request that can still write to Search, with the job slot it runs in. */
    private val inFlight = listOf(
        slot("typed") { searchJob = it },
        slot("chip") { searchJob = it },
        slot("voice title search") { searchJob = it },
        slot("voice transcript") { voiceTranscriptJob = it },
        slot("next page") { searchMoreJob = it }
    )

    @Test
    fun switchingProfileDuringAnyInFlightSearchCarriesNothingOver() = runBlocking {
        for ((kind, hold) in inFlight) {
            val state = MutableStateFlow(
                HubSearchUiState(
                    query = "main query", results = listOf(mainOnly), isSearching = true,
                    activeChip = "Horror", selectedType = "tv", hasMore = true
                )
            )
            val heading = MutableStateFlow<String?>("Horror")
            val session = ProfileSearchSession(state, heading)
            session.pagination = SearchPaginationSource.Query("main query")
            val answer = CompletableDeferred<List<MediaItemMeta>>()
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                val found = answer.await()
                state.value = HubSearchUiState(query = "main query", results = found)
                heading.value = "late"
            }
            session.hold(job)

            session.endForViewerChange()
            answer.complete(listOf(mainOnly))
            job.join()

            assertTrue(kind, job.isCancelled)
            assertEquals(kind, HubSearchUiState(), state.value)
            assertNull(kind, heading.value)
            assertNull(kind, session.pagination)
        }
    }

    @Test
    fun clearingTheSearchKeepsTheChosenTab() {
        val state = MutableStateFlow(HubSearchUiState(query = "q", results = listOf(mainOnly), selectedType = "tv"))
        ProfileSearchSession(state, MutableStateFlow<String?>(null)).clear()
        assertEquals(HubSearchUiState(selectedType = "tv"), state.value)
    }

    @Test
    fun aSmartBrainAnswerIsRememberedForTheProfileThatAsked() = runBlocking {
        val saved = HashMap<String, String?>()
        val recents = RecentSearchStore(read = { saved[it] }, write = { key, value -> saved[key] = value })
        var active = "main"
        val answer = CompletableDeferred<Int>()
        val pending = launch(start = CoroutineStart.UNDISPATCHED) {
            answerForAsker({ active }, { answer.await() }) { asker, _ -> recents.add(asker, "something scary") }
        }
        active = "kids"
        answer.complete(1)
        pending.join()

        assertEquals(emptyList<String>(), recents.list("kids"))
        assertEquals(listOf("something scary"), recents.list("main"))
    }

    @Test
    fun theViewModelRunsItsSearchesThroughTheSession() {
        val viewModel = source("HubViewModel.kt")
        listOf("searchJob", "searchMoreJob", "voiceTranscriptJob").forEach {
            assertTrue(it, viewModel.contains("var $it: Job? by searchSession::$it"))
        }
        val cancel = viewModel.substringAfter("fun cancelProfileScopedJobs() {").substringBefore("\n    }\n")
        assertTrue(cancel.contains("searchSession.endForViewerChange()"))
        assertTrue(cancel.contains("dismissVoiceImpl()"))
        val dismiss = source("HubViewModelVoiceAndAi.kt")
            .substringAfter("fun HubViewModel.dismissVoiceImpl(").substringBefore("\n}\n")
        assertTrue(dismiss.contains("voiceAttempts.end(")) // the listen itself, mic included
        listOf("fun switchProfile(", "fun toggleProfileKidsMode(", "fun deleteProfile(").forEach {
            val body = viewModel.substringAfter(it).substringBefore("\n    }\n")
            assertTrue(it, body.contains("crossViewerBoundary("))
        }
        val boundary = source("ViewerBoundary.kt")
            .substringAfter("fun HubViewModel.crossViewerBoundary(").substringBefore("\n}\n")
        assertTrue(boundary.contains("resetViewerState(")) // which cancels the jobs, asserted below
        val reset = source("HubViewModelHomeRows.kt")
            .substringAfter("fun HubViewModel.resetViewerState(").substringBefore("\n}\n")
        assertTrue(reset.contains("cancelProfileScopedJobs()"))

        assertTrue(source("HubViewModelVoiceAndAi.kt").contains("completeSmartBrainSearch(asker,"))
        val complete = source("HubViewModelSearch.kt")
            .substringAfter("fun HubViewModel.completeSmartBrainSearch(").substringBefore("\n}\n")
        assertFalse(complete.contains("_activeProfile"))
    }

    @Test
    fun everyViewerChangeDropsTheHeroFacts() {
        // switchProfile, deleteProfile and resetViewerState all go through this one function (asserted above).
        val cancel = source("HubViewModel.kt")
            .substringAfter("fun cancelProfileScopedJobs() {").substringBefore("\n    }\n")
        assertTrue(cancel.contains("heroFactsJob?.cancel()"))
        assertTrue(cancel.contains("heroDetails.clear()"))
    }

    @Test
    fun onlyANewTextSearchMovesTheGridBackToTheTop() {
        val shown = HubSearchUiState(query = "dune", results = listOf(mainOnly))
        assertEquals("", searchScrollKey(HubSearchUiState(results = listOf(mainOnly))))
        assertEquals(searchScrollKey(shown), searchScrollKey(shown.copy(results = listOf(mainOnly, other), page = 2)))
        assertNotEquals(searchScrollKey(shown), searchScrollKey(shown.copy(query = "arrival")))
        assertNotEquals(searchScrollKey(shown), searchScrollKey(shown.copy(results = listOf(other))))
    }

    private fun source(name: String): String {
        val relative = "src/main/java/com/glassplayer/tv/hub/ui/$name"
        return listOf(File(relative), File("app/$relative")).first { it.exists() }.readText()
    }
}
