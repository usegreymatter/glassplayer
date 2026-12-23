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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The Hub server binds only after a queued stop has given the port back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HubPortBarrierTest {

    private val port = LanConfigServer.DEFAULT_PORT

    @Test
    fun theHubServerTakesThePortAfterAQueuedStopReleasesIt() {
        val vm = HubViewModel(RuntimeEnvironment.getApplication())
        val holder = ServerSocket()
        val held = CountDownLatch(1)
        val stopEntered = CountDownLatch(1)
        val releaseStop = CountDownLatch(1)
        val stopFinished = CountDownLatch(1)
        val stopped = AtomicBoolean(false)
        var handle: AutoCloseable? = null
        try {
            // Retire the server that init started, including one still on its way to binding.
            val initJob = vm.lanServerJob
            vm.stopLanConfigServer()
            assertTrue("the init server job did not finish", waitUntil(10_000) { initJob?.isCompleted != false })
            assertTrue(
                "port $port is held by something outside this test; free it and run again",
                waitUntil(5_000) { runCatching { ServerSocket().use { it.bindAsLanServer() } }.isSuccess }
            )

            handle = startInBackground(
                create = { holder },
                start = {
                    it.bindAsLanServer()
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
            assertTrue("the holder did not bind port $port", held.await(5, TimeUnit.SECONDS))
            handle.close()
            assertTrue(stopEntered.await(5, TimeUnit.SECONDS))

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

    private fun ServerSocket.bindAsLanServer() {
        reuseAddress = true
        bind(lanBindEndpoint(defaultLanBindAddress(), port))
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
