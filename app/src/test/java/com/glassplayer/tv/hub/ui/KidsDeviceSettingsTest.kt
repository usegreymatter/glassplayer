package com.glassplayer.tv.hub.ui

import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.Signature
import androidx.core.content.FileProvider
import com.glassplayer.tv.hub.data.AppUpdateChecker
import com.glassplayer.tv.hub.data.AppUpdateInfo
import com.glassplayer.tv.hub.data.ProfileStore
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * While the active profile is Kids nothing is installed and no Real-Debrid or Trakt connection is made or removed,
 * including work an adult started before. The delayed tests change the stored profile behind the view model, so they
 * hold without the viewer boundary.
 */
@RunWith(RobolectricTestRunner::class)
class KidsDeviceSettingsTest {

    private lateinit var harness: KidsSliceHarness
    private val app get() = RuntimeEnvironment.getApplication()
    private val requests = CopyOnWriteArrayList<String>()
    @Volatile private var approved = false
    @Volatile private var heldPath: String? = null
    private val arrived = CountDownLatch(1)
    private val release = CountDownLatch(1)

    @Before fun setUp() {
        harness = KidsSliceHarness()
        harness.answers = { request ->
            val path = request.url.encodedPath
            val host = request.url.host
            requests += "$host$path"
            val answer = when {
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
            val held = heldPath
            if (approved && held != null && path.endsWith(held)) {
                arrived.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
            answer
        }
        // FileProvider keeps the first cache folder it saw, and every test has its own.
        runCatching {
            val cache = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
            (cache.get(null) as MutableMap<*, *>).clear()
        }
    }

    @After fun tearDown() {
        release.countDown()
        harness.close()
    }

    // Ways for Kids to come in while an operation waits

    private fun HubViewModel.newKid(): String = createProfile("Kid", 0xFF000000L, true).id

    private val main = ProfileStore.DEFAULT_PROFILE_ID

    private fun HubViewModel.storeToKids() {
        assertNotNull(profileStore.setActiveProfile(newKid()))
    }

    private fun HubViewModel.storeToKidsAndBack() {
        storeToKids()
        assertNotNull(profileStore.setActiveProfile(main))
    }

    // Real-Debrid

    private fun HubViewModel.assertNoRdLogin() {
        val creds = keyStore.getCredentials()
        assertNull(creds.rdAccessToken)
        assertNull(creds.rdRefreshToken)
        assertNull(creds.rdClientId)
        assertNull(creds.rdClientSecret)
    }

    private fun rdSignInHeldAt(path: String, vm: HubViewModel = harness.viewModel(), change: HubViewModel.() -> Unit): HubViewModel {
        heldPath = path
        vm.startRdDeviceAuthImpl()
        val job = vm.rdPollJob!!
        pumpKidsSlice { vm.settingsState.value.rdDeviceCode != null }
        approved = true
        pumpKidsSlice { arrived.count == 0L }
        vm.change()
        release.countDown()
        pumpKidsSlice { job.isCompleted }
        return vm
    }

    @Test fun aDelayedCredentialPollSavesNothingUnderKids() {
        rdSignInHeldAt("/device/credentials") { storeToKids() }.assertNoRdLogin()
    }

    @Test fun aDelayedCredentialPollStaysDeadAfterKids() {
        rdSignInHeldAt("/device/credentials") { storeToKidsAndBack() }.assertNoRdLogin()
    }

    @Test fun aDelayedTokenExchangeSavesNothingUnderKids() {
        rdSignInHeldAt("/token") { storeToKids() }.assertNoRdLogin()
    }

    @Test fun aDelayedTokenExchangeStaysDeadAfterKids() {
        rdSignInHeldAt("/token") { storeToKidsAndBack() }.assertNoRdLogin()
    }

    @Test fun aDelayedAdultTokenExchangeSavesTheWholeLogin() {
        val creds = rdSignInHeldAt("/token") {}.keyStore.getCredentials()

        assertEquals("a", creds.rdAccessToken)
        assertEquals("r", creds.rdRefreshToken)
        assertEquals("c", creds.rdClientId)
        assertEquals("s", creds.rdClientSecret)
    }

    @Test fun anotherAdultComingInDoesNotStopASignIn() {
        val vm = rdSignInHeldAt("/token") {
            val other = createProfile("Other", 0xFF000000L, false)
            assertNotNull(profileStore.setActiveProfile(other.id))
        }

        assertEquals("a", vm.keyStore.getCredentials().rdAccessToken)
    }

    @Test fun kidsInAnotherViewModelEndASignInForGood() {
        val other = harness.viewModel()
        val vm = rdSignInHeldAt("/token") {
            assertTrue(other.switchProfile(other.newKid()))
            assertTrue(other.switchProfile(main))
        }

        vm.assertNoRdLogin()
    }

    @Test fun turningKidsOnAndOffForTheActiveProfileEndsASignIn() {
        val vm = rdSignInHeldAt("/token") {
            assertTrue(toggleProfileKidsMode(main))
            assertTrue(toggleProfileKidsMode(main))
        }

        vm.assertNoRdLogin()
    }

    @Test fun deletingBackToAKidsProfileEndsASignIn() {
        val vm = harness.viewModel()
        val adult = vm.createProfile("Other", 0xFF000000L, false)
        assertTrue(vm.switchProfile(adult.id))
        assertNotNull(vm.profileStore.updateProfile(main, isKids = true))

        rdSignInHeldAt("/token", vm) { assertTrue(deleteProfile(adult.id)) }

        assertTrue(vm.activeProfile.value.isKids)
        vm.assertNoRdLogin()
    }

    // Trakt

    private fun traktSyncLinks(): List<String> =
        File(app.filesDir, "trakt_sync").list().orEmpty().filter { it.startsWith("link-") }

    /** The token has arrived and the save waits for the Trakt session, as behind a network renewal. */
    private fun traktSaveDelayed(change: HubViewModel.() -> Unit): HubViewModel {
        val vm = harness.viewModel()
        vm.keyStore.updateExtendedLanConfig(traktClientId = "client", traktClientSecret = "secret")
        vm.startTraktDeviceAuthImpl()
        val job = vm.traktPollJob!!
        pumpKidsSlice { vm.settingsState.value.traktDeviceCode != null }
        val session = CompletableDeferred<Unit>()
        vm.scope.launch { vm.traktSession.exclusive { session.await() } }
        approved = true
        pumpKidsSlice { requests.any { it.endsWith("/oauth/device/token") } }
        var turns = 0
        pumpKidsSlice {
            Thread.sleep(10)
            turns++ > 20
        }
        assertTrue(job.isActive)
        vm.change()
        session.complete(Unit)
        pumpKidsSlice { job.isCompleted }
        return vm
    }

    private fun HubViewModel.assertNoTraktLogin() {
        assertNull(keyStore.getCredentials().traktAccessToken)
        assertEquals(emptyList<String>(), traktSyncLinks())
    }

    @Test fun aDelayedTraktSaveDoesNothingUnderKids() {
        traktSaveDelayed { storeToKids() }.assertNoTraktLogin()
    }

    @Test fun aDelayedTraktSaveStaysDeadAfterKids() {
        traktSaveDelayed { storeToKidsAndBack() }.assertNoTraktLogin()
    }

    @Test fun aDelayedAdultTraktSaveCompletes() {
        val vm = traktSaveDelayed {}

        assertEquals("a", vm.keyStore.getCredentials().traktAccessToken)
        assertEquals(1, traktSyncLinks().size)
    }

    // Installer

    private fun HubViewModel.fakeUpdates(onDownload: () -> Unit = {}) {
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            requests += chain.request().url.toString()
            onDownload()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("apk".toResponseBody()).build()
        }).build()
        HubViewModel::class.java.getDeclaredField("updateChecker").apply { isAccessible = true }
            .set(this, AppUpdateChecker(httpClient = http))
        _availableUpdate.value = AppUpdateInfo(
            versionTag = "v99.0",
            versionName = "99.0",
            apkDownloadUrl = "https://github.com/usegreymatter/glassplayer/releases/download/v99.0/app.apk",
            releaseNotes = ""
        )
    }

