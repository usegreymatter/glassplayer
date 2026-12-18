package com.glassplayer.tv.hub.policy

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.UserProfile

/**
 * Where a list of titles came from, i.e. how much the age gate may trust its rating data.
 *  - [CAPPED]: the server already filtered with a rating cap and the movies are stamped with that cap
 *    (kids discover, home genre decks, kids trending). The normal [ViewerGate.isAllowed] check applies.
 *  - [RAW]: unrated / uncapped data (recommendations, collections, For You, provider picks, disk cache,
 *    Cinemeta trending). Kids need a KNOWN allowed rating ([ViewerGate.isAllowedStrict]); unrated Animation is not enough.
 */
enum class AdmitSource { CAPPED, RAW }

/**
 * THE choke point: every list of titles that is stored into view-model state (rows, decks, hero, grids, taste DNA,
 * known-meta, surprise pool) passes through here BEFORE it is stored. Adults: pass-through, nothing dropped.
 * Kids: fail-closed per [source]. Pure (no Android / UI types). Enforced by `AdmitSourceGuardTest`.
 */
fun admit(items: List<MediaItemMeta>, profile: UserProfile, source: AdmitSource): List<MediaItemMeta> =
    if (!profile.isKids) items else items.filter { it.admitted(profile, source) }

/** Single-item form of [admit]. */
fun MediaItemMeta.admitted(profile: UserProfile, source: AdmitSource): Boolean = when (source) {
    AdmitSource.CAPPED -> ViewerGate.isAllowed(this, profile)
    AdmitSource.RAW -> ViewerGate.isAllowedStrict(this, profile)
}

/**
 * Display-side form for entries that carry no rating of their own (Continue Watching, My List, new-episode badges):
 * adults keep everything; Kids keep an entry only when its title is known ([metaOf]) AND passes the capped gate.
 */
fun <T> admitEntries(entries: List<T>, profile: UserProfile, metaOf: (T) -> MediaItemMeta?): List<T> =
    if (!profile.isKids) entries else entries.filter { e -> metaOf(e)?.let { ViewerGate.isAllowedForKids(it) } == true }
