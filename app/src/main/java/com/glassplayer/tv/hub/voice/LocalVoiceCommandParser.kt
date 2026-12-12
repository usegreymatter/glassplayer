package com.glassplayer.tv.hub.voice

/**
 * Instant, zero-latency local voice commands parsed on-device (<5ms, zero API calls).
 *
 * - Playback & navigation commands always run locally (even when an OpenAI key is configured).
 * - When no OpenAI key is configured (Free Tier 1), `play <title>` / `watch <title>` routes to
 *   [PlayTitle] and any other spoken phrase routes to [SearchQuery].
 */
sealed interface LocalVoiceCommand {
    data object Pause : LocalVoiceCommand
    data object Resume : LocalVoiceCommand
    data class SeekRelative(val deltaSec: Int) : LocalVoiceCommand
    data class SetSubtitles(val enabled: Boolean) : LocalVoiceCommand
    data object WhatDidTheySay : LocalVoiceCommand
    data class SetNightMode(val enabled: Boolean) : LocalVoiceCommand
    data object OpenHome : LocalVoiceCommand
    data object OpenLibrary : LocalVoiceCommand
    data object OpenSettings : LocalVoiceCommand
    data object OpenSearch : LocalVoiceCommand
    data class PlayTitle(val query: String) : LocalVoiceCommand
    data class SearchQuery(val query: String) : LocalVoiceCommand
}

object LocalVoiceCommandParser {

    private const val DEFAULT_SEEK_SEC = 15

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val TRAILING_PUNCT_REGEX = Regex("[.!?,;:]+$")

    private val NUMBER_WORDS: Map<String, Int> = mapOf(
        "a" to 1,
        "an" to 1,
        "one" to 1,
        "two" to 2,
        "three" to 3,
        "four" to 4,
        "five" to 5,
        "six" to 6,
        "seven" to 7,
        "eight" to 8,
        "nine" to 9,
        "ten" to 10,
        "fifteen" to 15,
        "twenty" to 20,
        "thirty" to 30,
        "forty" to 40,
        "forty-five" to 45,
        "forty five" to 45,
        "fifty" to 50,
        "sixty" to 60,
        "ninety" to 90
    )

    private val SEEK_BACKWARD_PREFIXES = listOf(
        "rewind",
        "go back",
        "skip back",
        "skip backward",
        "skip backwards",
        "jump back"
    )

    private val SEEK_FORWARD_PREFIXES = listOf(
        "fast forward",
        "skip forward",
        "skip ahead",
        "jump forward",
        "jump ahead",
        "go forward"
    )

    fun parse(
        transcript: String,
        isInPlayer: Boolean,
        hasOpenAiKey: Boolean
    ): LocalVoiceCommand? {
        val trimmedOriginal = transcript.trim().replace(TRAILING_PUNCT_REGEX, "").trim()
        if (trimmedOriginal.isEmpty()) return null

        val norm = trimmedOriginal
            .lowercase()
            .replace(WHITESPACE_REGEX, " ")

        // 1. Instant playback commands (only when actively in the player, regardless of OpenAI key)
        if (isInPlayer) {
            when (norm) {
                "pause", "pause movie", "pause video", "pause playback", "stop", "stop playback" ->
                    return LocalVoiceCommand.Pause

                "resume", "resume movie", "resume playback", "unpause", "continue", "continue playing", "play" ->
                    return LocalVoiceCommand.Resume

                "subtitles on", "turn on subtitles", "turn subtitles on", "enable subtitles",
                "show subtitles", "captions on", "turn on captions", "turn captions on",
                "closed captions on" ->
                    return LocalVoiceCommand.SetSubtitles(true)

                "subtitles off", "turn off subtitles", "turn subtitles off", "disable subtitles",
                "hide subtitles", "no subtitles", "captions off", "turn off captions",
                "turn captions off", "closed captions off" ->
                    return LocalVoiceCommand.SetSubtitles(false)

                "what did they say", "what did he say", "what did she say", "what did they just say",
                "say that again", "missed that", "i missed that", "repeat that" ->
                    return LocalVoiceCommand.WhatDidTheySay

                "night mode on", "turn on night mode", "turn night mode on", "enable night mode" ->
                    return LocalVoiceCommand.SetNightMode(true)

                "night mode off", "turn off night mode", "turn night mode off", "disable night mode" ->
                    return LocalVoiceCommand.SetNightMode(false)
            }

            parseSeekRelative(norm)?.let { return it }
        }

        // 2. Instant navigation commands (always handled locally, regardless of OpenAI key)
        when (norm) {
            "go home", "open home", "home screen" ->
                return LocalVoiceCommand.OpenHome

            "open library", "go to library", "my library", "watchlist", "my watchlist", "open watchlist" ->
                return LocalVoiceCommand.OpenLibrary

            "open settings", "go to settings", "settings" ->
                return LocalVoiceCommand.OpenSettings

            "open search", "go to search" ->
                return LocalVoiceCommand.OpenSearch
        }

        // 3. Free Tier 1 mode (no OpenAI key): play/watch -> PlayTitle, anything else -> SearchQuery
        if (!hasOpenAiKey) {
            val playPrefix = when {
                norm.startsWith("play ") -> 5
                norm.startsWith("watch ") -> 6
                else -> 0
            }
            if (playPrefix > 0) {
                val stripped = trimmedOriginal.drop(playPrefix).trim()
                if (stripped.isNotEmpty()) {
                    return LocalVoiceCommand.PlayTitle(stripped)
                }
            }
            val cleaned = extractSearchQuery(trimmedOriginal)
            return LocalVoiceCommand.SearchQuery(cleaned.ifEmpty { trimmedOriginal })
        }

        // 4. OpenAI key is configured and not an instant local command -> hand off to Smart AI pipeline
        return null
    }

