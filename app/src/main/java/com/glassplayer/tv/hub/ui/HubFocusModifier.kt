package com.glassplayer.tv.hub.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer

/** Fill-focus colors for the current theme; [onDarkScrim] for player chrome that always sits on the video scrim. */
@Composable
fun rememberHubFillFocus(onDarkScrim: Boolean = false): HubFillFocus {
    val mode = LocalHubThemeMode.current
    return remember(mode, onDarkScrim) { hubFillFocus(mode, onDarkScrim) }
}

/** Tile/poster focus: theme-palette outline + gentle scale. Chips, rows and buttons use [HubFillFocus] instead. */
fun Modifier.hubFocus(
    focused: Boolean,
    shape: Shape,
    scale: Float = HubFocus.Scale,
    onDarkScrim: Boolean = false
): Modifier = composed {
    val outline = hubFocusOutlineColor(LocalHubThemeMode.current, onDarkScrim)
    val s by animateFloatAsState(
        targetValue = if (focused) scale else 1f,
        animationSpec = HubMotion.spec(),
        label = "hubFocusScale"
    )
    Modifier
        .graphicsLayer { scaleX = s; scaleY = s }
        .then(if (focused) Modifier.border(HubFocus.OutlineWidth, outline, shape) else Modifier)
}
