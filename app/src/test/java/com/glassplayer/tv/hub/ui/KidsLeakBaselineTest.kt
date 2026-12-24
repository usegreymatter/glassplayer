package com.glassplayer.tv.hub.ui

import android.app.Application
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.policy.ViewerGate
import java.io.IOException
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Real Kids leaks, one per test. The same file runs against an older commit, where each must fail by assertion,
 * so it uses only the API of that commit. Setup preconditions use check(), so an assertion failure is the leak.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class KidsLeakBaselineTest {

    private class Home(val vm: HubViewModel, val secondAdult: String, val kid: String)

    private val color = 0xFF4A90E2L
    private val opened = mutableListOf<HubViewModel>()
    private val clientField = HubHttpClient::class.java.getDeclaredField("_shared").apply { isAccessible = true }
    private lateinit var originalClient: OkHttpClient

    @Before
    fun setUp() {
        FakeAndroidKeyStore.install()
        originalClient = HubHttpClient.shared
        val offline = Interceptor { throw IOException("offline") }
        clientField.set(HubHttpClient, OkHttpClient.Builder().addInterceptor(offline).build())
    }

    @After
    fun tearDown() {
        opened.forEach { vm ->
            vm.profileStore.getProfiles().forEach {
                vm.profileStore.clearPin(it.id)
                vm.profileStore.deleteProfile(it.id) // refuses the default profile
            }
            vm.close()
        }
        opened.clear()
        clientField.set(HubHttpClient, originalClient)
        FakeAndroidKeyStore.uninstall()
    }

    /** The default adult has a PIN, a second adult has none, and a PIN-less Kids profile is active. */
    private fun kidsHome(): Home {
        val vm = HubViewModel(RuntimeEnvironment.getApplication()).also { opened += it }
        val adult = vm.activeProfile.value.id
        val secondAdult = vm.createProfile("Second", color, false).id
        val kid = vm.createProfile("Kid", color, true).id
        check(vm.setProfilePin(adult, "1234")) { "setup: the adult PIN was not saved" }
        check(vm.switchProfile(kid)) { "setup: the Kids profile was not entered" }
        check(vm.activeProfile.value.isKids) { "setup: the active profile is not Kids" }
        return Home(vm, secondAdult, kid)
    }

    @Test
    fun turningKidsOffNeedsTheAdultPin() {
        val home = kidsHome()

        assertFalse("Kids was turned off without the adult PIN", home.vm.toggleProfileKidsMode(home.kid))
        assertTrue("the profile is no longer Kids", home.vm.activeProfile.value.isKids)
    }

    @Test
    fun switchingToAPinlessAdultNeedsTheAdultPin() {
        val home = kidsHome()

        assertFalse("Kids reached a second adult without a PIN", home.vm.switchProfile(home.secondAdult))
    }

    @Test
    fun deletingTheActiveKidsProfileNeedsTheAdultPin() {
        val home = kidsHome()

        assertFalse("the Kids profile was deleted without the adult PIN", home.vm.deleteProfile(home.kid))
    }

    @Test
    fun anUnratedFamilyTitleIsNotForKids() {
        val film = MediaItemMeta(tmdbId = 1, mediaType = "movie", title = "Unrated film", genres = listOf("Family"))

        assertFalse("an unrated Family title was allowed", ViewerGate.isAllowedForKids(film))
    }

    @Test
    fun anUnratedAnimationShowIsNotForKids() {
        val show = MediaItemMeta(tmdbId = 2, mediaType = "tv", title = "Unrated show", genres = listOf("Animation"))

        assertFalse("an unrated Animation show was allowed", ViewerGate.isAllowedForKids(show))
    }
}
