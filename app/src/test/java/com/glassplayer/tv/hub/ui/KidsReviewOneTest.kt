package com.glassplayer.tv.hub.ui

import android.os.Looper
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.CastMember
import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.LanAction
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.voice.MediaKind
import java.io.IOException
import java.time.Duration
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Review round one of Kids mode. Every request is answered here; nothing reaches a network. */
@RunWith(RobolectricTestRunner::class)
class KidsReviewOneTest {

    private val opened = mutableListOf<HubViewModel>()
    private lateinit var originalLocale: Locale
    private lateinit var originalClient: OkHttpClient
    private val requested = CopyOnWriteArrayList<String>()
    private val film = MediaItemMeta(tmdbId = 77, mediaType = "movie", title = "Film")

    private val clientField = HubHttpClient::class.java.getDeclaredField("_shared").apply { isAccessible = true }

    @Before fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        FakeAndroidKeyStore.install()
        originalClient = HubHttpClient.shared
        clientField.set(HubHttpClient, OkHttpClient.Builder().addInterceptor(Interceptor { answer(it) }).build())
    }

    @After fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        clientField.set(HubHttpClient, originalClient)
        FakeAndroidKeyStore.uninstall()
        Locale.setDefault(originalLocale)
    }

    // Genre 16 is Animation (unrated: admitted only by the capped gate, never by the RAW strict rule); 18 and 28 are not.
    private fun item(id: Int, type: String, title: String, genre: Int): String {
        val name = if (type == "tv") "name" else "title"
        val date = if (type == "tv") "first_air_date" else "release_date"
        return """{"id":$id,"media_type":"$type","$name":"$title","$date":"2010-01-01","genre_ids":[$genre],""" +
            """"poster_path":"/p.jpg","vote_average":7.0,"vote_count":500,"popularity":50,"character":"Hero","order":0}"""
    }

    private fun answer(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        requested += url.host + url.encodedPath
        val path = url.encodedPath
        val body = when {
            path.contains("/genre/") ->
                """{"genres":[{"id":16,"name":"Animation"},{"id":18,"name":"Drama"},{"id":28,"name":"Action"}]}"""
            path.endsWith("/collection/9") ->
                """{"id":9,"name":"Saga","parts":[${item(901, "movie", "Cartoon", 16)},${item(902, "movie", "Grownup", 28)}]}"""
            path.endsWith("/person/5/combined_credits") ->
                """{"cast":[${item(501, "movie", "Cartoon", 16)},${item(502, "movie", "Grownup", 28)}],"crew":[]}"""
            path.endsWith("/search/multi") -> when (url.queryParameter("query")) {
                "Grownup Show" -> """{"results":[${item(601, "tv", "Grownup Show", 18)}]}"""
                "Cartoon Show" -> """{"results":[${item(602, "tv", "Cartoon Show", 16)}]}"""
                else -> """{"results":[${item(701, "movie", "Alpha", 16)},${item(702, "movie", "Beta", 16)}]}"""
            }
            else -> throw IOException("offline")
        }
        return Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }

    private fun viewModel(): HubViewModel = HubViewModel(RuntimeEnvironment.getApplication()).also {
        opened += it
        it.keyStore.setTmdbApiKey("test-key")
    }

    private fun HubViewModel.turnKidsOn() = assertTrue(toggleProfileKidsMode(activeProfile.value.id))

    private fun pumpUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!done() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.yield()
        }
        assertTrue("never settled", done())
    }

    // 1. LAN and the launch PIN lock

    @Test fun deletingTheKidsProfileLeavesThePhoneLockedUntilThePin() {
        val vm = viewModel()
        val adult = vm.activeProfile.value.id
        val kids = vm.createProfile("Kid", 0xFF4A90E2L, true)
        assertTrue(vm.setProfilePin(adult, "1234"))
        assertTrue(vm.switchProfile(kids.id))
        assertFalse(vm.deleteProfile(kids.id))
        assertFalse(vm.deleteProfile(kids.id, adultPin = "0000"))
        assertEquals(kids.id, vm.activeProfile.value.id)
        assertTrue(vm.profileStore.getProfiles().any { it.id == kids.id })
        assertTrue(vm.deleteProfile(kids.id, adultPin = "1234"))
        assertEquals(adult, vm.activeProfile.value.id)
        val stamp = vm.profileGeneration.get()

        LanAction.values().forEach { assertNotNull("$it", vm.lanRefusal(stamp, it)) }
        var ran = false
        assertNotNull(vm.lanViewerGate().act(stamp, LanAction.MOVIE_NIGHT) { ran = true })
        assertFalse(ran)

        assertTrue(vm.unlockActiveProfile("1234"))
        assertNull(vm.lanRefusal(vm.profileGeneration.get(), LanAction.MOVIE_NIGHT))
    }

    // 2. Voice recap

    @Test fun kidsRecapOfAnUnadmittedSeriesGeneratesNothing() {
        val vm = viewModel()
        vm.turnKidsOn()
        vm.keyStore.setOpenAiApiKey("sk-test")

        val bullets = runCatching {
            runBlocking { vm.voiceDelegate.generateRecap("Grownup Show", MediaKind.TV, 1, 1) }
        }

        assertEquals(emptyList<String>(), bullets.getOrNull())
        assertTrue(requested.none { it.startsWith("api.openai.com") })
    }

    @Test fun adultRecapOfAnUnratedSeriesStillAsks() {
        val vm = viewModel()
        vm.keyStore.setOpenAiApiKey("sk-test")

        runCatching { runBlocking { vm.voiceDelegate.generateRecap("Cartoon Show", MediaKind.TV, 1, 1) } }

        assertTrue(requested.any { it.startsWith("api.openai.com") })
    }

    // 3. Detail collection row

    /** Starts the collection load, then waits for its request to be seen and for the load job to finish. */
    private fun HubViewModel.loadSaga() {
        _detailState.value = HubDetailUiState(meta = film)
        loadCollectionAsync(9, film.tmdbId)
        pumpUntil { requested.any { it.endsWith("/collection/9") } }
        pumpUntil { collectionJob?.isActive != true }
    }

    @Test fun kidsCollectionShowsOnlyAdmittedParts() {
        val vm = viewModel()
        vm.turnKidsOn()

        vm.loadSaga()

        val titles = vm.collectionInfo.value?.parts?.map { it.title }.orEmpty()
        assertFalse(titles.contains("Cartoon"))
        assertFalse(titles.contains("Grownup"))
    }

    @Test fun adultCollectionShowsEveryPart() {
        val vm = viewModel()

        vm.loadSaga()

        assertEquals(listOf("Cartoon", "Grownup"), vm.collectionInfo.value?.parts?.map { it.title })
    }

    // 4. Late saves

    /** The store's lock is held across the switch, so the scheduled write cannot run before the profile changed. */
    private fun HubViewModel.switchBeforeTheWrite(other: String, save: () -> Unit) {
        val job = scope.coroutineContext[Job]!!
        var started = emptySet<Job>()
        synchronized(watchProgressStore) {
            val before = job.children.toSet()
            save()
            started = job.children.toSet() - before
            assertTrue(switchProfile(other))
        }
        assertTrue(started.isNotEmpty())
        pumpUntil { started.none { it.isActive } }
    }

    private fun HubViewModel.play(): HubPlaybackSession {
        val session = HubPlaybackSession(request = MediaRequest(url = "http://127.0.0.1:1/v.mkv", title = "Film"), meta = film)
        navigateTo(HubRoute.Player(session))
        return (currentRoute.value as HubRoute.Player).session
    }

    @Test fun aLateSubtitleDelayIsNotWrittenIntoTheNextProfile() {
        val vm = viewModel()
        val other = vm.createProfile("Other", 0xFF4A90E2L, false)
        val session = vm.play()

        vm.switchBeforeTheWrite(other.id) { vm.saveSubtitleDelay(session, 1.5) }

        assertEquals(0.0, vm.watchProgressStore.getSubtitleDelay("movie_77"), 0.0)
    }

    @Test fun aLateTrackPreferenceIsNotWrittenIntoTheNextProfile() {
        val vm = viewModel()
        val other = vm.createProfile("Other", 0xFF4A90E2L, false)

        vm.switchBeforeTheWrite(other.id) { vm.saveShowTrackPreference(77, "ar", "en", false, "movie") }

        assertNull(vm.watchProgressStore.getShowTrackPreference(77, "movie"))
    }

    // 5. Language reload after a voice title search

    @Test fun languageChangeKeepsTheVoiceQueryNotTheOlderTypedOne() {
        val vm = viewModel()
        vm.navigateTo(HubRoute.Search)
        vm.searchManual("typed")
        vm.handleFallbackSpeechTranscript("play zzz")
        pumpUntil { vm.searchState.value.resultsQuery == "zzz" && !vm.searchState.value.isSearching }

        Locale.setDefault(Locale("ar"))
        vm.onContentLanguageChanged()

        assertEquals("zzz", vm.searchState.value.query)
    }

    // 6. Person credits

    /**
     * Opens the filmography, then waits for its request to be seen and for the load to settle. The loading toast
     * is set before the request, so it is not a settle signal. Settled = a grid, or the "no credits" toast was seen
     * (openPersonCredits shows it and stays on the current route when nothing is admitted).
     */
    private fun HubViewModel.openCreditsAndSettle() {
        val noCredits = RuntimeEnvironment.getApplication().getString(R.string.home_toast_no_credits, "Actor")
        openPersonCredits(CastMember(personId = 5, name = "Actor", character = null, profilePath = null))
        pumpUntil { requested.any { it.endsWith("/person/5/combined_credits") } }
        // The toast can expire on the same pump it appears, so remember it when it is seen.
        var sawNoCredits = false
        pumpUntil {
            if (toastMessage.value == noCredits) sawNoCredits = true
            currentRoute.value is HubRoute.PosterGrid || sawNoCredits
        }
    }

    @Test fun kidsPersonCreditsListOnlyAdmittedTitles() {
        val vm = viewModel()
        vm.turnKidsOn()

        vm.openCreditsAndSettle()

        val titles = (vm.currentRoute.value as? HubRoute.PosterGrid)?.items?.map { it.title }.orEmpty()
        assertFalse(titles.contains("Cartoon"))
        assertFalse(titles.contains("Grownup"))
    }

    @Test fun adultPersonCreditsListEveryTitle() {
        val vm = viewModel()

        vm.openCreditsAndSettle()

        assertEquals(listOf("Cartoon", "Grownup"), (vm.currentRoute.value as HubRoute.PosterGrid).items.map { it.title })
    }
}
