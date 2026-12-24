package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.policy.AdmitSource
import com.glassplayer.tv.hub.policy.admit

/*
 * Admission is asked at PUBLICATION. A list that was rated before a later suspension may hold titles whose evidence
 * has since run out, so a producer passes everything it publishes through [admittedNow] after its last suspension.
 */

/** What of [items] may be published now, by stored evidence. Adults get the same list back. */
internal fun HubViewModel.admittedNow(items: List<MediaItemMeta>): List<MediaItemMeta> {
    val profile = activeProfile.value
    return if (!profile.isKids) items else admit(kidsStamped(items), profile, AdmitSource.RAW)
}

/**
 * Tile pictures with the title each one came from, so that a title which stops being admitted takes its picture with
 * it. Keeps what [admitted] still allows and gives each tile in [popular] a picture no other tile has.
 */
internal fun BrowseUiState.withTileArt(
    popular: List<Pair<String, List<MediaItemMeta>>>,
    admitted: (List<MediaItemMeta>) -> List<MediaItemMeta>
): BrowseUiState {
    val titles = LinkedHashMap(artTitles.filterValues { admitted(listOf(it)).isNotEmpty() })
    val urls = LinkedHashMap(art.filterKeys { it !in artTitles || it in titles })
    for ((tileId, items) in popular) {
        // Two genres often share their top title: give each tile its own picture.
        val title = admitted(items).firstOrNull { item ->
            val url = item.backdropUrl("w780")
            url != null && url !in urls.values
        } ?: continue
        urls[tileId] = title.backdropUrl("w780") ?: continue
        titles[tileId] = title
    }
    return copy(art = urls, artTitles = titles)
}
