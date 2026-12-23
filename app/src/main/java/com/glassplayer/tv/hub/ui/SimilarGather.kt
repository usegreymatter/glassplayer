package com.glassplayer.tv.hub.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Merges the reference title's (recommendations, similar) with hits for the first 8
 * [curatedTitles], de-duplicated by [id].
 *
 * The reference lookup and the curated lookups run concurrently; merge order is fixed
 * (recommendations, then similar, then curated in [curatedTitles] order) regardless of
 * completion order. Failures (including timeouts) skip the affected item, but
 * [CancellationException] is always rethrown.
 */
internal suspend fun <M : Any> gatherSimilar(
    reference: suspend () -> Pair<List<M>, List<M>>?,
    curatedTitles: List<String>,
    lookup: suspend (String) -> M?,
    id: (M) -> Int
): List<M> = coroutineScope {
    val titles = curatedTitles.take(8)
    val referenceDeferred = async {
        try {
            reference()
        } catch (e: TimeoutCancellationException) {
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
    val curatedHits = titles.map { title ->
        async(Dispatchers.IO) {
            try {
                lookup(title)
            } catch (e: TimeoutCancellationException) {
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
    }.awaitAll()
    val related = referenceDeferred.await()
    val collected = LinkedHashMap<Int, M>()
    if (related != null) {
        val (recommendations, similar) = related
        recommendations.forEach { collected[id(it)] = it }
        similar.forEach { collected.putIfAbsent(id(it), it) }
    }
    curatedHits.filterNotNull().forEach { hit ->
        collected.putIfAbsent(id(hit), hit)
    }
    collected.values.toList()
}
