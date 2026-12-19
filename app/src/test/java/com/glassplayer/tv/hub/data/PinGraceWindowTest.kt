package com.glassplayer.tv.hub.data

import com.glassplayer.tv.hub.ui.PinGraceWindow
import com.glassplayer.tv.hub.ui.ProfilePinPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PinGraceWindowTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Creds : CredentialStore {
        val pins = HashMap<String, String>()
        var active = CredentialStore.DEFAULT_PROFILE_ID
        var unlock: String? = null
        var window: String? = null
        override fun getCredentials() = HubCredentials()
        override fun saveRdClientCreds(clientId: String, clientSecret: String) = Unit
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) = Unit
        override fun updateFromLanConfig(
            openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
            scraperUrls: List<String>?, watchRegion: String?
        ) = Unit
        override fun getProfilePinHash(profileId: String) = pins[profileId]
        override fun setProfilePinHash(profileId: String, hash: String?) {
            if (hash == null) pins.remove(profileId) else pins[profileId] = hash
        }
        override fun getActiveProfileId() = active
        override fun setActiveProfileId(profileId: String) { active = profileId }
        override fun getPinUnlock() = unlock
        override fun setPinUnlock(value: String?) { unlock = value }
        override fun getPinGraceWindow() = window
        override fun setPinGraceWindow(key: String) { window = key }
    }

    private val main = ProfileStore.DEFAULT_PROFILE_ID
    private val creds = Creds()
    private var now = 1_000_000L
    private var boot: Int? = 7
    private val hour = 3_600_000L

    private val index by lazy { File(tmp.root, "profiles.json") }
    /** A fresh instance reads everything back, like an app restart or update. */
    private fun store() = ProfileStore(index, creds, { now }, { boot })

    private fun mainWithPin() = store().apply { setPin(main, "1234") }

    private fun unlocked() = mainWithPin().apply { recordPinUnlock(main) }

    /** What the view model decides at cold start: is the PIN / "Who's Watching?" shown? */
    private fun prompts(profileCount: Int = 2): Boolean {
        val s = store()
        val grace = s.isPinGraceActive()
        val hasPin = s.getActiveProfile().hasPin
        val picker = ProfilePinPolicy.shouldShowPickerAtLaunch(profileCount, hasPin, grace)
        assertEquals(!hasPin || grace, ProfilePinPolicy.initialLaunchAuthenticated(hasPin, grace))
        return picker
    }

    @Test fun `within the default three hours there is no picker and no PIN`() {
        unlocked()
        now += 3 * hour - 1
        assertFalse(prompts(profileCount = 2))
        assertFalse(prompts(profileCount = 1))
    }

    @Test fun `an expired window prompts`() {
        unlocked()
        now += 3 * hour
        assertTrue(prompts())
        assertNull(creds.unlock)
    }

    @Test fun `each timed choice ends at its own length`() {
        for ((window, hours) in listOf(PinGraceWindow.ONE_HOUR to 1, PinGraceWindow.EIGHT_HOURS to 8)) {
            val s = unlocked()
            creds.window = window.key
            val start = now
            now = start + hours * hour - 1
            assertTrue(s.isPinGraceActive())
            now = start + hours * hour
            assertFalse(s.isPinGraceActive())
        }
    }

    @Test fun `until restart has no time limit but a reboot prompts`() {
        unlocked()
        creds.window = PinGraceWindow.UNTIL_RESTART.key
        now += 1000 * hour
        assertFalse(prompts())
        boot = 8
        assertTrue(prompts())
    }

    @Test fun `a reboot prompts`() {
        unlocked()
        boot = 8
        assertTrue(prompts())
    }

    @Test fun `an unknown boot count never grants a window`() {
        boot = null
        unlocked()
        assertNull(creds.unlock)
        assertTrue(prompts())
    }

    @Test fun `a clock moved backwards prompts and putting it back does not revive the window`() {
        unlocked()
        now -= 1
        assertTrue(prompts())
        now += 2
        assertTrue(prompts())
    }

    @Test fun `every time always prompts`() {
        creds.window = PinGraceWindow.EVERY_TIME.key
        unlocked()
        assertTrue(prompts())
    }

    @Test fun `the record holds no PIN and nothing derived from it`() {
        unlocked()
        assertEquals("7|1000000|default", creds.unlock)
    }

    @Test fun `switching to a Kids profile ends the window at once`() {
        val s = unlocked()
        val kids = s.createProfile("Kid", isKids = true)
        s.setActiveProfile(kids.id)
        assertNull(creds.unlock)
        // Back to Main: still locked, even though the three hours have not passed.
        s.setActiveProfile(main)
        assertTrue(prompts())
    }

    @Test fun `turning the active profile into Kids ends the window`() {
        val s = unlocked()
        s.updateProfile(main, isKids = true)
        assertNull(creds.unlock)
        s.updateProfile(main, isKids = false)
        assertTrue(prompts())
    }

    @Test fun `a PIN entered on a Kids profile starts no window`() {
        val s = mainWithPin()
        val kids = s.createProfile("Kid", isKids = true)
        s.setPin(kids.id, "9999")
        s.setActiveProfile(kids.id)
        s.recordPinUnlock(kids.id)
        s.recordPinUnlock(main)
        assertNull(creds.unlock)
        assertTrue(prompts())
    }

    @Test fun `a window covers only the profile whose PIN was entered`() {
        val s = unlocked()
        val other = s.createProfile("Other")
        s.setPin(other.id, "5555")
        s.setActiveProfile(other.id)
        assertTrue(prompts())
    }

    @Test fun `changing or removing the PIN ends the window`() {
        unlocked().setPin(main, "4321")
        assertNull(creds.unlock)
        unlocked().clearPin(main)
        assertNull(creds.unlock)
    }

    /** Review blocker: Main stayed unlocked behind an open profile whose deletion falls back to Main. */
    @Test fun `switching away ends the window so deleting the other profile cannot skip the PIN`() {
        val s = unlocked()
        val open = s.createProfile("Open")
        s.setActiveProfile(open.id)
        assertNull(creds.unlock)
        assertTrue(s.deleteProfile(open.id))
        assertTrue(prompts(profileCount = 1))
    }

    @Test fun `selecting the already active profile keeps the window`() {
        val s = unlocked()
        s.setActiveProfile(main)
        assertFalse(prompts())
    }

    @Test fun `deleting the active profile ends any window`() {
        val s = mainWithPin()
        val open = s.createProfile("Open")
        s.setActiveProfile(open.id)
        creds.unlock = "7|$now|$main" // left over from an older build
        assertTrue(s.deleteProfile(open.id))
        assertNull(creds.unlock)
    }

    @Test fun `every time records nothing that a longer window could revive`() {
        creds.window = PinGraceWindow.EVERY_TIME.key
        unlocked()
        assertNull(creds.unlock)
    }

    @Test fun `choosing every time erases the unlock so a longer window cannot revive it`() {
        val s = unlocked()
        val verify = { id: String, pin: String -> s.verifyPin(id, pin) }
        assertTrue(s.changePinGraceWindow(PinGraceWindow.EVERY_TIME, "1234", verify))
        assertNull(creds.unlock)
        assertTrue(s.changePinGraceWindow(PinGraceWindow.EIGHT_HOURS, "1234", verify))
        assertTrue(prompts())
    }

    /** The default clock must not follow the wall clock, or setting it back revives an expired window. */
    @Test fun `the default clock is monotonic`() {
        val s = ProfileStore(index, creds, bootCount = { boot })
        s.setPin(main, "1234")
        val before = MonotonicClock.nowMs()
        s.recordPinUnlock(main)
        val stamped = creds.unlock!!.split('|')[1].toLong()
        assertTrue(stamped in before..MonotonicClock.nowMs())
        creds.unlock = "7|${before - 3 * hour}|$main"
        assertFalse(s.isPinGraceActive())
    }

    @Test fun `changing the setting needs the PIN`() {
        val s = mainWithPin()
        val verify = { id: String, pin: String -> s.verifyPin(id, pin) }
        for (bad in listOf(null, "", "0000")) {
            assertFalse(s.changePinGraceWindow(PinGraceWindow.UNTIL_RESTART, bad, verify))
        }
        assertEquals(PinGraceWindow.THREE_HOURS, s.pinGraceWindow())
        assertTrue(s.changePinGraceWindow(PinGraceWindow.UNTIL_RESTART, "1234", verify))
        assertEquals(PinGraceWindow.UNTIL_RESTART, store().pinGraceWindow())
    }

    @Test fun `from a Kids profile the setting needs the grown-up PIN`() {
        val s = mainWithPin()
        val kids = s.createProfile("Kid", isKids = true)
        s.setPin(kids.id, "9999")
        s.setActiveProfile(kids.id)
        val verify = { id: String, pin: String -> s.verifyPin(id, pin) }
        assertFalse(s.changePinGraceWindow(PinGraceWindow.UNTIL_RESTART, null, verify))
        assertFalse(s.changePinGraceWindow(PinGraceWindow.UNTIL_RESTART, "9999", verify))
        assertTrue(s.changePinGraceWindow(PinGraceWindow.UNTIL_RESTART, "1234", verify))
    }
}
