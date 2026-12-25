package com.glassplayer.tv.hub

import android.app.Application
import android.os.Looper
import com.glassplayer.tv.GPStartup
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.data.ResolvedStreamResult
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.ui.HubViewModel
import com.glassplayer.tv.hub.ui.playManualStream
import com.glassplayer.tv.hub.ui.smartPlay
import java.time.Duration
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowSystemClock

/** A Play press ends only its own startup timing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Repair17Test {

    private class HeldDispatcher : CoroutineDispatcher() {
        private val held = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            held.add(block)
        }
        fun releaseOne() {
            held.removeFirst().run()
            shadowOf(Looper.getMainLooper()).idle()
        }
        fun releaseAfterFirst() {
            while (held.size > 1) {
                held.removeLast().run()
                shadowOf(Looper.getMainLooper()).idle()
            }
        }
        fun release() {
            while (held.isNotEmpty()) releaseOne()
        }
    }

    private val io = HeldDispatcher()
    private lateinit var vm: HubViewModel
    private val movie = MediaItemMeta(tmdbId = 0, mediaType = "movie", title = "Film")

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
        vm.offMain.io = io
        GPStartup.finish("reset")
        ShadowLog.clear()
    }

    @After
    fun tearDown() {
        try {
            io.release()
        } finally {
            vm.close()
        }
    }

    private fun lines() = ShadowLog.getLogsForTag(GPStartup.TAG).map { it.msg }

    private fun started() = lines().filter { it.contains("ms t0 ") }.map { it.substringBefore(' ') }

    private fun ends(id: String) = lines().count { line ->
        line.startsWith("$id ") &&
            listOf("aborted", "cancelled", "failed", "replaced").any { line.contains("ms $it") }
    }

    @Test
    fun aPressAfterAFailedManualSourceStartsItsOwnTiming() {
        vm.keyStore.seedCredentials(HubCredentials(rdAccessToken = "test"))
        vm.debridProvider = object : DebridProvider by vm.realDebridClient {
            override suspend fun resolveBestCachedStream(
                rankedStreams: List<RankedStream>,
                maxAttempts: Int,
                season: Int?,
                episode: Int?,
                onProgress: ((String) -> Unit)?
            ): ResolvedStreamResult = throw IllegalStateException("no source")

            override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean): List<RdTorrent> =
                emptyList()
        }

        vm.smartPlay(movie) // A, held at its key read
        vm.playManualStream(movie, RankedStream(ScraperStream(infoHash = "hash", title = "Film"), score = 1))
        var spins = 0
        while (vm.detailState.value.errorMessage == null) {
            io.releaseAfterFirst() // pump manual stream's off-Main reads while A's read stays held
            shadowOf(Looper.getMainLooper()).idle()
            check(++spins < 1_000_000) { "the manual source never failed" }
        }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        vm.smartPlay(movie) // C

        assertEquals(2, started().size)
        val (a, c) = started()
        assertNotEquals(a, c)
        io.releaseOne() // A unwinds
        assertEquals(1, ends(a))
        assertEquals(0, ends(c))
    }

    @Test
    fun backEndsItsPressAndTheLateCancellationLeavesTheNextOneAlone() {
        vm.keyStore.seedCredentials(HubCredentials())
        vm.smartPlay(movie) // A
        vm.cancelSmartPlay() // what the resolving Back handler calls
        vm.smartPlay(movie) // C, before A has unwound

        assertEquals(2, started().size)
        val (a, c) = started()
        assertEquals(1, ends(a))
        io.releaseOne() // A's late cancellation
        assertEquals(1, ends(a))
        assertEquals(0, ends(c))
        io.release()
        assertEquals(1, ends(c))
    }
}
