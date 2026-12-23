package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class BackgroundStartTest {
    @Test fun aStartThatFinishesAfterCloseIsStopped() {
        val starting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val handle = startInBackground(
            create = { Any() },
            start = {
                starting.countDown()
                release.await(5, TimeUnit.SECONDS)
            },
            stop = { stopped.countDown() }
        )
        assertTrue(starting.await(5, TimeUnit.SECONDS))
        handle.close()
        release.countDown()
        assertTrue(stopped.await(5, TimeUnit.SECONDS))
    }

    @Test fun replacementWaitsForInFlightStartToStopAndReusesOriginalPort() {
        val port = freePortPair()
        val socketA = ServerSocket()
        val socketB = ServerSocket()
        var boundByB = socketB
        val aBound = CountDownLatch(1)
        val releaseA = CountDownLatch(1)
        val bBound = CountDownLatch(1)
        val aStopped = AtomicBoolean(false)
        val aStoppedWhenBBound = AtomicBoolean(false)
        var handleA: AutoCloseable? = null
        var handleB: AutoCloseable? = null
        try {
            handleA = startInBackground(
                create = { socketA },
                start = {
                    it.bindLoopback(port)
                    aBound.countDown()
                    releaseA.await(10, TimeUnit.SECONDS)
                },
                stop = {
                    it.close()
                    aStopped.set(true)
                }
            )
            assertTrue(aBound.await(5, TimeUnit.SECONDS))
            handleA.close()
            handleB = startInBackground(
                create = { socketB },
                start = {
                    // Falls back to the next port with a fresh socket, like LanConfigServer.
                    if (runCatching { it.bindLoopback(port) }.isFailure) {
                        boundByB = ServerSocket()
                        boundByB.bindLoopback(port + 1)
                    }
                    aStoppedWhenBBound.set(aStopped.get())
                    bBound.countDown()
                },
                stop = { boundByB.close() }
            )
            // Room for an unserialized replacement to bind while A still holds the port.
            bBound.await(1, TimeUnit.SECONDS)
            releaseA.countDown()
            assertTrue(bBound.await(5, TimeUnit.SECONDS))
            assertEquals(port, boundByB.localPort)
            assertTrue(aStoppedWhenBBound.get())
        } finally {
            releaseA.countDown()
            handleA?.close()
            handleB?.close()
            socketA.close()
            socketB.close()
            boundByB.close()
        }
    }

    @Test fun aStartThatThrowsAfterBindingIsStoppedAndFreesThePort() {
        val port = freePortPair()
        val socket = ServerSocket()
        val stopped = CountDownLatch(1)
        var handle: AutoCloseable? = null
        try {
            handle = startInBackground(
                create = { socket },
                start = {
                    it.bindLoopback(port)
                    error("start failed after binding")
                },
                stop = {
                    it.close()
                    stopped.countDown()
                }
            )
            assertTrue(stopped.await(5, TimeUnit.SECONDS))
            ServerSocket().use { it.bindLoopback(port) }
        } finally {
            handle?.close()
            socket.close()
        }
    }

    @Test fun aHungStartDoesNotHoldTheWaitPastItsTimeout() {
        val starting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val startReturned = AtomicBoolean(false)
        var handle: AutoCloseable? = null
        try {
            handle = startInBackground(
                create = { Any() },
                start = {
                    starting.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    startReturned.set(true)
                },
                stop = {}
            )
            assertTrue(starting.await(5, TimeUnit.SECONDS))
            awaitPendingBackgroundStops(timeoutMs = 200)
            assertTrue("the wait outlasted its timeout", !startReturned.get())
        } finally {
            release.countDown()
            handle?.close()
        }
    }

    private fun ServerSocket.bindLoopback(port: Int) {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getLoopbackAddress(), port))
    }

    /** A loopback port that is free along with the one after it. */
    private fun freePortPair(): Int {
        repeat(50) {
            val port = ServerSocket().use { first ->
                first.bindLoopback(0)
                val next = first.localPort + 1
                val nextIsFree = runCatching { ServerSocket().use { it.bindLoopback(next) } }.isSuccess
                first.localPort.takeIf { nextIsFree }
            }
            if (port != null) return port
        }
        error("no two adjacent free loopback ports")
    }
}
