package com.glassplayer.tv.hub

import android.app.Application
import android.os.Looper
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LoginSnapshot
import com.glassplayer.tv.hub.data.TraktClient
import com.glassplayer.tv.hub.data.TraktLoginState
import com.glassplayer.tv.hub.data.WatchProgressStore
import com.glassplayer.tv.hub.ui.HubViewModel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A manual sync ends with the caller that asked for it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Repair15Test {

    private val pulling = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private val first = AtomicBoolean(true)
    private lateinit var vm: HubViewModel

    /** The first progress pull is held and returns one film; every other request returns nothing. */
    private val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val request = chain.request()
        var reply = "[]"
        if (request.url.encodedPath == "/sync/playback" && first.compareAndSet(true, false)) {
            pulling.countDown()
            release.await(20, TimeUnit.SECONDS)
            reply = """[{"type":"movie","progress":40.0,"paused_at":"2026-01-01T00:00:00.000Z",""" +
                """"movie":{"title":"Film","ids":{"tmdb":603}}}]"""
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("x")
            .body(reply.toResponseBody("application/json".toMediaType())).build()
    }).build()

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
        WatchProgressStore::class.java.getDeclaredField("trakt").apply { isAccessible = true }
            .set(vm.watchProgressStore, TraktClient(httpClient = http))
        vm.keyStore.seedCredentials(HubCredentials(traktClientId = "cid"))
        TraktLoginState.PROCESS.snapshot = LoginSnapshot("a1", "r1", System.currentTimeMillis() + 86_400_000L)
    }

    @After
    fun tearDown() {
        release.countDown()
        vm.close()
        TraktLoginState.PROCESS.snapshot = null // shared by every ViewModel of the process
    }

    @Test
    fun aCancelledCallerDoesNotGetItsPulledProgressStored() {
        val caller = CoroutineScope(Job()).launch(Dispatchers.Unconfined) { vm.syncTraktNow() }
        val sync = vm.traktSyncs.children.single()
        assertTrue(pulling.await(20, TimeUnit.SECONDS))

        caller.cancel() // Settings is left
        release.countDown()

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!sync.isCompleted && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
        assertTrue(sync.isCompleted)
        assertNull(vm.watchProgressStore.getEntry(603, "movie"))
    }
}
