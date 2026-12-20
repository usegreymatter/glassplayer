package com.glassplayer.tv

import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.glassplayer.tv.hub.ui.HubFillFocus
import com.glassplayer.tv.hub.ui.HubShape
import com.glassplayer.tv.hub.ui.HubStroke
import com.glassplayer.tv.hub.ui.rememberHubFillFocus

/**
 * Player chrome focus: the same fill focus as the hub (chips, rows, buttons fill with the palette focus fill and
 * their content flips to the focus text color). No outline and no scale; those are for tiles and posters only.
 */
@Composable
internal fun rememberPlayerFocus(): HubFillFocus = rememberHubFillFocus(onDarkScrim = true)

/** Row background: [HubFillFocus.fill] when focused, a faint glass tint otherwise (a touch stronger when selected). */
internal fun glassRowFill(focus: HubFillFocus, focused: Boolean, selected: Boolean = false): Color = when {
    focused -> focus.fill
    selected -> Color(0x20FFFFFF)
    else -> Color(0x12FFFFFF)
}

/** Resting hairline for glass rows. Focused rows get none: the fill is the focus signal. */
internal fun Modifier.glassRowHairline(focused: Boolean, selected: Boolean = false): Modifier =
    if (focused) this else border(
        width = HubStroke.Hairline,
        brush = Brush.verticalGradient(
            listOf(Color.White.copy(alpha = if (selected) 0.24f else 0.14f), Color.White.copy(alpha = 0.04f))
        ),
        shape = HubShape.Card
    )

/** Text/icon color on a glass row: [HubFillFocus.content] (at [alpha]) when focused, white (at [restAlpha]) otherwise. */
internal fun glassRowContent(focus: HubFillFocus, focused: Boolean, alpha: Float = 1f, restAlpha: Float = alpha): Color =
    if (focused) focus.content.copy(alpha = alpha) else Color.White.copy(alpha = restAlpha)
