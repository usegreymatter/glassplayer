package com.glassplayer.tv.hub.voice

import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test

/** The "speak now" cue changes only when the capture reports the mic live. */
class VoiceMicCueTest {

    private fun controller(): VoiceSessionController {
        val intentClient = object : VoiceIntentClient {
            override suspend fun parseIntent(
                transcript: String,
                conversationHistory: List<ConversationTurn>,
                activeMovieContext: ActiveMovieContext?,
                candidates: List<VoiceMediaCandidate>
            ): VoiceIntent = error("not parsed")
        }
        val delegate = Proxy.newProxyInstance(
            VoiceHubDelegate::class.java.classLoader,
            arrayOf(VoiceHubDelegate::class.java)
        ) { _, method, _ -> error(method.name) } as VoiceHubDelegate
        return VoiceSessionController(intentClient, delegate)
    }

    @Test
    fun cueChangesOnlyOnMicLive() {
        val controller = controller()

        controller.startListening()
        assertEquals(VoiceSessionState.Listening(micLive = false), controller.state.value)

        controller.onMicLive()
        assertEquals(VoiceSessionState.Listening(micLive = true), controller.state.value)

        controller.startListening()
        assertEquals(VoiceSessionState.Listening(micLive = false), controller.state.value)

        controller.reset()
        controller.onMicLive()
        assertEquals(VoiceSessionState.Idle, controller.state.value)
    }
}
