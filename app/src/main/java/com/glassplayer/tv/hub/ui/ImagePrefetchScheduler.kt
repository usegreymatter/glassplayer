package com.glassplayer.tv.hub.ui

/** Handle for one in-flight prefetch (Coil `Disposable` adapts to this). */
interface PrefetchHandle {
    val isActive: Boolean
    fun cancel()
}

/**
 * Bounded image-prefetch policy, free of Android/Coil types so it is unit-testable.
 *
 * - at most [maxInFlight] requests are active; a new one evicts (cancels) the oldest active one,
 *   so a fast D-pad scroll never queues a backlog of stale downloads;
 * - [replace] cancels every active request that is not in the new wanted list (row change);
 * - a URL that is already active is never enqueued twice.
 */
class ImagePrefetchScheduler(private val maxInFlight: Int) {
    private val active = LinkedHashMap<String, PrefetchHandle>()

    init {
        require(maxInFlight > 0)
    }

    @Synchronized
    fun submit(url: String?, enqueue: (String) -> PrefetchHandle) {
        val u = url?.takeIf { it.isNotBlank() } ?: return
        prune()
        if (active.containsKey(u)) return
        while (active.size >= maxInFlight) {
            val oldest = active.entries.first()
            oldest.value.cancel()
            active.remove(oldest.key)
        }
        active[u] = enqueue(u)
    }

    /** Keep only [urls] (first [maxInFlight] distinct ones, in order); cancel everything else. */
    @Synchronized
    fun replace(urls: List<String?>, enqueue: (String) -> PrefetchHandle) {
        val wanted = urls.mapNotNull { it?.takeIf { s -> s.isNotBlank() } }.distinct().take(maxInFlight)
        val it = active.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key !in wanted) {
                e.value.cancel()
                it.remove()
            }
        }
        prune()
        wanted.forEach { u -> if (!active.containsKey(u)) active[u] = enqueue(u) }
    }

    @Synchronized
    fun cancelAll() {
        active.values.forEach { it.cancel() }
        active.clear()
    }

    @Synchronized
    fun activeCount(): Int {
        prune()
        return active.size
    }

    private fun prune() {
        val it = active.entries.iterator()
        while (it.hasNext()) if (!it.next().value.isActive) it.remove()
    }
}

/** Which neighbours of a focused deck/row are worth warming. */
object PrefetchPlan {
    /** Indices of decks adjacent to [activeIndex] (next first), within `0 until size`. */
    fun adjacentDeckIndices(activeIndex: Int, size: Int): List<Int> =
        listOf(activeIndex + 1, activeIndex - 1).filter { it in 0 until size }

    /** First [count] distinct non-blank poster URLs of a row. */
    fun firstPosterUrls(urls: List<String?>, count: Int): List<String> =
        urls.mapNotNull { it?.takeIf { s -> s.isNotBlank() } }.distinct().take(count.coerceAtLeast(0))
}
