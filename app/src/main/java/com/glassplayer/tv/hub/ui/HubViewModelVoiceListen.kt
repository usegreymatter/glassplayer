package com.glassplayer.tv.hub.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.FlightRecorder
import com.glassplayer.tv.hub.voice.VOICE_RELISTEN_DELAY_MS
import com.glassplayer.tv.hub.voice.VoiceFailureUi
import com.glassplayer.tv.hub.voice.VoicePath
import com.glassplayer.tv.hub.voice.recognizerFailureUi
import com.glassplayer.tv.hub.voice.shouldRelisten
import com.glassplayer.tv.hub.voice.systemSpeechFailureUi
import com.glassplayer.tv.hub.voice.voiceAttemptLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One listen, from the trigger to its outcome; logged exactly once. */
internal class VoiceAttempt(val path: VoicePath) {
    private val startMs = SystemClock.elapsedRealtime()
    var micOpenedMs: Long? = null
    var speech: Boolean? = if (path == VoicePath.SYSTEM_ACTIVITY) null else false
    var stopRequested = false

    fun openForMs(): Long = SystemClock.elapsedRealtime() - (micOpenedMs ?: startMs)
}

internal fun HubViewModel.beginVoiceAttempt(path: VoicePath): VoiceAttempt {
    endVoiceAttempt("superseded")
    return VoiceAttempt(path).also { voiceAttempt = it }
}

internal fun HubViewModel.endVoiceAttempt(error: String? = null) {
    val attempt = voiceAttempt ?: return
    voiceAttempt = null
    FlightRecorder.system(
        "voice_attempt",
        voiceAttemptLine(attempt.path, attempt.openForMs(), attempt.speech, error),
        if (error == null) FlightRecorder.Level.INFO else FlightRecorder.Level.WARN
    )
}

/** The system recognizer screen covers the app, so its attempt ends with its result, not on dismissal. */
internal fun HubViewModel.cancelVoiceAttempt() {
    if (voiceAttempt?.path != VoicePath.SYSTEM_ACTIVITY) endVoiceAttempt("cancelled")
}

internal fun HubViewModel.showListeningCue() {
    voiceController.startListening()
    _voiceAmplitude.value = 0.15f
}

/** The error card: its focused action is Retry. */
internal fun HubViewModel.showVoiceFailure(ui: VoiceFailureUi, code: Int) {
    _voiceAmplitude.value = 0f
    voiceController.fail(
        when (ui) {
            VoiceFailureUi.NO_SPEECH -> str(R.string.home_speech_nothing_heard)
            VoiceFailureUi.NEEDS_PERMISSION -> str(R.string.home_speech_permission)
            VoiceFailureUi.MIC_ERROR -> str(R.string.home_speech_error, code)
        }
    )
}

/** Google's recognizer screen came back; [heard] means it returned words. */
internal fun HubViewModel.finishSystemSpeech(resultCode: Int, heard: Boolean) {
    if (heard) {
        voiceAttempt?.speech = true
        endVoiceAttempt()
    } else {
        endVoiceAttempt("result_$resultCode")
        showVoiceFailure(systemSpeechFailureUi(resultCode), resultCode)
    }
}

/** Listens with the Android recognizer behind our own overlay; hands over to Google's screen if it cannot. */
internal fun HubViewModel.launchHeadlessSpeechFallback() {
    voiceCaptureJob = scope.launch(Dispatchers.Main.immediate) {
        destroyAndroidSpeechRecognizer()
        val micGranted = ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!micGranted || !SpeechRecognizer.isRecognitionAvailable(appContext)) {
            _speechFallbackNonce.update { it + 1 }
            return@launch
        }
        showListeningCue()
        listenOnce(beginVoiceAttempt(VoicePath.APP_RECOGNIZER))
    }
}

private fun HubViewModel.listenOnce(attempt: VoiceAttempt) {
    destroyAndroidSpeechRecognizer()
    val recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull()
    if (recognizer == null) {
        handOverToSystemSpeech("unavailable")
        return
    }
    androidSpeechRecognizer = recognizer
    val viewModel = this
    recognizer.setRecognitionListener(object : RecognitionListener {
        private fun stale() = androidSpeechRecognizer !== recognizer || voiceAttempt !== attempt

        override fun onReadyForSpeech(params: Bundle?) {
            if (stale()) return
            if (attempt.micOpenedMs == null) attempt.micOpenedMs = SystemClock.elapsedRealtime()
            _voiceAmplitude.value = 0.25f
        }
        override fun onBeginningOfSpeech() {
            if (stale()) return
            attempt.speech = true
            _voiceAmplitude.value = 0.45f
        }
        override fun onRmsChanged(rmsdB: Float) {
            if (!stale()) _voiceAmplitude.value = ((rmsdB + 2f) / 12f).coerceIn(0.08f, 1f)
        }
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() {
            if (!stale()) _voiceAmplitude.value = 0f
        }
        override fun onError(error: Int) {
            if (stale()) return
            destroyAndroidSpeechRecognizer()
            if (shouldRelisten(error, attempt.openForMs(), attempt.speech == true, attempt.stopRequested)) {
                voiceCaptureJob = scope.launch(Dispatchers.Main.immediate) {
                    delay(VOICE_RELISTEN_DELAY_MS)
                    if (!attempt.stopRequested) {
                        listenOnce(attempt)
                    } else {
                        endVoiceAttempt("$error")
                        showVoiceFailure(VoiceFailureUi.NO_SPEECH, error)
                    }
                }
                return
            }
            endVoiceAttempt("$error")
            showVoiceFailure(recognizerFailureUi(error), error)
        }
        override fun onResults(results: Bundle?) {
            if (stale()) return
            val transcript = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            destroyAndroidSpeechRecognizer()
            _voiceAmplitude.value = 0f
            if (transcript.isNotBlank()) {
                attempt.speech = true
                endVoiceAttempt()
                // Same routing as the system screen: without OpenAI a bare title is searched, not dropped
                routeSpokenTranscript(viewModel, transcript, activeMovie = null, chapters = emptyList())
            } else {
                endVoiceAttempt("empty_result")
                showVoiceFailure(VoiceFailureUi.NO_SPEECH, SpeechRecognizer.ERROR_NO_MATCH)
            }
        }
        override fun onPartialResults(partialResults: Bundle?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    })
    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        // These bound the pause after speech. Android has no extra for the wait before it: see shouldRelisten.
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2_800L)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2_200L)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
    }
    runCatching { recognizer.startListening(intent) }.onFailure { handOverToSystemSpeech("start_failed") }
}

private fun HubViewModel.handOverToSystemSpeech(reason: String) {
    destroyAndroidSpeechRecognizer()
    endVoiceAttempt(reason)
    _speechFallbackNonce.update { it + 1 }
}

/** "Done" pressed: let the recognizer deliver what it has, and do not reopen it. */
internal fun HubViewModel.stopAppRecognizer() {
    scope.launch(Dispatchers.Main.immediate) {
        voiceAttempt?.stopRequested = true
        runCatching { androidSpeechRecognizer?.stopListening() }
    }
}

internal fun HubViewModel.destroyAndroidSpeechRecognizer() {
    val current = androidSpeechRecognizer
    androidSpeechRecognizer = null
    if (current != null) {
        runCatching { current.cancel() }
        runCatching { current.destroy() }
    }
}
