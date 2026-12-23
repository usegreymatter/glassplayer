package com.glassplayer.tv

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
}
