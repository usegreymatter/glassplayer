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
    /**
     * A player control we cannot carry out, or an unknown phrase said during playback. It gets a
     * hint and never a title lookup.
     */
    data object UnsupportedInPlayer : LocalVoiceCommand
}

object LocalVoiceCommandParser {

    private const val DEFAULT_SEEK_SEC = 15

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val TRAILING_PUNCT_REGEX = Regex("[.!?,;:]+$")
    private val ACTOR_LEADING_PHRASE_REGEX = Regex(
        """^(?:(?:all\s+)?(?:(?:movies|films|shows|tv\s+shows|series|titles)\s+(?:with|starring|featuring|directed\s+by|acted\s+by|by|from))|(?:filmography\s+(?:of|for))|(?:directed\s+by|starring|featuring|acted\s+by))\s+""",
        RegexOption.IGNORE_CASE
    )
    private val ACTOR_TRAILING_PHRASE_REGEX = Regex(
        """(?:'s|\u2019s)?\s+(?:best\s+|top\s+|all\s+)?(?:movies\s+and\s+shows|movies\s*&\s*shows|tv\s+shows|movies|films|shows|series|filmography)$""",
        RegexOption.IGNORE_CASE
    )
    private val WHAT_MOVIES_IS_IN_REGEX = Regex(
        """^what\s+(?:movies|films|shows|tv\s+shows|series)\s+(?:is|was|has|did)\s+(.+?)\s+(?:in|star\s+in|starred\s+in|direct|directed|make|made)$""",
        RegexOption.IGNORE_CASE
    )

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

    private val CONTROL_WORDS = setOf(
        "louder", "quieter", "softer", "volume", "mute", "unmute", "pause", "unpause", "resume",
        "stop", "continue", "skip", "rewind", "forward", "faster", "slower", "brighter", "darker",
        "subtitle", "subtitles", "caption", "captions"
    )

    // Words that can surround a control word without turning the phrase into a title
    private val CONTROL_FILLERS = setOf(
        "play", "it", "this", "that", "the", "a", "an", "please", "can", "could", "would", "you", "just",
        "make", "turn", "put", "set", "get", "give", "me", "my", "change", "switch", "enable", "disable",
        "show", "hide", "go", "jump", "up", "down", "on", "off", "back", "ahead", "fast", "again", "now",
        "bit", "little", "some", "more", "much", "too", "even", "way", "less", "lot", "slightly", "really",
        "so", "still", "very", "far", "tad", "notch", "kind", "sort", "movie", "video", "episode", "playback", "sound",
        "audio", "language", "closed", "intro", "credits", "recap", "part", "to", "in", "by", "for",
        "with", "of", "and", "is", "at", "percent", "second", "seconds", "minute", "minutes",
        "arabic", "english", "french", "spanish", "german", "italian", "japanese", "korean", "turkish",
        "hindi", "chinese"
    )

    private val ADJUSTMENT_PREFIXES = listOf("make it ", "turn it ", "turn up ", "turn down ")

    private val NON_WORD_REGEX = Regex("""[^a-z0-9\s-]""")

    /**
     * True when the whole utterance is a player control ("play it louder", "volume up"). A title that
     * merely contains a control word ("play Louder Than Bombs") is not, and neither is a scene jump.
     */
    fun isPlayerControlPhrase(transcript: String): Boolean {
        val words = transcript.lowercase().replace(NON_WORD_REGEX, " ").trim().split(WHITESPACE_REGEX)
        val phrase = words.joinToString(" ")
        if (phrase.startsWith("skip to ") || phrase.startsWith("jump to ")) return false
        return words.any { it in CONTROL_WORDS } && words.all {
            it in CONTROL_WORDS || it in CONTROL_FILLERS || it in NUMBER_WORDS || it.toIntOrNull() != null
        }
    }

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

        // A control we have no command for must not reach a title lookup, here or in the Smart Brain.
        // With nothing playing there is nothing to control, so "play Mute" stays a title request.
        val unknownControl = isInPlayer && isPlayerControlPhrase(norm)
        if (unknownControl || (isInPlayer && ADJUSTMENT_PREFIXES.any { norm.startsWith(it) })) {
            return LocalVoiceCommand.UnsupportedInPlayer
        }

