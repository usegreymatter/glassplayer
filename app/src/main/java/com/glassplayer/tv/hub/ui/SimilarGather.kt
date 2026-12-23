package com.glassplayer.tv.hub.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Merges the reference title's (recommendations, similar) with hits for the first 8
 * [curatedTitles], de-duplicated by [id].
 */
internal suspend fun <M : Any> gatherSimilar(
    reference: suspend () -> Pair<List<M>, List<M>>?,
    curatedTitles: List<String>,
    lookup: suspend (String) -> M?,
    id: (M) -> Int
): List<M> {
    val collected = LinkedHashMap<Int, M>()
    val related = runCatching { reference() }.getOrNull()
    if (related != null) {
        val (recommendations, similar) = related
        recommendations.forEach { collected[id(it)] = it }
        similar.forEach { collected.putIfAbsent(id(it), it) }
    }
    val curatedHits = coroutineScope {
        curatedTitles.take(8).map { title ->
            async(Dispatchers.IO) {
                runCatching { lookup(title) }.getOrNull()
            }
        }.awaitAll()
    }
    curatedHits.filterNotNull().forEach { hit ->
        collected.putIfAbsent(id(hit), hit)
    }
    return collected.values.toList()
}
