package com.glassplayer.tv.hub.ui

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import androidx.tvprovider.media.tv.TvContractCompat
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RatingEvidence
import com.glassplayer.tv.hub.data.RatingStore
import com.glassplayer.tv.hub.data.TvEpisodeMeta
import com.glassplayer.tv.hub.data.WatchProgressEntry
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.launch
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowContentResolver

/** Kids mode: the launcher rows, late list batches, the next-episode prefetch and late player messages. */
@RunWith(RobolectricTestRunner::class)
class KidsReviewThreeTest {

    private class FakeLauncher : ContentProvider() {
        val rows = ConcurrentHashMap<Long, String>()
        private val ids = AtomicLong()

        fun titles(): List<String> = rows.values.map { it.substringAfterLast(':') }.sorted()

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?
        ): Cursor {
            val cursor = MatrixCursor(
                arrayOf(TvContractCompat.WatchNextPrograms._ID, TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID)
            )
            rows.forEach { (id, providerId) -> cursor.addRow(arrayOf<Any>(id, providerId)) }
            return cursor
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = ids.incrementAndGet()
            rows[id] = values?.getAsString(TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID).orEmpty()
            return ContentUris.withAppendedId(uri, id)
        }

        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 1
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int =
            if (rows.remove(ContentUris.parseId(uri)) != null) 1 else 0
    }

    /** Holds one answer back. The wait is far longer than [pumpUntil], so a held request cannot pass by timing out. */
    private class Gate {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
    }

    /** A null [body] fails the request, as does a path with no answer at all. */
    private class Answer(val body: String?, val gate: Gate? = null)

    private val opened = mutableListOf<HubViewModel>()
    private val gates = mutableListOf<Gate>()
    private val requested = CopyOnWriteArrayList<String>()
    private val answers = ConcurrentHashMap<String, Answer>()
    private val launcher = FakeLauncher()
    private val clientField = HubHttpClient::class.java.getDeclaredField("_shared").apply { isAccessible = true }
    private lateinit var originalClient: OkHttpClient

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
        originalClient = HubHttpClient.shared
        clientField.set(HubHttpClient, OkHttpClient.Builder().addInterceptor(Interceptor { answer(it) }).build())
        ShadowContentResolver.registerProviderInternal("android.media.tv", launcher)
    }

    @After fun tearDown() {
        gates.forEach { it.release.countDown() }
        opened.forEach { it.close() }
        opened.clear()
        clientField.set(HubHttpClient, originalClient)
        FakeAndroidKeyStore.uninstall()
    }

    private fun answer(chain: Interceptor.Chain): Response {
        val path = chain.request().url.encodedPath
        requested += path
        val answer = answers.entries.firstOrNull { path.contains(it.key) }?.value ?: throw IOException("offline")
        answer.gate?.let {
            it.entered.countDown()
            it.release.await(60, TimeUnit.SECONDS)
        }
        val body = answer.body ?: throw IOException("offline")
        return Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }

    private fun gate() = Gate().also { gates += it }

    private fun viewModel(): HubViewModel = HubViewModel(RuntimeEnvironment.getApplication()).also { opened += it }

    private fun HubViewModel.kids() = assertTrue(toggleProfileKidsMode(activeProfile.value.id))

    private fun pumpUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!done() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.yield()
        }
        assertTrue("never settled; rows=${launcher.rows.values} requested=$requested", done())
    }

    private fun HubViewModel.allow(type: String, id: Int) = kidsRatings.store.put(type, id, RatingEvidence("PG", emptyList()))

    /** Moves the clock of this view model's rating store ahead by the returned amount. */
    private fun HubViewModel.ratingClock(): AtomicLong {
        val ahead = AtomicLong()
        val clock: () -> Long = { System.currentTimeMillis() + ahead.get() }
        RatingStore::class.java.getDeclaredField("clock").apply { isAccessible = true }.set(kidsRatings.store, clock)
        return ahead
    }

    private fun askedForARating() = requested.any { Regex("/(movie|tv)/\\d+$").containsMatchIn(it) }

    // Watch Next

    private fun entry(id: Int) = WatchProgressEntry(
        tmdbId = id, imdbId = null, mediaType = "movie", title = "Title $id",
        positionMs = 600_000L, durationMs = 6_000_000L
    )

    private fun HubViewModel.watched(vararg entries: WatchProgressEntry) =
        entries.forEach { assertTrue(watchProgressStore.upsertProgress(it)) }

    private fun HubViewModel.publishedByAnAdult() {
        watched(entry(1), entry(2))
        refreshContinueWatchingAndCreds()
        pumpUntil { launcher.titles() == listOf("1", "2") }
    }

    @Test fun kidsRowsLeaveBeforeTheRatingLookupsAnswer() {
        val vm = viewModel()
        vm.keyStore.setTmdbApiKey("test-key")
        vm.publishedByAnAdult()
        vm.allow("movie", 2)
        answers["/movie/1"] = Answer(null, gate())

        vm.kids()

        pumpUntil { launcher.titles() == listOf("2") }
        assertFalse(vm.watchNextJob!!.isCompleted) // the lookup for title 1 is still held
    }

    @Test fun adultRowsAreAllPublishedWithNoRatingRequest() {
        val vm = viewModel()
        vm.keyStore.setTmdbApiKey("test-key")

        vm.publishedByAnAdult()

        assertFalse(askedForARating())
    }

    @Test fun anExpiredKidsTitleLeavesTheLauncher() {
        val vm = viewModel()
        val ahead = vm.ratingClock()
        vm.watched(entry(1), entry(2))
        vm.allow("movie", 1)
        vm.allow("movie", 2)
        vm.kids()
        pumpUntil { launcher.titles() == listOf("1", "2") }

        ahead.set(RatingStore.FOUND_TTL_MS + 1L)
        vm.allow("movie", 2) // looked up again; title 1 was not
        vm.dropUnadmitted() // what the expiry timer runs

        pumpUntil { launcher.titles() == listOf("2") }
    }

    // A list batch

    private fun film(id: Int) = MediaItemMeta(tmdbId = id, mediaType = "movie", title = "Film $id", posterPath = "/p.jpg")

    private val ratedG = JSONObject()
        .put("id", 1)
        .put("genres", JSONArray())
        .put(
            "release_dates",
            JSONObject().put(
                "results",
                JSONArray().put(
                    JSONObject()
                        .put("iso_3166_1", "US")
                        .put("release_dates", JSONArray().put(JSONObject().put("certification", "G")))
                )
            )
        )
        .toString()

    /** Title 1 is rated at once, title 2 is held; [expire] runs out title 1 meanwhile. */
    private fun heldBatch(expire: Boolean): List<Int> {
        val vm = viewModel()
        vm.keyStore.setTmdbApiKey("test-key")
        vm.kids()
        val ahead = vm.ratingClock()
        val held = gate()
        answers["/movie/1"] = Answer(ratedG)
        answers["/movie/2"] = Answer(null, held)
        var shown: List<MediaItemMeta>? = null
        val job = vm.scope.launch { shown = vm.listable(listOf(film(1), film(2))) }
        pumpUntil { held.entered.count == 0L && vm.kidsRatings.store.peek("movie", 1) != null }

        if (expire) ahead.set(RatingStore.FOUND_TTL_MS + 1L)
        held.release.countDown()
        pumpUntil { job.isCompleted }

        return shown!!.map { it.tmdbId }
    }

    @Test fun aRatingThatRunsOutWhileTheBatchWaitsIsNotPublished() {
        assertEquals(emptyList<Int>(), heldBatch(expire = true))
    }

    @Test fun aRatingStillCurrentAfterTheWaitIsPublished() {
        assertEquals(listOf(1), heldBatch(expire = false))
    }

    // Next-episode prefetch, stage 1

    private val show = MediaItemMeta(tmdbId = 5, mediaType = "tv", title = "Show", imdbId = "tt0000005")
    private val nextKey = "5:s1e2"
    private val hour = 3_600_000L

    private fun HubViewModel.play(session: HubPlaybackSession): HubPlaybackSession {
        navigateTo(HubRoute.Player(session))
        return (currentRoute.value as HubRoute.Player).session
    }

    private fun HubViewModel.playEpisode(): HubPlaybackSession {
        keyStore.setScraperBaseUrls(listOf("http://addon.test"))
        return play(
            HubPlaybackSession(
                request = MediaRequest(url = "file:///episode.mkv", title = "Show"),
                meta = show,
                season = 1,
                episode = 1,
                nextEpisode = TvEpisodeMeta(seasonNumber = 1, episodeNumber = 2, title = "Two")
            )
        )
    }

    private fun HubViewModel.nearTheEnd(session: HubPlaybackSession) = onPlaybackProgressTick(session, hour * 5 / 6, hour)

    private val oneStream = JSONObject().put(
        "streams",
        JSONArray().put(
            JSONObject()
                .put("infoHash", "a".repeat(40))
                .put("title", "Show S01E02 1080p")
        )
    ).toString()

    private fun HubViewModel.hasPrefetched() = prefetchedNextStreams[nextKey].orEmpty().isNotEmpty()

    @Test fun anUnadmittedKidsPlaybackPrefetchesNothing() {
        val vm = viewModel()
        val session = vm.playEpisode()
        vm.kids() // the player stays, with no evidence for the series

        vm.nearTheEnd(session)

        assertTrue(vm.prefetchedNextStreamJobs.isEmpty())
        assertTrue(vm.prefetchedNextStreams.isEmpty())
    }

    @Test fun aPrefetchStartedForThePreviousViewerIsDiscarded() {
        val vm = viewModel()
        val session = vm.playEpisode()
        val held = gate()
        answers["/stream/series/"] = Answer(oneStream, held)
        vm.nearTheEnd(session)
        pumpUntil { held.entered.count == 0L }
        val job = vm.prefetchedNextStreamJobs.values.single()

        vm.kids()

        assertTrue(vm.prefetchedNextStreams.isEmpty())
        held.release.countDown()
        pumpUntil { job.isCompleted }
        assertTrue(vm.prefetchedNextStreams.isEmpty())
    }

    @Test fun anAdultPrefetchIsStored() {
        val vm = viewModel()
        val session = vm.playEpisode()
        answers["/stream/series/"] = Answer(oneStream)

        vm.nearTheEnd(session)

        pumpUntil { vm.hasPrefetched() }
        assertFalse(askedForARating())
    }

    @Test fun anAdmittedKidsPrefetchIsStored() {
        val vm = viewModel()
        val session = vm.playEpisode()
        answers["/stream/series/"] = Answer(oneStream)
        vm.allow("tv", 5)
        vm.kids()

        vm.nearTheEnd(session)

        pumpUntil { vm.hasPrefetched() }
    }

    // Late player messages. Nothing resumes on Main until the looper is pumped, so the switch always comes first.

    private val laterToast = "someone else's screen"

    private fun HubViewModel.playFilm(): HubPlaybackSession {
        val transcript = File(RuntimeEnvironment.getApplication().cacheDir, "review_three.srt")
        transcript.writeText("1\n00:00:01,000 --> 00:00:04,000\nHello there.\n")
        return play(
            HubPlaybackSession(
                request = MediaRequest(url = "file:///film.mkv", title = "Film"),
                meta = MediaItemMeta(tmdbId = 77, mediaType = "movie", title = "Film"),
                subtitleSrtFilePath = transcript.absolutePath
            )
        )
    }

    /** The viewer changes with the player kept (or not at all), then the newer screen shows its own message. */
    private fun HubViewModel.thenViewer(changes: Boolean) {
        if (changes) kids()
        showToast(laterToast, 31_536_000_000L) // a year: pumping moves the looper clock and must not expire it
    }

    private fun chat(content: JSONObject, gate: Gate? = null) = Answer(
        JSONObject().put(
            "choices",
            JSONArray().put(JSONObject().put("message", JSONObject().put("content", content.toString())))
        ).toString(),
        gate
    )

    private fun chapters(changes: Boolean): HubViewModel {
        val vm = viewModel()
        vm.keyStore.setOpenAiApiKey("test-key")
        vm.playFilm()
        val held = gate()
        answers["/chat/completions"] = chat(
            JSONObject().put("chapters", JSONArray().put(JSONObject().put("title", "Opening").put("startSec", 1))),
            held
        )
        vm.generateAiChaptersForActiveSession()
        val job = vm.aiChaptersJob!!
        vm.thenViewer(changes)
        held.release.countDown()
        pumpUntil { job.isCompleted }
        return vm
    }

    @Test fun lateAiChaptersDoNotReachTheNextViewer() {
        val vm = chapters(changes = true)

        assertTrue(vm.aiChapters.value.isEmpty())
        assertEquals(laterToast, vm.toastMessage.value)
        assertFalse(vm.isGeneratingAiChapters.value)
    }

    @Test fun anAdultGetsTheirAiChapters() {
        val vm = chapters(changes = false)

        assertEquals(1, vm.aiChapters.value.size)
        assertNotEquals(laterToast, vm.toastMessage.value)
    }

    private fun translation(changes: Boolean): HubViewModel {
        val vm = viewModel()
        vm.keyStore.setOpenAiApiKey("test-key")
        vm.playFilm()
        val held = gate()
        answers["/chat/completions"] = chat(JSONObject().put("lines", JSONArray().put("Bonjour.")), held)
        vm.translateSubtitlesForActiveSession("French") { _, _, _ -> }
        val job = vm.translateSubtitlesJob!!
        vm.thenViewer(changes)
        held.release.countDown()
        pumpUntil { job.isCompleted }
        return vm
    }

    @Test fun aLateTranslationMessageIsDropped() {
        assertEquals(laterToast, translation(changes = true).toastMessage.value)
    }

    @Test fun anAdultHearsThatTheTranslationLoaded() {
        assertNotEquals(laterToast, translation(changes = false).toastMessage.value)
    }

    private fun HubViewModel.openSubtitlesAnswers(vararg found: JSONObject, gate: Gate? = null) {
        keyStore.setOpenSubtitlesApiKey("test-key")
        val data = JSONArray()
        found.forEach { data.put(it) }
        answers["/api/v1/subtitles"] = Answer(JSONObject().put("data", data).toString(), gate)
    }

    private val oneSubtitle = JSONObject().put(
        "attributes",
        JSONObject()
            .put("language", "en")
            .put("release", "Film.1080p")
            .put("files", JSONArray().put(JSONObject().put("file_id", 7)))
    )

    private fun search(changes: Boolean, vararg found: JSONObject): HubViewModel {
        val vm = viewModel()
        vm.playFilm()
        val held = gate()
        vm.openSubtitlesAnswers(*found, gate = held)
        vm.searchOnlineSubtitlesForActiveSession("en")
        val job = vm.onlineSubtitlesJob!!
        vm.thenViewer(changes)
        held.release.countDown()
        pumpUntil { job.isCompleted }
        return vm
    }

    @Test fun aLateSubtitleSearchPublishesNoList() {
        val vm = search(changes = true, oneSubtitle)

        assertTrue(vm.onlineSubtitles.value.isEmpty())
        assertFalse(vm.isSearchingOnlineSubtitles.value)
    }

    @Test fun aLateEmptySubtitleSearchSaysNothing() {
        assertEquals(laterToast, search(changes = true).toastMessage.value)
    }

    @Test fun anAdultGetsTheSubtitleList() {
        assertEquals(1, search(changes = false, oneSubtitle).onlineSubtitles.value.size)
    }

    private fun rescue(changes: Boolean): HubViewModel {
        val vm = viewModel()
        vm.playFilm()
        val held = gate()
        vm.openSubtitlesAnswers(oneSubtitle, gate = held)
        answers["/api/v1/download"] = Answer(JSONObject().put("link", "https://www.opensubtitles.com/dl/film.srt").toString())
        answers["/dl/film.srt"] = Answer("1\n00:00:01,000 --> 00:00:04,000\nHello there.\n")
        var loaded = 0
        vm.autoRescueMissingSubtitles("en") { _, _, _ -> loaded++ }
        val job = vm.autoRescueSubJob!!
        vm.thenViewer(changes)
        held.release.countDown()
        pumpUntil { job.isCompleted }
        assertEquals(1, loaded) // the kept playback still gets its subtitle, as with a manual download
        return vm
    }

    @Test fun aLateAutomaticSubtitleMessageIsDropped() {
        assertEquals(laterToast, rescue(changes = true).toastMessage.value)
    }

    @Test fun anAdultHearsThatSubtitlesWereRecovered() {
        assertNotEquals(laterToast, rescue(changes = false).toastMessage.value)
    }
}
