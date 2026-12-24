package com.glassplayer.tv.hub.ui

import android.os.Looper
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.R
import com.glassplayer.tv.ScrobbleEvent
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.HomeCacheClient
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.RatingEvidence
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.data.RdTorrentDetails
import com.glassplayer.tv.hub.data.RdUnrestrictedLink
import com.glassplayer.tv.hub.data.ResolvedStreamResult
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.data.TvEpisodeMeta
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import com.glassplayer.tv.hub.voice.ConversationTurn
import com.glassplayer.tv.hub.voice.CuratedTitleQuery
import com.glassplayer.tv.hub.voice.VoiceIntent
import com.glassplayer.tv.hub.voice.VoiceIntentClient
import com.glassplayer.tv.hub.voice.VoiceMediaCandidate
import com.glassplayer.tv.hub.voice.VoiceSessionController
import com.glassplayer.tv.hub.voice.VoiceSessionState
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Invariant: a Kids viewer opens and plays admitted titles only, plus more of the playback kept on screen. */
@RunWith(RobolectricTestRunner::class)
class KidsPlaybackGateTest {

    private val opened = mutableListOf<HubViewModel>()
    private lateinit var originalLocale: Locale
    private val admitted = MediaItemMeta(tmdbId = 77, imdbId = "tt0000077", mediaType = "movie", title = "Film", certification = "G")
    private val adultFilm = MediaItemMeta(tmdbId = 88, imdbId = "tt0000088", mediaType = "movie", title = "Adult", certification = "R")
    private val unrated = MediaItemMeta(tmdbId = 99, imdbId = "tt0000099", mediaType = "movie", title = "Unknown")
    private val ranked = RankedStream(stream = ScraperStream(infoHash = "abc123", title = "Source"), score = 0)
    private val hour = 3_600_000L

