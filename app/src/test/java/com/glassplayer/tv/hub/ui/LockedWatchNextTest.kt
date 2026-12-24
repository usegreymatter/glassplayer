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
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RatingEvidence
import com.glassplayer.tv.hub.data.WatchNextPublisher
import com.glassplayer.tv.hub.data.WatchProgressEntry
import java.io.IOException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowContentResolver

/** The launch PIN lock and the launcher's Watch Next rows. */
@RunWith(RobolectricTestRunner::class)
class LockedWatchNextTest {

    /** [holdNextQuery] parks one query, and with it the publisher's lock. */
    private class FakeLauncher : ContentProvider() {
        val rows = ConcurrentHashMap<Long, String>()
        private val ids = AtomicLong()
        val holdNextQuery = AtomicBoolean(false)
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)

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
    private val launcher = FakeLauncher()
    private val clientField = HubHttpClient::class.java.getDeclaredField("_shared").apply { isAccessible = true }
    private lateinit var originalClient: OkHttpClient

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
        originalClient = HubHttpClient.shared
        clientField.set(HubHttpClient, OkHttpClient.Builder().addInterceptor(Interceptor {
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

    private fun pumpUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!done() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.yield()
        }
        assertTrue("never settled; rows=${launcher.rows.values}", done())
    }

    private fun entry(id: Int) = WatchProgressEntry(
        tmdbId = id, imdbId = null, mediaType = "movie", title = "Title $id", season = null,
        episode = null, positionMs = 600_000L, durationMs = 6_000_000L
    )

    private fun HubViewModel.publishes(vararg ids: Int) {
        ids.forEach { assertTrue(watchProgressStore.upsertProgress(entry(it))) }
        refreshContinueWatchingAndCreds()
        pumpUntil { launcher.titles() == ids.map { it.toString() }.sorted() }
    }

    private fun HubViewModel.reconciled() = pumpUntil { watchNextJob?.isCompleted == true }

    @Test fun aLockedStartupClearsRowsAndUnlockRestoresThemPastStaleWork() {
        val first = viewModel()
        first.publishes(1, 2)
        first.profileStore.setPin(first.activeProfile.value.id, "1234") // stored only: nobody has entered it
        first.close()
        opened.remove(first)

        launcher.holdNextQuery.set(true)
        val locked = viewModel() // its empty reconcile parks inside the publisher
        assertTrue(launcher.held.await(10, TimeUnit.SECONDS))
        assertTrue(locked.unlockActiveProfile("1234"))
        launcher.release.countDown()

        pumpUntil { launcher.titles() == listOf("1", "2") }
    }

    @Test fun aLockedStartupLeavesNoRows() {
        val first = viewModel()
        first.publishes(1, 2)
        first.profileStore.setPin(first.activeProfile.value.id, "1234")
        first.close()
        opened.remove(first)

        val locked = viewModel()
        locked.reconciled()

        assertEquals(emptyList<String>(), launcher.titles())
    }

    @Test fun deletingTheActiveKidsProfileClearsRowsUntilUnlock() {
        val vm = viewModel()
        val main = vm.activeProfile.value.id
        vm.publishes(1, 2)
        val kid = vm.profileStore.createProfile("Kid", 0xFF000000L, true)
        vm.profileStore.setPin(main, "1234")
        assertTrue(vm.switchProfile(kid.id))
        vm.reconciled()
        vm.kidsRatings.store.put("movie", 3, RatingEvidence("PG", emptyList()))
        vm.publishes(3)

        assertFalse(vm.deleteProfile(kid.id))
        assertFalse(vm.deleteProfile(kid.id, adultPin = "0000"))
        assertEquals(kid.id, vm.activeProfile.value.id)
        assertTrue(vm.deleteProfile(kid.id, adultPin = "1234"))
        vm.reconciled()
        assertTrue(vm.continueRequiresPin())
        pumpUntil { launcher.titles().isEmpty() }

        assertTrue(vm.unlockActiveProfile("1234"))
        pumpUntil { launcher.titles() == listOf("1", "2") }
    }

    @Test fun aDelayedAdultPublicationIsDroppedOnceLocked() {
        val vm = viewModel()
        val main = vm.activeProfile.value.id
        val other = vm.profileStore.createProfile("Other", 0xFF000000L, false)
        vm.profileStore.setPin(main, "1234")
        assertTrue(vm.switchProfile(other.id))
        vm.reconciled()
        vm.publishes(6)

        launcher.holdNextQuery.set(true)
        val holder = thread { WatchNextPublisher.publishWatchNext(RuntimeEnvironment.getApplication(), "x", entry(9)) }
        assertTrue(launcher.held.await(10, TimeUnit.SECONDS))
        val meta = MediaItemMeta(tmdbId = 5, mediaType = "movie", title = "Adult Film")
        val session = HubPlaybackSession(request = MediaRequest(url = "http://127.0.0.1/a.mkv", title = "Adult Film"), meta = meta)
        vm.recordPlaybackProgress(session, 600_000L, 6_000_000L, ended = false, watchedMs = 600_000L)
        pumpUntil { vm.lastWatchNextPosMs == 600_000L } // the write is now headed for the publisher

        assertTrue(vm.deleteProfile(other.id))
        launcher.release.countDown()
        holder.join(10_000L)
        vm.reconciled()

        pumpUntil { launcher.titles().isEmpty() }
    }
}
