package com.glassplayer.tv.hub.ui

import android.os.Looper
import com.glassplayer.tv.LivePlayerBridge
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.DebridException
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.LanConfigHtmlPages
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.LanKeyExportConfirmation
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.data.RdTorrentDetails
import com.glassplayer.tv.hub.data.ResolvedStreamResult
import com.glassplayer.tv.hub.data.renderMovieNightPickerHtml
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Invariant: a phone request acts only for the viewer it arrived under, and only if Kids Mode allows it. */
@RunWith(RobolectricTestRunner::class)
class LanKidsGateTest {

    private val opened = mutableListOf<HubViewModel>()
    private val clients = Executors.newCachedThreadPool()
    private lateinit var originalLocale: Locale
    private val film = MediaItemMeta(tmdbId = 77, mediaType = "movie", title = "Secret Film")
    private val calls = CopyOnWriteArrayList<String>()
    private val refusedKids = "Kids Mode is on. Turn it off on the TV to do this."

    @Before fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        FakeAndroidKeyStore.install()
    }

    @After fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        clients.shutdownNow()
        FakeAndroidKeyStore.uninstall()
        Locale.setDefault(originalLocale)
    }

    private val debrid = object : DebridProvider {
        override suspend fun resolveBestCachedStream(
            rankedStreams: List<RankedStream>,
            maxAttempts: Int,
            season: Int?,
            episode: Int?,
            onProgress: ((String) -> Unit)?
        ): ResolvedStreamResult = throw DebridException(404, false, "none")

        override suspend fun orderMagnet(magnetOrHash: String): Result<RdTorrent> {
            calls += "order"
            return Result.failure(IOException("offline"))
        }

        override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean): List<RdTorrent> = emptyList()
        override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> = Result.failure(IOException("none"))
        override suspend fun unrestrictDirectLink(link: String): Result<String> = Result.failure(IOException("none"))
        override suspend fun deleteTorrent(torrentId: String) = Unit
        override fun clearAllCaches() = Unit
    }

    private val bridge = LivePlayerBridge(
        getPositionMs = { 5_000L },
        getDurationMs = { 9_000L },
        isPaused = { false },
        isNightMode = { false },
        getChapters = { emptyList() },
        togglePause = { calls += "togglePause" },
        seekRelativeMs = { calls += "seekRelativeMs" },
        toggleNightMode = { calls += "toggleNightMode" },
        triggerWhatDidTheySay = { calls += "whatSaid" },
    )

    private fun pumpUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
    }

    /** A view model with its own phone server running. */
    private fun viewModel(): HubViewModel = HubViewModel(RuntimeEnvironment.getApplication()).also { vm ->
        opened += vm
        vm.keyStore.saveTorBoxApiKey("test-key")
        vm.keyStore.setPreferredSubtitleLang("off")
        vm.debridProvider = debrid
        pumpUntil { vm.lanConfigServer?.isRunning == true }
    }

    private fun HubViewModel.kids() {
        assertTrue(toggleProfileKidsMode(activeProfile.value.id))
        _toastMessage.value = null
    }

    private class Reply(val status: Int, val body: String)

    /**
     * One request on the view model's server. With [meanwhile], only the headers are sent until the server has
     * taken its viewer stamp and [meanwhile] has run; then the body follows.
     */
    private fun HubViewModel.phone(method: String, path: String, body: String = "", meanwhile: (() -> Unit)? = null): Reply {
        val server: LanConfigServer = lanConfigServer!!
        val bytes = body.toByteArray()
        val type = if (body.startsWith("{")) "application/json" else "application/x-www-form-urlencoded"
        val head = "$method $path HTTP/1.1\r\nHost: 127.0.0.1:${server.boundPort}\r\n" +
            "x-glassplayer-token: ${server.sessionToken}\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\n\r\n"
        return Socket(InetAddress.getLoopbackAddress(), server.boundPort).use { socket ->
            val out = socket.getOutputStream()
            val stamped = CountDownLatch(1)
            if (meanwhile != null) server.onStamped = { stamped.countDown() }
            out.write(head.toByteArray())
            out.flush()
            if (meanwhile != null) {
                assertTrue(stamped.await(10, TimeUnit.SECONDS))
                server.onStamped = null
                meanwhile()
            }
            out.write(bytes)
            out.flush()
            val answer = clients.submit(Callable { socket.getInputStream().readBytes().toString(Charsets.UTF_8) })
            pumpUntil { answer.isDone }
            val text = answer.get()
            Reply(text.substringAfter(' ').substringBefore(' ').toInt(), text.substringAfter("\r\n\r\n"))
        }
    }

    private fun assertRefused(reply: Reply) {
        assertNotEquals(200, reply.status)
        assertTrue(reply.body, reply.body.contains(refusedKids) || reply.body.contains("Try again"))
    }

    private fun HubViewModel.votes(): Map<*, *> = LanConfigServer::class.java.getDeclaredField("pickVotes")
        .apply { isAccessible = true }.get(lanConfigServer) as Map<*, *>

    @Test fun anOrderHeldAcrossKidsOnOrdersNothing() {
        val vm = viewModel()
        val reply = vm.phone("POST", "/order", "magnet=abc123") { vm.kids() }
        assertRefused(reply)
        assertTrue(calls.isEmpty())
        assertNull(vm.toastMessage.value)
    }

    @Test fun aRemotePlayHeldAcrossKidsOnSearchesNothingAndEchoesNothing() {
        val vm = viewModel()
        val reply = vm.phone("POST", "/play", "query=Zzquery") { vm.kids() }
        assertRefused(reply)
        assertFalse(reply.body.contains("Zzquery"))
        assertFalse(vm.backStack.any { it is HubRoute.Detail })
        assertNull(vm.toastMessage.value)
    }

    @Test fun aQuestionHeldAcrossKidsOnNeverReachesVoice() {
        val vm = viewModel()
        val reply = vm.phone("POST", "/api/remote-cmd", """{"cmd":"ask_ai","value":"Zzquestion"}""") { vm.kids() }
        assertRefused(reply)
        assertFalse(reply.body.contains("Zzquestion"))
        assertNull(vm.voiceTranscriptJob)
    }

    @Test fun pauseAndSeekHeldAcrossKidsOnDoNothingButFreshOnesWork() {
        val vm = viewModel()
        vm.livePlayerBridge = bridge
        assertRefused(vm.phone("POST", "/api/remote-cmd", """{"cmd":"play_pause"}""") { vm.kids() })
        assertRefused(vm.phone("POST", "/api/remote-cmd", """{"cmd":"seek_rel","value":"10"}""") { vm.kids() })
        assertTrue(calls.isEmpty())

        vm.kids() // three toggles: Kids is on again
        assertTrue(vm.activeProfile.value.isKids)
        assertEquals(200, vm.phone("POST", "/api/remote-cmd", """{"cmd":"play_pause"}""").status)
        assertEquals(listOf("togglePause"), calls.toList())
    }

    @Test fun aLanguageChangeAloneAsksToTryAgain() {
        val vm = viewModel()
        vm.livePlayerBridge = bridge
        val reply = vm.phone("POST", "/api/remote-cmd", """{"cmd":"play_pause"}""") {
            Locale.setDefault(Locale("ar"))
            vm.onContentLanguageChanged()
        }
        assertEquals("Try again", JSONObject(reply.body).getString("message"))
        assertTrue(calls.isEmpty())
    }

    @Test fun aPickHeldAcrossKidsOnIsNotCountedNorReportedAsSuccess() {
        val vm = viewModel()
        assertRefused(vm.phone("POST", "/api/pick-vote", """{"voterId":"a","tmdbId":77,"liked":true}""") { vm.kids() })
        assertTrue(vm.votes().isEmpty())
        assertRefused(vm.phone("POST", "/api/pick-play", """{"tmdbId":77}"""))
    }

    @Test fun kidsPagesShowNoPrefilledTitle() {
        val vm = viewModel()
        vm.kids()
        for (path in listOf("/order?title=Zztitle", "/play?q=Zztitle", "/pick")) {
            val reply = vm.phone("GET", path)
            assertRefused(reply)
            assertFalse(path, reply.body.contains("Zztitle"))
        }
    }

    @Test fun kidsNowPlayingIsTransportStateOnly() {
        val vm = viewModel()
        val session = HubPlaybackSession(request = MediaRequest(url = "http://127.0.0.1:1/v.mkv", title = film.title), meta = film)
        vm.navigateTo(HubRoute.Player(session))
        vm.livePlayerBridge = bridge
        assertEquals(film.title, JSONObject(vm.phone("GET", "/api/now-playing").body).getString("title"))

        vm.kids()
        val reply = vm.phone("GET", "/api/now-playing")
        val json = JSONObject(reply.body)
        assertEquals("GlassPlayer TV", json.getString("title"))
        assertEquals("", json.getString("subtitle"))
        assertEquals(0, json.getJSONArray("cast").length())
        assertEquals(5_000L, json.getLong("positionMs"))
        assertFalse(reply.body.contains(film.title))
    }

    @Test fun aPendingKeyRequestCannotComeBackAfterKidsOn() {
        val vm = viewModel()
        vm.lanKeyExportConfirmation.requestApproval()
        val reply = vm.phone("POST", "/api/export-setup/request", "x=1") {
            vm.kids()
            assertEquals(LanKeyExportConfirmation.State.Idle, vm.lanKeyExportState.value)
        }
        assertRefused(reply)
        assertEquals(LanKeyExportConfirmation.State.Idle, vm.lanKeyExportState.value)
    }

    @Test fun aDelayedOldVoteCannotClearTheNewViewersVotes() {
        val vm = viewModel()
        val other = vm.createProfile("Other", 0xFF4A90E2L, false)
        val reply = vm.phone("POST", "/api/pick-vote", """{"reset":true}""") {
            assertTrue(vm.switchProfile(other.id))
            assertEquals(200, vm.phone("POST", "/api/pick-vote", """{"voterId":"b","tmdbId":77,"liked":true}""").status)
        }
        assertRefused(reply)
        assertEquals(setOf("b"), vm.votes()[77])
    }

    @Test fun aSetupSaveHeldAcrossAViewerChangeIsStoredWithoutTvEffects() {
        val vm = viewModel()
        val other = vm.createProfile("Other", 0xFF4A90E2L, false)
        val revision = vm.keyStore.getConfigRevision()
        val reply = vm.phone("POST", "/save", "revision=$revision&preferred_sub_lang=ar") {
            assertTrue(vm.switchProfile(other.id))
            vm._toastMessage.value = null
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(200, reply.status)
        assertEquals("ar", vm.keyStore.getPreferredSubtitleLang())
        assertNull(vm.toastMessage.value)
        assertEquals(HubRoute.Home, vm.currentRoute.value)
    }

    @Test fun movieNightPageChecksAcceptanceBeforeShowingSuccess() {
        val page = LanConfigHtmlPages.renderMovieNightPickerHtml()
        assertTrue(page.contains("if (!r.ok || !d.ok)"))
        assertTrue(page.contains("send('/api/pick-vote', { voterId"))
        assertTrue(page.contains("send('/api/pick-vote', { reset: true })"))
        assertTrue(page.contains("send('/api/pick-play'"))
        assertEquals(1, Regex("method: 'POST'").findAll(page).count())
    }
}
