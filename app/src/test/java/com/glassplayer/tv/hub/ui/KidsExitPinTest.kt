package com.glassplayer.tv.hub.ui

import android.os.Looper
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.UserProfile
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Invariant: every way out of Kids mode needs an adult's PIN, when an adult profile has one. */
@RunWith(RobolectricTestRunner::class)
class KidsExitPinTest {

    private val opened = mutableListOf<HubViewModel>()
    private val color = 0xFF4A90E2L
    private val clientField = HubHttpClient::class.java.getDeclaredField("_shared").apply { isAccessible = true }
    private lateinit var originalClient: OkHttpClient

    /** `adult` holds 1234, `second` is another adult, `kid` is active, `plain` and `otherKid` are inactive. */
    private class Home(
        val vm: HubViewModel,
        val adult: String,
        val second: String,
        val plain: String,
        val kid: String,
        val otherKid: String
    )

    private class Exit(val name: String, val attempt: Home.(pin: String?) -> Boolean)

    private val exits = listOf(
        Exit("switch to a PIN-less adult") { vm.switchProfile(plain, it) },
        Exit("Kids off") { vm.toggleProfileKidsMode(kid, it) },
        Exit("another profile's Kids flag on") { vm.toggleProfileKidsMode(plain, it) },
        Exit("another profile's Kids flag off") { vm.toggleProfileKidsMode(otherKid, it) },
        Exit("delete the active Kids profile") { vm.deleteProfile(kid, it) },
        Exit("delete another profile") { vm.deleteProfile(plain, it) },
        Exit("set another profile's PIN") { vm.setProfilePin(plain, "4321", it) }
    )

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
        originalClient = HubHttpClient.shared
        clientField.set(HubHttpClient, OkHttpClient.Builder().addInterceptor(Interceptor {
            throw IOException("offline")
        }).build())
    }

    @After fun tearDown() {
        closeAll()
        clientField.set(HubHttpClient, originalClient)
        FakeAndroidKeyStore.uninstall()
    }

    private fun closeAll() {
        opened.forEach { vm ->
            vm.profileStore.getProfiles().forEach {
                vm.profileStore.clearPin(it.id)
                vm.profileStore.deleteProfile(it.id) // refuses the default profile
                vm.pinAttemptLimiter.reset(it.id)
            }
            vm.close()
        }
        opened.clear()
    }

    private fun home(adultPin: String? = "1234", kidPin: String? = null, secondPin: String? = null, otherKidPin: String? = null): Home {
        val vm = HubViewModel(RuntimeEnvironment.getApplication()).also { opened += it }
        val adult = vm.activeProfile.value.id
        val second = vm.createProfile("Second", color, false).id
        val plain = vm.createProfile("Plain", color, false).id
        val kid = vm.createProfile("Kid", color, true).id
        val otherKid = vm.createProfile("Other kid", color, true).id
        listOf(adult to adultPin, second to secondPin, kid to kidPin, otherKid to otherKidPin).forEach { (id, pin) ->
            if (pin != null) assertTrue(vm.setProfilePin(id, pin))
        }
        assertTrue(vm.switchProfile(kid, kidPin))
        vm.navigateTo(HubRoute.Settings)
        return Home(vm, adult, second, plain, kid, otherKid)
    }

    private fun HubViewModel.snapshot(): List<Any?> = listOf(
        profileStore.getProfiles(),
        activeProfile.value,
        profileGeneration.get(),
        backStack.toList(),
        currentRoute.value
    )

    private fun Home.assertNothingUnlocked(label: String) {
        assertNull(label, vm.keyStore.getPinUnlock())
        assertFalse(label, vm.profileStore.isPinGraceActive())
        assertFalse("$label: the adult profile still asks", vm.switchProfile(adult))
    }

    @Test fun cancelledOrWrongPinsChangeNothing() {
        for (exit in exits) {
            val home = home(secondPin = "2222")
            val before = home.vm.snapshot()
            assertFalse("${exit.name}: cancelled", exit.attempt(home, null))
            assertFalse("${exit.name}: wrong", exit.attempt(home, "0000"))
            assertFalse("${exit.name}: another adult's", exit.attempt(home, "2222"))
            assertEquals(exit.name, before, home.vm.snapshot())
            closeAll()
        }
    }

    @Test fun theAdultPinAllowsTheExitAndUnlocksNothing() {
        for (exit in exits) {
            val home = home()
            assertTrue(exit.name, exit.attempt(home, "1234"))
            home.assertNothingUnlocked(exit.name)
            closeAll()
        }
    }

    @Test fun aLockedOutAdultPinChangesNothing() {
        for (exit in exits) {
            val home = home()
            var tries = 0
            while (home.vm.pinLockoutRemainingMs(home.adult) == 0L && tries++ < 20) {
                assertFalse(exit.name, exit.attempt(home, "0000"))
            }
            assertTrue(exit.name, home.vm.pinLockoutRemainingMs(home.adult) > 0L)
            val before = home.vm.snapshot()
            assertFalse(exit.name, exit.attempt(home, "1234"))
            assertEquals(exit.name, before, home.vm.snapshot())
            closeAll()
        }
    }

    @Test fun noAdultPinNeedsNoPin() {
        for (exit in exits) {
            val home = home(adultPin = null)
            assertTrue(exit.name, exit.attempt(home, null))
            closeAll()
        }
    }

    @Test fun aKidsProfilesOwnPinIsNeverTheAdultOne() {
        val unprotected = home(adultPin = null, kidPin = "5678")
        assertTrue(unprotected.vm.switchProfile(unprotected.plain))
        closeAll()

        val ownOnly = home(adultPin = null, kidPin = "5678")
        assertFalse(ownOnly.vm.toggleProfileKidsMode(ownOnly.kid, null))
        assertTrue(ownOnly.vm.toggleProfileKidsMode(ownOnly.kid, "5678"))
        closeAll()

        val guarded = home(kidPin = "5678")
        assertFalse(guarded.vm.toggleProfileKidsMode(guarded.kid, "5678"))
        assertTrue("the adult PIN alone", guarded.vm.toggleProfileKidsMode(guarded.kid, "1234"))
        assertFalse(guarded.vm.activeProfile.value.isKids)
    }

    @Test fun aProtectedTargetKeepsItsOwnPinBesideTheAdultOne() {
        val changes: List<Pair<String, Home.(own: String?, adultPin: String?) -> Boolean>> = listOf(
            "delete active Kids" to { own, adultPin -> vm.deleteProfile(kid, own, adultPin) },
            "delete inactive Kids" to { own, adultPin -> vm.deleteProfile(otherKid, own, adultPin) },
            "delete inactive adult" to { own, adultPin -> vm.deleteProfile(second, own, adultPin) },
            "inactive Kids off" to { own, adultPin -> vm.toggleProfileKidsMode(otherKid, own, adultPin) },
            "another adult's PIN" to { own, adultPin -> vm.setProfilePin(second, "4321", own, adultPin) }
        )
        for ((name, change) in changes) {
            val home = home(kidPin = "5678", secondPin = "5678", otherKidPin = "5678")
            val before = home.vm.snapshot()
            assertFalse("$name: own only", home.change("5678", null))
            assertFalse("$name: adult only", home.change(null, "1234"))
            assertFalse("$name: adult PIN as the own one", home.change("1234", null))
            assertEquals(name, before, home.vm.snapshot())
            assertTrue("$name: both", home.change("5678", "1234"))
            closeAll()
        }
    }

    @Test fun aProtectedProfileIsEnteredWithItsOwnPinAndStartsNoGraceWindow() {
        val home = home(secondPin = "2222", otherKidPin = "5678")
        assertFalse(home.vm.switchProfile(home.second, "1234"))
        assertFalse(home.vm.switchProfile(home.otherKid, "1234"))
        assertTrue(home.vm.switchProfile(home.second, "2222"))
        assertNull(home.vm.keyStore.getPinUnlock())
        assertFalse(home.vm.profileStore.isPinGraceActive())
    }

    @Test fun anotherKidsProfileAndANewKidsProfileNeedNoAdultPin() {
        val home = home()
        assertTrue(home.vm.switchProfile(home.otherKid))
        assertTrue(home.vm.createProfileFromSettings("New kid", color, true))
        assertTrue(home.vm.createProfileFromPicker("Newer kid", color, true))
        assertTrue(home.vm.activeProfile.value.isKids)
    }

    @Test fun thePickerEntersTheAdultProfileItCreated() {
        val home = home()
        val generation = home.vm.profileGeneration.get()

        assertTrue(home.vm.createProfileFromPicker("New", color, false, "1234"))

        assertEquals("New", home.vm.activeProfile.value.name)
        assertNotEquals(generation, home.vm.profileGeneration.get())
        home.assertNothingUnlocked("picker")
    }

    @Test fun onlyAPinLessAdultTargetIsAskedForTheHoldersPin() {
        val home = home(secondPin = "2222")
        assertEquals(home.adult, home.vm.switchPinHolder(home.plain)?.id)
        assertNull(home.vm.switchPinHolder(home.second))
        assertNull(home.vm.switchPinHolder(home.otherKid))
        assertNull(home.vm.switchPinHolder(home.kid))
        assertNull(home.vm.switchPinHolder("nobody"))
    }

    @Test fun untrimmedIdsMeetTheSameRule() {
        for (change in listOf<Pair<String, Home.(String?) -> Boolean>>(
            "switch" to { vm.switchProfile(" $plain ", it) },
            "toggle" to { vm.toggleProfileKidsMode(" $kid ", it) },
            "delete" to { vm.deleteProfile(" $kid ", it) },
            "set PIN" to { vm.setProfilePin(" $plain ", "4321", it) }
        )) {
            val (name, act) = change
            val home = home()
            val before = home.vm.snapshot()
            assertFalse("$name: no PIN", home.act(null))
            assertEquals(name, before, home.vm.snapshot())
            assertTrue(name, home.act("1234"))
            assertNotEquals(name, before, home.vm.snapshot())
            closeAll()
        }
    }

    @Test fun unknownIdsChangeNothing() {
        val home = home()
        val before = home.vm.snapshot()
        assertFalse(home.vm.switchProfile("nobody", "1234"))
        assertFalse(home.vm.toggleProfileKidsMode("nobody", "1234"))
        assertFalse(home.vm.deleteProfile("nobody", "1234"))
        assertFalse(home.vm.setProfilePin("nobody", "4321", "1234"))
        assertEquals(before, home.vm.snapshot())
        assertFalse(home.vm.profileStore.verifyPin("nobody", "4321"))
    }

    @Test fun deletingTheKidsProfileKeepsTheFallbacksOwnLock() {
        val home = home()
        assertTrue(home.vm.deleteProfile(home.kid, "1234"))
        assertEquals(home.adult, home.vm.activeProfile.value.id)
        assertTrue(home.vm.continueRequiresPin())
    }

    @Test fun aPadOpenedForAnotherViewerChangesNothing() {
        val home = home()
        val controls = kidsExitControls(home.vm)
        assertTrue(home.vm.switchProfile(home.otherKid))
        val before = home.vm.snapshot()
        assertFalse(controls.turnKidsOff(home.kid, "1234"))
        assertFalse(controls.delete(home.kid, "1234", null))
        assertEquals(before, home.vm.snapshot())
    }

    @Test fun aStoreReReadNeverMovesAGuardedKidsViewer() {
        val home = home()
        val plain: UserProfile = home.vm.profileStore.getProfiles().first { it.id == home.plain }
        home.vm.adoptActiveProfile(plain)
        assertEquals(home.kid, home.vm.activeProfile.value.id)

        home.vm.offMain.io = Dispatchers.Unconfined
        home.vm.profileStore.setActiveProfile(home.plain)
        val picker = MutableStateFlow(emptyList<UserProfile>())
        home.vm.loadProfilePicker(picker)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(picker.value.isNotEmpty())
        assertEquals(home.kid, home.vm.activeProfile.value.id)
    }
}
