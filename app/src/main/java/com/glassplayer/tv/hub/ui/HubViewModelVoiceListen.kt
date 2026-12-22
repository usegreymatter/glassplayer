package com.glassplayer.tv.hub.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.FlightRecorder
import com.glassplayer.tv.hub.voice.VOICE_RELISTEN_DELAY_MS
import com.glassplayer.tv.hub.voice.VoiceAttempt
import com.glassplayer.tv.hub.voice.VoiceAttemptOwner
import com.glassplayer.tv.hub.voice.VoiceAudioCapture
import com.glassplayer.tv.hub.voice.VoiceFailureUi
import com.glassplayer.tv.hub.voice.VoiceMic
import com.glassplayer.tv.hub.voice.VoicePath
import com.glassplayer.tv.hub.voice.recognizerFailureUi
import com.glassplayer.tv.hub.voice.shouldRelisten
import com.glassplayer.tv.hub.voice.systemSpeechFailureUi
import com.glassplayer.tv.hub.voice.voiceAttemptLine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The view model's [VoiceAttemptOwner]; each attempt is logged exactly once. */
internal fun HubViewModel.newVoiceAttemptOwner(): VoiceAttemptOwner = VoiceAttemptOwner(
    profileGeneration = { profileGeneration.get() },
    clock = SystemClock::elapsedRealtime,
    parent = scope.coroutineContext[Job]
) { attempt, openForMs, error ->
    FlightRecorder.system(
        "voice_attempt",
        voiceAttemptLine(attempt.path, openForMs, attempt.speech, error, attempt.stats, attempt.cueMs, attempt.sttMs),
        if (error == null) FlightRecorder.Level.INFO else FlightRecorder.Level.WARN
    )
}

/** A new listen replaces the old one and whatever is still being done with its words. */
internal fun HubViewModel.beginVoiceAttempt(path: VoicePath): VoiceAttempt {
    voiceTranscriptJob?.cancel()
    return voiceAttempts.begin(path)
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

/**
 * Google's recognizer screen came back for the listen [token]; [heard] means it returned words.
 * True only when those words are still wanted. A result for a listen that is over changes nothing.
 */
internal fun HubViewModel.finishSystemSpeech(token: Long, resultCode: Int, heard: Boolean): Boolean {
    val attempt = voiceAttempts.attempt(token) ?: return false
    if (heard) {
        attempt.speech = true
        return voiceAttempts.finish(attempt)
    }
    if (voiceAttempts.finish(attempt, "result_$resultCode")) {
        showVoiceFailure(systemSpeechFailureUi(resultCode), resultCode)
    }
    return false
}

/** Asks the UI to open Google's screen for a new attempt; it will not once that attempt is over. */
private fun HubViewModel.requestSystemSpeechScreen() {
    _speechFallbackNonce.value = beginVoiceAttempt(VoicePath.SYSTEM_ACTIVITY).id
}

/** Listens with the Android recognizer behind our own overlay; hands over to Google's screen if it cannot. */
internal fun HubViewModel.launchHeadlessSpeechFallback() {
    val micGranted = ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    if (!micGranted || !SpeechRecognizer.isRecognitionAvailable(appContext)) {
        requestSystemSpeechScreen()
        return
    }
    showListeningCue()
    val attempt = beginVoiceAttempt(VoicePath.APP_RECOGNIZER)
    scope.launch(attempt.job + Dispatchers.Main.immediate) { listenOnce(attempt) }
}

private class RecognizerMic(val recognizer: SpeechRecognizer, private val scope: CoroutineScope) : VoiceMic {
    override fun finishListening() = onMain { runCatching { recognizer.stopListening() } }

    override fun release() = onMain {
        runCatching { recognizer.cancel() }
        runCatching { recognizer.destroy() }
    }

    /** Inline on the main thread: a nested Main.immediate launch is queued, and the mic must be free on return. */
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else scope.launch(Dispatchers.Main) { block() }
    }
}

/** The OpenAI path records by itself; this is its hold on the microphone. */
internal class CaptureMic(private val capture: VoiceAudioCapture) : VoiceMic {
    override fun finishListening() = capture.stop()
    override fun release() = capture.stop()
}

private fun HubViewModel.listenOnce(attempt: VoiceAttempt) {
    if (!voiceAttempts.owns(attempt)) return
    val mic = voiceAttempts.open(attempt) {
        runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull()
            ?.let { RecognizerMic(it, scope) }
    }
    if (mic == null) {
        handOverToSystemSpeech(attempt, "unavailable")
        return
    }
    val viewModel = this
    mic.recognizer.setRecognitionListener(object : RecognitionListener {
        private fun stale() = !voiceAttempts.owns(attempt, mic)

        override fun onReadyForSpeech(params: Bundle?) {
            if (stale()) return
            if (attempt.micOpenedMs == null) attempt.micOpenedMs = SystemClock.elapsedRealtime()
            _voiceAmplitude.value = 0.25f
            voiceController.onMicLive()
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
            val openForMs = attempt.openForMs(SystemClock.elapsedRealtime())
            if (shouldRelisten(error, openForMs, attempt.speech == true, attempt.stopRequested)) {
                voiceController.startListening() // back to "connecting" until ready again
                voiceAttempts.relisten(
                    scope,
                    attempt,
                    pause = { delay(VOICE_RELISTEN_DELAY_MS) },
                    reopen = { listenOnce(attempt) },
                    stopped = {
                        if (voiceAttempts.finish(attempt, "$error")) showVoiceFailure(VoiceFailureUi.NO_SPEECH, error)
                    }
                )
                return
            }
            if (voiceAttempts.finish(attempt, "$error")) showVoiceFailure(recognizerFailureUi(error), error)
        }
        override fun onResults(results: Bundle?) {
            if (stale()) return
            val transcript = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            _voiceAmplitude.value = 0f
            if (transcript.isNotBlank()) {
                attempt.speech = true
                if (!voiceAttempts.finish(attempt)) return
                // Same routing as the system screen: without OpenAI a bare title is searched, not dropped
                routeSpokenTranscript(viewModel, transcript, activeMovie = null, chapters = emptyList())
            } else if (voiceAttempts.finish(attempt, "empty_result")) {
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
    runCatching { mic.recognizer.startListening(intent) }
        .onFailure { handOverToSystemSpeech(attempt, "start_failed") }
}

private fun HubViewModel.handOverToSystemSpeech(attempt: VoiceAttempt, reason: String) {
    if (voiceAttempts.finish(attempt, reason)) requestSystemSpeechScreen()
}
