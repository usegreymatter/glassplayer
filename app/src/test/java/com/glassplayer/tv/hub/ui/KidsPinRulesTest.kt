package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.UserProfile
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

/** Invariant: a Kids profile gets no grown-up profile, and leaves Kids mode, only with the right PIN. */
@RunWith(RobolectricTestRunner::class)
class KidsPinRulesTest {

    private val opened = mutableListOf<HubViewModel>()
    private val color = 0xFF4A90E2L

    /** The two functions the screens' "Add profile" callbacks call. */
    private val entryPoints: List<Pair<String, HubViewModel.(Boolean, String?) -> Boolean>> = listOf(
        "settings" to { isKids, pin -> createProfileFromSettings("New", color, isKids, pin) },
        "picker" to { isKids, pin -> createProfileFromPicker("New", color, isKids, pin) }
    )

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
    }

    @After fun tearDown() {
        closeAll()
        FakeAndroidKeyStore.uninstall()
    }

    /** Profiles, PINs and lockouts are on disk, so they are wiped before the next home is built. */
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

    private fun viewModel(): HubViewModel = HubViewModel(RuntimeEnvironment.getApplication()).also { opened += it }

    private class Home(val vm: HubViewModel, val adultId: String, val kidId: String)

    /** A Kids profile is active, on Settings. */
    private fun kidsHome(adultPin: String? = "1234", kidPin: String? = null): Home {
        val vm = viewModel()
        val adultId = vm.activeProfile.value.id
        val kid = vm.createProfile("Kid", color, true)
        if (kidPin != null) assertTrue(vm.setProfilePin(kid.id, kidPin))
        if (adultPin != null) assertTrue(vm.setProfilePin(adultId, adultPin))
        assertTrue(vm.switchProfile(kid.id, kidPin))
        vm.navigateTo(HubRoute.Settings)
        return Home(vm, adultId, kid.id)
    }

    private fun HubViewModel.snapshot(): List<Any?> = listOf(
        profileStore.getProfiles(),
        activeProfile.value,
        profileGeneration.get(),
        backStack.toList(),
        currentRoute.value
    )

    private fun HubViewModel.ids(): List<String> = profileStore.getProfiles().map(UserProfile::id)

    @Test fun withoutTheAdultPinNothingIsCreatedOrSwitched() {
        for ((entry, create) in entryPoints) {
            val home = kidsHome()
            val before = home.vm.snapshot()
            assertEquals(entry, home.adultId, home.vm.profileCreationPinHolder(false)?.id)
            assertFalse("$entry: cancelled", home.vm.create(false, null))
            assertFalse("$entry: wrong", home.vm.create(false, "0000"))
            assertEquals(entry, before, home.vm.snapshot())
            closeAll()
        }
    }

    @Test fun theViewModelItselfRefuses() {
        val home = kidsHome()
        val before = home.vm.snapshot()
        val result = runCatching { home.vm.createProfile("New", color, false) }
        assertTrue(result.exceptionOrNull() is AdultPinRequiredException)
        assertEquals(before, home.vm.snapshot())
    }

    @Test fun theAdultPinAllowsOneCreationAndUnlocksNothing() {
        for ((entry, create) in entryPoints) {
            val home = kidsHome()
            val count = home.vm.ids().size
            assertTrue(entry, home.vm.create(false, "1234"))
            assertEquals(entry, count + 1, home.vm.ids().size)
            val createdId = home.vm.ids().last()
            val expectedActive = if (entry == "picker") createdId else home.kidId
            assertEquals(entry, expectedActive, home.vm.activeProfile.value.id)
            assertNull(entry, home.vm.keyStore.getPinUnlock())
            assertFalse(entry, home.vm.profileStore.isPinGraceActive())
            assertFalse("$entry: the adult profile still asks", home.vm.switchProfile(home.adultId))
            closeAll()
        }
    }

    @Test fun aLockedOutAdultPinCreatesNothing() {
        for ((entry, create) in entryPoints) {
            val home = kidsHome()
            var tries = 0
            while (home.vm.pinLockoutRemainingMs(home.adultId) == 0L && tries++ < 20) {
                assertFalse(entry, home.vm.create(false, "0000"))
            }
            assertTrue(entry, home.vm.pinLockoutRemainingMs(home.adultId) > 0L)
            val before = home.vm.snapshot()
            assertFalse(entry, home.vm.create(false, "1234"))
            assertEquals(entry, before, home.vm.snapshot())
            closeAll()
        }
    }

    @Test fun aKidsProfilesPinNeverAuthorizesAndIsNotAskedFor() {
        for ((entry, create) in entryPoints) {
            val home = kidsHome(adultPin = null, kidPin = "5678")
            assertNull(entry, home.vm.profileCreationPinHolder(false))
            assertTrue(entry, home.vm.create(false, null))
            closeAll()
        }
    }

    @Test fun noPinAnywhereNeedsNoPin() {
        for ((entry, create) in entryPoints) {
            val home = kidsHome(adultPin = null)
            assertTrue(entry, home.vm.create(false, null))
            closeAll()
        }
    }

    @Test fun aKidsProfileNeedsNoPinAndNeitherDoesAnAdultCreator() {
        for ((entry, create) in entryPoints) {
            val home = kidsHome()
            assertTrue(entry, home.vm.create(true, null))
            assertTrue(entry, home.vm.switchProfile(home.adultId, "1234"))
            assertTrue(entry, home.vm.create(false, null))
            closeAll()
        }
    }

    @Test fun onlyTurningKidsOffOnAProtectedProfileAsksForThePin() {
        val kid = UserProfile(id = "k", name = "Kid", avatarColorHex = color, isKids = true, hasPin = true,
            hasOwnRdKey = false, createdAt = 0L)
        assertTrue(ProfilePinPolicy.kidsOffNeedsPin(kid))
        assertFalse(ProfilePinPolicy.kidsOffNeedsPin(kid.copy(hasPin = false)))
        assertFalse(ProfilePinPolicy.kidsOffNeedsPin(kid.copy(isKids = false)))
    }

    @Test fun protectedKidsToggleChangesNothingWithoutTheRightPin() {
        val home = kidsHome(kidPin = "5678")
        home.vm.navigateTo(HubRoute.Player(HubPlaybackSession(request = MediaRequest(url = "http://127.0.0.1:1/v.mkv", title = "Film"))))
        val before = home.vm.snapshot()
        assertFalse(home.vm.toggleProfileKidsMode(home.kidId, null))
        assertFalse(home.vm.toggleProfileKidsMode(home.kidId, "0000"))
        assertEquals(before, home.vm.snapshot())
    }

    @Test fun protectedKidsToggleSucceedsWithTheRightPin() {
        val home = kidsHome(kidPin = "5678")
        val generation = home.vm.profileGeneration.get()
        // An adult has a PIN: the Kids profile's own no longer leaves Kids mode.
        val before = home.vm.snapshot()
        assertFalse(home.vm.toggleProfileKidsMode(home.kidId, null))
        assertFalse(home.vm.toggleProfileKidsMode(home.kidId, "5678"))
        assertFalse(home.vm.toggleProfileKidsMode(home.kidId, adultPin = "0000"))
        assertEquals(before, home.vm.snapshot())
        assertTrue(home.vm.toggleProfileKidsMode(home.kidId, adultPin = "1234"))
        assertFalse(home.vm.activeProfile.value.isKids)
        assertNotEquals(generation, home.vm.profileGeneration.get())
    }

    @Test fun protectedKidsToggleUsesItsOwnPinWhenNoAdultHasOne() {
        val home = kidsHome(adultPin = null, kidPin = "5678")
        assertTrue(home.vm.toggleProfileKidsMode(home.kidId, "5678"))
        assertFalse(home.vm.activeProfile.value.isKids)
    }
}
