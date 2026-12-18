package com.glassplayer.tv.hub.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer

/** The one D1 focus treatment: white outline + gentle scale. Reused by the player HUD pills and the settings sheet. */
fun Modifier.hubFocus(focused: Boolean, shape: Shape, scale: Float = HubFocus.Scale): Modifier = composed {
    val s by animateFloatAsState(
        targetValue = if (focused) scale else 1f,
        animationSpec = tween(HubFocus.DurationMs),
        label = "hubFocusScale"
    )
    Modifier
        .graphicsLayer { scaleX = s; scaleY = s }
        .then(if (focused) Modifier.border(HubFocus.OutlineWidth, HubFocus.OutlineColor, shape) else Modifier)
}
