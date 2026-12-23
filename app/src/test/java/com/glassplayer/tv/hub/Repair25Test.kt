package com.glassplayer.tv.hub

import android.app.Application
import android.os.Looper
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.ui.HubViewModel
import com.glassplayer.tv.hub.ui.RdCloudUiState
import com.glassplayer.tv.hub.ui.startCloudPollingIfNeeded
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** An off-screen poll never publishes rows cached under a key that has since been replaced. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Repair25Test {

    private lateinit var vm: HubViewModel
    private lateinit var provider: DebridProvider
    private val calls = mutableListOf<Pair<Int, Boolean>>() // limit to forceRefresh
    private val oldRow = RdTorrent("old-1", "Old Film", "hash1", 1L, "downloading")
    private val newRow = RdTorrent("new-1", "New Film", "hash2", 1L, "downloading")

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
        vm.offMain.io = Dispatchers.Unconfined
        vm.keyStore.seedCredentials(HubCredentials(rdAccessToken = "first"))
        // Like the real client, the cache does not know which account filled it
        provider = object : DebridProvider by vm.realDebridClient {
            private var cached: List<RdTorrent>? = null

            override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean): List<RdTorrent> {
                calls.add(limit to forceRefresh)
                cached?.let { if (!forceRefresh) return it }
                val first = vm.keyStore.getCredentials().rdAccessToken == "first"
                return listOf(if (first) oldRow else newRow).also { cached = it }
            }
        }
        vm.debridProvider = provider
    }

    @After
    fun tearDown() = vm.close()

    @Test
    fun anOffScreenPollAfterTheKeyIsReplacedAsksTheProviderAfresh() {
        runBlocking { provider.getTorrents(limit = 20, page = 1, forceRefresh = true) } // fills the cache
        vm.keyStore.seedCredentials(HubCredentials(rdAccessToken = "second"))
        vm._cloudState.value = RdCloudUiState(torrents = listOf(oldRow))
        calls.clear()

        vm.startCloudPollingIfNeeded()
        shadowOf(Looper.getMainLooper()).idleFor(21, TimeUnit.SECONDS)

        assertEquals(listOf(20 to true), calls.filter { it.first == 20 })
        assertEquals(listOf(newRow.id), vm.cloudState.value.torrents.map { it.id })
    }
}
