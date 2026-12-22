package com.glassplayer.tv.hub.voice

private val PLAY_LEAD_INS = listOf(
    "please", "hey", "can you", "could you", "i want to", "i'd like to", "let's",
    "\u0627\u0628\u064a", "\u0623\u0628\u064a"
).map { it.split(" ") }

private val PLAY_VERBS = listOf("play", "watch", "put on", "start", "resume", "\u0634\u063a\u0644", "\u0634\u063a\u0651\u0644")
    .map { it.split(" ") }

/** Punctuation a recognizer sticks to a word ("Hey, play Dune"); an apostrophe inside a word is kept. */
private val WORD_EDGE_PUNCTUATION = ".,!?;:-\"'()\u2026\u060c\u061f\u061b\u201c\u201d\u2018\u2019\u00ab\u00bb\u2068\u2069".toCharArray()

/**
 * Whether an utterance actually asks for playback. A bare title ("Arrival"), a question ("what should I watch")
 * or a title that merely contains the word ("The Play That Goes Wrong") never plays on its own.
 */
internal fun asksToPlay(transcript: String): Boolean {
    var words = transcript.split(Regex("\\s+"))
        .map { it.trim(*WORD_EDGE_PUNCTUATION).replace('\u2019', '\'').lowercase() }
        .filter { it.isNotEmpty() }
    while (true) {
        val lead = PLAY_LEAD_INS.firstOrNull { words.take(it.size) == it } ?: break
        words = words.drop(lead.size)
    }
    return PLAY_VERBS.any { words.take(it.size) == it }
}
