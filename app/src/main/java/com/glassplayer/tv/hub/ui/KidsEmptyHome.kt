package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R

/**
 * Kids viewer with nothing to show (no metadata key, or every row filtered out): calm message, never an adult
 * fallback and never a black screen. Pure so the state logic is unit-testable.
 */
internal fun kidsHomeNeedsSetupMessage(kidsViewer: Boolean, hasDecks: Boolean, isLoading: Boolean): Boolean =
    kidsViewer && !hasDecks && !isLoading

/** No adult hero for a Kids viewer without rows. Ignores loading on purpose: trending can arrive before the rows. */
internal fun kidsHidesHero(kidsViewer: Boolean, hasRows: Boolean): Boolean = kidsViewer && !hasRows

/** Text-only on purpose: it takes no focus, so the top capsule stays the focus target (focus-safe). */
@Composable
internal fun KidsSetupMessage() {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(modifier = Modifier.widthIn(max = 560.dp)) {
        Text(
            text = stringResource(R.string.kids_home_setup_title),
            color = palette.textPrimary,
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = stringResource(R.string.kids_home_setup_body),
            color = palette.textSecondary,
            fontSize = 15.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Which calm message an empty home shows. A Kids viewer only ever gets the Kids one. */
internal enum class EmptyHome { NONE, KIDS, GENERAL }

internal fun emptyHomeState(kidsViewer: Boolean, hasRows: Boolean, isLoading: Boolean): EmptyHome = when {
    hasRows || isLoading -> EmptyHome.NONE
    kidsViewer -> EmptyHome.KIDS
    else -> EmptyHome.GENERAL
}

/** Offline, or nothing set up yet: one plain sentence instead of a black area. Takes no focus. */
@Composable
internal fun GeneralEmptyMessage() {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(modifier = Modifier.widthIn(max = 560.dp)) {
        Text(
            text = stringResource(R.string.home_empty_title),
            color = palette.textPrimary,
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(text = stringResource(R.string.home_empty_body), color = palette.textSecondary, fontSize = 15.sp)
    }
}

/** Classic (list) home: the empty-state message as one list item; without it the list renders blank. */
internal fun LazyListScope.emptyHomeItem(state: EmptyHome) {
    if (state == EmptyHome.NONE) return
    item(key = "empty_home") {
        Box(modifier = Modifier.padding(horizontal = 48.dp, vertical = 24.dp)) {
            if (state == EmptyHome.KIDS) KidsSetupMessage() else GeneralEmptyMessage()
        }
    }
}

/** Hero-area status when there is no hero: spinner while loading, else the error text if any. */
@Composable
internal fun SpatialHeroStatus(isLoading: Boolean, errorMessage: String?) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    if (isLoading) {
        CircularProgressIndicator(color = palette.textPrimary, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
    } else if (!errorMessage.isNullOrBlank()) {
        Text(
            text = errorMessage,
            color = palette.textSecondary,
            fontSize = 14.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 560.dp)
        )
    } else {
        GeneralEmptyMessage()
    }
}
