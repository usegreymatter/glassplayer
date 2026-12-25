package com.glassplayer.tv.hub.ui

import android.app.Application
import android.os.Looper
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.defaultLanBindAddress
import com.glassplayer.tv.hub.data.lanBindEndpoint
import com.glassplayer.tv.startInBackground
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The Hub server binds only after a queued stop has given the port back, using ephemeral ports in tests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HubPortBarrierTest {

    @Test
    fun theHubServerTakesThePortAfterAQueuedStopReleasesIt() {
        val vm = HubViewModel(RuntimeEnvironment.getApplication())
        val holder = ServerSocket()
        val held = CountDownLatch(1)
        val stopEntered = CountDownLatch(1)
        val releaseStop = CountDownLatch(1)
        val stopFinished = CountDownLatch(1)
        val stopped = AtomicBoolean(false)
        val assignedPort = AtomicInteger(0)
        var handle: AutoCloseable? = null
        try {
            // Retire the server that init started, including one still on its way to binding.
            val initJob = vm.lanServerJob
            vm.stopLanConfigServer()
            assertTrue("the init server job did not finish", waitUntil(10_000) { initJob?.isCompleted != false })

            handle = startInBackground(
                create = { holder },
                start = {
                    it.reuseAddress = true
                    it.bind(lanBindEndpoint(defaultLanBindAddress(), 0))
                    assignedPort.set(it.localPort)
                    held.countDown()
                },
                stop = {
                    stopEntered.countDown()
                    releaseStop.await(10, TimeUnit.SECONDS)
                    it.close()
                    stopped.set(true)
                    stopFinished.countDown()
                }
            )
            assertTrue("the holder did not bind ephemeral port", held.await(5, TimeUnit.SECONDS))
            val port = assignedPort.get()
            assertTrue("expected OS-assigned ephemeral port > 0, got $port", port > 0)
            handle.close()
            assertTrue(stopEntered.await(5, TimeUnit.SECONDS))

            vm.lanServerPort = port
            vm.startLanConfigServer()
            var server: LanConfigServer? = null
            var boundAfterStop = false
            val hubBound = {
                synchronized(vm.lanLock) { vm.lanConfigServer }?.also {
                    server = it
                    boundAfterStop = stopped.get()
                } != null
            }
            // Room for a Hub server that does not wait to bind while the port is still held.
            val boundEarly = waitUntil(1_000, hubBound)
            releaseStop.countDown()
            if (!boundEarly) assertTrue("the Hub server never started", waitUntil(10_000, hubBound))

            assertEquals(port, server?.boundPort)
            assertTrue("bound before the stop finished", boundAfterStop)
        } finally {
            releaseStop.countDown()
            handle?.close()
            if (handle != null) stopFinished.await(5, TimeUnit.SECONDS)
            holder.close()
            val job = vm.lanServerJob
            vm.close()
            waitUntil(5_000) { job?.isCompleted != false }
        }
    }

    @Test
    fun concurrentViewModelsBindDistinctEphemeralPortsWithoutCollidingOn8765() {
        val app = RuntimeEnvironment.getApplication()
        val vm1 = HubViewModel(app)
        val vm2 = HubViewModel(app)
        try {
            assertTrue(
                "vm1 LAN server never bound",
                waitUntil(10_000) { synchronized(vm1.lanLock) { vm1.lanConfigServer?.isRunning == true } }
            )
            assertTrue(
                "vm2 LAN server never bound",
                waitUntil(10_000) { synchronized(vm2.lanLock) { vm2.lanConfigServer?.isRunning == true } }
            )
            val p1 = synchronized(vm1.lanLock) { vm1.lanConfigServer?.boundPort ?: 0 }
            val p2 = synchronized(vm2.lanLock) { vm2.lanConfigServer?.boundPort ?: 0 }
            assertTrue("p1 must be > 0", p1 > 0)
            assertTrue("p2 must be > 0", p2 > 0)
            assertNotEquals("parallel HubViewModels must not share a port", p1, p2)
            assertNotEquals("unit tests must not default to 8765", LanConfigServer.DEFAULT_PORT, p1)
            assertNotEquals("unit tests must not default to 8765", LanConfigServer.DEFAULT_PORT, p2)
        } finally {
            val j1 = vm1.lanServerJob
            val j2 = vm2.lanServerJob
            vm1.close()
            vm2.close()
            waitUntil(5_000) { j1?.isCompleted != false && j2?.isCompleted != false }
        }
    }

    /** Polls until [condition] holds or [timeoutMs] passes, keeping the main looper moving. */
    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val pause = CountDownLatch(1)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return true
            pause.await(10, TimeUnit.MILLISECONDS)
        }
        return condition()
    }
}