    /** The package manager reports the downloaded file as this app, signed with the installed certificate. */
    @Suppress("DEPRECATION")
    private fun trustTheDownload() {
        val certificate = arrayOf(Signature("0a0b0c0d"))
        val packages = shadowOf(app.packageManager)
        packages.getInternalMutablePackageInfo(app.packageName).signatures = certificate
        val apk = File(File(app.cacheDir, "updates"), "glassplayer-99.0.apk")
        packages.setPackageArchiveInfo(
            apk.absolutePath,
            PackageInfo().apply {
                packageName = app.packageName
                signatures = certificate
            }
        )
    }

    private fun installerStarted(): Boolean =
        generateSequence { shadowOf(app).nextStartedActivity }.toList().any { it.action == Intent.ACTION_VIEW }

    private fun installDelayed(change: HubViewModel.() -> Unit): Boolean {
        val vm = harness.viewModel()
        trustTheDownload()
        vm.fakeUpdates {
            arrived.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        vm.downloadAndInstallUpdate(app)
        val job = vm.updateDownloadJob!!
        pumpKidsSlice { arrived.count == 0L }
        vm.change()
        release.countDown()
        pumpKidsSlice { job.isCompleted }
        return installerStarted()
    }

    // Below API 28 the certificates are plain fields, which the package manager fake can carry.
    @Config(sdk = [27])
    @Test fun aDelayedInstallerDoesNotOpenUnderKids() {
        assertEquals(false, installDelayed { storeToKids() })
    }

    @Config(sdk = [27])
    @Test fun aDelayedInstallerStaysShutAfterKids() {
        assertEquals(false, installDelayed { storeToKidsAndBack() })
    }

    @Config(sdk = [27])
    @Test fun aDelayedAdultInstallerOpens() {
        assertEquals(true, installDelayed {})
    }

    // Each operation asked for while Kids

    private fun kidsViewModel(): HubViewModel {
        val vm = harness.viewModel()
        vm.keyStore.saveRdTokens("rd", "rdr", 3600L)
        vm.keyStore.updateExtendedLanConfig(traktClientId = "client", traktClientSecret = "secret")
        vm.keyStore.saveTraktTokens("tk", "tkr", System.currentTimeMillis() + 86_400_000L)
        vm.turnKidsOnForSlice()
        settle() // the launch-time update check is over before a test counts requests
        return vm
    }

    private fun settle() {
        var turns = 0
        pumpKidsSlice {
            Thread.sleep(10)
            turns++ > 30
        }
    }

    private fun requestsTo(part: String) = requests.filter { part in it }

    @Test fun kidsStartNoUpdateCheck() {
        val vm = kidsViewModel()
        vm.fakeUpdates()
        requests.clear()

        vm.checkForAppUpdate(forceRefresh = true)
        settle()

        assertEquals(emptyList<String>(), requestsTo("github"))
    }

    @Test fun kidsStartNoDownload() {
        val vm = kidsViewModel()
        vm.fakeUpdates()
        requests.clear()

        vm.downloadAndInstallUpdate(app)
        settle()

        assertNull(vm.updateDownloadJob)
        assertEquals(emptyList<String>(), requestsTo("github"))
        assertEquals(false, installerStarted())
    }

    @Test fun kidsStartNoRealDebridSignIn() {
        val vm = kidsViewModel()
        requests.clear()

        vm.startRdDeviceAuthImpl()
        settle()

        assertNull(vm.rdPollJob)
        assertEquals(emptyList<String>(), requestsTo("/device/"))
    }

    @Test fun kidsCannotDisconnectRealDebrid() {
        val vm = kidsViewModel()

        vm.disconnectRdImpl()
        settle()

        assertEquals("rd", vm.keyStore.getCredentials().rdAccessToken)
    }

    @Test fun kidsStartNoTraktSignIn() {
        val vm = kidsViewModel()
        requests.clear()

        vm.startTraktDeviceAuthImpl()
        settle()

        assertNull(vm.traktPollJob)
        assertEquals(emptyList<String>(), requestsTo("/oauth/device/"))
    }

    @Test fun kidsCannotDisconnectTrakt() {
        val vm = kidsViewModel()

        vm.disconnectTraktImpl()
        settle()

        assertEquals("tk", vm.keyStore.getCredentials().traktAccessToken)
    }

    // A store that cannot say who is watching

    private fun refusedOverBrokenStore(damage: HubViewModel.() -> Unit) {
        val vm = harness.viewModel()
        vm.keyStore.saveRdTokens("rd", "rdr", 3600L)
        vm.damage()

        vm.disconnectRdImpl()
        vm.startRdDeviceAuthImpl()
        settle()

        assertEquals("rd", vm.keyStore.getCredentials().rdAccessToken)
        assertNull(vm.rdPollJob)
    }

    @Test fun anUnreadableProfileIndexRefuses() {
        refusedOverBrokenStore { File(app.filesDir, ProfileStore.INDEX_FILE_NAME).writeText("not json") }
    }

    @Test fun aMissingActiveProfileRefuses() {
        refusedOverBrokenStore { keyStore.setActiveProfileId("p_gone") }
    }
}
