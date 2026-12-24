package com.glassplayer.tv.hub.data

/**
 * Titles a Kids viewer removed from the default profile's list. Such a removal never reaches Trakt, so
 * without a marker the next sync would bring the title back. The markers are extra entries in the
 * watchlist file, so one rename saves the list and the markers together. They carry no tmdbId, so
 * [WatchlistJson.decode] (also in older versions) skips them. Guarded by the lock of [WatchProgressStore].
 */
internal class WatchlistRemovals {
    private val keys = LinkedHashSet<String>()

    operator fun contains(key: String): Boolean = key in keys

    fun snapshot(): Set<String> = keys.toSet()

    fun restore(before: Set<String>) {
        keys.clear()
        keys.addAll(before)
    }

    /** Only a movie or a show with an id can come back from Trakt; nothing else is marked. */
    fun mark(key: String) {
        if (SYNCABLE.matches(key)) keys.add(key)
    }

    fun unmark(key: String) {
        keys.remove(key)
    }

    fun clear() = keys.clear()

    /** [root] is the parsed watchlist file. A file without markers means none. */
    fun load(root: Any?) {
        restore((root as? List<*>).orEmpty()
            .mapNotNull { (it as? Map<*, *>)?.get(FIELD) as? String }
            .filter { SYNCABLE.matches(it) }
            .toSet())
    }

    /** [list] is the encoded JSON array of titles. */
    fun appendTo(list: String): String {
        if (keys.isEmpty()) return list
        val marks = keys.joinToString(",") { "{\"$FIELD\":\"$it\"}" }
        val titles = list.removeSuffix("]")
        return if (titles == "[") "[$marks]" else "$titles,$marks]"
    }

    private companion object {
        const val FIELD = "removedHere"
        val SYNCABLE = Regex("(movie|tv):[1-9]\\d*")
    }
}
