package com.glassplayer.tv.hub.ui

/** How long a dispatched deck may stay absent from the ViewModel's loading key before its slot is released. */
internal const val LAZY_DECK_STALL_MS = 10_000L

/** Counts one finished load (ok or failed) of [key]. */
internal fun Map<String, Int>.countSettled(key: String): Map<String, Int> = this + (key to (this[key] ?: 0) + 1)

/**
 * Pure load queue of the stacked home list: at most ONE lazy deck in flight, the rest in row order, one automatic
 * attempt per deck. A deck that finished without items is only asked for again through [retry].
 *
 * Root cause it fixes: each row keyed its load on "empty and not loading", while the ViewModel has one user job slot
 * and one loading key, so two empty rows cancelled and restarted each other forever.
 */
internal data class LazyDeckQueue(
    val wanted: Set<String> = emptySet(),
    val attempted: Set<String> = emptySet(),
    val inFlight: String? = null,
    val settledAtDispatch: Int = 0
) {
    fun want(key: String): LazyDeckQueue = copy(wanted = wanted + key)

    /** The row left the screen. A load already in flight keeps the slot until it settles. */
    fun drop(key: String): LazyDeckQueue = copy(wanted = wanted - key)

    fun retry(key: String): LazyDeckQueue = copy(wanted = wanted + key, attempted = attempted - key)

    /** Releases the slot of a load that will never settle (cancelled, or refused by the ViewModel). */
    fun abandon(key: String): LazyDeckQueue = if (inFlight == key) copy(inFlight = null) else this

    fun needsRetry(key: String): Boolean = key in attempted && key != inFlight

    /** Settles the in-flight deck, then dispatches the next one. A new [inFlight] value is the load to start. */
    fun step(rowOrder: List<String>, hasItems: (String) -> Boolean, settled: (String) -> Int): LazyDeckQueue {
        val flying = inFlight?.takeUnless { hasItems(it) || settled(it) != settledAtDispatch }
        // A deck that got items may load again if they are ever cleared.
        val tried = attempted.filterTo(mutableSetOf()) { !hasItems(it) }
        val next = if (flying != null) null else rowOrder.firstOrNull { it in wanted && it !in tried && !hasItems(it) }
        if (next != null) tried.add(next)
        return LazyDeckQueue(wanted, tried, flying ?: next, next?.let(settled) ?: settledAtDispatch)
    }
}
