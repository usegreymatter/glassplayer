package com.glassplayer.tv.hub.ui

import android.os.Looper
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.FlightRecorder
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.MediaItemMeta
import java.net.InetAddress
import java.net.Socket
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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

/** Invariant: Kids never sees event details or logs, and a device job speaks only to the viewer who started it. */
@RunWith(RobolectricTestRunner::class)
class KidsDiagnosticsAndCallbacksTest {

    private val opened = mutableListOf<HubViewModel>()
    private val clients = Executors.newCachedThreadPool()
    private val blockers = CoroutineScope(Job() + Dispatchers.IO)
    private val gate = CountDownLatch(1)
    private lateinit var originalLocale: Locale
    private val secret = "Zzsecret Film"

    @Before fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        FakeAndroidKeyStore.install()
        FlightRecorder.clear()
    }

    @After fun tearDown() {
        gate.countDown()
        blockers.cancel()
        opened.forEach { it.close() }
        opened.clear()
        clients.shutdownNow()
        FlightRecorder.clear()
        FakeAndroidKeyStore.uninstall()
        Locale.setDefault(originalLocale)
    }

    private fun pumpUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
    }

    private fun viewModel(): HubViewModel = HubViewModel(RuntimeEnvironment.getApplication()).also { vm ->
        opened += vm
        pumpUntil { vm.lanConfigServer?.isRunning == true }
    }

    private fun HubViewModel.toggleKids() {
        assertTrue(toggleProfileKidsMode(activeProfile.value.id))
        _toastMessage.value = null
    }

    /** Fills every IO slot, so IO work started afterwards waits until [gate] opens. */
    private fun holdIo() {
        repeat(maxOf(64, Runtime.getRuntime().availableProcessors())) {
            blockers.launch { gate.await(30, TimeUnit.SECONDS) }
        }
    }

    private class Reply(val status: Int, val body: String)

    private fun request(server: LanConfigServer, method: String, path: String): Reply {
        val head = "$method $path HTTP/1.1\r\nHost: 127.0.0.1:${server.boundPort}\r\n" +
            "x-glassplayer-token: ${server.sessionToken}\r\nContent-Length: 0\r\n\r\n"
        return Socket(InetAddress.getLoopbackAddress(), server.boundPort).use { socket ->
            socket.getOutputStream().apply { write(head.toByteArray()); flush() }
            val answer = clients.submit(Callable { socket.getInputStream().readBytes().toString(Charsets.UTF_8) })
            pumpUntil { answer.isDone }
            val text = answer.get()
            Reply(text.substringAfter(' ').substringBefore(' ').toInt(), text.substringAfter("\r\n\r\n"))
        }
    }

    private val logRoutes = listOf(
        "GET" to "/diagnostics",
        "GET" to "/api/diagnostics",
        "GET" to "/api/diagnostics.txt",
        "POST" to "/api/diagnostics/clear"
    )

    private fun recordFailure() = FlightRecorder.error(FlightRecorder.Category.PLAYBACK, "resolve_failed", secret)

    @Test fun anAdultsFailedTitleReachesNoKidsSurfaceAndStaysForAdults() {
        val vm = viewModel()
        val server = vm.lanConfigServer!!
        recordFailure()
        assertTrue(viewerFlightSummary(hidden = false).lastError!!.contains(secret))

        vm.toggleKids()
        val shown = viewerFlightSummary(!vm.viewerAllows(KidsFeature.DIAGNOSTICS))
        assertNull(shown.lastError)
        assertTrue(shown.errorCount > 0) // health counters stay
        for ((method, path) in logRoutes) {
            val reply = request(server, method, path)
            assertEquals(path, 403, reply.status)
            assertFalse(path, reply.body.contains(secret))
        }
        for (path in listOf("/more", "/remote")) {
            val page = request(server, "GET", path)
            assertEquals(path, 200, page.status)
            assertFalse(path, page.body.contains("href=\"/diagnostics\""))
            assertFalse(path, page.body.contains("onclick=\"downloadDiagnostics()\""))
        }

        vm.toggleKids()
        assertTrue(request(server, "GET", "/api/diagnostics.txt").body.contains(secret))
        assertTrue(request(server, "GET", "/more").body.contains("href=\"/diagnostics\""))
    }

    @Test fun theStandaloneServerHidesTheLogForAKidsProfile() {
        val vm = viewModel()
        recordFailure()
        val server = LanConfigServer(vm.keyStore, port = 0, diagnosticsHidden = { true })
        try {
            server.start()
            for ((method, path) in logRoutes) {
                val reply = request(server, method, path)
                assertEquals(path, 403, reply.status)
                assertFalse(path, reply.body.contains(secret))
            }
            assertTrue(FlightRecorder.exportText().contains(secret))
        } finally {
            server.stop()
        }
    }

    @Test fun aKeyTestHeldAcrossKidsOnSaysNothing() {
        val vm = viewModel()
        holdIo()
        vm.testOpenAiKey()
        val job = vm.openAiKeyTestJob!!
        vm.toggleKids()
        gate.countDown()
        pumpUntil { job.isCompleted }
        assertNull(vm.toastMessage.value)
        assertNull(vm.openAiKeyTestStatus.value)
        assertFalse(vm.isTestingOpenAiKey.value)
    }

    @Test fun aTraktSyncHeldAcrossKidsOnSaysNothingAndGoesNowhere() {
        val vm = viewModel()
        holdIo()
        val job = vm.scope.launch { vm.syncTraktNowImpl() }
        vm.toggleKids()
        val route = vm.currentRoute.value
        gate.countDown()
        pumpUntil { job.isCompleted }
        assertNull(vm.toastMessage.value)
        assertEquals(route, vm.currentRoute.value)
    }

    @Test fun aPhoneLinkResetHeldAcrossAProfileSwitchPostsNoToast() {
        val vm = viewModel()
        val other = vm.createProfile("Other", 0xFF4A90E2L, false)
        val oldToken = vm.lanConfigServer!!.sessionToken
        val root = vm.scope.coroutineContext[Job]!!
        holdIo()
        val before = root.children.toSet()
        vm.resetPhoneLink()
        val started = root.children.toSet() - before
        assertTrue(vm.switchProfile(other.id))
        vm._toastMessage.value = null
        gate.countDown()
        pumpUntil { started.none { it.isActive } }
        assertNotEquals(oldToken, vm.lanConfigServer!!.sessionToken) // the device work still happened
        assertNull(vm.toastMessage.value)
    }

    @Test fun anOlderToastTimerDoesNotClearANewerIdenticalMessage() {
        val vm = viewModel()
        val looper = shadowOf(Looper.getMainLooper())
        vm.showToast("same")
        looper.idleFor(2, TimeUnit.SECONDS)
        vm.showToast("same")
        looper.idleFor(2, TimeUnit.SECONDS)
        assertEquals("same", vm.toastMessage.value)
        looper.idleFor(2, TimeUnit.SECONDS)
        assertNull(vm.toastMessage.value)
    }

    @Test fun onlyAViewerChangeAwayFromSettingsCutsTheTransition() {
        val vm = viewModel()
        val other = vm.createProfile("Other", 0xFF4A90E2L, false)
        vm.navigateTo(HubRoute.Settings)
        val inSettings = vm.viewerCuts.value
        vm.toggleKids()
        assertEquals(inSettings, vm.viewerCuts.value)
        vm.toggleKids()

        val film = MediaItemMeta(tmdbId = 77, mediaType = "movie", title = secret)
        vm.navigateTo(HubRoute.PosterGrid(title = "Grid", subtitle = "", items = listOf(film)))
        assertTrue(vm.switchProfile(other.id))
        assertTrue(vm.viewerCuts.value > inSettings)
    }
}
