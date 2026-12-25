package com.glassplayer.tv

import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.LanExposureHold
import com.glassplayer.tv.hub.data.ProfileStore
import com.glassplayer.tv.hub.data.SecureKeyStore
import com.glassplayer.tv.hub.ui.HubViewModel
import com.glassplayer.tv.hub.ui.PinAttemptLimiter
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Invariant: while the active profile is Kids, another app's video is not opened without an adult's PIN. */
@RunWith(RobolectricTestRunner::class)
class KidsExternalVideoTest {

    @get:Rule(order = 0)
    val hostActivity = ComposeHostActivityRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private val url = "https://example.test/clip.mkv"
    private val pinAllowed = GateState.Allowed(byPin = true)

    /** Holds the gate's background work until the test runs it. */
    private class Queue : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.add(block)
        }

        fun run() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }

    private val queue = Queue()
    private val opened = mutableListOf<ExternalVideoGates>()
    private val viewModels = mutableListOf<HubViewModel>()
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences(SecureKeyStore.PREFS_NAME, Context.MODE_PRIVATE)
    private val index get() = File(app.filesDir, ProfileStore.INDEX_FILE_NAME)
    private val limiter get() = PinAttemptLimiter.forFilesDir(app.filesDir)

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
    }

    @After fun tearDown() {
        opened.forEach { it.destroy(finishing = true) }
        viewModels.forEach { it.close() }
        FakeAndroidKeyStore.uninstall()
    }

    private class Home(val keys: SecureKeyStore, val store: ProfileStore, val kidId: String)

    private fun kidsHome(adultPin: String? = "1234"): Home {
        val keys = SecureKeyStore(app)
        val store = ProfileStore(app, keys)
        val kid = store.createProfile("Kid", isKids = true)
        if (adultPin != null) store.setPin(ProfileStore.DEFAULT_PROFILE_ID, adultPin)
        store.setActiveProfile(kid.id)
        return Home(keys, store, kid.id)
    }

    private fun gates(
        grants: ExternalGrants = ExternalGrants(),
        read: () -> ProfileSnapshot = { readProfileSnapshot(app) }
    ) = ExternalVideoGates(grants) { token, request ->
        ExternalVideoGate(token, request, read, { limiter }, grants, Dispatchers.Unconfined, queue)
    }.also { opened += it }

    private fun ExternalVideoGates.openAndRead(mediaUrl: String = url): ExternalVideoGate =
        open(mediaUrl, "video/*")!!.also { queue.run() }

    private fun ExternalVideoGate.enter(pin: String): GateState {
        submit(pin)
        queue.run()
        return state.value
    }

    private fun decision() = externalDecision(readProfileSnapshot(app))

    @Test fun noStoredProfileIsAnAdultAndNothingIsCreated() {
        assertEquals(ProfileSnapshot.Absent, readProfileSnapshot(app))
        assertEquals(GateDecision.Allow, decision())
        assertEquals(GateState.Allowed(byPin = false), gates().openAndRead().state.value)
        assertFalse(index.exists())
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun anAdultIsAllowedAndKidsNeedAnAdultsPin() {
        val home = kidsHome()
        val ask = decision() as GateDecision.AskPin
        assertEquals(ProfileStore.DEFAULT_PROFILE_ID, ask.adult.id)
        home.store.setActiveProfile(ProfileStore.DEFAULT_PROFILE_ID)
        assertEquals(GateDecision.Allow, decision())
    }

    @Test fun kidsWithoutAnAdultPinAreRefusedEvenWithAPinOfTheirOwn() {
        val home = kidsHome(adultPin = null)
        home.store.setPin(home.kidId, "4321")
        assertEquals(GateDecision.Refuse, decision())
        val gate = gates().openAndRead()
        assertEquals(GateState.Refused, gate.state.value)
        assertEquals(GateState.Refused, gate.enter("4321"))
    }

    @Test fun everyContradictoryOrUnreadableStateIsRefused() {
        val pinKey = SecureKeyStore.KEY_PROFILE_PIN_PREFIX + ProfileStore.DEFAULT_PROFILE_ID
        val cases: List<Pair<String, (Home) -> Unit>> = listOf(
            "not json" to { _ -> index.writeText("not json") },
            "trailing text" to { _ -> index.appendText("x") },
            "empty list" to { _ -> index.writeText("[]") },
            "duplicate id" to { h -> index.writeText(index.readText().replace("\"${h.kidId}\"", "\"default\"")) },
            "flag without a record" to { _ -> prefs.edit().remove(pinKey).commit() },
            "record without a flag" to { h -> h.keys.setProfilePinHash(h.kidId, "0".repeat(32) + ":" + "0".repeat(64)) },
            "malformed record" to { h -> h.keys.setProfilePinHash(ProfileStore.DEFAULT_PROFILE_ID, "abc") },
            "failed decryption" to { _ -> prefs.edit().putString(pinKey, "AAAA").commit() },
            "orphaned credential" to { _ -> prefs.edit().putString(SecureKeyStore.KEY_PROFILE_PIN_PREFIX + "p_gone", "AAAA").commit() },
            "unknown active id" to { h -> h.keys.setActiveProfileId("p_gone") },
            "index lost" to { _ -> index.delete() }
        )
        for ((name, damage) in cases) {
            index.delete()
            prefs.edit().clear().commit()
            val home = kidsHome()
            damage(home)
            assertEquals(name, ProfileSnapshot.Unknown, readProfileSnapshot(app))
            assertEquals(name, GateDecision.Refuse, decision())
        }
    }

    @Test fun onlyTheRightPinAllowsAndTheLockoutIsSharedAndPersisted() {
        kidsHome()
        val gate = gates().openAndRead()
        val wrong = gate.enter("0000") as GateState.AskPin
        assertTrue(wrong.wrong)
        repeat(PinAttemptLimiter.DEFAULT_MAX_FAILURES - 1) { gate.enter("0000") }
        assertTrue((gate.enter("1234") as GateState.AskPin).lockedMs > 0L)

        val vm = HubViewModel(app).also { viewModels += it }
        assertSame(limiter, vm.pinAttemptLimiter)
        assertTrue(vm.pinLockoutRemainingMs(ProfileStore.DEFAULT_PROFILE_ID) > 0L)
        val relaunched = PinAttemptLimiter(store = com.glassplayer.tv.hub.ui.FilePinLockoutStore(File(app.filesDir, "pin_lockout.v1")))
        assertTrue(relaunched.remainingLockMs(ProfileStore.DEFAULT_PROFILE_ID) > 0L)
    }

    @Test fun theRightPinAllowsAndStartsNoGraceWindow() {
        val home = kidsHome()
        assertEquals(pinAllowed, gates().openAndRead().enter("1234"))
        assertNull(home.keys.getPinUnlock())
    }

    @Test fun aNewIntentWithTheSameUriAsksAgain() {
        kidsHome()
        val gates = gates()
        val first = gates.openAndRead()
        assertEquals(pinAllowed, first.enter("1234"))
        gates.onNewIntent()
        assertEquals(GateState.Checking, first.state.value) // before any read
        queue.run()
        assertTrue(first.state.value is GateState.AskPin)
        assertEquals(pinAllowed, first.enter("1234"))

        gates.onNewIntent()
        val second = gates.openAndRead()
        assertTrue(second.token != first.token)
        assertTrue(second.state.value is GateState.AskPin)
    }

    @Test fun recreationKeepsTheGrantAndANewProcessDoesNot() {
        val home = kidsHome()
        val grants = ExternalGrants()
        val before = gates(grants)
        val first = before.openAndRead()
        first.enter("1234")
        val saved = Bundle().also { before.save(it) }
        before.destroy(finishing = false)

        val recreated = gates(grants).apply { restore(saved) }.openAndRead()
        assertEquals(first.token, recreated.token)
        assertEquals(pinAllowed, recreated.state.value)

        val newProcess = gates(ExternalGrants()).apply { restore(saved) }.openAndRead()
        assertTrue(newProcess.state.value is GateState.AskPin)

        val otherVideo = gates(grants).apply { restore(saved) }.openAndRead("https://example.test/other.mkv")
        assertTrue(otherVideo.state.value is GateState.AskPin)

        home.store.setPin(ProfileStore.DEFAULT_PROFILE_ID, "5678")
        val changed = gates(grants).apply { restore(saved) }.openAndRead()
        assertTrue(changed.state.value is GateState.AskPin)
    }

    @Test fun aResultForAReplacedOrClosedRequestDoesNothing() {
        kidsHome()
        val grants = ExternalGrants()
        val gates = gates(grants)
        val first = gates.openAndRead()
        first.submit("1234") // verification still pending
        val second = gates.openAndRead()
        assertFalse(first.state.value is GateState.Allowed)
        assertFalse(grants.holds(first.token, "$url\nvideo/*"))
        assertTrue(second.state.value is GateState.AskPin)

        second.submit("1234")
        gates.onNewIntent() // same request, newer intent
        queue.run()
        assertTrue(second.state.value is GateState.AskPin)

        second.submit("1234")
        gates.destroy(finishing = true)
        queue.run()
        assertFalse(second.state.value is GateState.Allowed)
        assertFalse(grants.holds(second.token, "$url\nvideo/*"))
    }

    @Test fun profilesThatChangeDuringVerificationAreNotGranted() {
        kidsHome()
        var reads = 0
        val gate = gates(read = { if (++reads < 3) readProfileSnapshot(app) else ProfileSnapshot.Unknown }).openAndRead()
        assertEquals(GateState.Refused, gate.enter("1234"))
    }

    @Test fun nothingIsBuiltUntilTheGateAllows() {
        kidsHome()
        val gate = gates().open(url, null)!!
        var built = 0
        compose.setContent {
            ExternalVideoGateHost(gate, onShown = {}, onBack = {}) { remember { built++ } }
        }
        compose.runOnIdle { assertEquals(0, built) }
        compose.runOnIdle { queue.run() }
        compose.runOnIdle { assertEquals(0, built) }
        compose.runOnIdle { gate.enter("1234") }
        compose.runOnIdle { assertEquals(1, built) }
    }

    @Test fun theRefusalHasAWayBack() {
        kidsHome(adultPin = null)
        val gate = gates().openAndRead()
        var backs = 0
        compose.setContent { ExternalVideoGateHost(gate, onShown = {}, onBack = { backs++ }) { error("must not compose") } }
        compose.onNodeWithText(app.getString(R.string.external_gate_back)).performClick()
        compose.runOnIdle { assertEquals(1, backs) }
    }

    @Test fun aPendingGateKeepsTheHubPhoneServerClosedEvenForAViewModelStillBeingBuilt() {
        kidsHome()
        val gates = gates()
        val gate = gates.openAndRead()
        val vm = HubViewModel(app).also { viewModels += it }
        runBlocking { vm.lanServerJob?.join() }
        assertNull(vm.lanConfigServer)

        gate.enter("1234")
        vm.startLanConfigServer()
        runBlocking { withTimeout(10_000) { vm.settingsState.first { it.lanServerUrl != null } } }
        assertNotNull(vm.lanConfigServer)

        gates.onNewIntent() // pending again: the running server is stopped
        assertNull(vm.lanConfigServer)
        queue.run()
        gates.destroy(finishing = true)
        var started = false
        LanExposureHold.startUnlessHeld(this, {}) { started = true }
        LanExposureHold.forget(this)
        assertTrue("no gate is pending: the Hub starts as before", started)
    }
}
