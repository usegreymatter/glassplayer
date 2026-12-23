package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.R
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PlaybackLookupToastTest {

    private class Outcome {
        val opened = mutableListOf<String>()
        val toasts = mutableListOf<Int>()
        var thrown: Throwable? = null
    }

    private fun lookUp(stillPlaying: Boolean = true, lookup: suspend () -> String?): Outcome = runBlocking {
        val outcome = Outcome()
        outcome.thrown = runCatching {
            openOrExplain(
                lookup = lookup,
                stillPlaying = { stillPlaying },
                open = { outcome.opened += it },
                toast = { outcome.toasts += it }
            )
        }.exceptionOrNull()
        outcome
    }

    private fun assertSearchError(outcome: Outcome) {
        assertNull(outcome.thrown)
        assertEquals(listOf(R.string.home_error_search), outcome.toasts)
        assertEquals(emptyList<String>(), outcome.opened)
    }

    @Test
    fun noMatchSaysTheCommandCannotBeDoneWhilePlaying() {
        val outcome = lookUp { null }
        assertEquals(listOf(R.string.home_toast_command_unsupported), outcome.toasts)
        assertEquals(emptyList<String>(), outcome.opened)
    }

    @Test
    fun ioFailureSaysTheSearchDidNotWork() = assertSearchError(lookUp { throw IOException("offline") })

    @Test
    fun socketTimeoutSaysTheSearchDidNotWork() =
        assertSearchError(lookUp { throw SocketTimeoutException("timeout") })

    @Test
    fun unexpectedExceptionSaysTheSearchDidNotWork() =
        assertSearchError(lookUp { throw IllegalStateException("bad response") })

    @Test
    fun coroutineTimeoutInsideTheLookupSaysTheSearchDidNotWork() =
        assertSearchError(lookUp { withTimeout(1) { awaitCancellation() } })

    @Test
    fun cancellationPropagatesWithoutAToast() {
        val cancel = CancellationException("superseded")
        val outcome = lookUp { throw cancel }
        // Coroutine stack-trace recovery may wrap, so compare type and message
        assertEquals(CancellationException::class.java, outcome.thrown?.javaClass)
        assertEquals(cancel.message, outcome.thrown?.message)
        assertEquals(emptyList<Int>(), outcome.toasts)
        assertEquals(emptyList<String>(), outcome.opened)
    }

    @Test
    fun matchOpensWithoutAToast() {
        val outcome = lookUp { "Heat" }
        assertEquals(listOf("Heat"), outcome.opened)
        assertEquals(emptyList<Int>(), outcome.toasts)
    }

    private fun assertSilent(outcome: Outcome) {
        assertSame(null, outcome.thrown)
        assertEquals(emptyList<Int>(), outcome.toasts)
        assertEquals(emptyList<String>(), outcome.opened)
    }

    @Test
    fun matchArrivingAfterPlaybackEndedIsIgnored() = assertSilent(lookUp(stillPlaying = false) { "Heat" })

    @Test
    fun noMatchArrivingAfterPlaybackEndedIsIgnored() = assertSilent(lookUp(stillPlaying = false) { null })

    @Test
    fun errorArrivingAfterPlaybackEndedIsIgnored() =
        assertSilent(lookUp(stillPlaying = false) { throw IOException("offline") })

    @Test
    fun timeoutArrivingAfterPlaybackEndedIsIgnored() =
        assertSilent(lookUp(stillPlaying = false) { withTimeout(1) { awaitCancellation() } })
}
