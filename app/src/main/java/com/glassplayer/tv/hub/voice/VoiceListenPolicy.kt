package com.glassplayer.tv.hub.voice

import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/** One tap must leave at least this long to start speaking. */
const val VOICE_MIN_SPEECH_WAIT_MS = 8_000L

/** Pause before reopening a recognizer that gave up early, so it is no longer busy. */
const val VOICE_RELISTEN_DELAY_MS = 250L

enum class VoicePath(val tag: String) {
    OPENAI_CAPTURE("openai_capture"),
    APP_RECOGNIZER("app_recognizer"),
    SYSTEM_ACTIVITY("system_activity")
}

enum class VoiceStep { SHOW_LISTENING_CUE, REQUEST_MIC_PERMISSION, IN_APP_CAPTURE, SYSTEM_ACTIVITY }

enum class VoiceFailureUi { NO_SPEECH, NEEDS_PERMISSION, MIC_ERROR }

/**
 * What one voice trigger does, in order. The cue always comes first. Google's recognizer screen is
 * only for devices where nothing in-app can listen: we cannot set how long it waits for speech.
 */
fun planVoiceStart(hasOpenAiKey: Boolean, micGranted: Boolean, recognizerAvailable: Boolean): List<VoiceStep> = listOf(
    VoiceStep.SHOW_LISTENING_CUE,
    when {
        !hasOpenAiKey && !recognizerAvailable -> VoiceStep.SYSTEM_ACTIVITY
        !micGranted -> VoiceStep.REQUEST_MIC_PERMISSION
        else -> VoiceStep.IN_APP_CAPTURE
    }
)

/** True while a recognizer that gave up without hearing anything must be reopened. */
fun shouldRelisten(error: Int, waitedMs: Long, speechStarted: Boolean, stoppedByUser: Boolean): Boolean =
    !speechStarted && !stoppedByUser && waitedMs < VOICE_MIN_SPEECH_WAIT_MS &&
        (error == SpeechRecognizer.ERROR_NO_MATCH ||
            error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
            error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY)

fun recognizerFailureUi(error: Int): VoiceFailureUi = when (error) {
    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> VoiceFailureUi.NO_SPEECH
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> VoiceFailureUi.NEEDS_PERMISSION
    else -> VoiceFailureUi.MIC_ERROR
}

/** For a result of Google's recognizer screen that carried no words. It reports silence as "cancelled". */
fun systemSpeechFailureUi(resultCode: Int): VoiceFailureUi = when (resultCode) {
    0, // Activity.RESULT_CANCELED
    -1, // Activity.RESULT_OK with no words
    RecognizerIntent.RESULT_NO_MATCH,
    RecognizerIntent.RESULT_AUDIO_ERROR -> VoiceFailureUi.NO_SPEECH
    else -> VoiceFailureUi.MIC_ERROR
}

/**
 * The diagnostics line for one attempt. It takes no audio and no words, so it cannot leak them:
 * [cueMs] is when the "Speak now" cue went out, [sttMs] how long the transcription took.
 */
fun voiceAttemptLine(
    path: VoicePath,
    micOpenMs: Long,
    speechDetected: Boolean?,
    error: String?,
    stats: CaptureStats? = null,
    cueMs: Long? = null,
    sttMs: Long? = null
): String {
    val speech = when (speechDetected) {
        true -> "y"
        false -> "n"
        null -> "unknown"
    }
    val capture = stats?.let {
        val audio = it.firstAudioMs?.let { ms -> " firstAudioMs=$ms" }.orEmpty()
        val speechMs = it.firstSpeechMs?.let { ms -> " firstSpeechMs=$ms" }.orEmpty()
        " route=${it.routedDeviceType ?: "unknown"} connectMs=${it.connectWaitMs} peakRms=${it.peakRms.toInt()}$audio$speechMs"
    }.orEmpty()
    val cue = cueMs?.let { " cueMs=$it" }.orEmpty()
    val stt = sttMs?.let { " sttMs=$it" }.orEmpty()
    return "path=${path.tag} micOpenMs=$micOpenMs speech=$speech err=${error ?: "none"}$capture$cue$stt"
}
