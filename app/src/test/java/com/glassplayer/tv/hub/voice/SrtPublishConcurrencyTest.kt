package com.glassplayer.tv.hub.voice

import java.io.File
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SrtPublishConcurrencyTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun twoPublishesOfOneTargetBothSucceedAndLeaveOneWholeText() {
        val out = File(folder.root, "movie.ar.srt")
        val texts = listOf("first\n".repeat(20_000), "second\n".repeat(30_000))
        // Both have written their temp file before either moves it: the overlap is certain, not lucky.
        val bothWritten = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val publishes = texts.map { text ->
                pool.submit {
                    publishSrt(text, out) { source, target, atomic ->
                        bothWritten.await(10, TimeUnit.SECONDS)
                        moveSrt(source, target, atomic)
                    }
                }
            }
            publishes.forEach { it.get(20, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        assertTrue("target must hold one complete text", out.readText() in texts)
        assertEquals(listOf(out.name), folder.root.list()?.toList())
    }
}
