package com.glassplayer.tv.hub.ui

import android.os.Looper
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RatingEvidence
import com.glassplayer.tv.hub.data.SecureKeyStore
import com.glassplayer.tv.hub.data.StreamingProvider
import com.glassplayer.tv.hub.data.ratingJson
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import com.glassplayer.tv.hub.voice.ConversationTurn
import com.glassplayer.tv.hub.voice.CuratedTitleQuery
import com.glassplayer.tv.hub.voice.MediaKind
import com.glassplayer.tv.hub.voice.RecommendationFilters
import com.glassplayer.tv.hub.voice.VoiceIntent
import com.glassplayer.tv.hub.voice.VoiceIntentClient
import com.glassplayer.tv.hub.voice.VoiceMediaCandidate
import com.glassplayer.tv.hub.voice.VoiceSessionController
import com.glassplayer.tv.hub.voice.VoiceSessionState
import java.io.IOException
import java.time.Duration
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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

/** Kids mode on grids, search and voice: only a known allowed rating is listed. No request reaches a network. */
@RunWith(RobolectricTestRunner::class)
class KidsListsTest {

    private val opened = mutableListOf<HubViewModel>()
    private lateinit var originalLocale: Locale
    private lateinit var originalClient: OkHttpClient
    private val requested = CopyOnWriteArrayList<String>()
    private val clientField = HubHttpClient::class.java.getDeclaredField("_shared").apply { isAccessible = true }

    private val ratedPg = MediaItemMeta(tmdbId = 1, mediaType = "movie", title = "Rated PG", certification = "PG")
    private val mixed = listOf(
        ratedPg,
        MediaItemMeta(tmdbId = 2, mediaType = "movie", title = "Rated Teen", certification = "PG-13"),
        MediaItemMeta(tmdbId = 3, mediaType = "movie", title = "Unrated Family", genres = listOf("Family")),
        MediaItemMeta(tmdbId = 4, mediaType = "movie", title = "Unrated Cartoon", genres = listOf("Animation"))
    )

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

    private fun item(id: Int, type: String, title: String, genre: Int): String {
        val name = if (type == "tv") "name" else "title"
        val date = if (type == "tv") "first_air_date" else "release_date"
        return """{"id":$id,"media_type":"$type","$name":"$title","$date":"2010-01-01","genre_ids":[$genre],""" +
            """"poster_path":"/p.jpg","vote_average":7.0,"vote_count":500,"popularity":50,"character":"Hero","order":0}"""
    }

    private fun results(vararg items: String) = """{"results":[${items.joinToString(",")}]}"""

