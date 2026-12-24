package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.LivePlayerBridge
import com.glassplayer.tv.hub.data.LanKeyExportConfirmation
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Wake and binge reset, TV approval of a key export, and setup import, for a Kids profile and an adult. */
@RunWith(RobolectricTestRunner::class)
class KidsPhoneApprovalTest {

    private lateinit var harness: KidsSliceHarness
    private val clients = Executors.newCachedThreadPool()
    private val calls = CopyOnWriteArrayList<String>()

    @Before fun setUp() {
        harness = KidsSliceHarness()
    }

    @After fun tearDown() {
        harness.close()
        clients.shutdownNow()
    }

    private val bridge = LivePlayerBridge(
        getPositionMs = { 5_000L },
        getDurationMs = { 9_000L },
        isPaused = { false },
        isNightMode = { false },
        getChapters = { emptyList() },
        togglePause = { calls += "togglePause" },
        seekRelativeMs = { calls += "seekRelativeMs" },
        toggleNightMode = { calls += "toggleNightMode" },
        triggerWhatDidTheySay = { calls += "whatSaid" },
    )

    private fun viewModel(kids: Boolean): HubViewModel = harness.viewModel().also { vm ->
        pumpKidsSlice { vm.lanConfigServer?.isRunning == true }
        if (kids) vm.turnKidsOnForSlice()
    }

    private class Reply(val status: Int, val body: String)

    private fun HubViewModel.phone(method: String, path: String, body: String = ""): Reply {
        val server = lanConfigServer!!
        val bytes = body.toByteArray()
        val type = if (body.startsWith("{")) "application/json" else "application/x-www-form-urlencoded"
        val head = "$method $path HTTP/1.1\r\nHost: 127.0.0.1:${server.boundPort}\r\n" +
            "x-glassplayer-token: ${server.sessionToken}\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\n\r\n"
        return Socket(InetAddress.getLoopbackAddress(), server.boundPort).use { socket ->
            socket.getOutputStream().apply { write(head.toByteArray()); write(bytes); flush() }
            val answer = clients.submit(Callable { socket.getInputStream().readBytes().toString(Charsets.UTF_8) })
            pumpKidsSlice { answer.isDone }
            val text = answer.get()
            Reply(text.substringAfter(' ').substringBefore(' ').toInt(), text.substringAfter("\r\n\r\n"))
        }
    }

    // Wake and binge reset

    private fun HubViewModel.twoUnattendedEpisodes() {
        repeat(2) { assertTrue(bingeGuard.onAutoAdvanceDue(threshold = 3, suppressed = false)) }
        assertEquals(2, bingeGuard.autoAdvances)
    }

    @Test fun aRefusedKidsPhoneRequestDoesNotResetTheBingeCountButAPlayerButtonDoes() {
        val vm = viewModel(kids = true)
        vm.livePlayerBridge = bridge
        vm.twoUnattendedEpisodes()

        assertNotEquals(200, vm.phone("POST", "/api/remote-cmd", """{"cmd":"ask_ai","value":"Zz"}""").status)
        assertEquals(2, vm.bingeGuard.autoAdvances)

        assertEquals(200, vm.phone("POST", "/api/remote-cmd", """{"cmd":"play_pause"}""").status)
        assertEquals(0, vm.bingeGuard.autoAdvances)
        assertEquals(listOf("togglePause"), calls.toList())
    }

    @Test fun anAdultQuestionFromThePhoneResetsTheBingeCount() {
        val vm = viewModel(kids = false)
        vm.twoUnattendedEpisodes()

        assertEquals(200, vm.phone("POST", "/api/remote-cmd", """{"cmd":"ask_ai","value":"Zz"}""").status)

        assertEquals(0, vm.bingeGuard.autoAdvances)
    }

    // TV approval

    @Test fun theTvCannotApproveAKeyExportUnderKids() {
        val vm = viewModel(kids = true)
        vm.lanKeyExportConfirmation.requestApproval()
        val pending = vm.lanKeyExportState.value
        assertNotEquals(LanKeyExportConfirmation.State.Idle, pending)

        assertNull(vm.approveLanKeyExport())

        assertEquals(pending, vm.lanKeyExportState.value)
    }

    @Test fun anAdultApprovesAKeyExportOnTheTv() {
        val vm = viewModel(kids = false)
        vm.lanKeyExportConfirmation.requestApproval()

        assertNotNull(vm.approveLanKeyExport())
    }

    @Test fun aKidsPhoneRequestForKeysIsRefusedAndRaisesNoBanner() {
        val vm = viewModel(kids = true)

        assertEquals(403, vm.phone("POST", "/api/export-setup/request", "x=1").status)

        assertEquals(LanKeyExportConfirmation.State.Idle, vm.lanKeyExportState.value)
    }

    @Test fun anAdultPhoneRequestForKeysAsksTheTv() {
        val vm = viewModel(kids = false)

        assertEquals(200, vm.phone("POST", "/api/export-setup/request", "x=1").status)

        assertNotEquals(LanKeyExportConfirmation.State.Idle, vm.lanKeyExportState.value)
    }

    // Connect / import

    private fun importKeepsTheViewer(kids: Boolean) {
        val vm = viewModel(kids)
        val backup = vm.phone("GET", "/api/export-setup")
        assertEquals(200, backup.status)
        val profile = vm.activeProfile.value
        val route = vm.currentRoute.value

        assertEquals(if (kids) 403 else 200, vm.phone("POST", "/api/import-setup", backup.body).status)

        assertEquals(profile.id, vm.activeProfile.value.id)
        assertEquals(kids, vm.activeProfile.value.isKids)
        assertEquals(route, vm.currentRoute.value)
    }

    @Test fun aSetupImportNeverTurnsKidsOff() = importKeepsTheViewer(kids = true)

    @Test fun aSetupImportLeavesAnAdultAsTheyWere() = importKeepsTheViewer(kids = false)
}
