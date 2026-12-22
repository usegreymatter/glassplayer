package com.glassplayer.tv.hub.voice

/**
 * Wording the voice controller shows on screen. The defaults are English (JVM tests); the app supplies resource-backed
 * values, read each time so a language change applies.
 */
data class VoiceWords(
    val noCandidates: String = "No active disambiguation candidates",
    val badChoice: String = "That choice isn't there. Try another.",
    val heardNothing: String = "I didn't hear anything. Try again.",
    val controlHint: String = VoiceSessionController.CONTROL_HINT,
    val requestFailed: (Throwable) -> String = { it.message ?: "Voice didn't work. Try again." },
    val notFound: (String) -> String = { "I couldn't find \"$it\". Try another title." },
    val whatToPlay: String = "What movie or show would you like to play?",
    val whichOne: (Int) -> String = { "Which one did you mean? Say the year or 1 to $it." },
    val sceneNeedsMovie: String = "Play a movie first, or say the movie title and the scene together.",
    val recapWhich: String = "Which show or movie would you like a spoiler-free recap for?",
    val recapFailed: (String) -> String = { "I couldn't make a recap for \"$it\". Try again soon." },
    val askNeedsMovie: String = "Play a movie or show first to ask about what's happened so far.",
    val answerFailed: (String) -> String = { "I couldn't answer that about \"$it\". Try asking again." },
    val replayNeedsVideo: String = "Play a video first so I can rewind and show what they just said.",
    val animated: String = "Animated",
    val multipleMatches: (String, List<String>) -> String = { query, labels ->
        "Multiple matches for \"$query\": ${labels.joinToString(" or ")}?"
    },
    val playThis: (String) -> String = { "Play \"$it\"?" }
)
