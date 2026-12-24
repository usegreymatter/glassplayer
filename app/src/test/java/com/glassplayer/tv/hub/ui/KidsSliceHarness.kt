package com.glassplayer.tv.hub.ui

import android.os.Looper
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.DebridException
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.RatingEvidence
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.data.RdTorrentDetails
import com.glassplayer.tv.hub.data.RdUnrestrictedLink
import com.glassplayer.tv.hub.data.ResolvedStreamResult
import com.glassplayer.tv.hub.data.ScraperStream
import java.io.IOException
import java.time.Duration
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertTrue
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * Shared setup for the Kids slice tests. The shared HTTP client answers from [answers] and is offline for everything
 * else, so no request leaves the machine. Create before the first view model and [close] after the test.
 */
internal class KidsSliceHarness {
    private val opened = mutableListOf<HubViewModel>()
    private val originalLocale: Locale = Locale.getDefault()
    private val clientField = HubHttpClient::class.java.getDeclaredField("_shared").apply { isAccessible = true }
    private val originalClient: OkHttpClient

    /** Status and body for a request, or null to be offline for it. */
    @Volatile
    var answers: (okhttp3.Request) -> Pair<Int, String>? = { null }

    init {
        Locale.setDefault(Locale.US)
        FakeAndroidKeyStore.install()
        originalClient = HubHttpClient.shared
        val fake = Interceptor { chain ->
            val (status, body) = answers(chain.request()) ?: throw IOException("offline")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("fake")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }
        clientField.set(HubHttpClient, OkHttpClient.Builder().addInterceptor(fake).build())
    }

    fun close() {
        opened.forEach { it.close() }
        opened.clear()
        clientField.set(HubHttpClient, originalClient)
        FakeAndroidKeyStore.uninstall()
        Locale.setDefault(originalLocale)
    }

    fun viewModel(): HubViewModel = HubViewModel(RuntimeEnvironment.getApplication()).also { opened += it }
}

/** A debrid account that records what it was asked. [gate] holds a resolve until the test lets it go. */
internal class KidsSliceDebrid : DebridProvider {
    val calls = CopyOnWriteArrayList<String>()
    var gate: CompletableDeferred<Unit>? = null
    var failResolve = false

    override suspend fun resolveBestCachedStream(
        rankedStreams: List<RankedStream>,
        maxAttempts: Int,
        season: Int?,
        episode: Int?,
        onProgress: ((String) -> Unit)?
    ): ResolvedStreamResult {
        calls += "resolve"
        gate?.await()
        if (failResolve) throw DebridException(404, false, "none")
        val link = RdUnrestrictedLink(id = "r1", filename = "next.mkv", downloadUrl = NEXT_URL)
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

    companion object {
        const val FIRST_URL = "http://127.0.0.1:1/first.mkv"
        const val NEXT_URL = "http://127.0.0.1:1/next.mkv"
    }
}

/** Admitted for Kids by its own rating. */
internal val kidsSliceFilm = MediaItemMeta(
    tmdbId = 77, imdbId = "tt0000077", mediaType = "movie", title = "Film", certification = "PG", genres = listOf("Family")
)

internal val kidsSliceFirst = RankedStream(stream = ScraperStream(infoHash = "aaa111", title = "First"), score = 1)
internal val kidsSliceSecond =
    RankedStream(stream = ScraperStream(infoHash = "bbb222", title = "Zzrelease.2160p.WEB-GRP.mkv"), score = 0)

/** Puts a two-source playback of [kidsSliceFilm] on screen and returns the bound session. */
internal fun HubViewModel.playTwoSources(): HubPlaybackSession {
    kidsRatings.store.put("movie", kidsSliceFilm.tmdbId, RatingEvidence("PG", listOf("Family")))
    navigateTo(
        HubRoute.Player(
            HubPlaybackSession(
                request = MediaRequest(url = KidsSliceDebrid.FIRST_URL, title = kidsSliceFilm.title),
                meta = kidsSliceFilm,
                activeSourceId = rankedSourceId(kidsSliceFirst),
                rankedCandidates = listOf(kidsSliceFirst, kidsSliceSecond)
            )
        )
    )
    return (currentRoute.value as HubRoute.Player).session
}

internal fun HubViewModel.turnKidsOnForSlice() {
    assertTrue(toggleProfileKidsMode(activeProfile.value.id))
    _toastMessage.value = null
}

/** Runs the paused main looper, moving its clock, until [done]. */
internal fun pumpKidsSlice(done: () -> Boolean) {
    val deadline = System.nanoTime() + 10_000_000_000L
    while (!done()) {
        check(System.nanoTime() < deadline) { "timed out" }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        Thread.yield()
    }
}
