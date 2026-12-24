package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.voice.CuratedTitleQuery
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A spoken list is matched against the Cloud for adults only, also when it is not a "in my Cloud" request. */
@RunWith(RobolectricTestRunner::class)
class KidsVoiceCloudMatchTest {

    private lateinit var harness: KidsSliceHarness

    @Before fun setUp() {
        harness = KidsSliceHarness()
        harness.answers = { request ->
            if (!request.url.encodedPath.endsWith("/search/multi")) {
                null
            } else if (request.url.queryParameter("query") == "Nothing") {
                200 to """{"results":[]}"""
            } else {
                200 to """{"results":[{"id":701,"media_type":"movie","title":"Alpha","release_date":"2010-01-01",""" +
                    """"genre_ids":[10751],"vote_count":500,"popularity":50}]}"""
            }
        }
    }

    @After fun tearDown() = harness.close()

    /** Resolves the list, waits for the background Cloud matching too, and returns what the account was asked. */
    private fun cloudCallsFor(query: String, kids: Boolean): List<String> {
        val debrid = KidsSliceDebrid()
        val vm = harness.viewModel()
        vm.keyStore.saveTorBoxApiKey("test-key")
        vm.keyStore.setTmdbApiKey("test-key")
        vm.debridProvider = debrid
        if (kids) vm.turnKidsOnForSlice()
        val root = vm.scope.coroutineContext[Job]!!
        val before = root.children.toSet()
        vm.scope.async { vm.voiceDelegate.resolveCuratedList("Saga", listOf(CuratedTitleQuery(query)), false) }
        pumpKidsSlice { (root.children.toSet() - before).none { it.isActive } }
        return debrid.calls.toList()
    }

    @Test fun kidsVoiceListsNeverReadTheCloud() {
        assertEquals(emptyList<String>(), cloudCallsFor("Alpha", kids = true))
    }

    @Test fun adultVoiceListsAreMatchedAgainstTheCloud() {
        assertEquals(listOf("list"), cloudCallsFor("Alpha", kids = false))
    }

    /** A Kids list from search is empty today, so this is what gives the Kids test above its meaning. */
    @Test fun anEmptyAdultListStillReachesTheCloudMatching() {
        assertEquals(listOf("list"), cloudCallsFor("Nothing", kids = false))
    }
}
