package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.AppUpdateChecker
import com.glassplayer.tv.hub.data.AppUpdateInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Real-Debrid sign-in, Trakt sign-in and the update installer keep working across Kids being switched on, but their
 * codes, progress and messages stay with the adult who started them. Each has an adult control.
 */
@RunWith(RobolectricTestRunner::class)
class KidsDeviceJobsTest {

    private lateinit var harness: KidsSliceHarness
    @Volatile private var approved = false
    private val releaseDownload = CountDownLatch(1)

    @Before fun setUp() {
        harness = KidsSliceHarness()
        harness.answers = { request ->
            val path = request.url.encodedPath
            val host = request.url.host
            when {
                host.contains("real-debrid") && path.endsWith("/device/code") ->
                    200 to """{"device_code":"dev","user_code":"RDCODE","interval":3,"expires_in":1800}"""
                host.contains("real-debrid") && path.endsWith("/device/credentials") ->
                    if (approved) 200 to """{"client_id":"c","client_secret":"s"}""" else 403 to "{}"
                host.contains("real-debrid") && path.endsWith("/token") ->
                    200 to """{"access_token":"a","refresh_token":"r","expires_in":3600}"""
                host.contains("trakt") && path.endsWith("/oauth/device/code") ->
                    200 to """{"device_code":"dev","user_code":"TKCODE","interval":3,"expires_in":600}"""
                host.contains("trakt") && path.endsWith("/oauth/device/token") ->
                    if (approved) 200 to """{"access_token":"a","refresh_token":"r","expires_in":7776000}""" else 400 to "{}"
                else -> null
            }
        }
    }

    @After fun tearDown() {
        releaseDownload.countDown()
        harness.close()
    }

    // Real-Debrid sign-in

    private fun signInToRealDebrid(kidsMidway: Boolean): HubViewModel {
        val vm = harness.viewModel()
        vm.startRdDeviceAuthImpl()
        val job = vm.rdPollJob!!
        pumpKidsSlice { vm.settingsState.value.rdDeviceCode != null }
        if (kidsMidway) {
            vm.turnKidsOnForSlice()
            assertNull(vm.settingsState.value.rdDeviceCode)
            assertNull(vm.settingsState.value.rdStatusMessage)
        }
        approved = true
        pumpKidsSlice { job.isCompleted }
        if (kidsMidway) assertTrue(!vm.keyStore.getCredentials().hasRdAuth) else assertTrue(vm.keyStore.getCredentials().hasRdAuth)
        return vm
    }

    @Test fun aRealDebridSignInFinishingUnderKidsSaysNothing() {
        val vm = signInToRealDebrid(kidsMidway = true)

        assertNull(vm.settingsState.value.rdDeviceCode)
        assertNull(vm.settingsState.value.rdStatusMessage)
        assertNotEquals(vm.str(R.string.home_rd_connected), vm.toastMessage.value)
    }

    @Test fun anAdultRealDebridSignInIsAnnounced() {
        val vm = signInToRealDebrid(kidsMidway = false)

        assertEquals(vm.str(R.string.home_rd_connected), vm.settingsState.value.rdStatusMessage)
        assertEquals(vm.str(R.string.home_rd_connected), vm.toastMessage.value)
    }

    // Trakt sign-in

    private fun signInToTrakt(kidsMidway: Boolean): HubViewModel {
        val vm = harness.viewModel()
        vm.keyStore.updateExtendedLanConfig(traktClientId = "client", traktClientSecret = "secret")
        vm.startTraktDeviceAuthImpl()
        val job = vm.traktPollJob!!
        pumpKidsSlice { vm.settingsState.value.traktDeviceCode != null }
        if (kidsMidway) {
            vm.turnKidsOnForSlice()
            assertNull(vm.settingsState.value.traktDeviceCode)
            assertNull(vm.settingsState.value.traktStatusMessage)
        }
        approved = true
        pumpKidsSlice { job.isCompleted }
        if (kidsMidway) assertNull(vm.keyStore.getCredentials().traktAccessToken) else assertEquals("a", vm.keyStore.getCredentials().traktAccessToken)
        return vm
    }

    @Test fun aTraktSignInFinishingUnderKidsSaysNothing() {
        val vm = signInToTrakt(kidsMidway = true)

        assertNull(vm.settingsState.value.traktDeviceCode)
        assertNull(vm.settingsState.value.traktStatusMessage)
        assertNotEquals(vm.str(R.string.home_trakt_connected), vm.toastMessage.value)
    }

    @Test fun anAdultTraktSignInIsAnnounced() {
        val vm = signInToTrakt(kidsMidway = false)

        assertEquals(vm.str(R.string.home_trakt_connected), vm.settingsState.value.traktStatusMessage)
        assertEquals(vm.str(R.string.home_trakt_connected), vm.toastMessage.value)
    }

    // Update installer

    /**
     * Downloads a file that is not a real APK, so the signature check refuses it and says so: the last message before
     * the installer would open.
     */
    private fun installUpdate(kidsMidway: Boolean): HubViewModel {
        val entered = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            entered.countDown()
            releaseDownload.await(10, TimeUnit.SECONDS)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("not an apk".toResponseBody()).build()
        }).build()
        val vm = harness.viewModel()
        HubViewModel::class.java.getDeclaredField("updateChecker").apply { isAccessible = true }
            .set(vm, AppUpdateChecker(httpClient = http))
        vm._availableUpdate.value = AppUpdateInfo(
            versionTag = "v99.0",
            versionName = "99.0",
            apkDownloadUrl = "https://github.com/usegreymatter/glassplayer/releases/download/v99.0/app.apk",
            releaseNotes = ""
        )
        vm.downloadAndInstallUpdate(RuntimeEnvironment.getApplication())
        val job = vm.updateDownloadJob!!
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        if (kidsMidway) vm.turnKidsOnForSlice()
        releaseDownload.countDown()
        pumpKidsSlice { job.isCompleted }
        assertNull(vm.updateDownloadProgress.value)
        return vm
    }

    @Test fun anUpdateFinishingUnderKidsSaysNothing() {
        val vm = installUpdate(kidsMidway = true)

        assertNotEquals(vm.str(R.string.home_toast_update_signature), vm.toastMessage.value)
    }

    @Test fun anAdultUpdateReportsItsResult() {
        val vm = installUpdate(kidsMidway = false)

        assertEquals(vm.str(R.string.home_toast_update_signature), vm.toastMessage.value)
    }
}
