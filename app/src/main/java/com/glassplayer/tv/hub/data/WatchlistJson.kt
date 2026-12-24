package com.glassplayer.tv.hub.data

import java.io.File

/**
 * The watchlist file of [WatchProgressStore]: its JSON shape and its writer. The store supplies the string
 * escaping and the parsed JSON value, so this file shares its one serializer.
 */
internal object WatchlistJson {
    fun encode(items: List<WatchlistItem>, str: (String?) -> String): String =
        items.joinToString(",", "[", "]") { w ->
            buildString {
                append("{\"tmdbId\":").append(w.tmdbId)
                append(",\"mediaType\":").append(str(w.mediaType))
                append(",\"title\":").append(str(w.title))
                append(",\"posterPath\":").append(str(w.posterPath))
                append(",\"year\":").append(str(w.year))
                append(",\"addedAt\":").append(w.addedAt)
                // In the same object as the title, so a title is never saved without its mark.
                if (w.localOnly) append(",\"localOnly\":true")
                append('}')
            }
        }

    fun decode(root: Any?): List<WatchlistItem> = (root as? List<*>).orEmpty().mapNotNull { elem ->
        val map = elem as? Map<*, *> ?: return@mapNotNull null
        val tmdbId = (map["tmdbId"] as? Number)?.toInt() ?: return@mapNotNull null
        val mediaType = map["mediaType"] as? String ?: "movie"
        val title = map["title"] as? String ?: return@mapNotNull null
        WatchlistItem(
            tmdbId = tmdbId,
            mediaType = mediaType,
            title = title,
            posterPath = map["posterPath"] as? String,
            year = map["year"] as? String,
            addedAt = (map["addedAt"] as? Number)?.toLong() ?: 0L,
            localOnly = (map["localOnly"] as? Boolean) ?: false
        )
    }

    /**
     * Temporary file, then rename. There is deliberately no direct overwrite: a failure leaves the old file
     * whole and returns false.
     */
    fun write(target: File, content: String): Boolean {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        val saved = runCatching {
            target.parentFile?.mkdirs()
            tmp.writeText(content, Charsets.UTF_8)
            tmp.renameTo(target)
        }.getOrDefault(false)
        if (!saved) tmp.delete()
        return saved
    }
}
