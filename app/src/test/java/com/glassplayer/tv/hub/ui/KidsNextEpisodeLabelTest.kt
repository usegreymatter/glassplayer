package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RatingEvidence
import com.glassplayer.tv.hub.data.RatingStore
import com.glassplayer.tv.hub.data.TvEpisodeMeta
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** A playback already running names its next episode only to a viewer who may be offered it. */
@RunWith(RobolectricTestRunner::class)
class KidsNextEpisodeLabelTest {

    private val opened = mutableListOf<HubViewModel>()
    private lateinit var originalLocale: Locale
    private val series = MediaItemMeta(tmdbId = 4242, mediaType = "tv", title = "Series")

    @Before fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        FakeAndroidKeyStore.install()
    }

    @After fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        FakeAndroidKeyStore.uninstall()
        Locale.setDefault(originalLocale)
    }

    private fun viewModel(): HubViewModel = HubViewModel(RuntimeEnvironment.getApplication()).also { opened += it }

    /** Stored evidence is fresh, so no rating is requested. A null [certification] means "no rating". */
    private fun HubViewModel.rate(certification: String?) =
        kidsRatings.store.put(series.mediaType, series.tmdbId, RatingEvidence(certification, emptyList()))

    private fun HubViewModel.play() = navigateTo(
        HubRoute.Player(
            HubPlaybackSession(
                request = MediaRequest(url = "http://127.0.0.1:1/v.mkv", title = "Series S1E1"),
                meta = series,
                season = 1,
                episode = 1,
                nextEpisode = TvEpisodeMeta(seasonNumber = 1, episodeNumber = 2, title = "The Next One")
            )
        )
    )

    private fun HubViewModel.shown() = (currentRoute.value as HubRoute.Player).session

    private fun HubViewModel.label(): String? = shown().upNextLabel(RuntimeEnvironment.getApplication())

    private fun HubViewModel.switchToKids() {
        val playing = shown().playbackId
        assertTrue(toggleProfileKidsMode(activeProfile.value.id))
        assertEquals("the playback is kept", playing, shown().playbackId)
    }

    /** Moves the store's clock past the life of a found rating, without waiting. */
    private fun HubViewModel.expireRatings() {
        val later: () -> Long = { System.currentTimeMillis() + RatingStore.FOUND_TTL_MS + 1L }
        RatingStore::class.java.getDeclaredField("clock").apply { isAccessible = true }.set(kidsRatings.store, later)
    }

    @Test fun keptPlaybackAfterTheSwitchToKidsNamesNoEpisode() {
        val vm = viewModel()
        vm.rate(null)
        vm.play()
        assertNotNull(vm.label())

        vm.switchToKids()

        assertNull(vm.label())
    }

    @Test fun anExpiredRatingTakesTheLabelFromTheOpenPlayer() {
        val vm = viewModel()
        vm.rate("PG")
        vm.play()
        vm.switchToKids()
        assertNotNull(vm.label())
        val playing = vm.shown()

        vm.expireRatings()

        assertNull(vm.label())
        assertEquals("the playback is untouched", playing, vm.shown())
    }

    @Test fun kidsStillGetTheNextEpisodeOfAnAllowedSeries() {
        val vm = viewModel()
        vm.rate("PG")
        vm.play()

        vm.switchToKids()

        assertTrue(vm.label().orEmpty().contains("The Next One"))
    }

    @Test fun adultsGetTheLabelWhateverTheRating() {
        val vm = viewModel()
        vm.play()
        assertTrue(vm.label().orEmpty().contains("The Next One"))

        vm.rate("R")

        assertTrue(vm.label().orEmpty().contains("The Next One"))
    }
}
