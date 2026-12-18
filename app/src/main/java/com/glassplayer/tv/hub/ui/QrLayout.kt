package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp

/** When a QR code and its instructions fit side by side, and how big the square may be. */
object QrFit {
    const val INFO_MIN_DP = 320

    fun sideBySide(availableDp: Float): Boolean = availableDp >= ScreenFitRules.QR_MIN_DP + INFO_MIN_DP

    /** The target side, shrunk only when the container is smaller, and always square. */
    fun squareSide(target: Int, maxWidth: Int, maxHeight: Int): Int = minOf(target, maxWidth, maxHeight)
}

/** A square of [side] that never overflows (or distorts inside) its container. */
fun Modifier.squareFit(side: Dp): Modifier = layout { measurable, constraints ->
    val px = QrFit.squareSide(side.roundToPx(), constraints.maxWidth, constraints.maxHeight)
    val placeable = measurable.measure(Constraints.fixed(px, px))
    layout(px, px) { placeable.place(0, 0) }
}

/** QR beside its info when both fit; otherwise QR above the info, so the code keeps its scannable size. */
@Composable
fun QrInfoLayout(
    modifier: Modifier = Modifier,
    spacing: Dp,
    showQr: Boolean = true,
    qr: @Composable () -> Unit,
    info: @Composable (Modifier) -> Unit
) {
    BoxWithConstraints(modifier) {
        if (QrFit.sideBySide(maxWidth.value)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (showQr) qr()
                info(Modifier.weight(1f))
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(spacing),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (showQr) qr()
                info(Modifier.fillMaxWidth())
            }
        }
    }
}
