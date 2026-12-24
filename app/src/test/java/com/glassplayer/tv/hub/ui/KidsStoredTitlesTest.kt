package com.glassplayer.tv.hub.ui

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import androidx.tvprovider.media.tv.TvContractCompat
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.LanRefusal
import com.glassplayer.tv.hub.data.LanViewerGate
import com.glassplayer.tv.hub.data.LanAction
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RatingEvidence
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.data.WatchNextPublisher
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchlistItem
import com.glassplayer.tv.hub.home.BYW_DECK_PREFIX
import com.glassplayer.tv.hub.home.HomeRowBuilder
import com.glassplayer.tv.hub.home.HomeRowKind
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowContentResolver

/** Kids mode on stored titles: Library, home rows, headings, new-episode lookups, Watch Next and phone setup. */
@RunWith(RobolectricTestRunner::class)
class KidsStoredTitlesTest {

    /** The launcher's Watch Next table. [holdNextQuery] parks one query, and with it the publisher's lock. */
    private class FakeLauncher : ContentProvider() {
        val rows = ConcurrentHashMap<Long, String>()
        private val ids = AtomicLong()
        val holdNextQuery = AtomicBoolean(false)
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)

        /** The TMDB id at the end of every row's provider id. */
        fun titles(): List<String> = rows.values.map { it.substringAfterLast(':') }.sorted()

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?
        ): Cursor {
            if (holdNextQuery.compareAndSet(true, false)) {
                held.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
            val cursor = MatrixCursor(
                arrayOf(TvContractCompat.WatchNextPrograms._ID, TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID)
            )
            rows.forEach { (id, providerId) -> cursor.addRow(arrayOf<Any>(id, providerId)) }
            return cursor
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = ids.incrementAndGet()
            rows[id] = values?.getAsString(TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID).orEmpty()
            return ContentUris.withAppendedId(uri, id)
        }

        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 1
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int =
            if (rows.remove(ContentUris.parseId(uri)) != null) 1 else 0
    }

    private val opened = mutableListOf<HubViewModel>()
    private val requested = CopyOnWriteArrayList<String>()
    private val launcher = FakeLauncher()
    private val clientField = HubHttpClient::class.java.getDeclaredField("_shared").apply { isAccessible = true }
    private lateinit var originalClient: OkHttpClient

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
        originalClient = HubHttpClient.shared
        clientField.set(HubHttpClient, OkHttpClient.Builder().addInterceptor(Interceptor {
            requested += it.request().url.encodedPath
            throw IOException("offline")
        }).build())
        ShadowContentResolver.registerProviderInternal("android.media.tv", launcher)
    }

    @After fun tearDown() {
        launcher.release.countDown()
        opened.forEach { it.close() }
        opened.clear()
        clientField.set(HubHttpClient, originalClient)
        FakeAndroidKeyStore.uninstall()
    }

    private fun viewModel(): HubViewModel = HubViewModel(RuntimeEnvironment.getApplication()).also { opened += it }

    private fun HubViewModel.kids() = assertTrue(toggleProfileKidsMode(activeProfile.value.id))

    private fun pumpUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!done() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.yield()
        }
        assertTrue("never settled; rows=${launcher.rows.values} requested=$requested", done())
    }

    private fun entry(id: Int, type: String = "movie", season: Int? = null) = WatchProgressEntry(
        tmdbId = id, imdbId = null, mediaType = type, title = "Title $id", season = season,
        episode = season?.let { 1 }, positionMs = 600_000L, durationMs = 6_000_000L
    )

    private fun HubViewModel.watched(vararg entries: WatchProgressEntry) =
        entries.forEach { assertTrue(watchProgressStore.upsertProgress(it)) }

    private fun HubViewModel.publishedByAnAdult() {
        watched(entry(1), entry(2))
        refreshContinueWatchingAndCreds()
        pumpUntil { launcher.titles() == listOf("1", "2") }
    }

    private fun HubViewModel.reconciled() = pumpUntil { watchNextJob?.isCompleted == true }

    // Watch Next

    @Test fun kidsToggleWithoutNavigationRemovesAdultRows() {
        val vm = viewModel()
        vm.publishedByAnAdult()
        val route = vm.currentRoute.value

        vm.kids()
        vm.reconciled()

        assertEquals(route, vm.currentRoute.value)
        assertEquals(emptyList<String>(), launcher.titles())
    }

    @Test fun kidsToggleRemovesRowsWhenThereIsNoHistoryAtAll() {
        val vm = viewModel()
        WatchNextPublisher.publishWatchNext(RuntimeEnvironment.getApplication(), "other", entry(9))
        assertEquals(listOf("9"), launcher.titles())

        vm.kids()
        vm.reconciled()

        assertEquals(emptyList<String>(), launcher.titles())
    }

    @Test fun kidsRowsAreOnlyTheAdmittedTitles() {
        val vm = viewModel()
        vm.watched(entry(1), entry(2))
        vm.kids()
        vm.reconciled()
        vm.kidsRatings.store.put("movie", 2, RatingEvidence("PG", emptyList()))

        vm.refreshContinueWatchingAndCreds()

        pumpUntil { launcher.titles() == listOf("2") }
    }

    @Test fun turningKidsOffRestoresRowsFromUnchangedHistory() {
        val vm = viewModel()
        vm.publishedByAnAdult()
        val history = vm.watchProgressStore.getAllEntries()
        vm.kids()
        vm.reconciled()

        vm.kids() // off again

        pumpUntil { launcher.titles() == listOf("1", "2") }
        assertEquals(history, vm.watchProgressStore.getAllEntries())
    }

    @Test fun aDelayedAdultPublicationCannotRepopulateKidsRows() {
        val vm = viewModel()
        launcher.holdNextQuery.set(true)
        val holder = thread { WatchNextPublisher.publishWatchNext(RuntimeEnvironment.getApplication(), "other", entry(9)) }
        assertTrue(launcher.held.await(10, TimeUnit.SECONDS))
        val meta = MediaItemMeta(tmdbId = 5, mediaType = "movie", title = "Adult Film")
        val session = HubPlaybackSession(request = MediaRequest(url = "http://127.0.0.1/a.mkv", title = "Adult Film"), meta = meta)
        vm.recordPlaybackProgress(session, 600_000L, 6_000_000L, ended = false, watchedMs = 600_000L)
        pumpUntil { vm.lastWatchNextPosMs == 600_000L } // the adult write is now headed for the publisher

        vm.kids()
        launcher.release.countDown()
        holder.join(10_000L)
        vm.reconciled()

        assertEquals(emptyList<String>(), launcher.titles())
    }

    // Stored lists

    @Test fun adultListsKeepEveryStoredTitle() {
        val vm = viewModel()
        val stored = listOf(entry(1), entry(2))

        assertEquals(stored, vm.shownToViewer(stored) { it.mediaType to it.tmdbId })
    }

    @Test fun kidsListsKeepOnlyAdmittedStoredTitles() {
        val vm = viewModel()
        vm.kids()
        vm.kidsRatings.store.put("movie", 2, RatingEvidence("PG", emptyList()))

        val shown = vm.shownToViewer(listOf(entry(1), entry(2))) { it.mediaType to it.tmdbId }

        assertEquals(listOf(2), shown.map { it.tmdbId })
    }

    private val kid = UserProfile(id = "k", name = "Kid", avatarColorHex = 0xFF000000L, isKids = true)
    private val adult = kid.copy(id = "a", isKids = false)

    private fun meta(id: Int, title: String, rating: String?) =
        MediaItemMeta(tmdbId = id, mediaType = "movie", title = title, certification = rating, posterPath = "/p.jpg")

    private fun rows(profile: UserProfile, home: HubHomeUiState) = HomeRowBuilder.build(
        buildHomeInputs(
            home,
            listOf(1, 2).map {
                WatchlistItem(tmdbId = it, mediaType = "movie", title = "Title $it", posterPath = "/p.jpg", year = null, addedAt = 0L)
            },
            emptySet(), emptySet(), profile, hasApiKey = true
        ),
        nowMs = 0L
    )

    @Test fun kidsHomeRowsDropUnadmittedStoredTitlesAndAdultRowsKeepThem() {
        val home = HubHomeUiState(
            continueWatching = listOf(entry(3), entry(4)),
            trendingMovies = listOf(meta(2, "Title 2", "PG"), meta(4, "Title 4", "PG"))
        )
        fun listed(profile: UserProfile, kind: HomeRowKind) = rows(profile, home).firstOrNull { it.kind == kind }
            ?.let { row -> row.entries.map { it.tmdbId } + row.watchlist.map { it.tmdbId } }.orEmpty()

        assertEquals(listOf(4), listed(kid, HomeRowKind.CONTINUE_WATCHING))
        assertEquals(listOf(2), listed(kid, HomeRowKind.MY_LIST))
        assertEquals(listOf(3, 4), listed(adult, HomeRowKind.CONTINUE_WATCHING))
        assertEquals(listOf(1, 2), listed(adult, HomeRowKind.MY_LIST))
    }

    @Test fun kidsSeedHeadingNeverNamesAStoredTitle() {
        val home = HubHomeUiState(
            continueWatching = listOf(entry(7)),
            spatialDeckItems = mapOf(BYW_DECK_PREFIX + "movie:7" to listOf(meta(8, "Rec", "PG")))
        )
        fun headings(profile: UserProfile) = rows(profile, home)
            .filter { it.kind == HomeRowKind.BECAUSE_YOU_WATCHED }.map { it.label }

        assertEquals(listOf("Title 7"), headings(adult))
        assertEquals(emptyList<String?>(), headings(kid))
    }

    // New-episode lookups

    private fun HubViewModel.lookUpNewEpisodes() {
        // The Home load starts its own check, which would cancel this one: let it finish first.
        pumpUntil {
            requested.any { it.contains("trending") || it.contains("discover") || it.contains("catalog") } &&
                !homeState.value.isLoadingHome
        }
        checkNewEpisodesAsync(listOf(entry(4001, "tv", 1), entry(4002, "tv", 1)), emptyList(), hasTmdbKey = true)
        pumpUntil { newEpisodeCheckJob?.isCompleted == true }
    }

    private fun asked(id: Int) = requested.any { it.contains("/tv/$id") }

    @Test fun adultNewEpisodeCheckAsksAboutEveryShow() {
        val vm = viewModel()
        vm.keyStore.setTmdbApiKey("test-key")

        vm.lookUpNewEpisodes()

        assertTrue(asked(4001) && asked(4002))
    }

    @Test fun kidsNewEpisodeCheckAsksOnlyAboutAdmittedShows() {
        val vm = viewModel()
        vm.keyStore.setTmdbApiKey("test-key")
        vm.kids()
        vm.kidsRatings.store.put("tv", 4001, RatingEvidence("PG", emptyList()))
        // Stored refusal: otherwise its rating lookup is itself a /tv/4002 request.
        vm.kidsRatings.store.put("tv", 4002, RatingEvidence("R", emptyList()))

        vm.lookUpNewEpisodes()

        assertTrue(asked(4001))
        assertTrue(!asked(4002))
    }

    // Phone setup, backup and restore

    private fun answer(locked: Boolean, method: String, path: String): Pair<Int, String> {
        val gate = object : LanViewerGate {
            override fun generation() = 0L
            override fun act(stamp: Long, action: LanAction, effect: () -> Unit): LanRefusal? { effect(); return null }
            override fun setupSaved(stamp: Long, publish: (HubCredentials) -> Unit) = Unit
            override fun locked() = locked
        }
        val server = LanConfigServer(viewModel().keyStore, port = 0, requireSessionToken = false, viewer = gate)
        server.start()
        try {
            val link = URL("http://127.0.0.1:${server.boundPort}$path").openConnection() as HttpURLConnection
            link.requestMethod = method
            link.connectTimeout = 10_000
            link.readTimeout = 10_000
            val status = link.responseCode
            val body = (if (status < 400) link.inputStream else link.errorStream)?.bufferedReader()?.readText().orEmpty()
            return status to body
        } finally {
            server.stop()
        }
    }

    @Test fun aPinLockedTvRefusesSetupBackupAndRestore() {
        for ((method, path) in listOf("GET" to "/more", "GET" to "/api/export-setup", "POST" to "/api/import-setup")) {
            val (status, body) = answer(locked = true, method = method, path = path)

            assertEquals("$method $path", 403, status)
            assertTrue("$method $path: $body", body.contains(LanRefusal.LOCKED.message))
        }
    }

    @Test fun anUnlockedTvStillGivesTheBackup() {
        assertEquals(200, answer(locked = false, method = "GET", path = "/api/export-setup").first)
    }

    @Test fun theTvGateReportsTheLaunchPinLock() {
        val first = viewModel()
        assertEquals(false, first.lanViewerGate().locked())
        first.profileStore.setPin(first.activeProfile.value.id, "1234") // stored only: nobody has entered it

        val relaunched = viewModel()

        assertEquals(true, relaunched.lanViewerGate().locked())
    }
}