    private fun answer(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        requested += url.host + url.encodedPath + "?cap=" + url.queryParameter("certification.lte")
        val path = url.encodedPath
        val page = url.queryParameter("page")?.toIntOrNull() ?: 1
        val body = when {
            url.host.contains("cinemeta") ->
                if (path.contains("/movie/")) {
                    """{"metas":[{"imdb_id":"tt0000001","type":"movie","name":"Nokey Film","releaseInfo":"2010","genres":["Animation"]}]}"""
                } else """{"metas":[]}"""
            path.contains("/genre/") ->
                """{"genres":[{"id":16,"name":"Animation"},{"id":10751,"name":"Family"},{"id":28,"name":"Action"}]}"""
            // Real ratings for the two capped movies; every other title has none.
            path.endsWith("/movie/101") -> ratingJson("movie", 101, "US" to "PG", genres = listOf("Action"))
            path.endsWith("/movie/102") -> ratingJson("movie", 102, "US" to "PG", genres = listOf("Action"))
            path.endsWith("/discover/movie") ->
                if (url.queryParameter("certification.lte") == "PG") results(item(100 + page, "movie", "Capped $page", 28))
                else results(item(200 + page, "movie", "Teen $page", 28))
            path.endsWith("/discover/tv") -> results(item(300 + page, "tv", "Family Show $page", 10751))
            path.endsWith("/trending/tv/week") -> results(item(350 + page, "tv", "Trend Show $page", 16))
            path.endsWith("/trending/movie/week") -> results(item(400 + page, "movie", "Trend $page", 16))
            path.endsWith("/trending/all/week") ->
                results(item(400 + page, "movie", "Trend $page", 16), item(350 + page, "tv", "Trend Show $page", 16))
            path.endsWith("/search/person") ->
                if (url.queryParameter("query") == "Actor") results("""{"id":5,"name":"Actor","known_for_department":"Acting"}""")
                else results()
            path.endsWith("/person/5/combined_credits") ->
                """{"cast":[${item(501, "movie", "Credit Cartoon", 16)}],"crew":[]}"""
            path.endsWith("/search/multi") -> when (url.queryParameter("query")) {
                "Nothing" -> results()
                "Moon" -> results(item(801, "movie", "Moon Rising", 16), item(802, "movie", "Moon Falls", 10751))
                else -> results(item(701, "movie", "Alpha", 16), item(702, "tv", "Beta", 10751))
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

    private fun viewModel(kids: Boolean, key: Boolean = true): HubViewModel =
        HubViewModel(RuntimeEnvironment.getApplication()).also {
            opened += it
            if (key) it.keyStore.setTmdbApiKey("test-key")
            if (kids) assertTrue(it.toggleProfileKidsMode(it.activeProfile.value.id))
            if (kids) it.kidsRatings.store.put("movie", ratedPg.tmdbId, RatingEvidence("PG", emptyList()))
            if (!key) it.dropBuiltInTmdbKey()
        }

    /**
     * Saving no key is not enough: a build made with GP_TMDB_API_KEY falls back to that built-in key, which is a
     * compile-time constant. Blank it in the store's cached credentials, and prove the client sees no key.
     */
    private fun HubViewModel.dropBuiltInTmdbKey() {
        val keyless = keyStore.getCredentials().copy(builtInTmdbKey = "")
        SecureKeyStore::class.java.getDeclaredField("cachedCredentials")
            .apply { isAccessible = true }
            .set(keyStore, keyless)
        assertFalse("a TMDB key is still in effect", tmdbClient.hasApiKey())
    }

    private fun HubViewModel.pumpUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!done() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.yield()
        }
        assertTrue("never settled; requested=$requested searchState=${searchState.value}", done())
    }

    private fun HubViewModel.grid() = currentRoute.value as HubRoute.PosterGrid

    private fun HubViewModel.gridTitles() = grid().items.map { it.title }

    private fun HubViewModel.settleSearch(done: (HubSearchUiState) -> Boolean): List<String> {
        pumpUntil { !searchState.value.isSearching && done(searchState.value) }
        return searchState.value.results.map { it.title }
    }

    // Grids

    @Test fun adultDeckGridKeepsEveryTitle() {
        val vm = viewModel(kids = false)

        vm.openSpatialDeckGrid("Movies", mixed, "trending_movies")

        assertEquals(mixed.map { it.title }, vm.gridTitles())
    }

    @Test fun kidsDeckGridKeepsOnlyKnownAllowedRatings() {
        val vm = viewModel(kids = true)

        vm.openSpatialDeckGrid("Movies", mixed, "trending_movies")

        assertEquals(listOf("Rated PG"), vm.gridTitles())
    }

    private fun HubViewModel.providerGrid(): List<String> {
        _homeState.update { it.copy(providerMediaType = "movie", trendingMovies = mixed) }
        openProviderGrid(StreamingProvider.ALL)
        return gridTitles()
    }

    @Test fun adultProviderGridKeepsEveryTitle() {
        assertEquals(mixed.map { it.title }, viewModel(kids = false).providerGrid())
    }

    @Test fun kidsProviderGridKeepsOnlyKnownAllowedRatings() {
        assertEquals(listOf("Rated PG"), viewModel(kids = true).providerGrid())
    }

    private fun HubViewModel.secondShowPage(): List<String> {
        openSpatialDeckGrid("Shows", listOf(ratedPg), "trending_shows")
        loadMorePosterGrid()
        pumpUntil { grid().page == 2 && !grid().isLoadingMore }
        return gridTitles()
    }

    @Test fun adultSecondGridPageAppends() {
        assertEquals(listOf("Rated PG", "Trend Show 2"), viewModel(kids = false).secondShowPage())
    }

    @Test fun kidsSecondGridPageRefusesUnratedFamilyShows() {
        assertEquals(listOf("Rated PG"), viewModel(kids = true).secondShowPage())
        assertTrue(requested.any { it.contains("/discover/tv") })
    }

    // Search

    private fun HubViewModel.typed(query: String): List<String> {
        navigateTo(HubRoute.Search)
        searchManual(query)
        return settleSearch { it.resultsQuery == query }
    }

    @Test fun adultSearchListsEveryResult() {
        assertEquals(setOf("Alpha", "Beta"), viewModel(kids = false).typed("Alpha").toSet())
    }

    @Test fun kidsSearchRefusesUnratedResults() {
        assertEquals(emptyList<String>(), viewModel(kids = true).typed("Alpha"))
    }

    @Test fun adultSearchShowsThePersonHeaderAndCredits() {
        val vm = viewModel(kids = false)

        assertTrue(vm.typed("Actor").contains("Credit Cartoon"))
        assertNotNull(vm.searchState.value.personSummary)
    }

    @Test fun kidsSearchCountsNoRefusedCredits() {
        val vm = viewModel(kids = true)

        assertEquals(emptyList<String>(), vm.typed("Actor"))
        assertNull(vm.searchState.value.personSummary)
    }

    private fun HubViewModel.twoPagesOfEverything(): List<String> {
        browseByGenre("all", 0, "All")
        settleSearch { it.page == 1 && it.results.isNotEmpty() }
        loadMoreSearchResults()
        pumpUntil { searchState.value.page == 2 && !searchState.value.isLoadingMore }
        return searchState.value.results.map { it.title }
    }

    @Test fun adultBrowseAppendsBothKindsOnPageTwo() {
        val titles = viewModel(kids = false).twoPagesOfEverything()

        assertEquals(listOf("Trend 1", "Trend Show 1", "Trend 2", "Trend Show 2"), titles)
    }

    @Test fun kidsBrowseKeepsCappedMoviesAndRefusesUnratedShowsOnBothPages() {
        assertEquals(listOf("Capped 1", "Capped 2"), viewModel(kids = true).twoPagesOfEverything())
    }

    private fun HubViewModel.actionGenre(): List<String> {
        browseByGenre("movie", 28, "Action")
        return settleSearch { it.activeChip == "Action" }
    }

    @Test fun adultGenreBrowseListsResults() {
        assertEquals(listOf("Teen 1"), viewModel(kids = false).actionGenre())
    }

    @Test fun kidsGenreBrowseRefusesPg13CappedResults() {
        assertEquals(emptyList<String>(), viewModel(kids = true).actionGenre())
        assertTrue(requested.any { it.contains("/discover/movie") && it.endsWith("cap=PG-13") })
    }

    // Missing key: Cinemeta, including the empty-result fallback

    private fun HubViewModel.providerBrowse(): List<String> {
        browseByProviderInSearch("movie", StreamingProvider.ALL)
        pumpUntil { requested.any { it.contains("cinemeta") && it.contains("/catalog/movie/") } }
        val titles = settleSearch { true }
        assertNull(searchState.value.errorMessage) // an empty list from a failed load would prove nothing
        return titles
    }

    @Test fun adultWithoutAKeyBrowsesCinemeta() {
        assertEquals(listOf("Nokey Film"), viewModel(kids = false, key = false).providerBrowse())
    }

    @Test fun kidsWithoutAKeyAreNotGivenTheFallbackList() {
        assertEquals(emptyList<String>(), viewModel(kids = true, key = false).providerBrowse())
    }

    // Voice producers

    private fun HubViewModel.titleCandidates() = runBlocking {
        voiceDelegate.searchTitles("Alpha", MediaKind.MOVIE, null, null)
    }.map { it.title }

    @Test fun adultVoiceCandidatesAreListed() {
        assertEquals(listOf("Alpha"), viewModel(kids = false).titleCandidates())
    }

    @Test fun kidsVoiceCandidatesAreRefusedWithNoTypeFallback() {
        assertEquals(emptyList<String>(), viewModel(kids = true).titleCandidates())
    }

    private fun HubViewModel.similar() = runBlocking {
        voiceDelegate.findSimilar("Nothing", RecommendationFilters(), listOf("Alpha"))
    }.map { it.title }

    @Test fun adultSimilarUsesTheCuratedFallback() {
        assertTrue(viewModel(kids = false).similar().contains("Alpha"))
    }

    @Test fun kidsSimilarFallbackRefusesUnratedTitles() {
        assertEquals(emptyList<String>(), viewModel(kids = true).similar())
    }

    private fun HubViewModel.curated() = runBlocking {
        voiceDelegate.resolveCuratedList("Saga", listOf(CuratedTitleQuery("Alpha")), false)
    }.map { it.title }

    @Test fun adultCuratedListResolves() {
        assertEquals(listOf("Alpha"), viewModel(kids = false).curated())
    }

    @Test fun kidsCuratedListRefusesUnratedTitles() {
        assertEquals(emptyList<String>(), viewModel(kids = true).curated())
    }

    private fun HubViewModel.discovered() = runBlocking {
        voiceDelegate.discoverByProvider("All", null, null, null, MediaKind.MOVIE)
    }.map { it.title }

    @Test fun adultDiscoveryListsResults() {
        assertEquals(listOf("Teen 1"), viewModel(kids = false).discovered())
    }

    @Test fun kidsDiscoveryRefusesPg13CappedResults() {
        assertEquals(emptyList<String>(), viewModel(kids = true).discovered())
    }

    private fun HubViewModel.askForTheMoon(): VoiceSessionState {
        val intents = object : VoiceIntentClient {
            override suspend fun parseIntent(
                transcript: String,
                conversationHistory: List<ConversationTurn>,
                activeMovieContext: ActiveMovieContext?,
                candidates: List<VoiceMediaCandidate>
            ): VoiceIntent = VoiceIntent.PlayTitle(query = "Moon")
        }
        val controller = VoiceSessionController(intentClient = intents, delegate = voiceDelegate)
        return runBlocking { controller.handleTranscript("play Moon", playerLive = false) }
    }

    @Test fun adultDisambiguationOffersBothTitles() {
        val state = viewModel(kids = false).askForTheMoon() as VoiceSessionState.Disambiguating

        assertEquals(setOf("Moon Rising", "Moon Falls"), state.candidates.map { it.title }.toSet())
    }

    @Test fun kidsDisambiguationOffersNoRefusedTitle() {
        val state = viewModel(kids = true).askForTheMoon()

        assertTrue("$state", state is VoiceSessionState.Clarifying)
        assertFalse("$state", state.toString().contains("Moon Rising"))
        assertFalse("$state", state.toString().contains("Moon Falls"))
    }

    /** Direct play; returns every toast shown on the way, the one before the lookup included. */
    private fun HubViewModel.sayPlayAlpha(): List<String> {
        val toasts = CopyOnWriteArrayList<String>()
        scope.launch(Dispatchers.Unconfined) { toastMessage.collect { if (it != null) toasts += it } }
        handleFallbackSpeechTranscript("play Alpha")
        settleSearch { it.resultsQuery.equals("Alpha", ignoreCase = true) }
        return toasts
    }

    @Test fun adultDirectPlayNamesTheTitle() {
        val vm = viewModel(kids = false)

        val toasts = vm.sayPlayAlpha()

        val playing = RuntimeEnvironment.getApplication().getString(R.string.home_toast_playing, "Alpha")
        assertTrue("$toasts", toasts.contains(playing))
    }

    @Test fun kidsDirectPlayStartsAndNamesNothing() {
        val vm = viewModel(kids = true)

        val toasts = vm.sayPlayAlpha()

        assertEquals(emptyList<MediaItemMeta>(), vm.searchState.value.results)
        assertEquals(HubRoute.Search, vm.currentRoute.value)
        assertTrue("$toasts", toasts.none { it.contains("alpha", ignoreCase = true) })
    }

    // Headings and quoted requests

    @Test fun adultHeadingsKeepTheirWords() {
        val vm = viewModel(kids = false)

        assertEquals("Saga", vm.curatedHeading("Saga"))
        assertTrue(vm.quoting(R.string.home_similar_to, R.string.viewer_more_like_this, "Saga").contains("Saga"))
    }

    @Test fun kidsHeadingsNameNothing() {
        val vm = viewModel(kids = true)

        assertFalse(vm.curatedHeading("Saga").contains("Saga"))
        assertFalse(vm.quoting(R.string.home_similar_to, R.string.viewer_more_like_this, "Saga").contains("Saga"))
    }
}