        // 3. Free Tier 1 mode (no OpenAI key): play/watch -> PlayTitle (unless actor filmography query), anything else -> SearchQuery
        if (!hasOpenAiKey) {
            // Guessing a search here would close the player on a misheard or unknown command
            if (isInPlayer && !asksToLeavePlayer(norm, trimmedOriginal)) {
                return LocalVoiceCommand.UnsupportedInPlayer
            }
            val playPrefix = when {
                norm.startsWith("play ") -> 5
                norm.startsWith("watch ") -> 6
                else -> 0
            }
            if (playPrefix > 0) {
                val stripped = trimmedOriginal.drop(playPrefix).trim()
                if (stripped.isNotEmpty()) {
                    if (isActorFilmographyQuery(stripped)) {
                        val parsed = com.glassplayer.tv.hub.data.TmdbClient.parsePersonQuery(stripped)
                        val queryOut = if (parsed.minYear != null || parsed.maxYear != null || parsed.mediaTypeFilter != null) {
                            stripped
                        } else {
                            parsed.personName.ifEmpty { stripped }
                        }
                        return LocalVoiceCommand.SearchQuery(queryOut)
                    }
                    // "watch horror movies" is a browse request, not a title to play.
                    // A genre keeps the whole phrase so search can apply its media type and years.
                    com.glassplayer.tv.hub.data.TmdbClient.parsePersonQuery(stripped).titleSearchQuery?.let {
                        val isGenre = com.glassplayer.tv.hub.data.parseGenreBrowse(stripped) != null
                        return LocalVoiceCommand.SearchQuery(if (isGenre) stripped else it)
                    }
                    return LocalVoiceCommand.PlayTitle(stripped)
                }
            }
            val parsed = com.glassplayer.tv.hub.data.TmdbClient.parsePersonQuery(trimmedOriginal)
            if (parsed.isExplicitPersonIntent) {
                val queryOut = if (parsed.minYear != null || parsed.maxYear != null || parsed.mediaTypeFilter != null) {
                    trimmedOriginal
                } else {
                    parsed.personName.ifEmpty { trimmedOriginal }
                }
                return LocalVoiceCommand.SearchQuery(queryOut)
            }
            val cleaned = extractSearchQuery(trimmedOriginal)
            return LocalVoiceCommand.SearchQuery(cleaned.ifEmpty { trimmedOriginal })
        }

        // 4. OpenAI key is configured and not an instant local command -> hand off to Smart AI pipeline
        return null
    }

    private val LEAVE_PLAYER_PREFIXES = listOf("play ", "watch ", "search ", "find ", "look up ")

    private fun asksToLeavePlayer(norm: String, original: String): Boolean =
        LEAVE_PLAYER_PREFIXES.any { norm.startsWith(it) } ||
            com.glassplayer.tv.hub.data.TmdbClient.parsePersonQuery(original).isExplicitPersonIntent ||
            com.glassplayer.tv.hub.data.parseGenreBrowse(extractSearchQuery(original)) != null

    /**
     * Returns `true` when [raw] uses explicit actor/director filmography phrasing
     * (e.g. `"movies with Tom Cruise"`, `"films starring Cillian Murphy"`, `"Tom Cruise movies"`).
     */
    fun isActorFilmographyQuery(raw: String): Boolean =
        com.glassplayer.tv.hub.data.TmdbClient.hasPersonIntentPhrasing(raw)

    /**
     * Strips trailing punctuation, common voice search/play prefixes ("play ", "watch ",
     * "search for ", "search ", "find me ", "find ", "show me ", "give me ", "look up "),
     * and actor/director filmography phrasing ("movies with Tom Cruise" -> "Tom Cruise",
     * "films starring Cillian Murphy" -> "Cillian Murphy", "Tom Cruise movies" -> "Tom Cruise",
     * "directed by Christopher Nolan" -> "Christopher Nolan") so raw spoken transcripts always
     * map cleanly to a movie, show, or actor filmography search query.
     */
    fun extractSearchQuery(transcript: String): String {
        val trimmedOriginal = transcript.trim().replace(TRAILING_PUNCT_REGEX, "").trim()
        if (trimmedOriginal.isEmpty()) return ""
        val collapsedOriginal = trimmedOriginal.replace(WHITESPACE_REGEX, " ")
        val norm = collapsedOriginal.lowercase()
        val prefixLen = when {
            norm.startsWith("search for ") -> 11
            norm.startsWith("search ") -> 7
            norm.startsWith("find me ") -> 8
            norm.startsWith("find ") -> 5
            norm.startsWith("show me ") -> 8
            norm.startsWith("give me ") -> 8
            norm.startsWith("look up ") -> 8
            norm.startsWith("list ") -> 5
            norm.startsWith("play ") -> 5
            norm.startsWith("watch ") -> 6
            else -> 0
        }
        val afterPrefix = if (prefixLen > 0) {
            collapsedOriginal.drop(prefixLen).trim().ifEmpty { collapsedOriginal }
        } else {
            collapsedOriginal
        }

        val normalizedSpaces = afterPrefix.trim()
        // Stripping "movies"/"shows" or years from a genre request would lose the filters.
        if (com.glassplayer.tv.hub.data.parseGenreBrowse(normalizedSpaces) != null) return normalizedSpaces
        WHAT_MOVIES_IS_IN_REGEX.matchEntire(normalizedSpaces)?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { return it }

        val afterActorPrefix = ACTOR_LEADING_PHRASE_REGEX.replaceFirst(normalizedSpaces, "").trim()
            .ifEmpty { normalizedSpaces }
        val afterActorSuffix = ACTOR_TRAILING_PHRASE_REGEX.replaceFirst(afterActorPrefix, "").trim()
            .ifEmpty { afterActorPrefix }
        return afterActorSuffix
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
