package com.glassplayer.tv.hub.home

import com.glassplayer.tv.hub.data.MediaItemMeta

/** Endless home rows: pure paging rules shared by the row builder, the view-model and the row UI. */

/** A paginating row never grows past this many posters (soft cap). */
const val ROW_SOFT_CAP = 200

/** The next page is requested when focus is within this many posters of the row end. */
const val PAGINATE_WITHIN = 6

/** True when the focused poster at [index] of [size] is within [PAGINATE_WITHIN] of the end and the row is below the cap. */
fun shouldLoadMoreRow(index: Int, size: Int): Boolean =
    size in 1 until ROW_SOFT_CAP && index >= 0 && size - 1 - index < PAGINATE_WITHIN

/** Poster cap per row kind: only rows backed by a paged source may exceed the first page. */
fun rowMetaCap(kind: HomeRowKind): Int = when (kind) {
    HomeRowKind.GENRE, HomeRowKind.TRENDING_MOVIES, HomeRowKind.TRENDING_SHOWS -> ROW_SOFT_CAP
    else -> HomeRowBuilder.MAX_CARDS
}

/** One page in flight at a time: a next-page request is dropped while the user-slot deck job (DeckJobSlots) is still running. */
fun rowPageInFlight(userSlotActive: Boolean): Boolean = userSlotActive

/**
 * Appends a fetched page to [prior]: de-duped by media type + tmdbId (first copy wins, order kept), then
 * [admitter] (the viewer's content gate), then capped. Root cause (r6): the cap used to run BEFORE the gate,
 * so titles a Kids viewer may not see used up slots of the 200 and the visible row ended short of the cap.
 */
fun mergeRowPage(
    prior: List<MediaItemMeta>,
    fetched: List<MediaItemMeta>,
    cap: Int = ROW_SOFT_CAP,
    admitter: (List<MediaItemMeta>) -> List<MediaItemMeta> = { it }
): List<MediaItemMeta> =
    admitter((prior + fetched).distinctBy { "${it.mediaType}_${it.tmdbId}" }).take(cap)
