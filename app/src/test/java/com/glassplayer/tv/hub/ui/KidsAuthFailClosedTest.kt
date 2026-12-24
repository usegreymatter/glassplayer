package com.glassplayer.tv.hub.ui

import android.content.Context
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.*
import com.glassplayer.tv.hub.policy.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Invariants: an unreadable PIN record is never "no PIN", and no view model keeps acting as a viewer the device has
 * left, nor becomes a less restricted one without a PIN. Everything runs on the main thread; nothing waits.
 */
@RunWith(RobolectricTestRunner::class)
class KidsAuthFailClosedTest {

    private val opened = mutableListOf<HubViewModel>()
    private val color = 0xFF4A90E2L

    /** Too short to hold an IV, and well formed but not decryptable. */
    private val brokenRecords = listOf("AAAA", "DAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
    }

    @After fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        FakeAndroidKeyStore.uninstall()
    }

    private fun viewModel(): HubViewModel = HubViewModel(RuntimeEnvironment.getApplication()).also { opened += it }

    private fun breakPinRecord(profileId: String, stored: String) {
        RuntimeEnvironment.getApplication()
            .getSharedPreferences(SecureKeyStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(SecureKeyStore.KEY_PROFILE_PIN_PREFIX + profileId, stored).commit()
    }

    private class Home(val vm: HubViewModel, val adultId: String, val kidId: String)

    private fun kidsHome(adultPin: String?): Home {
        val vm = viewModel()
        val adultId = vm.activeProfile.value.id
        val kid = vm.createProfile("Kid", color, true)
        if (adultPin != null) assertTrue(vm.setProfilePin(adultId, adultPin))
        assertTrue(vm.switchProfile(kid.id))
        return Home(vm, adultId, kid.id)
    }

    private fun assertStaysKids(home: Home) {
        assertEquals(home.kidId, home.vm.activeProfile.value.id)
        assertTrue(home.vm.activeProfile.value.isKids)
    }

    // --- Unreadable PIN record ---

    @Test fun anUnreadableAdultPinStillGuardsEveryWayOutOfKids() {
        val home = kidsHome("1234")
        for (broken in brokenRecords) {
            breakPinRecord(home.adultId, broken)
            assertTrue(broken, home.vm.profileStore.getProfiles().first { it.id == home.adultId }.hasPin)
            assertFalse(broken, home.vm.switchProfile(home.adultId))
            assertFalse(broken, home.vm.switchProfile(home.adultId, "1234"))
            assertFalse(broken, home.vm.toggleProfileKidsMode(home.kidId))
            assertFalse(broken, home.vm.toggleProfileKidsMode(home.kidId, adultPin = "1234"))
            assertFalse(broken, home.vm.createProfileFromPicker("New", color, false, "1234"))
            assertFalse(broken, home.vm.setProfilePin(home.adultId, null, "1234", "1234"))
            assertFalse(broken, home.vm.deleteProfile(home.kidId, adultPin = "1234"))
            assertStaysKids(home)
        }
    }

    @Test fun anUnreadableAdultPinLocksThatProfileAtLaunch() {
        val first = viewModel()
        val adultId = first.activeProfile.value.id
        assertTrue(first.setProfilePin(adultId, "1234"))
        breakPinRecord(adultId, brokenRecords.first())

        val relaunched = viewModel()
        assertTrue(relaunched.continueRequiresPin())
        assertFalse(relaunched.unlockActiveProfile("1234"))
    }

    @Test fun anAbsentAdultPinStillNeedsNone() {
        val home = kidsHome(adultPin = null)
        assertTrue(home.vm.switchProfile(home.adultId))
        assertFalse(home.vm.activeProfile.value.isKids)
    }

    @Test fun aReadableAdultPinStillOpens() {
        val home = kidsHome("1234")
        assertFalse(home.vm.switchProfile(home.adultId))
        assertTrue(home.vm.switchProfile(home.adultId, "1234"))
        assertFalse(home.vm.activeProfile.value.isKids)
    }

    // --- Two instances ---

    /** Two unlocked view models on the adult, who has a PIN. */
    private fun twoAdults(): Triple<HubViewModel, HubViewModel, String> {
        val a = viewModel()
        val adultId = a.activeProfile.value.id
        assertTrue(a.setProfilePin(adultId, "1234"))
        val b = viewModel()
        assertTrue(b.unlockActiveProfile("1234"))
        return Triple(a, b, adultId)
    }

    @Test fun theOtherInstanceFollowsASwitchToKidsBeforeItDoesAnything() {
        val (a, b, _) = twoAdults()
        val kid = a.createProfile("Kid", color, true) // made after b read the profiles
        val asked = b.viewerStamp() // what a phone request or a late publisher of b holds
        assertTrue(b.viewerAllows(KidsFeature.CLOUD))

        assertTrue(a.switchProfile(kid.id))

        assertEquals(kid.id, b.activeProfile.value.id)
        assertFalse(asked.isCurrent())
        assertFalse(b.viewerAllows(KidsFeature.CLOUD))
    }

    @Test fun resumeFollowsAChangeNobodyAnnounced() {
        val vm = viewModel()
        val kid = vm.createProfile("Kid", color, true)
        vm.keyStore.setActiveProfileId(kid.id)

        vm.onAppResumed()

        assertEquals(kid.id, vm.activeProfile.value.id)
        assertFalse(vm.viewerAllows(KidsFeature.CLOUD))
    }

    // --- Phone requests after a change nobody announced ---

    @Test fun aPhoneRequestIsNotAnsweredAsTheAdultTheStoreHasLeftForKids() {
        val vm = viewModel()
        val kid = vm.createProfile("Kid", color, true)
        val gate = vm.lanViewerGate()
        val stamp = gate.generation()
        vm.keyStore.setActiveProfileId(kid.id)

        var ran = false
        assertEquals(LanRefusal.KIDS, gate.act(stamp, LanAction.ORDER) { ran = true })

        assertFalse(ran)
        assertEquals(kid.id, vm.activeProfile.value.id)
    }

    @Test fun aPhoneRequestStampedForTheOldAdultIsStale() {
        val vm = viewModel()
        val other = vm.createProfile("Other", color, false)
        val gate = vm.lanViewerGate()
        val stamp = gate.generation()
        vm.keyStore.setActiveProfileId(other.id)

        var ran = false
        assertEquals(LanRefusal.STALE, gate.act(stamp, LanAction.ORDER) { ran = true })
        assertFalse(ran)
        assertEquals(null, gate.act(gate.generation(), LanAction.ORDER) { ran = true })
        assertTrue(ran)
    }

    @Test fun aPhoneSetupRequestIsLockedWhenTheStoreMovedToAProtectedAdult() {
        val vm = viewModel()
        val other = vm.createProfile("Other", color, false)
        assertTrue(vm.setProfilePin(other.id, "2222"))
        val gate = vm.lanViewerGate()
        vm.keyStore.setActiveProfileId(other.id)

        var ran = false
        assertEquals(LanRefusal.LOCKED, gate.commit { ran = true })
        assertFalse(ran)
    }

    @Test fun aPhoneRequestNeverTakesAnInstanceOutOfKids() {
        val vm = viewModel()
        val adultId = vm.activeProfile.value.id
        val kid = vm.createProfile("Kid", color, true)
        assertTrue(vm.switchProfile(kid.id)) // no adult PIN, so only the request itself could move it back
        val gate = vm.lanViewerGate()
        vm.keyStore.setActiveProfileId(adultId)

        assertEquals(LanRefusal.KIDS, gate.act(gate.generation(), LanAction.ORDER) {})
        assertEquals(kid.id, vm.activeProfile.value.id)
    }

    @Test fun anotherProtectedAdultArrivesLocked() {
        val (a, b, _) = twoAdults()
        val other = a.createProfile("Other", color, false)
        assertTrue(a.setProfilePin(other.id, "2222"))

        assertTrue(a.switchProfile(other.id, "2222"))

        assertEquals(other.id, b.activeProfile.value.id)
        assertTrue(b.continueRequiresPin())
        assertEquals(HubRoute.Profiles, b.currentRoute.value)
    }

    @Test fun anAdultWithoutAPinIsFollowedUnlocked() {
        val a = viewModel()
        val b = viewModel()
        val other = a.createProfile("Other", color, false)

        assertTrue(a.switchProfile(other.id))

        assertEquals(other.id, b.activeProfile.value.id)
        assertFalse(b.continueRequiresPin())
    }

    /** [Home.vm] is a second instance that started on Kids; the first has since left with the adult PIN. */
    private fun kidsLeftBehind(): Pair<HubViewModel, Home> {
        val first = kidsHome("1234")
        val behind = viewModel()
        behind.dismissProfilePickerOnLaunch()
        assertTrue(first.vm.switchProfile(first.adultId, "1234"))
        return first.vm to Home(behind, first.adultId, first.kidId)
    }

    @Test fun aKidsInstanceNeverBecomesTheAdultByItself() {
        val (_, behind) = kidsLeftBehind()
        behind.vm.onAppResumed()
        assertStaysKids(behind)
        assertFalse(behind.vm.switchProfile(behind.adultId))
        assertTrue(behind.vm.switchProfile(behind.adultId, "1234"))
    }

    @Test fun aPinChangeOnAKidsInstanceDoesNotPublishTheStoredAdult() {
        val (_, behind) = kidsLeftBehind()
        assertTrue(behind.vm.setProfilePin(behind.kidId, "5678"))
        assertStaysKids(behind)
    }

    @Test fun choosingKidsOnAKidsInstanceMakesTheDeviceKidsAgain() {
        val (first, behind) = kidsLeftBehind()
        assertTrue(behind.vm.switchProfile(behind.kidId))
        assertEquals(behind.kidId, behind.vm.keyStore.getActiveProfileId())
        assertEquals(behind.kidId, first.activeProfile.value.id)
    }
}
