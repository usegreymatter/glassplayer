package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.ExternalGrants
import com.glassplayer.tv.ExternalVideoGate
import com.glassplayer.tv.GateProfile
import com.glassplayer.tv.GateState
import com.glassplayer.tv.ProfileSnapshot
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.HubHttpClient
import java.io.IOException
import kotlinx.coroutines.Dispatchers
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

/** Invariant: no window or external player keeps adult access once the stored viewer is Kids, or the reverse. */
@RunWith(RobolectricTestRunner::class)
class KidsReviewFourAuthTest {

    private val opened = mutableListOf<HubViewModel>()
    private val gates = mutableListOf<ExternalVideoGate>()
    private val color = 0xFF4A90E2L
    private val clientField = HubHttpClient::class.java.getDeclaredField("_shared").apply { isAccessible = true }
    private lateinit var originalClient: OkHttpClient

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
        originalClient = HubHttpClient.shared
        clientField.set(HubHttpClient, OkHttpClient.Builder().addInterceptor(Interceptor {
            throw IOException("offline")
        }).build())
    }

    @After fun tearDown() {
        gates.forEach { it.close(revoke = true) }
        opened.forEach { vm ->
            vm.profileStore.getProfiles().forEach {
                vm.profileStore.clearPin(it.id)
                vm.profileStore.deleteProfile(it.id) // refuses the default profile
                vm.pinAttemptLimiter.reset(it.id)
            }
            vm.close()
        }
        clientField.set(HubHttpClient, originalClient)
        FakeAndroidKeyStore.uninstall()
    }

    private fun window(): HubViewModel = HubViewModel(RuntimeEnvironment.getApplication()).also { opened += it }

    private class Home(val vm: HubViewModel, val adultId: String, val kidId: String)

    /** The adult holds 1234 and is active. */
    private fun home(): Home {
        val vm = window()
        val adultId = vm.activeProfile.value.id
        val kidId = vm.createProfile("Kid", color, true).id
        assertTrue(vm.setProfilePin(adultId, "1234"))
        return Home(vm, adultId, kidId)
    }

    private fun HubViewModel.gateSnapshot(): ProfileSnapshot = ProfileSnapshot.Known(
        keyStore.getActiveProfileId(),
        profileStore.getProfiles().map { GateProfile(it.id, it.name, it.isKids, keyStore.getProfilePinHash(it.id)) }
    )

    private fun gate(read: () -> ProfileSnapshot): ExternalVideoGate = ExternalVideoGate(
        "token", "request",
        read = read,
        limiter = { PinAttemptLimiter() },
        grants = ExternalGrants(),
        main = Dispatchers.Unconfined,
        io = Dispatchers.Unconfined
    ).also { gates += it }

    // --- F2: the external player ---

    @Test fun anAdultsExternalVideoAsksAgainOnceTheViewerIsKids() {
        val home = home()
        val gate = gate { home.vm.gateSnapshot() }
        gate.check()
        assertEquals(GateState.Allowed(byPin = false), gate.state.value)

        assertTrue(home.vm.switchProfile(home.kidId))

        assertTrue(gate.state.value is GateState.AskPin)
    }

    @Test fun anAdultReadThatStartedBeforeTheChangeIsNotPublishedAfterIt() {
        val home = home()
        var changed = false
        val gate = gate {
            val before = home.vm.gateSnapshot()
            if (!changed) {
                changed = true
                assertTrue(home.vm.switchProfile(home.kidId))
            }
            before
        }

        gate.check()

        assertTrue(gate.state.value is GateState.AskPin)
    }

    @Test fun anAdultKeepsPlayingThroughAnUnrelatedChange() {
        val home = home()
        val gate = gate { home.vm.gateSnapshot() }
        gate.check()

        home.vm.createProfile("Guest", color, false)

        assertEquals(GateState.Allowed(byPin = false), gate.state.value)
    }

    // --- F3: a window that still shows Kids ---

    private class Windows(val stale: HubViewModel, val adultId: String, val kidId: String)

    /** Two windows on the Kids profile; one turns it into a grown-up with the adult PIN. */
    private fun retainedKidsWindow(): Windows {
        val home = home()
        assertTrue(home.vm.switchProfile(home.kidId))
        val stale = window()
        assertTrue(home.vm.toggleProfileKidsMode(home.kidId, "1234"))
        assertTrue("the other window stays Kids", stale.activeProfile.value.isKids)
        return Windows(stale, home.adultId, home.kidId)
    }

    @Test fun theRetainedKidsWindowCreatesNoAdultWithoutThePin() {
        val windows = retainedKidsWindow()
        val count = windows.stale.profileStore.getProfiles().size

        assertFalse(windows.stale.createProfileFromPicker("New", color, false, null))

        assertEquals(count, windows.stale.profileStore.getProfiles().size)
        assertTrue(windows.stale.activeProfile.value.isKids)
        assertTrue(windows.stale.createProfileFromSettings("New", color, false, "1234"))
    }

    @Test fun theRetainedKidsWindowCannotSetThatProfilesPinWithoutTheAdults() {
        val windows = retainedKidsWindow()

        assertFalse(windows.stale.setProfilePin(windows.kidId, "4321"))

        assertTrue(windows.stale.activeProfile.value.isKids)
    }

    @Test fun settingThatPinWithTheAdultsStillLeavesTheWindowInKids() {
        val windows = retainedKidsWindow()

        assertTrue(windows.stale.setProfilePin(windows.kidId, "4321", adultPin = "1234"))

        assertTrue(windows.stale.activeProfile.value.isKids)
    }

    @Test fun anAdultWindowOverAStoredKidsProfileNeedsThePinToo() {
        val home = home()
        val second = home.vm.createProfile("Second", color, false).id
        home.vm.keyStore.setActiveProfileId(home.kidId) // unannounced: this window still shows the adult

        assertEquals(home.adultId, home.vm.profileCreationPinHolder(false)?.id)
        assertTrue(runCatching { home.vm.createProfile("New", color, false) }.isFailure)
        assertFalse(home.vm.switchProfile(second))
        assertTrue(home.vm.switchProfile(second, "1234"))
    }

    @Test fun anAdultWithReadableStateIsAskedNothingNew() {
        val home = home()
        val second = home.vm.createProfile("Second", color, false).id

        assertTrue(home.vm.createProfileFromSettings("New", color, false, null))
        assertTrue(home.vm.setProfilePin(home.adultId, "5678", currentPin = "1234"))
        assertTrue(home.vm.switchProfile(second))
        assertTrue(home.vm.setProfilePin(second, "2468"))
    }
}
