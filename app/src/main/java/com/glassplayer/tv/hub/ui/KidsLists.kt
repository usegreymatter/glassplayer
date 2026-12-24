package com.glassplayer.tv.hub.ui

import androidx.annotation.StringRes
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.MediaDetailsResult
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.policy.AdmitSource
import com.glassplayer.tv.hub.policy.admit

/*
 * Grids, search and voice results. A Kids viewer needs a KNOWN allowed rating here, whatever produced the list: a
 * Kids flag, a TMDB key or a discover endpoint proves no rating (TV discover has no cap, the others cap at PG-13).
 * So the rule is applied to the items themselves, before anything reads them. Adults get the list back unchanged.
 */
internal suspend fun HubViewModel.listable(items: List<MediaItemMeta>): List<MediaItemMeta> =
    admit(rated(items), activeProfile.value, AdmitSource.RAW)

/**
 * [listable] on stored evidence only, no waiting: for items already on screen, and at publication for anything that
 * waited for something else after it was rated.
 */
internal fun HubViewModel.listed(items: List<MediaItemMeta>): List<MediaItemMeta> =
    admit(kidsStamped(items), activeProfile.value, AdmitSource.RAW)

/** [listed] for both title rows of a Detail page, which are rated one after the other. */
internal fun HubViewModel.listedDetails(details: MediaDetailsResult): MediaDetailsResult =
    details.copy(recommendations = listed(details.recommendations), similar = listed(details.similar))

/** A line quoting a request or a reference title. It may name a refused title, so Kids get [kids], which names none. */
internal fun HubViewModel.quoting(@StringRes adult: Int, @StringRes kids: Int, quoted: String): String =
    if (activeProfile.value.isKids) str(kids) else str(adult, quoted)

/** A curated heading is free text from the model and can name a franchise the list itself may not show. */
internal fun HubViewModel.curatedHeading(heading: String): String =
    if (activeProfile.value.isKids) str(R.string.kids_list_picks) else heading
