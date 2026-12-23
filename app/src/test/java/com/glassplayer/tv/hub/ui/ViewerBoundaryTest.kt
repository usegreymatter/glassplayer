package com.glassplayer.tv.hub.ui

import android.content.Intent
import android.net.Uri
import android.os.Looper
import com.glassplayer.tv.DeepLinkInbox
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.ScrobbleEvent
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.LanKeyExportConfirmation
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.parseGlassDeepLink
import java.util.Locale
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Invariant: nothing produced for one viewer survives a viewer change; anything else leaves it alone. */
@RunWith(RobolectricTestRunner::class)
class ViewerBoundaryTest {

    private val opened = mutableListOf<HubViewModel>()
    private lateinit var originalLocale: Locale
    private val film = MediaItemMeta(tmdbId = 77, mediaType = "movie", title = "Film")
    private val hour = 3_600_000L

    @Before fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        FakeAndroidKeyStore.install() // the relay URL and PIN hashes are stored encrypted
    }

    @After fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        FakeAndroidKeyStore.uninstall()
        Locale.setDefault(originalLocale)
    }

    private fun viewModel(): HubViewModel = HubViewModel(RuntimeEnvironment.getApplication()).also { opened += it }

    private fun HubViewModel.addProfile(name: String) = createProfile(name, 0xFF4A90E2L, false)

    private fun grid() = HubRoute.PosterGrid(title = "Grid", subtitle = "", items = listOf(film))

    private fun HubViewModel.play(): HubPlaybackSession {
        val session = HubPlaybackSession(request = MediaRequest(url = "http://127.0.0.1:1/v.mkv", title = "Film"), meta = film)
        navigateTo(HubRoute.Player(session))
        return (currentRoute.value as HubRoute.Player).session
    }

    /** A room on a closed local port and a pending order with its poller. */
    private fun HubViewModel.roomAndOrder(): Pair<String, Job> {
        keyStore.setWatchPartyRelayUrl("http://127.0.0.1:1")
        val code = hostWatchParty(null)
        trackedOrderingIds.add("order-1")
        startCloudPollingIfNeeded()
        return code to cloudOrderPollJob!!
    }

    private fun assertLandsOnHomeWithoutGrid(vm: HubViewModel) {
        assertFalse(vm.backStack.any { it is HubRoute.PosterGrid })
        // begin() ends the repeated-Back window that a viewer change opens (real clock, no sleeping).
        vm.startSession.begin()
        if (vm.currentRoute.value != HubRoute.Home) assertTrue(vm.navigateBack())
        assertEquals(HubRoute.Home, vm.currentRoute.value)
    }

    @Test fun kidsOnFromSettingsLeavesNoGridBehind() {
        val vm = viewModel()
        vm.navigateTo(grid())
        vm.navigateTo(HubRoute.Settings)
        assertTrue(vm.toggleProfileKidsMode(vm.activeProfile.value.id))
        assertEquals(HubRoute.Settings, vm.currentRoute.value)
        assertLandsOnHomeWithoutGrid(vm)
    }

    @Test fun switchFromThePickerLeavesNoGridBehind() {
        val vm = viewModel()
        val other = vm.addProfile("Other")
        vm.navigateTo(grid())
        vm.navigateTo(HubRoute.Profiles)
        assertTrue(vm.switchProfile(other.id))
        assertLandsOnHomeWithoutGrid(vm)
    }

    @Test fun deletingTheActiveProfileLeavesNoGridBehind() {
        val vm = viewModel()
        val other = vm.addProfile("Other")
        assertTrue(vm.switchProfile(other.id))
        vm.navigateTo(grid())
        vm.navigateTo(HubRoute.Settings)
        assertTrue(vm.deleteProfile(other.id))
        assertLandsOnHomeWithoutGrid(vm)
    }

    @Test fun switchStopsTheRoomThePollerAndTheOrders() {
        val vm = viewModel()
        val other = vm.addProfile("Other")
        val (_, poller) = vm.roomAndOrder()
        assertTrue(vm.switchProfile(other.id))
        assertFalse(vm.watchPartyState.value.isActive)
        assertTrue(poller.isCancelled)
        assertTrue(vm.trackedOrderingIds.isEmpty())
    }

    @Test fun languageChangeKeepsDetailRoomAndPendingOrder() {
        val vm = viewModel()
        vm.navigateTo(HubRoute.Detail(film))
        val (code, poller) = vm.roomAndOrder()
        Locale.setDefault(Locale("ar"))
        vm.onContentLanguageChanged()
        assertEquals(HubRoute.Detail(film), vm.currentRoute.value)
        assertEquals(film.tmdbId, vm.detailState.value.meta?.tmdbId)
        assertEquals(code, vm.watchPartyState.value.roomCode)
        assertTrue(poller.isActive)
        assertTrue("order-1" in vm.trackedOrderingIds)
    }

    @Test fun deletingAnInactiveProfileTouchesNothing() {
        val vm = viewModel()
        val other = vm.addProfile("Other")
        val session = vm.play()
        val (code, poller) = vm.roomAndOrder()
        val generation = vm.profileGeneration.get()

        assertTrue(vm.deleteProfile(other.id))

        assertEquals(generation, vm.profileGeneration.get())
        assertEquals(code, vm.watchPartyState.value.roomCode)
        assertTrue(poller.isActive)
        assertEquals(session.playbackId, (vm.currentRoute.value as HubRoute.Player).session.playbackId)
        assertTrue(vm.profiles.value.none { it.id == other.id })
    }

    private fun LanConfigServer.field(name: String) =
        LanConfigServer::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Test fun switchForgetsMovieNightVotesAndMatch() {
        val vm = viewModel()
        val other = vm.addProfile("Other")
        vm.stopLanConfigServer() // the start still in flight would otherwise replace the server below
        val server = LanConfigServer(vm.keyStore)
        vm.lanConfigServer = server
        @Suppress("UNCHECKED_CAST")
        val votes = server.field("pickVotes").get(server) as MutableMap<Int, MutableSet<String>>
        votes[film.tmdbId] = mutableSetOf("phone")
        server.field("pickMatchedId").set(server, film.tmdbId)

        assertTrue(vm.switchProfile(other.id))

        assertTrue(votes.isEmpty())
        assertNull(server.field("pickMatchedId").get(server))
    }

    @Test fun switchDropsAPendingKeyExportApproval() {
        val vm = viewModel()
        val other = vm.addProfile("Other")
        vm.lanKeyExportConfirmation.requestApproval()
        assertTrue(vm.lanKeyExportState.value is LanKeyExportConfirmation.State.AwaitingApproval)

        assertTrue(vm.switchProfile(other.id))

        assertEquals(LanKeyExportConfirmation.State.Idle, vm.lanKeyExportState.value)
    }

    @Test fun kidsToggleKeepsTheRunningPlayback() {
        val vm = viewModel()
        val session = vm.play()
        assertTrue(vm.toggleProfileKidsMode(vm.activeProfile.value.id))
        assertEquals(session.playbackId, (vm.currentRoute.value as HubRoute.Player).session.playbackId)
        assertTrue(vm.isViewerPlayback(session))
        assertEquals(listOf(HubRoute.Home, vm.currentRoute.value), vm.backStack.toList())
    }

    @Test fun theOldPlayersExitIsNotCreditedToTheNewProfile() {
        val vm = viewModel()
        val other = vm.addProfile("Other")
        val session = vm.play()
        assertTrue(vm.switchProfile(other.id))

        val job = vm.scope.coroutineContext[Job]!!
        val before = job.children.toSet()
        vm.recordPlaybackProgress(session, hour / 2, hour, false, watchedMs = hour / 2)
        // Only what the call itself started; pump Main until it is done, so a write would be visible.
        val started = job.children.toSet() - before
        val deadline = System.nanoTime() + 10_000_000_000L
        while (started.any { it.isActive } && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
        vm.scrobbleLifecycle(session, ScrobbleEvent.EXIT, hour / 2, hour)

        assertTrue(vm.watchProgressStore.getContinueWatching().none { it.tmdbId == film.tmdbId })
        assertNull(vm.lastScrobbleKey)
    }

    /** A PIN profile at a fresh launch, with a deep link waiting behind the picker. */
    private fun lockedWithPendingLink(): Pair<HubViewModel, String> {
        val first = viewModel()
        val id = first.activeProfile.value.id
        first.addProfile("Other")
        assertTrue(first.setProfilePin(id, "1234"))
        val vm = viewModel()
        vm.openDeepLink("movie", film.tmdbId)
        assertEquals(HubRoute.Profiles, vm.currentRoute.value)
        return vm to id
    }

    private fun assertLinkOpenedOnce(vm: HubViewModel, generation: Long) {
        assertEquals(film.tmdbId, (vm.currentRoute.value as HubRoute.Detail).meta.tmdbId)
        assertEquals(1, vm.backStack.count { it is HubRoute.Detail })
        assertNull(vm.pendingDeepLink)
        assertEquals(generation, vm.profileGeneration.get())
    }

    @Test fun unlockingByTheActiveTileOpensTheLinkOnce() {
        val (vm, id) = lockedWithPendingLink()
        val generation = vm.profileGeneration.get()
        assertTrue(vm.switchProfile(id, "1234"))
        assertLinkOpenedOnce(vm, generation)
        vm.dismissProfilePickerOnLaunch()
        assertEquals(1, vm.backStack.count { it is HubRoute.Detail })
    }

    @Test fun unlockingByContinueOpensTheLinkOnce() {
        val (vm, _) = lockedWithPendingLink()
        val generation = vm.profileGeneration.get()
        assertTrue(vm.unlockActiveProfile("1234"))
        assertLinkOpenedOnce(vm, generation)
    }

    @Test fun switchingToADifferentProfileDropsTheLink() {
        val (vm, id) = lockedWithPendingLink()
        val other = vm.profiles.value.first { it.id != id }
        assertTrue(vm.switchProfile(other.id))
        assertNull(vm.pendingDeepLink)
        assertFalse(vm.currentRoute.value is HubRoute.Detail)
        assertTrue(vm.switchProfile(id, "1234"))
        assertFalse(vm.currentRoute.value is HubRoute.Detail)
    }

    private fun linkIntent(tmdbId: Int) = Intent(Intent.ACTION_VIEW, Uri.parse("glassplayer://detail/movie/$tmdbId"))

    @Test fun aConsumedLinkCannotBeReplayedByRecreation() {
        val inbox = DeepLinkInbox()
        val intent = linkIntent(1)
        inbox.receive("movie" to 1, intent)
        inbox.consume(inbox.pending!!)
        assertNull(inbox.pending)
        assertNull(parseGlassDeepLink(intent.dataString))

        // A restored process is handed the original intent again, plus the saved state.
        val redelivered = linkIntent(1)
        DeepLinkInbox().restore(inbox.consumedUri, redelivered)
        assertNull(parseGlassDeepLink(redelivered.dataString))
    }

    @Test fun aNewerLinkSurvivesConsumingTheOlderOne() {
        val inbox = DeepLinkInbox()
        inbox.receive("movie" to 1, linkIntent(1))
        val older = inbox.pending!!
        val newer = linkIntent(2)
        inbox.receive("movie" to 2, newer)
        inbox.consume(older)
        assertNotNull(inbox.pending)
        assertNotEquals(older.link, inbox.pending!!.link)
        assertNotNull(parseGlassDeepLink(newer.dataString))
    }
}
