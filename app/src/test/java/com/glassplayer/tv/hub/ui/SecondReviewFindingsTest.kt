package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.hub.data.DebridException
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.MultiDebridRouter
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.RdUnrestrictedLink
import com.glassplayer.tv.hub.data.ResolvedStreamResult
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.planNetworkRetry
import com.glassplayer.tv.hub.voice.LocalVoiceCommand
import com.glassplayer.tv.hub.voice.LocalVoiceCommandParser
import com.glassplayer.tv.hub.voice.OpenAiKeyRejection
import com.glassplayer.tv.hub.voice.OpenAiVoiceClient
import com.glassplayer.tv.hub.voice.transcribeWithKey
import java.io.IOException
import java.lang.reflect.Proxy
import kotlin.coroutines.Continuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecondReviewFindingsTest {

    // ── 1. A queued error belongs to the playback that raised it ────────────

    private val url = "https://cdn.example/a.mkv"

    private fun session(sourceId: String) = HubPlaybackSession(
        request = MediaRequest(url = url, title = "Movie"),
        activeSourceId = sourceId
    )

    @Test
    fun aLateErrorFromTheOldSourceIsIgnoredAfterASwitchToTheSameUrl() {
        val playback = PlaybackGeneration()
        val a = playback.bind(null, session("a"))
        val b = playback.bind(a, session("b"))
        // A's player reports the id it was bound with, after B is already on screen
        assertNull(failedPlaybackFor(b, a.playbackId, url))
        assertEquals(b, failedPlaybackFor(b, b.playbackId, url))
        // Same request, so it is re-keyed and B gets its own player and callback
        assertTrue(b.request != a.request)
        // Details added later keep the id; navigating to what is already playing is not a new playback
        assertEquals(b.playbackId, b.copy(episodeTitle = "Pilot").playbackId)
        assertTrue(playback.isAlreadyBound(b, b.copy(playbackId = 0L)))
        assertFalse(playback.isAlreadyBound(b, session("c")))
    }

    // ── 2. An addon's own link is not credited to a debrid provider ─────────

    private val ranked = RankedStream(
        stream = ScraperStream(title = "Movie.mkv", infoHash = "a".repeat(40), source = "addon"),
        score = 1
    )

    /** A provider that answers every resolve with a link carrying [id]. */
    private fun providerReturning(id: String): DebridProvider = Proxy.newProxyInstance(
        DebridProvider::class.java.classLoader,
        arrayOf(DebridProvider::class.java)
    ) { _, method, args ->
        check(method.name == "resolveBestCachedStream" && args.last() is Continuation<*>) { method.name }
        ResolvedStreamResult(
            ranked,
            RdUnrestrictedLink(id = id, filename = "Movie.mkv", downloadUrl = "https://cdn.example/a.mkv")
        )
    } as DebridProvider

    private fun creditedFor(id: String): String? = runBlocking {
        MultiDebridRouter(listOf(MultiDebridRouter.ProviderEntry("Real-Debrid", providerReturning(id)) { true }))
            .resolveBestCachedStream(listOf(ranked))
            .providerName
    }

    @Test
    fun onlyLinksTheProviderServedAreCreditedToIt() {
        listOf("direct_0", "ad_direct_1", "torbox_direct_2", "pm_direct_3").forEach {
            assertNull(it, creditedFor(it))
        }
        assertEquals("Real-Debrid", creditedFor("ABCDEF123"))
        assertEquals("Real-Debrid", creditedFor("torbox_12_3"))
        // So a reconnect after a dead addon link still asks every provider
        assertNull(planNetworkRetry(2001, false, creditedFor("direct_0"), listOf("Real-Debrid", "TorBox"))!!.skipProvider)
    }

    // ── 3. Next Episode steps share one deadline ────────────────────────────

    @Test
    fun aBudgetBoundsTheStepAndNoBudgetLeavesItAlone() = runBlocking {
        val error = runCatching { ResolveDeadline(timeoutMs = 50L).bound { delay(5_000); "late" } }
            .exceptionOrNull()
        assertTrue(error is DebridException)
        val none: ResolveDeadline? = null
        assertEquals("done", none.bound { "done" })
    }

    @Test
    fun aSpentBudgetFailsTheCloudStepWithTheTimeoutMessage() = runBlocking {
        var now = 0L
        val deadline = ResolveDeadline(timeoutMs = 15_000L, nanoTime = { now })
        // "Nothing in the cloud" is an answer, not a timeout
        assertNull(deadline.bound<String?> { null })
        now = 15_000L * 1_000_000L
        val error = runCatching { deadline.bound<String?> { delay(5_000); "cloud" } }.exceptionOrNull()
        assertTrue(error is DebridException)
        assertTrue(error!!.message!!.startsWith("Stream took too long"))
    }

    // ── Reconnect is only spent by a replay ─────────────────────────────────

    @Test
    fun aReconnectSupersededDuringBackoffDoesNotSpendTheNextSourcesRetry() = runBlocking {
        val playback = PlaybackGeneration()
        val a = playback.bind(null, session("a"))
        var onScreen = a
        var replayed = false
        reconnect<String>(
            playback = playback,
            live = { failedPlaybackFor(onScreen, a.playbackId, url) },
            replay = { _, _ -> replayed = true },
            wait = { onScreen = playback.bind(a, session("b")) }
        ) { throw IOException("offline") }
        assertFalse(replayed)
        assertFalse(playback.retryUsed)
    }

    @Test
    fun aCancelledReconnectSpendsNothing() = runBlocking {
        val playback = PlaybackGeneration()
        val a = playback.bind(null, session("a"))
        runCatching {
            reconnect<String>(playback, { a }, { _, _ -> }, wait = { throw CancellationException("left") }) {
                throw IOException("offline")
            }
        }
        assertFalse(playback.retryUsed)
    }

    @Test
    fun aReplaySpendsTheRetryUntilTheViewerStartsSomethingElse() = runBlocking {
        val playback = PlaybackGeneration()
        var onScreen = playback.bind(null, session("a"))
        reconnect<String>(
            playback = playback,
            live = { onScreen },
            replay = { live, _ -> onScreen = playback.bind(live, live) },
            wait = {}
        ) { throw IOException("offline") }
        assertTrue(playback.retryUsed)
        playback.bind(onScreen, session("b"))
        assertFalse(playback.retryUsed)
    }

    // ── 4. No replacement means one more try of the same URL ────────────────

    @Test
    fun aFailedReplacementBacksOffThenReplaysTheSameUrl() = runBlocking {
        val waits = mutableListOf<Long>()
        val result = replacementOrSameUrl<String>(wait = { waits.add(it) }) { throw IOException("offline") }
        assertNull(result)
        assertEquals(listOf(SAME_URL_RETRY_BACKOFF_MS), waits)
        // The automatic retry is spent, so a second error is shown to the viewer
        assertNull(planNetworkRetry(2001, true, null, emptyList()))
    }

    @Test
    fun aFoundReplacementDoesNotWaitAndCancellationPropagates() = runBlocking {
        val waits = mutableListOf<Long>()
        assertEquals("fresh", replacementOrSameUrl(wait = { waits.add(it) }) { "fresh" })
        val cancelled = runCatching {
            replacementOrSameUrl<String>(wait = { waits.add(it) }) { throw CancellationException("viewer left") }
        }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
        assertTrue(waits.isEmpty())
    }

    // ── 5. A refused key is not used again ──────────────────────────────────

    @Test
    fun aRefusedKeyStaysUnusableUntilItChanges() {
        listOf(401, 403).forEach { status ->
            val rejection = OpenAiKeyRejection()
            rejection.record("sk-old", OpenAiVoiceClient.OpenAiApiException(status, "refused"))
            assertFalse(rejection.isUsable("sk-old"))
            assertTrue(rejection.isUsable("sk-new"))
        }
    }

    @Test
    fun outagesAndQuotaDoNotCondemnTheKey() {
        val rejection = OpenAiKeyRejection()
        rejection.record("sk", OpenAiVoiceClient.OpenAiApiException(429, "quota"))
        rejection.record("sk", OpenAiVoiceClient.OpenAiApiException(500, "down"))
        rejection.record("sk", IOException("offline"))
        assertTrue(rejection.isUsable("sk"))
        assertFalse(rejection.isUsable(null))
        assertFalse(rejection.isUsable(" "))
    }

    @Test
    fun aRefusalIsRecordedAgainstTheKeyThatWasSent() = runBlocking {
        val rejection = OpenAiKeyRejection()
        var storedKey = "sk-old"
        var sent = ""
        transcribeWithKey(storedKey, rejection) { key ->
            sent = key
            storedKey = "sk-new" // the viewer saves another key while the request is in flight
            throw OpenAiVoiceClient.OpenAiApiException(401, "refused")
        }
        assertEquals("sk-old", sent)
        assertFalse(rejection.isUsable("sk-old"))
        assertTrue(rejection.isUsable(storedKey))
    }

    // ── A play request during playback leaves only for a match ──────────────

    private fun title(name: String) = MediaItemMeta(tmdbId = 1, mediaType = "movie", title = name)

    @Test
    fun playItLouderKeepsPlayingWhenNothingMatches() = runBlocking {
        // Never even looked up now; a lookup for it would still open nothing
        assertEquals(LocalVoiceCommand.UnsupportedInPlayer, inPlayer("play it louder"))
        listOf(emptyList(), listOf(title("Louder Than Bombs"))).forEach { results ->
            var opened = false
            var hinted = false
            openOnlyOnMatch(
                lookup = { voiceTitleMatch("it louder", results) },
                stillPlaying = { true },
                open = { opened = true },
                reject = { hinted = true }
            )
            assertFalse(opened)
            assertTrue(hinted)
        }
    }

    @Test
    fun aMatchedTitleOpensAndAFailedLookupDoesNot() = runBlocking {
        var opened: MediaItemMeta? = null
        var hints = 0
        val match = title("The Godfather")
        openOnlyOnMatch({ voiceTitleMatch("godfather", listOf(match)) }, { true }, { opened = it }, { hints++ })
        assertEquals(match, opened)
        openOnlyOnMatch<MediaItemMeta>({ throw IOException("offline") }, { true }, { opened = null }, { hints++ })
        assertEquals(1, hints)
        assertEquals(match, opened)
        // The viewer already left the player: neither open nor hint
        openOnlyOnMatch({ match }, { false }, { opened = null }, { hints++ })
        assertEquals(1, hints)
        assertEquals(match, opened)
    }

    // ── 6. An unknown command never closes the player ───────────────────────

    private fun inPlayer(transcript: String) =
        LocalVoiceCommandParser.parse(transcript, isInPlayer = true, hasOpenAiKey = false)

    @Test
    fun anUnsupportedCommandDuringPlaybackStaysInThePlayer() {
        listOf("turn up the volume", "make it brighter", "who is that", "stop the movie").forEach {
            assertEquals(it, LocalVoiceCommand.UnsupportedInPlayer, inPlayer(it))
        }
        assertEquals(
            TranscriptRoute.Command(LocalVoiceCommand.UnsupportedInPlayer),
            planTranscriptRoute("turn up the volume", false, isInPlayer = true, false, openAiUsable = false)
        )
    }

    @Test
    fun playerCommandsAndExplicitRequestsStillWork() {
        assertEquals(LocalVoiceCommand.Pause, inPlayer("pause"))
        assertEquals(LocalVoiceCommand.OpenHome, inPlayer("go home"))
        assertEquals(LocalVoiceCommand.PlayTitle("Dune"), inPlayer("play Dune"))
        assertEquals(LocalVoiceCommand.SearchQuery("Arrival"), inPlayer("search for Arrival"))
        assertEquals(
            LocalVoiceCommand.SearchQuery("horror movies from the 1990s"),
            inPlayer("show me horror movies from the 1990s")
        )
        // Outside the player an unknown phrase is still a search
        assertTrue(
            LocalVoiceCommandParser.parse("who is that", isInPlayer = false, hasOpenAiKey = false)
                is LocalVoiceCommand.SearchQuery
        )
    }

    // ── 7. A filterable genre request does not depend on OpenAI ─────────────

    @Test
    fun genreRequestsGoToDiscoveryBeforeOpenAi() {
        val query = "horror movies from the 1990s"
        assertFalse(usesSmartBrainFirst(query, smartBrain = true, hasTmdbKey = true))
        val similar = "movies like Interstellar"
        assertTrue(usesSmartBrainFirst(similar, smartBrain = true, hasTmdbKey = true))
        assertFalse(usesSmartBrainFirst(similar, smartBrain = false, hasTmdbKey = true))
    }

    private fun spoken(text: String, inPlayer: Boolean = false, tmdb: Boolean = true) = planTranscriptRoute(
        transcript = text,
        hasLivePlayer = false,
        isInPlayer = inPlayer,
        isOnSearchScreen = false,
        openAiUsable = true,
        hasTmdbKey = tmdb
    )

    @Test
    fun aSpokenGenreRequestOnHomeNeverReachesSmartBrain() {
        val query = "horror movies from the 1990s"
        assertEquals(TranscriptRoute.Search(query, query), spoken(query))
        assertEquals(TranscriptRoute.SmartBrain, spoken(query, tmdb = false))
        assertEquals(TranscriptRoute.Command(LocalVoiceCommand.SearchQuery(query)), spoken(query, inPlayer = true))
        assertEquals(TranscriptRoute.SmartBrain, spoken("movies like Interstellar"))
    }
}
