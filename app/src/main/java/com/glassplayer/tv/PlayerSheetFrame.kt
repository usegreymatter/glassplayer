package com.glassplayer.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.glassplayer.tv.hub.ui.HubShape
import com.glassplayer.tv.hub.ui.HubStroke

/**
 * Frame of the player's sheet host. Every sheet is a floating card, except the settings sheet on a TV-width screen,
 * which is a full-height right-side panel (~42% of the width, 97% opaque). Kept out of PlayerSheets.kt (size ratchet).
 */
internal const val SIDE_PANEL_WIDTH_FRACTION = 0.42f

/**
 * True while the side-panel frame applies. It remembers the last open sheet's answer so the fade-out after closing
 * does not snap the panel back into a card.
 */
@Composable
internal fun rememberSidePanelFrame(activeSheet: ActiveSheet, isCompactWidth: Boolean): Boolean {
    var last by remember { mutableStateOf(false) }
    val current = activeSheet != ActiveSheet.NONE
    val wanted = activeSheet == ActiveSheet.SETTINGS && !isCompactWidth
    // The remembered answer is written from an effect, never during composition.
    LaunchedEffect(current, wanted) { if (current) last = wanted }
    return if (current) wanted else last
}

/** Placement of the sheet host inside the overlay. */
@Composable
internal fun BoxScope.sheetHostModifier(sidePanel: Boolean, isCompactWidth: Boolean): Modifier = when {
    sidePanel -> Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(SIDE_PANEL_WIDTH_FRACTION)
    else -> Modifier
        .align(if (isCompactWidth) Alignment.Center else Alignment.CenterEnd)
        .padding(
            start = if (isCompactWidth) 12.dp else 0.dp,
            end = if (isCompactWidth) 12.dp else com.glassplayer.tv.hub.ui.tvSafeHorizontal(52.dp),
            // TV: keep the card above the bottom HUD buttons (Audio/Settings stay visible and reachable).
            top = if (isCompactWidth) 0.dp else com.glassplayer.tv.hub.ui.tvSafeVertical(24.dp),
            bottom = if (isCompactWidth) 0.dp else 96.dp
        )
}

private fun Modifier.consumeTaps(): Modifier = pointerInput(Unit) { detectTapGestures { } }

/** Background, border, size and padding of the sheet itself (card or side panel). */
internal fun Modifier.sheetFrame(sidePanel: Boolean): Modifier {
    if (sidePanel) {
        val shape = HubShape.SheetEdge
        return fillMaxSize()
            .clip(shape)
            .background(Color(0xF70D1119))
            .border(HubStroke.Hairline, Color.White.copy(alpha = 0.10f), shape)
            .consumeTaps()
            // TV-safe: the panel touches the right, top and bottom screen edges.
            .padding(start = 20.dp, end = 48.dp, top = 28.dp, bottom = 28.dp)
    }
    val shape = HubShape.Sheet
    val specularBorder = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.06f)))
    return widthIn(max = 400.dp)
        .fillMaxWidth(0.92f)
        .heightIn(max = 480.dp)
        .shadow(
            elevation = 24.dp,
            shape = shape,
            ambientColor = Color.Black.copy(alpha = 0.55f),
            spotColor = Color.Black.copy(alpha = 0.65f)
        )
        .clip(shape)
        .background(Color(0xE60D1119))
        .border(HubStroke.Hairline, specularBorder, shape)
        .consumeTaps()
        .padding(24.dp)
}
