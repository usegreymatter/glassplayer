package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.HubCredentials
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The first-run layer: offered once, skippable, and finished by the phone's submit without a remote press. */
class FirstRunFlowTest {
    private var seen = false

    private fun launch(hasSource: Boolean = false) = FirstRunController(seen, { seen = true }, hasSource)

    @Test
    fun aNewInstallWithoutASourceSeesTheScanScreenOnce() {
        assertEquals(FirstRunPhase.SCAN, launch().phase.value)
        assertEquals("second launch", FirstRunPhase.HIDDEN, launch().phase.value)
    }

    @Test
    fun aConfiguredTvNeverSeesIt() {
        assertEquals(FirstRunPhase.HIDDEN, launch(hasSource = true).phase.value)
        assertEquals("removing the source later does not bring it back", FirstRunPhase.HIDDEN, launch().phase.value)
    }

    @Test
    fun skipGoesStraightToHome() {
        val flow = launch()
        flow.dismiss()
        assertEquals(FirstRunPhase.HIDDEN, flow.phase.value)
    }

    @Test
    fun aPhoneSubmitOnTheScanScreenShowsConnectedThenHome() {
        val flow = launch()
        assertTrue(flow.onPhoneSaved(hadSource = false, hasSource = true, route = HubRoute.Home))
        assertEquals(FirstRunPhase.CONNECTED, flow.phase.value)
        flow.dismiss()
        assertEquals(FirstRunPhase.HIDDEN, flow.phase.value)
    }

    @Test
    fun aSubmitWithoutASourceKeepsTheScanScreenWaiting() {
        val flow = launch()
        assertFalse(flow.onPhoneSaved(hadSource = false, hasSource = false, route = HubRoute.Home))
        assertEquals(FirstRunPhase.SCAN, flow.phase.value)
        assertTrue(flow.onPhoneSaved(hadSource = false, hasSource = true, route = HubRoute.Home))
        assertEquals(FirstRunPhase.CONNECTED, flow.phase.value)
    }

    /** Needs a device to run; Back on "Connected" must dismiss the layer, not leave the app. */
    @Test
    fun backOnTheConnectedScreenDismissesIt() {
        val screens = listOf(File("src"), File("app/src")).first { it.isDirectory }
            .resolve("main/java/com/glassplayer/tv/hub/ui/FirstRunScreens.kt").readText()
        assertTrue(screens.contains("FirstRunConnectedScreen(viewModel.firstRun::dismiss)"))
        val connected = screens.substringAfter("fun FirstRunConnectedScreen(")
        assertTrue(connected.contains("BackHandler(onBack = onDismiss)"))
    }

    @Test
    fun theFirstSourceAddedFromSettingsAlsoConfirms() {
        val flow = launch().apply { dismiss() }
        assertTrue(flow.onPhoneSaved(hadSource = false, hasSource = true, route = HubRoute.Settings))
        assertEquals(FirstRunPhase.CONNECTED, flow.phase.value)
    }

    @Test
    fun laterEditsAndOtherScreensAreLeftAlone() {
        val flow = launch().apply { dismiss() }
        assertFalse(flow.onPhoneSaved(hadSource = true, hasSource = true, route = HubRoute.Settings))
        assertFalse(flow.onPhoneSaved(hadSource = false, hasSource = false, route = HubRoute.Home))
        assertFalse(flow.onPhoneSaved(hadSource = false, hasSource = true, route = HubRoute.Search))
        assertEquals(FirstRunPhase.HIDDEN, flow.phase.value)
    }

    @Test
    fun aSourceIsADebridAccountOrAScraper() {
        assertFalse(FirstRunFlow.hasSource(HubCredentials()))
        assertTrue(FirstRunFlow.hasSource(HubCredentials(rdAccessToken = "test-token")))
        assertTrue(FirstRunFlow.hasSource(HubCredentials(scraperBaseUrls = listOf("https://example.invalid/addon"))))
    }

    /** The wiring needs a device to run; these lines are what connects the flow to the app. */
    @Test
    fun theHubDrawsTheLayerAndThePhoneServerReportsToIt() {
        fun ui(name: String) = listOf(File("src"), File("app/src")).first { it.isDirectory }
            .resolve("main/java/com/glassplayer/tv/hub/ui/$name").readText()
        assertTrue(ui("GlassHubNavHost.kt").contains("!firstRunShowing(viewModel, route, settingsState)"))
        val server = ui("HubViewModelSocialAndOps.kt")
        assertTrue(server.contains("onConfigSaved = { onPhoneSetupSaved(it) }"))
        assertTrue(server.contains("keepPhoneLinkFresh(server)"))
    }
}
