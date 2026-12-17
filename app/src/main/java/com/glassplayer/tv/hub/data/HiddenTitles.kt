package com.glassplayer.tv.hub.data

/**
 * Maps hidden keys ("movie:123" / "tv_45") back to display titles so the AI recommender
 * can be told what NOT to suggest (the post-filter alone lets look-alikes through).
 */
internal object HiddenTitles {

    private fun keysOf(type: String, id: Int): List<String> {
        val t = type.lowercase()
        return listOf("$t:$id", "${t}_$id")
    }

    /**
     * @param sources every known (mediaType, tmdbId, title) triple: progress, watchlist, home rows.
     * @return distinct non-blank titles whose key is in [hidden], capped at [limit].
     */
    fun resolve(
        hidden: Set<String>,
        sources: List<Triple<String, Int, String>>,
        limit: Int = 30
    ): List<String> {
        if (hidden.isEmpty()) return emptyList()
        return sources.asSequence()
            .filter { (type, id, title) -> title.isNotBlank() && keysOf(type, id).any { it in hidden } }
            .map { it.third.trim() }
            .distinct()
            .take(limit)
            .toList()
    }
}
