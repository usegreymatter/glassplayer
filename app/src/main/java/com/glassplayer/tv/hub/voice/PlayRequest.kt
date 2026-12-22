package com.glassplayer.tv.hub.voice

/**
 * Whether an utterance actually asks for playback. A bare title ("Arrival"), a question ("what should I watch")
 * or a title that merely contains the word ("The Play That Goes Wrong") never plays on its own.
 */
internal fun asksToPlay(transcript: String): Boolean {
    val clean = transcript.trim()
    if (clean.isEmpty()) return false
    val body = clean
        .replace(Regex("[.,!?;:\"'()\\[\\]…]+$"), "")
        .trim()
        .lowercase()
        .replace(Regex("[\\s_]+"), " ")
        .replace(Regex("^[\\s\\p{Cntrl}]+"), "")
    if (body.isEmpty()) return false
    val withoutLeadIn = body.replace(
        Regex("^(?:please|hey|can you|could you|i want to|i'd like to|let's|ابي|أبي)\\s+"),
        ""
    ).trim()
    val verbs = listOf("play", "watch", "put on", "start", "resume", "شغل", "شغّل")
    return verbs.any { verb ->
        withoutLeadIn.startsWith(verb) &&
            (withoutLeadIn.length == verb.length || withoutLeadIn[verb.length] == ' ')
    }
}
