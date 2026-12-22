package com.glassplayer.tv.hub.voice

/**
 * Whether an utterance actually asks for playback. A bare title ("Arrival"), a question ("what should I watch")
 * or a title that merely contains the word ("The Play That Goes Wrong") never plays on its own.
 */
private val PLAY_LEAD_INS = listOf(
    "please", "hey", "can you", "could you", "i want to", "i'd like to", "i would like to", "lets", "let's",
    "\u0627\u0628\u064a", "\u0623\u0628\u064a"
)

private val PLAY_VERBS = listOf("play", "watch", "put on", "start", "resume", "\u0634\u063a\u0644", "\u0634\u063a\u0651\u0644")

private fun playWordEnd(text: String, from: Int): Boolean =
    from >= text.length || text[from] == ' ' || text[from] == ',' || text[from] == '.' ||
        text[from] == '!' || text[from] == '?' || text[from] == ':' || text[from] == ';' ||
        text[from] == '\u2068' || text[from] == '\u2069'

/**
 * Whether an utterance actually asks for playback. A bare title ("Arrival"), a question ("what should I watch")
 * or a title that merely contains the word ("The Play That Goes Wrong") never plays on its own.
 */
internal fun asksToPlay(transcript: String): Boolean {
    var words = transcript.trim()
        .trimEnd('.', '?', '!', ',')
        .trim()
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
        .map { it.lowercase() }
    if (words.isEmpty()) return false
    while (words.isNotEmpty() && PLAY_LEAD_INS.any { lead -> lead.split(" ") == words.take(lead.split(" ").size) }) {
        words = words.drop(PLAY_LEAD_INS.first { lead -> lead.split(" ") == words.take(lead.split(" ").size) }.split(" ").size)
    }
    if (words.isEmpty()) return false
    val verb = PLAY_VERBS.firstOrNull { candidate -> candidate.split(" ") == words.take(candidate.split(" ").size) } ?: return false
    val rest = words.drop(verb.split(" ").size)
    if (rest.isEmpty()) return false
    val body = rest.joinToString(" ")
    return body.isNotEmpty() && playWordEnd(body, 0)
}