    @Before fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        FakeAndroidKeyStore.install()
    }

    @After fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        FakeAndroidKeyStore.uninstall()
        Locale.setDefault(originalLocale)
    }

    private class FakeDebrid : DebridProvider {
        val calls = CopyOnWriteArrayList<String>()

        override suspend fun resolveBestCachedStream(
            rankedStreams: List<RankedStream>,
            maxAttempts: Int,
            season: Int?,
            episode: Int?,
            onProgress: ((String) -> Unit)?
        ): ResolvedStreamResult {
            calls += "resolve"
            val link = RdUnrestrictedLink(id = "r1", filename = "next.mkv", downloadUrl = "http://127.0.0.1:1/next.mkv")
            return ResolvedStreamResult(rankedStream = rankedStreams.first(), unrestrictedLink = link)
        }

        override suspend fun orderMagnet(magnetOrHash: String): Result<RdTorrent> = Result.failure(IOException("unused"))

        override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean): List<RdTorrent> {
            calls += "list"
            return emptyList()
        }

        override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> =
            Result.failure(IOException("unused"))

        override suspend fun unrestrictDirectLink(link: String): Result<String> = Result.failure(IOException("unused"))

        override suspend fun deleteTorrent(torrentId: String) = Unit

        override fun clearAllCaches() = Unit
    }

    private fun fakeHttp(body: String, count: AtomicInteger = AtomicInteger()): OkHttpClient =
        OkHttpClient.Builder().addInterceptor { chain ->
            count.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()

    private fun Any.replace(name: String, value: Any) {
        javaClass.getDeclaredField(name).apply { isAccessible = true }.set(this, value)
    }

    /** A debrid key that is not Real-Debrid and a TMDB that never leaves the machine. */
    private fun viewModel(debrid: FakeDebrid): HubViewModel =
        HubViewModel(RuntimeEnvironment.getApplication()).also {
            opened += it
            val tmdbHttp = fakeHttp("""{"results":[],"genres":[],"cast":[]}""")
            it.replace("tmdbClient", TmdbClient(apiKeyProvider = { "test" }, baseUrl = "http://tmdb.invalid", httpClient = tmdbHttp))
            it.keyStore.saveTorBoxApiKey("test-key")
            it.keyStore.setPreferredSubtitleLang("off")
            it.debridProvider = debrid
        }

    private fun HubViewModel.kids() {
        kidsRatings.store.put("movie", admitted.tmdbId, RatingEvidence("PG", emptyList()))
        assertTrue(toggleProfileKidsMode(activeProfile.value.id))
        _toastMessage.value = null
    }

    private fun pumpUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
    }

    private fun session(meta: MediaItemMeta, season: Int? = null, episode: Int? = null, next: TvEpisodeMeta? = null) =
        HubPlaybackSession(
            request = MediaRequest(url = "http://127.0.0.1:1/v.mkv", title = meta.title),
            meta = meta, season = season, episode = episode, nextEpisode = next
        )

    private val HubViewModel.playing: HubPlaybackSession? get() = (currentRoute.value as? HubRoute.Player)?.session

    @Test fun kidsCannotOpenOrPlayAnUnadmittedTitleByAnyDoor() {
        val debrid = FakeDebrid()
        val vm = viewModel(debrid)
        vm.kids()
        vm.kidsRatings.store.put("movie", adultFilm.tmdbId, RatingEvidence("R", emptyList()))
        vm.kidsRatings.store.put("movie", unrated.tmdbId, RatingEvidence(null, emptyList()))
        val refusal = vm.str(R.string.viewer_title_unavailable)
        val route = vm.currentRoute.value

        listOf(adultFilm, unrated).forEach { meta ->
            val doors: List<HubViewModel.() -> Unit> = listOf(
                { smartPlay(meta) },
                { navigateTo(HubRoute.Detail(meta)) },
                { openDeepLink(meta.mediaType, meta.tmdbId) },
                { playManualStream(meta, ranked) },
                { navigateTo(HubRoute.Player(session(meta))) },
                {
                    resumeContinueWatching(
                        WatchProgressEntry(
                            tmdbId = meta.tmdbId, imdbId = meta.imdbId, mediaType = meta.mediaType, title = meta.title,
                            positionMs = hour / 2, durationMs = hour
                        )
                    )
                }
            )
            doors.forEach { door ->
                vm._toastMessage.value = null
                vm.door()
                assertEquals(refusal, vm.toastMessage.value)
                assertEquals(route, vm.currentRoute.value)
                assertNull(vm.resolveJob)
            }
        }
        assertTrue(debrid.calls.isEmpty())
    }

    @Test fun anAdmittedTitleStaysAdmittedWhenDetailReloadsItWithoutARating() {
        val vm = viewModel(FakeDebrid())
        vm.kids()
        vm.navigateTo(HubRoute.Detail(admitted))
        assertEquals(HubRoute.Detail(admitted), vm.currentRoute.value)
        assertTrue(vm.admitsTitle(admitted.copy(certification = null)))
        assertFalse(vm.admitsTitle(admitted.copy(certification = "R")))
    }

    /** A ready TV episode in the Home Cache that shares the movie's numeric id. */
    private fun HubViewModel.cachedEpisode(lookups: AtomicInteger) {
        val jobs = """[{"id":"1","title":"Show S1E1","status":"ready","tmdb_id":77,"stream_url":"http://cache.invalid/e.mkv"}]"""
        replace("homeCacheClient", HomeCacheClient(fakeHttp(jobs, lookups)))
        keyStore.setHomeCacheServerUrl("http://cache.invalid")
    }

    private fun playWithNoSources(vm: HubViewModel) {
        vm.smartPlay(admitted)
        pumpUntil { vm.detailState.value.errorMessage != null || vm.playing != null }
    }

    @Test fun kidsNeverAskTheHomeCacheOrTheCloud() {
        val lookups = AtomicInteger()
        val debrid = FakeDebrid()
        val vm = viewModel(debrid)
        vm.cachedEpisode(lookups)
        vm.kids()
        playWithNoSources(vm)

        assertEquals(0, lookups.get())
        assertFalse("list" in debrid.calls)
        assertNull(vm.playing)
    }

    @Test fun anAdultMovieNeverReusesACachedEpisode() {
        val lookups = AtomicInteger()
        val vm = viewModel(FakeDebrid())
        vm.cachedEpisode(lookups)
        playWithNoSources(vm)

        assertEquals(1, lookups.get())
        assertNull(vm.playing)
    }

    @Test fun aKidsCloudOnlyListIsRefusedWithoutATorrentRequest() {
        val debrid = FakeDebrid()
        val vm = viewModel(debrid)
        vm.kids()
        vm.voiceController.replaceIntent(VoiceIntent.CuratedList("List", listOf(CuratedTitleQuery("Film")), onlyInCloud = true))
        val answer = vm.scope.async { vm.voiceController.handleTranscript("what is in my cloud", playerLive = false) }
        pumpUntil { answer.isCompleted }

        val state = vm.voiceController.state.value
        assertEquals(vm.neutralVoiceRefusal(), (state as VoiceSessionState.Clarifying).message)
        assertTrue(debrid.calls.isEmpty())
    }

    private fun VoiceSessionController.replaceIntent(intent: VoiceIntent) {
        replace("intentClient", object : VoiceIntentClient {
            override suspend fun parseIntent(
                transcript: String,
                conversationHistory: List<ConversationTurn>,
                activeMovieContext: ActiveMovieContext?,
                candidates: List<VoiceMediaCandidate>
            ): VoiceIntent = intent
        })
    }

    @Test fun aReplacedViewersPlayerLeavesNothingBehind() {
        val vm = viewModel(FakeDebrid())
        val other = vm.createProfile("Other", 0xFF4A90E2L, false)
        vm.navigateTo(HubRoute.Player(session(admitted)))
        val old = vm.playing!!
        vm.scrobbleLifecycle(old, ScrobbleEvent.PAUSED, hour / 2, hour)
        vm.lastWatchNextPosMs = hour / 2
        assertTrue(vm.switchProfile(other.id))

        assertNull(vm.lastScrobbleKey)
        assertNull(vm.lastScrobbleAction)
        assertNull(vm.lastWatchNextPosMs)
        vm.recordPlaybackProgress(old, hour / 2, hour, false, watchedMs = hour / 2)
        vm.scrobbleLifecycle(old, ScrobbleEvent.EXIT, hour / 2, hour)
        assertNull(vm.lastScrobbleKey)
        assertTrue(vm.watchProgressStore.getContinueWatching().none { it.tmdbId == admitted.tmdbId })
    }

    private val next = TvEpisodeMeta(seasonNumber = 1, episodeNumber = 2, title = "Two")
    private val show = MediaItemMeta(tmdbId = 5, mediaType = "tv", title = "Show")

    /** An adult starts a series, then Kids is switched on with the player kept. [rated]: stored evidence allows it. */
    private fun keptSeries(vm: HubViewModel, meta: MediaItemMeta = show, rated: Boolean = true): HubPlaybackSession {
        vm.navigateTo(HubRoute.Player(session(meta, season = 1, episode = 1, next = next)))
        val running = vm.playing!!
        if (rated) vm.kidsRatings.store.put("tv", meta.tmdbId, RatingEvidence("PG", emptyList()))
        vm.kids()
        assertEquals(running.playbackId, vm.playing?.playbackId) // the running episode plays on
        return vm.playing!!
    }

    private fun assertNextEpisodeRefused(vm: HubViewModel, kept: HubPlaybackSession) {
        vm.playNextEpisode(kept)

        assertEquals(vm.str(R.string.viewer_title_unavailable), vm.toastMessage.value)
        assertEquals(kept, vm.playing)
        assertNull(vm.resolveJob?.takeIf { it.isActive })
        assertNull(vm.detailState.value.errorMessage)
    }

    @Test fun anUnratedKeptSeriesStartsNoPrefetchedNextEpisode() {
        val debrid = FakeDebrid()
        val vm = viewModel(debrid)
        val kept = keptSeries(vm, rated = false)
        vm.prefetchedNextStreams["5:s1e2"] = listOf(ranked)

        assertNextEpisodeRefused(vm, kept)
        assertTrue(vm.prefetchedNextStreams.containsKey("5:s1e2"))
        assertTrue(debrid.calls.isEmpty())
    }

    @Test fun anUnratedKeptSeriesStartsNoOrdinaryNextEpisode() {
        val debrid = FakeDebrid()
        val vm = viewModel(debrid)
        val kept = keptSeries(vm, show.copy(imdbId = "tt0000005"), rated = false)

        assertNextEpisodeRefused(vm, kept)
        assertTrue(debrid.calls.isEmpty())
    }

    private fun assertUnrelatedRefused(vm: HubViewModel) {
        val kept = vm.playing!!
        vm.smartPlay(unrated)
        vm.navigateTo(HubRoute.Player(session(unrated)))
        vm.playNextEpisode(session(unrated, season = 1, episode = 1, next = next).copy(playbackId = kept.playbackId + 1000))
        assertEquals(kept, vm.playing)
        assertNull(vm.resolveJob?.takeIf { it.isActive })
    }

    @Test fun aPrefetchedNextEpisodeContinuesTheKeptSeriesOnly() {
        val vm = viewModel(FakeDebrid())
        val kept = keptSeries(vm)
        assertUnrelatedRefused(vm)
        vm.prefetchedNextStreams["5:s1e2"] = listOf(ranked)
        vm.playNextEpisode(kept)
        pumpUntil { vm.playing?.episode == 2 }

        assertEquals(show.tmdbId, vm.playing?.meta?.tmdbId)
    }

    @Test fun anOrdinaryNextEpisodePassesTheGateForTheKeptSeries() {
        val vm = viewModel(FakeDebrid())
        val kept = keptSeries(vm, show.copy(imdbId = "tt0000005"))
        assertUnrelatedRefused(vm)
        vm.playNextEpisode(kept)
        pumpUntil { vm.detailState.value.errorMessage != null }

        // No addon is configured: reaching the source search is what proves the episode was admitted.
        assertEquals(vm.str(R.string.home_error_no_addons), vm.detailState.value.errorMessage)
    }
}
