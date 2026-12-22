package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Curated lists are shown from the title lookup alone: the Real-Debrid library check runs afterwards and only
 * marks the tiles that are already in the cloud.
 *
 * With [onlyInCloud] false the titles come back at once and [cloudKeys] plus [onCloudKeys] run in [scope].
 * With [onlyInCloud] true the keys are awaited first, [onCloudKeys] runs, and only the titles whose key is in
 * them are returned (no titles when the check found no keys). A key is `"${mediaType}:${tmdbId}"`; a failing
 * check counts as no keys.
 */
internal suspend fun curatedTitles(
    scope: CoroutineScope,
    onlyInCloud: Boolean,
    titles: suspend () -> List<MediaItemMeta>,
    cloudKeys: suspend (List<MediaItemMeta>) -> Set<String>,
    onCloudKeys: (List<MediaItemMeta>, Set<String>) -> Unit
): List<MediaItemMeta> {
    val resolved = titles()
    if (!onlyInCloud) {
        scope.launch { onCloudKeys(resolved, keysOrNone(resolved, cloudKeys)) }
        return resolved
    }
    val keys = keysOrNone(resolved, cloudKeys)
    onCloudKeys(resolved, keys)
    return resolved.filter { "${it.mediaType}:${it.tmdbId}" in keys }
}

/**
 * Subtitle of a curated list grid: the title count, then how many are in the cloud. With no match the cloud part
 * is left out, unless [onlyInCloud] asked for cloud titles, which says that none are.
 */
internal fun curatedSubtitleText(
    items: List<MediaItemMeta>,
    inCloud: Set<String>,
    onlyInCloud: Boolean,
    separator: String,
    titleCount: (Int) -> String,
    inCloudCount: (Int) -> String,
    noneInCloud: () -> String
): String {
    val cloudCount = items.count { "${it.mediaType}:${it.tmdbId}" in inCloud }
    if (onlyInCloud && items.isEmpty()) return noneInCloud()
    return buildString {
        append(titleCount(items.size))
        if (cloudCount > 0) append("$separator${inCloudCount(cloudCount)}")
        if (onlyInCloud && cloudCount == 0) append("$separator${noneInCloud()}")
    }
}

/** A failed check counts as no keys; a cancelled one stays cancelled. */
private suspend fun keysOrNone(
    items: List<MediaItemMeta>,
    cloudKeys: suspend (List<MediaItemMeta>) -> Set<String>
): Set<String> = try {
    cloudKeys(items)
} catch (ce: CancellationException) {
    throw ce
} catch (_: Exception) {
    emptySet()
}
