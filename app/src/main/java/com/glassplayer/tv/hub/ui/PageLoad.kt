package com.glassplayer.tv.hub.ui

import kotlinx.coroutines.CancellationException

/** Decides whether a failed page load is worth telling the viewer about. */
internal class PageFailureNotice {
    fun shouldNotify(key: String): Boolean = false

    fun reset() = Unit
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
        apply(fetch())
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        failed()
    }
}

/** One provider discover call. [strict] is not yet honoured: every failure reads as an empty page. */
internal suspend fun <T> providerPage(strict: Boolean, fetch: suspend () -> List<T>): List<T> =
    runCatching { fetch() }.getOrDefault(emptyList())
