package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.home.HomeRow
import com.glassplayer.tv.hub.home.HomeRowKind

/** Spatial deck for a builder row, or null when this layout has no deck for it yet (rounds 2+ add them). */
internal fun spatialDeckFor(row: HomeRow): SpatialDeckKind? = when (row.kind) {
    HomeRowKind.CONTINUE_WATCHING -> SpatialDeckKind.CONTINUE_WATCHING
    HomeRowKind.PICK_UP_AGAIN -> SpatialDeckKind.PICK_UP_AGAIN
    HomeRowKind.MY_LIST -> SpatialDeckKind.MY_LIBRARY
    else -> SpatialDeckKind.entries.firstOrNull { it.deckKey == row.deckKey }
}

private val BYW_SLOTS = listOf(SpatialDeckKind.BYW_1, SpatialDeckKind.BYW_2, SpatialDeckKind.BYW_3, SpatialDeckKind.BYW_4)

/** Builder rows keyed by spatial deck; the dynamic Because-you-watched rows take the BYW slots in order. */
internal fun spatialRowsByDeck(rows: List<HomeRow>): Map<SpatialDeckKind, HomeRow> {
    var byw = 0
    return rows.mapNotNull { r ->
        val deck = if (r.kind == HomeRowKind.BECAUSE_YOU_WATCHED) BYW_SLOTS.getOrNull(byw++) else spatialDeckFor(r)
        deck?.let { it to r }
    }.toMap()
}

/** Localised row title shared by both home layouts (strings.xml; dynamic parts come from [HomeRow.label]). */
@Composable
internal fun homeRowTitle(row: HomeRow, kids: Boolean): String = when (row.kind) {
    HomeRowKind.CONTINUE_WATCHING ->
        stringResource(if (kids) R.string.home_row_keep_watching else R.string.home_row_continue_watching)
    HomeRowKind.NEW_EPISODES -> stringResource(R.string.home_row_new_episodes)
    HomeRowKind.PICK_UP_AGAIN -> stringResource(R.string.home_row_pick_up_again)
    HomeRowKind.BECAUSE_YOU_WATCHED -> stringResource(R.string.home_row_because_you_watched, row.label.orEmpty())
    HomeRowKind.MY_LIST -> stringResource(R.string.home_row_my_list)
    HomeRowKind.ARABIC_PICKS -> stringResource(R.string.home_row_arabic_picks)
    HomeRowKind.TRENDING_MOVIES -> stringResource(R.string.home_row_trending_movies)
    HomeRowKind.TRENDING_SHOWS -> stringResource(R.string.home_row_trending_shows)
    HomeRowKind.GENRE -> when (row.deckKey) {
        "genre_10751" -> stringResource(R.string.home_row_family_films)
        "genre_16" -> stringResource(R.string.home_row_animation)
        "kidstv_10762" -> stringResource(R.string.home_row_kids_tv)
        "genre_28" -> stringResource(R.string.home_row_genre_action)
        "genre_878" -> stringResource(R.string.home_row_genre_scifi)
        "genre_35" -> stringResource(R.string.home_row_genre_comedy)
        "genre_53" -> stringResource(R.string.home_row_genre_thriller)
        "genre_27" -> stringResource(R.string.home_row_genre_horror)
        "genre_18" -> stringResource(R.string.home_row_genre_drama)
        else -> row.label.orEmpty()
    }
}
