package com.glassplayer.tv.hub.ui

import android.os.Looper
import com.glassplayer.tv.R
import com.glassplayer.tv.SwitchableSource
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Placeholder clip skip, reconnect and source switch for a Kids playback: they stay on the admitted title's own
 * sources, never touch the Cloud and never name a release. Each has an adult control.
 */
@RunWith(RobolectricTestRunner::class)
class KidsKeptPlaybackTest {

    private lateinit var harness: KidsSliceHarness
    private val networkError = 2001 // Media3 ERROR_CODE_IO_NETWORK_CONNECTION_FAILED

    @Before fun setUp() {
        harness = KidsSliceHarness()
    }

    @After fun tearDown() = harness.close()

    private fun viewModel(debrid: KidsSliceDebrid, kids: Boolean): HubViewModel = harness.viewModel().also {
        it.keyStore.saveTorBoxApiKey("test-key")
        it.keyStore.setPreferredSubtitleLang("off")
        it.debridProvider = debrid
        if (kids) it.turnKidsOnForSlice()
    }

    private val HubViewModel.playing: HubPlaybackSession? get() = (currentRoute.value as? HubRoute.Player)?.session

    // Placeholder clip skip

    private fun skipsThePlaceholder(kids: Boolean) {
        val debrid = KidsSliceDebrid()
        val vm = viewModel(debrid, kids)
        val session = vm.playTwoSources()

        vm.onSuspectedPlaceholderClipImpl(session.request.url, 10.0)
        pumpKidsSlice { vm.playing?.request?.url == KidsSliceDebrid.NEXT_URL }

        assertEquals(rankedSourceId(kidsSliceSecond), vm.playing?.activeSourceId)
        assertEquals(kidsSliceFilm.tmdbId, vm.playing?.meta?.tmdbId)
        assertEquals(listOf("resolve"), debrid.calls.toList())
        assertFalse(vm.toastMessage.value.orEmpty().contains("Zzrelease"))
    }

    @Test fun aKidsPlaceholderClipIsSkippedToTheNextSourceOfTheSameTitle() = skipsThePlaceholder(kids = true)

    @Test fun anAdultPlaceholderClipIsSkipped() = skipsThePlaceholder(kids = false)

    // Reconnect

    private fun reconnects(kids: Boolean) {
        val debrid = KidsSliceDebrid()
        val vm = viewModel(debrid, kids)
        val session = vm.playTwoSources()

        vm.onPlaybackNetworkErrorImpl(session.playbackId, session.request.url, networkError, 60_000L)
        pumpKidsSlice { vm.playing?.request?.url == KidsSliceDebrid.NEXT_URL }

        assertEquals(60_000L, vm.playing?.startPosMs)
        assertEquals(listOf("resolve"), debrid.calls.toList())
    }

    @Test fun aKidsPlaybackReconnects() = reconnects(kids = true)

    @Test fun anAdultPlaybackReconnects() = reconnects(kids = false)

    @Test fun aKidsReconnectThatFindsNothingRetriesTheSameStreamWithoutTheCloud() {
        val debrid = KidsSliceDebrid().apply { failResolve = true }
        val vm = viewModel(debrid, kids = true)
        val session = vm.playTwoSources()

        vm.onPlaybackNetworkErrorImpl(session.playbackId, session.request.url, networkError, 60_000L)
        pumpKidsSlice { vm.playing?.playbackId != session.playbackId }

        assertEquals(session.request.url, vm.playing?.request?.url)
        assertEquals(listOf("resolve"), debrid.calls.toList())
    }

    @Test fun anAdultsPendingReconnectDoesNotReopenThePlayerForAKidsProfile() {
        val held = CompletableDeferred<Unit>()
        val debrid = KidsSliceDebrid().apply { gate = held }
        val vm = viewModel(debrid, kids = false)
        val kid = vm.createProfile("Kid", 0xFF4A90E2L, true)
        val session = vm.playTwoSources()
        vm.onPlaybackNetworkErrorImpl(session.playbackId, session.request.url, networkError, 60_000L)
        pumpKidsSlice { "resolve" in debrid.calls }

        assertTrue(vm.switchProfile(kid.id))
        held.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(vm.backStack.any { it is HubRoute.Player })
    }

    // Source switch

    /** Switches to the second source and returns the toast shown while it resolves, with the source's own label. */
    private fun switchSource(kids: Boolean): Pair<HubViewModel, SwitchableSource> {
        val held = CompletableDeferred<Unit>()
        val debrid = KidsSliceDebrid().apply { gate = held }
        val vm = viewModel(debrid, kids)
        vm.playTwoSources()
        val source = kidsSliceSecond.toSwitchableSource(false)

        vm.switchPlaybackSource(source, 60_000L)
        pumpKidsSlice { "resolve" in debrid.calls }
        val name = if (kids) vm.str(R.string.home_neutral_version) else source.label.take(28)
        assertEquals(vm.str(R.string.home_toast_switching, source.qualityBadge, name), vm.toastMessage.value)

        held.complete(Unit)
        pumpKidsSlice { vm.playing?.request?.url == KidsSliceDebrid.NEXT_URL }
        assertEquals(listOf("resolve"), debrid.calls.toList())
        return vm to source
    }

    @Test fun aKidsSourceSwitchStaysOnTheTitleAndNamesNoRelease() {
        val (vm, source) = switchSource(kids = true)

        assertEquals(source.id, vm.playing?.activeSourceId)
        assertEquals(kidsSliceFilm.tmdbId, vm.playing?.meta?.tmdbId)
        assertNotEquals(source.label.take(28), vm.str(R.string.home_neutral_version))
    }

    @Test fun anAdultSourceSwitchNamesTheSource() {
        val (vm, source) = switchSource(kids = false)

        assertEquals(source.id, vm.playing?.activeSourceId)
    }
}
