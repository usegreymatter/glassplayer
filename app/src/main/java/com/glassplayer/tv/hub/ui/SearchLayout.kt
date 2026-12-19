package com.glassplayer.tv.hub.ui

import kotlin.math.floor

/** Fixed dp sizes of the Search screen. The composables and [searchGridLayout] both read these. */
internal object SearchDimens {
    const val HEADER_TOP = 12f
    const val FIELD_ROW = 40f
    const val HEADER_GAP = 8f
    const val FILTER_ROW = 40f
    const val HEADER_BOTTOM = 4f
    const val SIDE_PAD = 48f
    const val SIDE_PAD_COMPACT = 16f
    const val COLUMN_GAP = 12f
    const val ROW_GAP = 10f
    /** Room for the focused poster's 1.06 scale; never more than [ROW_GAP], so no sliver of the row above shows. */
    const val GRID_TOP = 6f
    const val CAPTION_SPACER = 7f
    const val CAPTION_LINE_SP = 17
    const val POSTER_ASPECT = 1.45f
    const val MIN_POSTER_HEIGHT = 96f
    /** Whole rows plus the peek of the next one that a TV should show. */
    const val TV_VISIBLE_ROWS = 2.5f
}

internal data class SearchGridLayout(
    val columns: Int,
    val headerHeight: Float,
    val sidePad: Float,
    val cellWidth: Float,
    val posterWidth: Float,
    val posterHeight: Float,
    val captionHeight: Float
) {
    val rowHeight: Float get() = posterHeight + captionHeight
    val rowPitch: Float get() = rowHeight + SearchDimens.ROW_GAP

    /** Bottom padding that lets the last row but one still rest at the top of a [gridHeight] viewport. */
    fun bottomPad(gridHeight: Float): Float =
        (gridHeight - SearchDimens.GRID_TOP - rowPitch - rowHeight).coerceAtLeast(24f)
}

/**
 * Sizes the results grid for a [widthDp] x [heightDp] screen. On a TV the poster is as large as its column allows
 * while [SearchDimens.TV_VISIBLE_ROWS] rows still fit under the header; phones only fit the width.
 */
internal fun searchGridLayout(widthDp: Float, heightDp: Float, fontScale: Float = 1f): SearchGridLayout {
    val compact = widthDp < 600f
    val columns = when {
        compact -> 3
        widthDp < 840f -> 5
        else -> 6
    }
    val sidePad = if (compact) SearchDimens.SIDE_PAD_COMPACT else SearchDimens.SIDE_PAD
    val header = SearchDimens.HEADER_TOP + SearchDimens.FIELD_ROW + SearchDimens.HEADER_GAP +
        SearchDimens.FILTER_ROW + SearchDimens.HEADER_BOTTOM
    val cell = floor((widthDp - 2 * sidePad - (columns - 1) * SearchDimens.COLUMN_GAP) / columns)
    val caption = SearchDimens.CAPTION_SPACER + 2 * SearchDimens.CAPTION_LINE_SP * fontScale
    val widthBound = floor(cell * SearchDimens.POSTER_ASPECT)
    val posterHeight = if (compact) {
        widthBound
    } else {
        val free = heightDp - header - SearchDimens.GRID_TOP - 2 * (caption + SearchDimens.ROW_GAP)
        floor(free / SearchDimens.TV_VISIBLE_ROWS)
            .coerceAtLeast(SearchDimens.MIN_POSTER_HEIGHT)
            .coerceAtMost(widthBound)
    }
    return SearchGridLayout(
        columns = columns,
        headerHeight = header,
        sidePad = sidePad,
        cellWidth = cell,
        posterWidth = floor(posterHeight / SearchDimens.POSTER_ASPECT).coerceAtMost(cell),
        posterHeight = posterHeight,
        captionHeight = caption
    )
}

/**
 * How far to scroll so the focused card rests on a row boundary: at the top of the grid, or one row below it when
 * both rows fit. [offset] is the card's leading edge now. The row above is therefore never cut by the header.
 * The answer stays the same while the scroll animates (the resting slot does not depend on what is visible).
 */
internal fun searchRowScrollDistance(offset: Float, size: Float, container: Float, topInset: Float, pitch: Float): Float {
    val slot = offset - topInset
    val lowest = if (topInset + pitch + size <= container) pitch else 0f
    val resting = when {
        slot <= 0f -> 0f
        slot >= lowest -> lowest
        slot < lowest / 2 -> 0f
        else -> lowest
    }
    return slot - resting
}
