package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Curated lists are shown from the title lookup alone: the Real-Debrid library check runs afterwards and only
 * marks the tiles that are already in the cloud.
 *
 * With [onlyInCloud] false the titles come back at once and [cloudKeys] plus [onCloudKeys] run in [scope].
 * With [onlyInCloud] true the keys are awaited first, [onCloudKeys] runs, and only the titles whose key is in
 * them are returned (every title when the check found no keys). A key is `"${mediaType}:${tmdbId}"`; a failing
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
        scope.launch {
            val keys = runCatching { cloudKeys(resolved) }.getOrDefault(emptySet())
            onCloudKeys(resolved, keys)
        }
        return resolved
    }
    val keys = runCatching { cloudKeys(resolved) }.getOrDefault(emptySet())
    onCloudKeys(resolved, keys)
    return if (keys.isEmpty()) resolved else resolved.filter { "${it.mediaType}:${it.tmdbId}" in keys }
}
