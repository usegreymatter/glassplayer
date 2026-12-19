package com.glassplayer.tv.hub.voice

import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceListenPolicyTest {

    private val bools = listOf(false, true)

    @Test
    fun `every trigger shows the cue before anything else`() {
        for (key in bools) for (mic in bools) for (available in bools) {
            val steps = planVoiceStart(key, mic, available)
            assertEquals(VoiceStep.SHOW_LISTENING_CUE, steps.first())
            assertEquals(2, steps.size)
        }
    }

    @Test
    fun `without a key the app listens itself and uses the system screen only when it cannot`() {
        assertEquals(VoiceStep.IN_APP_CAPTURE, planVoiceStart(false, true, true).last())
        assertEquals(VoiceStep.REQUEST_MIC_PERMISSION, planVoiceStart(false, false, true).last())
        assertEquals(VoiceStep.SYSTEM_ACTIVITY, planVoiceStart(false, true, false).last())
        assertEquals(VoiceStep.IN_APP_CAPTURE, planVoiceStart(true, true, false).last())
    }

    @Test
    fun `speech gets at least eight seconds to start`() {
        assertTrue(VOICE_MIN_SPEECH_WAIT_MS >= 8_000L)
        assertTrue(VoiceAudioCapture.MAX_CAPTURE_MS > VOICE_MIN_SPEECH_WAIT_MS)
        // The real-TV case: the recognizer gave up after about 4.5 s of silence
        assertTrue(shouldRelisten(SpeechRecognizer.ERROR_SPEECH_TIMEOUT, 4_500L, false, false))
        assertTrue(shouldRelisten(SpeechRecognizer.ERROR_NO_MATCH, 7_999L, false, false))
        assertTrue(shouldRelisten(SpeechRecognizer.ERROR_RECOGNIZER_BUSY, 5_000L, false, false))
        assertFalse(shouldRelisten(SpeechRecognizer.ERROR_SPEECH_TIMEOUT, 8_000L, false, false))
    }

    @Test
    fun `no relisten once speech began, the user pressed Done, or the fault is something else`() {
        assertFalse(shouldRelisten(SpeechRecognizer.ERROR_NO_MATCH, 1_000L, true, false))
        assertFalse(shouldRelisten(SpeechRecognizer.ERROR_NO_MATCH, 1_000L, false, true))
        assertFalse(shouldRelisten(SpeechRecognizer.ERROR_NETWORK, 1_000L, false, false))
    }

    @Test
    fun `errors map to the right card`() {
        assertEquals(VoiceFailureUi.NO_SPEECH, recognizerFailureUi(SpeechRecognizer.ERROR_NO_MATCH))
        assertEquals(VoiceFailureUi.NO_SPEECH, recognizerFailureUi(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        assertEquals(VoiceFailureUi.NEEDS_PERMISSION, recognizerFailureUi(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
        assertEquals(VoiceFailureUi.MIC_ERROR, recognizerFailureUi(SpeechRecognizer.ERROR_CLIENT))
        assertEquals(VoiceFailureUi.MIC_ERROR, recognizerFailureUi(SpeechRecognizer.ERROR_NETWORK))
        assertEquals(VoiceFailureUi.NO_SPEECH, systemSpeechFailureUi(0))
        assertEquals(VoiceFailureUi.NO_SPEECH, systemSpeechFailureUi(RecognizerIntent.RESULT_NO_MATCH))
        assertEquals(VoiceFailureUi.MIC_ERROR, systemSpeechFailureUi(RecognizerIntent.RESULT_NETWORK_ERROR))
    }

    @Test
    fun `the log line holds only path, duration, speech flag and code`() {
        assertEquals(
            "path=app_recognizer micOpenMs=8200 speech=n err=6",
            voiceAttemptLine(VoicePath.APP_RECOGNIZER, 8_200L, false, "6")
        )
        assertEquals(
            "path=system_activity micOpenMs=4500 speech=unknown err=result_0",
            voiceAttemptLine(VoicePath.SYSTEM_ACTIVITY, 4_500L, null, "result_0")
        )
        val shape = Regex("^path=[a-z_]+ micOpenMs=\\d+ speech=(y|n|unknown) err=[a-z_0-9]+$")
        for (path in VoicePath.entries) {
            assertTrue(shape.matches(voiceAttemptLine(path, 1L, true, null)))
        }
    }
}
