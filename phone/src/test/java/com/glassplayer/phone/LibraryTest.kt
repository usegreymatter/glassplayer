package com.glassplayer.phone

import com.glassplayer.phone.ui.DetailModel
import com.glassplayer.phone.ui.DetailViewModel
import com.glassplayer.phone.ui.UiState
import com.glassplayer.phone.ui.toFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryTest {
    @Before
    fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestBackend.firstId(list: String) =
        JSONObject(apiServer.next().body.readUtf8())
            .getJSONArray(list).getJSONObject(0).getJSONObject("ids").getInt("tmdb")

    @Test
    fun watchlistAddAndRemoveGoThroughTheRepository() = runBlocking {
        TestBackend().use { b ->
            b.apiServer.route { reply() }
            b.library.addToWatchlist(7, "movie")
            assertEquals(7, b.firstId("movies"))
            b.library.removeFromWatchlist(9, "tv")
            assertEquals(9, b.firstId("shows"))
        }
    }

    @Test
    fun expiredTokenOnWatchlistRefreshesInsteadOfShowingAnEmptyList() = runBlocking {
        TestBackend().use { b ->
            b.authServer.route { reply(NEW_TOKENS) }
            b.apiServer.route {
                when {
                    it.getHeader("Authorization") == "Bearer a1" -> reply(code = 401)
                    it.path == "/sync/watchlist/movies" -> reply("""[{"movie":{"title":"M","ids":{"tmdb":7}}}]""")
                    else -> reply("[]")
                }
            }
            b.tmdbServer.route { reply(code = 404) }
            assertEquals(listOf("M"), b.library.watchlist().map { it.title }) // Trakt title kept
            assertEquals(1, b.authServer.requestCount)
        }
    }

    @Test
    fun playbackProgressMapsToPercentWithTmdbTitleAndPoster() = runBlocking {
        TestBackend().use { b ->
            b.apiServer.route {
                reply(
                    """[{"type":"movie","progress":40.0,"paused_at":"2023-01-01T00:00:00.000Z",
                         "movie":{"title":"M","ids":{"tmdb":7}}},
                        {"type":"episode","progress":12.5,"paused_at":"2024-01-01T00:00:00.000Z",
                         "show":{"title":"S","ids":{"tmdb":9}},"episode":{"season":2,"number":3}}]"""
                )
            }
            b.tmdbServer.route {
                if (it.requestUrl?.encodedPath == "/tv/9") {
                    reply("""{"id":9,"name":"مسلسل","poster_path":"/p.jpg","first_air_date":"2020-05-01"}""")
                } else {
                    reply("""{"id":7,"title":"فيلم","poster_path":null}""")
                }
            }

            val (show, movie) = b.library.continueWatching() // newest pause first

            assertEquals(12.5f, show.progressPercent, 0.01f)
            assertEquals("مسلسل", show.media.title)
            assertEquals("https://image.tmdb.org/t/p/w342/p.jpg", show.media.posterUrl())
            assertEquals(2020, show.media.year)
            assertEquals(2, show.season)
            assertEquals(3, show.episode)
            assertEquals(40f, movie.progressPercent, 0.01f)
            assertNull(movie.media.posterUrl())
            assertEquals("ar-SA", b.tmdbServer.next().requestUrl?.queryParameter("language"))
        }
    }

    @Test
    fun searchKeepsOnlyMoviesAndShows() = runBlocking {
        TestBackend().use { b ->
            b.tmdbServer.route {
                reply(
                    """{"results":[{"media_type":"person","id":1,"name":"P"},
                        {"media_type":"movie","id":2,"title":"M","release_date":""},
                        {"media_type":"tv","id":3,"name":"S"}]}"""
                )
            }
            assertEquals(listOf(2, 3), b.tmdb.search("x y").map { it.tmdbId })
            assertEquals("x y", b.tmdbServer.next().requestUrl?.queryParameter("query"))
        }
    }

    @Test
    fun unreachableHostsMapToNoConnection() = runBlocking {
        TestBackend().use { b ->
            b.apiServer.shutdown()
            b.tmdbServer.shutdown()
            val trakt = runCatching { b.library.watchlist() }.exceptionOrNull()
            val tmdb = runCatching { b.tmdb.search("x") }.exceptionOrNull()
            assertEquals(UiState.NoConnection, trakt?.toFailure())
            assertEquals(UiState.NoConnection, tmdb?.toFailure())
        }
    }

    @Test
    fun detailLoadsMembershipAndToggles() = runBlocking {
        TestBackend().use { b ->
            b.apiServer.route {
                if (it.path == "/sync/watchlist/movies") {
                    reply("""[{"movie":{"title":"M","ids":{"tmdb":7}}}]""")
                } else {
                    reply("[]")
                }
            }
            b.tmdbServer.route { reply("""{"id":7,"title":"M"}""") }
            val viewModel = DetailViewModel(b.library, b.tmdb)
            suspend fun awaitListed(listed: Boolean) = withTimeout(5_000) {
                viewModel.state.first { (it as? UiState.Ready<DetailModel>)?.data?.inWatchlist == listed }
            }

            viewModel.load(7, "movie")
            awaitListed(true)
            viewModel.toggleWatchlist()
            awaitListed(false)

            val paths = List(b.apiServer.requestCount) { b.apiServer.next().path }
            assertEquals("/sync/watchlist/remove", paths.last())
        }
    }
}
