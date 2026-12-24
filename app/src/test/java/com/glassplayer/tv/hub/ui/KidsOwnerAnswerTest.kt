package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.R
import com.glassplayer.tv.StandaloneViewerGate
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.LanRefusal
import com.glassplayer.tv.hub.data.LanViewerGate
import com.glassplayer.tv.hub.data.commitSetupWrite
import com.glassplayer.tv.hub.data.connectPhone
import com.glassplayer.tv.hub.data.restoreSetupBackup
import com.glassplayer.tv.hub.data.LanRefusedException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Invariant: while Kids is active nothing is ordered from the TV and the phone saves no setup. */
@RunWith(RobolectricTestRunner::class)
class KidsOwnerAnswerTest {

    private lateinit var harness: KidsSliceHarness

    @Before fun setUp() {
        harness = KidsSliceHarness()
    }

    @After fun tearDown() = harness.close()

    private val link = "https://addon.example.invalid/manifest.json"
    private val key = "ABCDEFGHIJKLMNOPQRSTUVWXYZ012345"
    private val backup = JSONObject()
        .put("schema", "glassplayer-setup-v1")
        .put("keysIncluded", true)
        .put("rdApiKey", key)
        .put("preferredSubtitleLang", "ar")

    @Test fun aKidsOrderNeverReachesTheService() {
        val vm = harness.viewModel()
        val debrid = KidsSliceDebrid()
        var orders = 0
        vm.keyStore.saveTorBoxApiKey("test-key")
        vm.debridProvider = object : com.glassplayer.tv.hub.data.DebridProvider by debrid {
            override suspend fun orderMagnet(magnetOrHash: String) =
                debrid.orderMagnet(magnetOrHash).also { orders++ }
        }
        vm.turnKidsOnForSlice()

        vm.orderUncachedStream(kidsSliceFirst)
        pumpKidsSlice { vm.toastMessage.value != null }

        assertEquals(0, orders)
        assertEquals(vm.str(R.string.detail_kids_needs_grown_up), vm.toastMessage.value)
    }

    private val uncached = com.glassplayer.tv.hub.data.ScraperStream(
        infoHash = "",
        title = "Film.2160p [RD download]",
        directUrl = "https://addon.example.invalid/play/film.mkv"
    )

    @Test fun kidsAreNotHandedAnUncachedProxyLink() {
        val vm = harness.viewModel()
        val debrid = KidsSliceDebrid()
        vm.keyStore.saveTorBoxApiKey("test-key")
        vm.debridProvider = debrid
        vm.turnKidsOnForSlice()

        assertNull(runBlocking { vm.resolveExternalAudioUrl(uncached) })
        assertEquals(
            KidsSliceDebrid.NEXT_URL,
            runBlocking { vm.resolveExternalAudioUrl(uncached.copy(infoHash = "ccc333")) }
        )
    }

    @Test fun adultsStillGetAnUncachedProxyLink() {
        val vm = harness.viewModel()

        assertEquals(uncached.directUrl, runBlocking { vm.resolveExternalAudioUrl(uncached) })
    }

    /** Every phone write path of the setup, against [gate]. */
    private fun assertNothingIsSaved(vm: HubViewModel, gate: LanViewerGate) {
        val store = vm.keyStore
        val server = LanConfigServer(store, port = 0, requireSessionToken = false, viewer = gate)
        val before = store.getCredentials()
        val revision = store.getConfigRevision()
        val subtitles = store.getPreferredSubtitleLang()

        for (value in listOf(link, key, backup.toString())) {
            assertEquals(403, server.connectPhone(value, null).status)
        }
        val refused = assertThrows(LanRefusedException::class.java) { server.restoreSetupBackup(backup, null) }
        assertEquals(LanRefusal.KIDS, refused.refusal)
        var ran = false
        assertEquals(LanRefusal.KIDS, server.commitSetupWrite { ran = true })

        assertFalse(ran)
        assertEquals(before, store.getCredentials())
        assertEquals(revision, store.getConfigRevision())
        assertEquals(subtitles, store.getPreferredSubtitleLang())
    }

    @Test fun theHubSavesNoPhoneSetupForKids() {
        val vm = harness.viewModel()
        vm.turnKidsOnForSlice()
        assertNothingIsSaved(vm, vm.lanViewerGate())
    }

    @Test fun theStandaloneServerSavesNoPhoneSetupForKids() {
        assertNothingIsSaved(harness.viewModel(), StandaloneViewerGate({ true }, { false }))
    }

    @Test fun theStandaloneServerSavesNoPhoneSetupForAnUnknownViewer() {
        assertNothingIsSaved(harness.viewModel(), StandaloneViewerGate({ null }, { false }))
    }

    @Test fun adultsStillSaveFromThePhone() {
        val vm = harness.viewModel()
        for (gate in listOf(vm.lanViewerGate(), StandaloneViewerGate({ false }, { false }))) {
            var ran = false
            assertNull(gate.commitSetup { ran = true })
            assertEquals(true, ran)
        }
        val server = LanConfigServer(vm.keyStore, port = 0, requireSessionToken = false, viewer = vm.lanViewerGate())
        assertEquals(200, server.connectPhone(backup.toString(), null).status)
        assertEquals("ar", vm.keyStore.getPreferredSubtitleLang())
    }
}
