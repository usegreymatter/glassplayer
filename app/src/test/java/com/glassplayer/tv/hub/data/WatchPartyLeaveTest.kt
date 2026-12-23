package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class WatchPartyLeaveTest {
    @Test fun aFailureAfterLeavingReportsNoDisconnect() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor {
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            throw IOException("socket closed")
        }.build()
        val parent = Job()
        val client = WatchPartyClient(http)
        val changes = Collections.synchronizedList(mutableListOf<Boolean>())
        client.startRoom(CoroutineScope(parent + Dispatchers.IO), "GP-ABCD-EFGH", onEvent = {}) { changes.add(it) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        client.stop()
        release.countDown()
        parent.cancelAndJoin()
        assertEquals(emptyList<Boolean>(), changes.toList())
    }
}
