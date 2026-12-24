package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.GenreNames
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RatingEvidence
import com.glassplayer.tv.hub.data.RatingLookup
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.data.ratingMediaType
import com.glassplayer.tv.hub.policy.ViewerGate
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Stamps items with real rating evidence before a Kids viewer's age gate. It does not filter.
 * Adult profiles get the same list back and cause no requests.
 */
class KidsRatingAdmit(private val lookup: RatingLookup) {

    /** [onFailure]: a title that could have a rating could not be checked. */
    suspend fun rated(
        items: List<MediaItemMeta>,
        profile: UserProfile,
        onFailure: () -> Unit = {}
    ): List<MediaItemMeta> {
        if (!profile.isKids) return items
        return coroutineScope {
            items.map { item ->
                async {
                    val evidence = lookup.lookup(item.mediaType, item.tmdbId)
                    if (evidence == null && item.tmdbId > 0 && ratingMediaType(item.mediaType) != null) onFailure()
                    stamp(item, evidence)
                }
            }.awaitAll()
        }
    }

    /** Same as [rated] using stored evidence only. */
    fun ratedFromStore(items: List<MediaItemMeta>, profile: UserProfile): List<MediaItemMeta> {
        if (!profile.isKids) return items
        return items.map { stamp(it, lookup.cached(it.mediaType, it.tmdbId)) }
    }

    companion object {
        /** [item] as [evidence] rates it. No evidence clears the certification. */
        fun stamp(item: MediaItemMeta, evidence: RatingEvidence?): MediaItemMeta = item.copy(
            // A supplied refusal stays; every other supplied value is replaced by the evidence.
            certification = item.certification?.takeIf { ViewerGate.isRefusingLabel(it) } ?: evidence?.certification,
            genres = (item.genres + evidence?.genres.orEmpty())
                .distinctBy { GenreNames.canonical(it).trim().lowercase() }
        )
    }
}
