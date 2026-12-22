package com.glassplayer.tv.hub.voice

import com.glassplayer.tv.hub.ui.HubSearchUiState
import com.glassplayer.tv.hub.ui.ProfileSearchSession
import com.glassplayer.tv.hub.ui.cancelVoiceWork
import com.glassplayer.tv.hub.ui.supersede
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Invariant: one [VoiceAttemptOwner] holds the mic. Never two recognizers alive, nothing is delivered for a
 * request that was superseded, and every way out releases the mic.
 */
class VoiceAttemptOwnerTest {

    private enum class Request { TYPED, VOICE_HEADLESS, VOICE_SYSTEM, CHIP }
    private enum class Interrupt { CANCEL, NEW_ATTEMPT, PROFILE_SWITCH, ERROR_RELISTEN }

    private class Rig {
        var alive = 0
        var mostAlive = 0
        var created = 0
        var generation = 0L
        var stoppedByUser = 0
        val delivered = mutableListOf<String>()
        val log = mutableListOf<Pair<Long, String?>>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val owner = VoiceAttemptOwner(
            profileGeneration = { generation },
            clock = { 0L },
            report = { attempt, _, error -> log += attempt.id to error }
        )
        val session = ProfileSearchSession(MutableStateFlow(HubSearchUiState()), MutableStateFlow<String?>(null))

        inner class Mic : VoiceMic {
            private var released = false
            init {
                created++
                alive++
                mostAlive = maxOf(mostAlive, alive)
            }
            override fun finishListening() = Unit
            override fun release() {
                if (!released) alive--
                released = true
            }
        }

        /** A recognizer listen; the returned callback is its onResults arriving, however late. */
        fun listen(label: String): Listening {
            val attempt = owner.begin(VoicePath.APP_RECOGNIZER)
            return Listening(attempt, reopen(attempt), label)
        }

        fun reopen(attempt: VoiceAttempt): Mic = requireNotNull(owner.open(attempt) { Mic() })

        inner class Listening(val attempt: VoiceAttempt, val mic: Mic, private val label: String) {
            fun results() {
                if (owner.owns(attempt, mic) && owner.finish(attempt)) delivered += label
            }
        }

        /** The recognizer gave up early: reopen after [pause]. */
        fun error(listening: Listening, pause: CompletableDeferred<Unit>, reopened: (Listening) -> Unit = {}) =
            owner.relisten(
                scope,
                listening.attempt,
                pause = { pause.await() },
                reopen = { reopened(Listening(listening.attempt, reopen(listening.attempt), "relisten")) },
                stopped = { stoppedByUser++ }
            )

        /** Puts [request] in flight; the returned callback is its answer arriving late. */
        fun start(request: Request): () -> Unit = when (request) {
            Request.TYPED, Request.CHIP -> {
                val answer = CompletableDeferred<Unit>()
                session.searchJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    answer.await()
                    delivered += request.name
                }
                val late: () -> Unit = { answer.complete(Unit) }
                late
            }
            Request.VOICE_HEADLESS -> listen(request.name)::results
            Request.VOICE_SYSTEM -> {
                val attempt = owner.begin(VoicePath.SYSTEM_ACTIVITY)
                attempt.screenShown = true
                val late: () -> Unit = {
                    val current = owner.attempt(attempt.id)
                    if (current != null && owner.finish(current)) delivered += request.name
                }
                late
            }
        }

