package com.glassplayer.tv.hub.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import java.util.Collections

/** Decides whether a failed page load is worth telling the viewer about. */
internal class PageFailureNotice {
    private val announced: MutableSet<String> =
        Collections.synchronizedSet(HashSet())

    /** True the first time [key] fails; false on repeats until reset for [key]. */
    fun shouldNotify(key: String): Boolean = announced.add(key)

    /** Forgets only the announced failure for [key]. */
    fun reset(key: String) {
        announced.remove(key)
    }
}

/** Loads one more page: [apply]s it on success, calls [failed] otherwise. */
internal suspend fun <T> loadNextPage(
    key: String,
    notice: PageFailureNotice,
    fetch: suspend () -> T,
    apply: (T) -> Unit,
    failed: () -> Unit,
    notify: () -> Unit
) {
    try {
        val page = fetch()
        notice.reset(key)
        apply(page)
    } catch (te: TimeoutCancellationException) {
        failed()
        if (notice.shouldNotify(key)) notify()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        failed()
        if (notice.shouldNotify(key)) notify()
    }
}

/**
 * One provider discover call. [strict] failures propagate; lenient failures read as an
 * empty page. Cancellation always propagates (timeouts count as failures, not cancellation).
 */
internal suspend fun <T> providerPage(strict: Boolean, fetch: suspend () -> List<T>): List<T> =
    try {
        fetch()
    } catch (te: TimeoutCancellationException) {
        if (strict) throw te
        emptyList()
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        if (strict) throw t
        emptyList()
    }
