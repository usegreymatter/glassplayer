package com.glassplayer.tv.hub.voice

import java.io.IOException
import kotlinx.coroutines.CancellationException

// Result of one OpenAI speech-to-text attempt, after applying the recognizer fallback policy.
sealed interface SttOutcome {
    data class Transcript(val text: String) : SttOutcome

    // OpenAI is unreachable or refusing the key/quota: hand over to the Google TV recognizer.
    data class UseSystemRecognizer(val cause: Throwable) : SttOutcome

    // A problem another recognizer would not fix (e.g. bad recording): just report it.
    data class Failed(val cause: Throwable) : SttOutcome
}

fun shouldFallbackToSystemRecognizer(error: Throwable): Boolean = when (error) {
    is CancellationException -> false
    // Must precede IOException: OpenAiApiException is itself an IOException.
    is OpenAiVoiceClient.OpenAiApiException ->
        error.statusCode == 401 || error.statusCode == 403 || error.statusCode == 429 ||
            error.statusCode in 500..599
    is IOException -> true // offline, DNS, reset, call timeout
    else -> false
}

// Runs [transcribe]; cancellation always propagates so a dismissed session stays dismissed.
suspend fun runSpeechToText(transcribe: suspend () -> String): SttOutcome =
    try {
        SttOutcome.Transcript(transcribe())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        if (shouldFallbackToSystemRecognizer(t)) SttOutcome.UseSystemRecognizer(t) else SttOutcome.Failed(t)
    }

// Remembers, for this session, an API key OpenAI refused, so nothing more is sent with it. A
// different key is usable again without any reset.

// One transcription with [key]; a refusal is recorded against that same key, even if the stored one
// changed while the request was running.
suspend fun transcribeWithKey(
    key: String,
    rejection: OpenAiKeyRejection,
    transcribe: suspend (key: String) -> String
): SttOutcome = runSpeechToText { transcribe(key) }.also {
    if (it is SttOutcome.UseSystemRecognizer) rejection.record(key, it.cause)
}

class OpenAiKeyRejection {
    private var rejectedKey: String? = null

    fun record(key: String?, error: Throwable) {
        if (error is OpenAiVoiceClient.OpenAiApiException && error.statusCode in listOf(401, 403)) {
            rejectedKey = key
        }
    }

    fun isUsable(key: String?): Boolean = !key.isNullOrBlank() && key != rejectedKey
}