        /** What the app does on each way out of a request. */
        fun interrupt(how: Interrupt) {
            when (how) {
                Interrupt.CANCEL -> {
                    owner.end("cancelled")
                    cancelVoiceWork(listOf(session.searchJob), VoiceSessionState.Listening()) {}
                }
                Interrupt.NEW_ATTEMPT -> {
                    session.searchJob = supersede(session.searchJob)
                    listen("new")
                }
                Interrupt.PROFILE_SWITCH -> {
                    generation++
                    owner.end("cancelled")
                    session.endForViewerChange()
                }
                Interrupt.ERROR_RELISTEN -> {
                    // A new listen takes over, errors, and reopens by itself
                    session.searchJob = supersede(session.searchJob)
                    val pause = CompletableDeferred<Unit>()
                    val first = listen("first")
                    error(first, pause)
                    assertEquals("mic is free during the pause", 0, alive)
                    pause.complete(Unit)
                    first.results() // the replaced recognizer speaks up late
                }
            }
        }
    }

    @Test
    fun noRequestOutlivesWhatSupersededIt() {
        for (request in Request.values()) for (how in Interrupt.values()) {
            val cell = "$request x $how"
            val rig = Rig()
            val late = rig.start(request)

            rig.interrupt(how)
            late()

            assertEquals(cell, emptyList<String>(), rig.delivered)
            val stillListening = how == Interrupt.NEW_ATTEMPT || how == Interrupt.ERROR_RELISTEN
            assertEquals(cell, if (stillListening) 1 else 0, rig.alive)
            rig.owner.end("cancelled")
            assertEquals(cell, 0, rig.alive)
            assertTrue(cell, rig.mostAlive <= 1)
            assertEquals("$cell: each attempt is logged once", rig.log.map { it.first }.distinct(), rig.log.map { it.first })
        }
    }

    @Test
    fun aRelistenStillPendingNeverReopensTheMicOnceSuperseded() {
        val supersessions = mapOf<String, (Rig) -> Unit>(
            "cancel" to { it.owner.end("cancelled") },
            "new attempt" to { it.listen("new") },
            "system screen" to { it.owner.begin(VoicePath.SYSTEM_ACTIVITY) },
            "profile switch" to { it.generation++; it.owner.end("cancelled") },
            // The viewer changed but nothing has cancelled the job yet: ownership alone must stop it
            "profile generation only" to { it.generation++ }
        )
        for ((name, supersession) in supersessions) {
            val rig = Rig()
            val pause = CompletableDeferred<Unit>()
            val first = rig.listen("first")
            var reopened = false
            rig.error(first, pause) { reopened = true }

            supersession(rig)
            val micsBefore = rig.created
            pause.complete(Unit)
            first.results()

            assertFalse(name, reopened)
            assertEquals(name, micsBefore, rig.created)
            assertEquals(name, 0, rig.stoppedByUser)
            assertEquals(name, emptyList<String>(), rig.delivered)
            rig.owner.end("cancelled")
            assertEquals(name, 0, rig.alive)
            assertTrue(name, rig.mostAlive <= 1)
        }
    }

    @Test
    fun anUninterruptedRelistenReopensAndDeliversOnce() {
        val rig = Rig()
        val pause = CompletableDeferred<Unit>()
        var second: Rig.Listening? = null
        rig.error(rig.listen("first"), pause) { second = it }
        pause.complete(Unit)

        second!!.results()
        second!!.results()

        assertEquals(listOf("relisten"), rig.delivered)
        assertEquals(2, rig.created)
        assertEquals(0, rig.alive)
    }

    @Test
    fun doneDuringThePauseDoesNotReopen() {
        val rig = Rig()
        val pause = CompletableDeferred<Unit>()
        var reopened = false
        rig.error(rig.listen("first"), pause) { reopened = true }

        rig.owner.finishListening()
        pause.complete(Unit)

        assertFalse(reopened)
        assertEquals(1, rig.stoppedByUser)
        assertEquals(0, rig.alive)
    }

    @Test
    fun aSystemResultIsDroppedForEveryTokenButTheCurrentOne() {
        val rig = Rig()
        val old = rig.owner.begin(VoicePath.SYSTEM_ACTIVITY)
        val new = rig.owner.begin(VoicePath.SYSTEM_ACTIVITY)

        assertNull(rig.owner.attempt(old.id))
        assertFalse(rig.owner.finish(old, "result_0")) // a stale failure may not end the new listen either
        assertEquals(new, rig.owner.attempt(new.id))
        assertTrue(old.job.isCancelled)

        rig.generation++
        assertNull(rig.owner.attempt(new.id))
    }

    @Test
    fun beingPausedKeepsOnlyAListenGooglesScreenIsShowing() {
        val rig = Rig()
        val shown = rig.owner.begin(VoicePath.SYSTEM_ACTIVITY).also { it.screenShown = true }
        rig.owner.endForBackground("cancelled")
        assertEquals(shown, rig.owner.attempt(shown.id))

        val waiting = rig.owner.begin(VoicePath.SYSTEM_ACTIVITY)
        rig.owner.endForBackground("cancelled")
        assertNull(rig.owner.attempt(waiting.id))

        rig.listen("headless")
        rig.owner.endForBackground("cancelled")
        assertEquals(0, rig.alive)
    }

    @Test
    fun micOffReleasesTheMicAndLeavesTheOutcomeForLater() {
        val rig = Rig()
        val first = rig.listen("openai")
        rig.owner.micOff(first.attempt)
        assertEquals(0, rig.alive)
        assertEquals(emptyList<Pair<Long, String?>>(), rig.log)

        rig.owner.heard(first.attempt, "blank_transcript")
        assertTrue(rig.owner.finish(first.attempt))
        assertEquals(listOf<Pair<Long, String?>>(first.attempt.id to "blank_transcript"), rig.log)

        rig.log.clear()
        val second = rig.listen("failing")
        rig.owner.micOff(second.attempt)
        assertTrue(rig.owner.finish(second.attempt, "stt_failed"))
        assertEquals(listOf<Pair<Long, String?>>(second.attempt.id to "stt_failed"), rig.log)
    }

    @Test
    fun heardTurnsTheMicOffButKeepsTheAttemptForItsAnswer() {
        val rig = Rig()
        val listening = rig.listen("openai")

        rig.owner.heard(listening.attempt)

        assertEquals(0, rig.alive)
        assertTrue(rig.owner.owns(listening.attempt))
        assertTrue(listening.attempt.job.isActive)
        rig.owner.end("cancelled")
        assertTrue(listening.attempt.job.isCancelled)
        assertEquals(listOf<Pair<Long, String?>>(listening.attempt.id to null), rig.log)
    }
}