    /**
     * Strips trailing punctuation and common voice search/play prefixes ("play ", "watch ",
     * "search for ", "search ", "find me ", "find ", "show me ", "look up ") so raw spoken
     * transcripts always map cleanly to a movie or show search query.
     */
    fun extractSearchQuery(transcript: String): String {
        val trimmedOriginal = transcript.trim().replace(TRAILING_PUNCT_REGEX, "").trim()
        if (trimmedOriginal.isEmpty()) return ""
        val norm = trimmedOriginal.lowercase().replace(WHITESPACE_REGEX, " ")
        val prefixLen = when {
            norm.startsWith("search for ") -> 11
            norm.startsWith("search ") -> 7
            norm.startsWith("find me ") -> 8
            norm.startsWith("find ") -> 5
            norm.startsWith("show me ") -> 8
            norm.startsWith("look up ") -> 8
            norm.startsWith("play ") -> 5
            norm.startsWith("watch ") -> 6
            else -> 0
        }
        return if (prefixLen > 0) {
            trimmedOriginal.drop(prefixLen).trim().ifEmpty { trimmedOriginal }
        } else {
            trimmedOriginal
        }
    }

    private fun parseSeekRelative(norm: String): LocalVoiceCommand.SeekRelative? {
        for (prefix in SEEK_BACKWARD_PREFIXES) {
            if (norm == prefix) {
                return LocalVoiceCommand.SeekRelative(-DEFAULT_SEEK_SEC)
            }
            if (norm.startsWith("$prefix ")) {
                val seconds = parseDurationSeconds(norm.removePrefix("$prefix ")) ?: return null
                return LocalVoiceCommand.SeekRelative(-seconds)
            }
        }
        for (prefix in SEEK_FORWARD_PREFIXES) {
            if (norm == prefix) {
                return LocalVoiceCommand.SeekRelative(DEFAULT_SEEK_SEC)
            }
            if (norm.startsWith("$prefix ")) {
                val seconds = parseDurationSeconds(norm.removePrefix("$prefix ")) ?: return null
                return LocalVoiceCommand.SeekRelative(seconds)
            }
        }
        return null
    }

    private fun parseDurationSeconds(rest: String): Int? {
        val cleaned = rest.trim().removePrefix("by ").trim()
        if (cleaned.isEmpty()) return DEFAULT_SEEK_SEC

        val tokens = cleaned.split(' ')
        var value: Int? = null
        var unitStartIdx = 0

        // Try two-word number first (e.g. "forty five")
        if (tokens.size >= 2) {
            val twoWord = "${tokens[0]} ${tokens[1]}"
            NUMBER_WORDS[twoWord]?.let {
                value = it
                unitStartIdx = 2
            }
        }
        if (value == null) {
            val first = tokens[0]
            value = first.toIntOrNull() ?: NUMBER_WORDS[first]
            if (value != null) {
                unitStartIdx = 1
            }
        }

        val unitToken = tokens.getOrNull(unitStartIdx)
        val isMinutes = unitToken != null && (
            unitToken == "m" || unitToken == "min" || unitToken == "mins" ||
                unitToken == "minute" || unitToken == "minutes"
            )
        val isSeconds = unitToken == null ||
            unitToken == "s" || unitToken == "sec" || unitToken == "secs" ||
            unitToken == "second" || unitToken == "seconds"

        if (!isMinutes && !isSeconds) return null

        val rawAmount = value ?: if (isMinutes) 1 else DEFAULT_SEEK_SEC
        if (rawAmount <= 0) return null
        return if (isMinutes) rawAmount * 60 else rawAmount
    }
}
