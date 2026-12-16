package com.glassplayer.tv.hub.data

// Pure helpers for TmdbClient.parsePersonQuery: "<subject> movies" disambiguation and decades.

private val SUBJECT_QUALIFIER_REGEX = Regex(
    """^(?:(?:the|a|some|any|all|best|top|other|more|recent|latest|new|newest|good|great|classic|popular)(?:\s+|$))+""",
    RegexOption.IGNORE_CASE
)

// Any one of these words means "<subject> movies" is a genre/category browse, not a filmography.
private val CATEGORY_WORDS = setOf(
    "action", "adventure", "animated", "animation", "anime", "comedy", "comedies", "crime",
    "documentary", "drama", "family", "fantasy", "horror", "mystery", "romance", "romantic",
    "romcom", "sci", "scifi", "thriller", "war", "western", "musical", "superhero", "zombie",
    "vampire", "christmas", "halloween", "kids", "funny", "scary",
    "american", "arabic", "british", "bollywood", "foreign", "french", "indian", "japanese",
    "korean", "spanish", "turkish",
    "oscar", "award", "netflix", "disney", "marvel", "pixar", "hbo", "dc", "trending"
)

// Offline there is no way to tell "Harry Potter" from a person's name, so popular franchises
// are listed. A miss only means the old behaviour (treated as a person).
private val FRANCHISES = setOf(
    "alien", "avatar", "avengers", "batman", "captain america", "conjuring", "deadpool",
    "despicable me", "dune", "fast and furious", "fast and the furious", "fast & furious",
    "frozen", "godzilla", "harry potter", "hobbit", "hunger games", "indiana jones", "iron man",
    "james bond", "john wick", "joker", "jurassic park", "jurassic world", "kung fu panda",
    "lord of the rings", "matrix", "minions", "mission impossible", "pirates of the caribbean",
    "predator", "rambo", "rocky", "scream", "shrek", "spider man", "spiderman", "star trek",
    "star wars", "superman", "terminator", "thor", "toy story", "transformers", "twilight",
    "wonder woman", "x men"
)

/**
 * Returns the title-search text when [subject] (the words before "movies"/"shows") is a franchise,
 * genre or category rather than a person; `null` when it should be treated as a person's name.
 */
internal fun nonPersonSubject(subject: String): String? {
    val stripped = SUBJECT_QUALIFIER_REGEX.replaceFirst(subject.trim(), "").trim()
    if (stripped.isEmpty()) return subject.trim()
    val key = stripped.lowercase()
        .replace(Regex("""[^a-z0-9&]+"""), " ")
        .trim()
    val isCategory = key in FRANCHISES || key.split(' ').any { it in CATEGORY_WORDS }
    return if (isCategory) stripped else null
}

internal data class DecadeMatch(val minYear: Int, val maxYear: Int, val label: String, val range: IntRange)

// "90s", "'90s", "1990s", "nineties", "early 2000s", optionally led by from/in/of/during + the.
// A following singular "show" is excluded so the title "That 70s Show" survives.
private val DECADE_REGEX = Regex(
    """(?<![a-z0-9])(?:(?:from|in|of|during)\s+)?(?:the\s+)?(?:(early|mid|late)[\s-]+)?""" +
        """(?:((?:19|20)\d0)['’]?s|['’]?([0-9]0)['’]?s|(thirties|forties|fifties|sixties|seventies|eighties|nineties))""" +
        """(?![a-z0-9])(?!\s+show\b)""",
    RegexOption.IGNORE_CASE
)

private val DECADE_WORDS = mapOf(
    "thirties" to 1930, "forties" to 1940, "fifties" to 1950, "sixties" to 1960,
    "seventies" to 1970, "eighties" to 1980, "nineties" to 1990
)

internal fun findDecade(text: String, currentYear: Int): DecadeMatch? {
    val match = DECADE_REGEX.find(text) ?: return null
    val (part, fullYear, shortYear, word) = match.destructured
    val start = when {
        fullYear.isNotEmpty() -> fullYear.toInt()
        shortYear.isNotEmpty() -> {
            val inThisCentury = 2000 + shortYear.toInt()
            if (inThisCentury <= currentYear) inThisCentury else inThisCentury - 100
        }
        else -> DECADE_WORDS.getValue(word.lowercase())
    }
    val (from, to) = when (part.lowercase()) {
        "early" -> start to start + 3
        "mid" -> start + 4 to start + 6
        "late" -> start + 7 to start + 9
        else -> start to start + 9
    }
    val prefix = part.lowercase().replaceFirstChar { it.uppercase() }
    return DecadeMatch(from, to, "$prefix ${start}s".trim(), match.range)
}
