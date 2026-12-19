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

    /** A narrower info column, accepted when there is no height to stack the code above it. */
    const val INFO_MIN_SHORT_DP = 200
    /** Panes this low (960x540dp TVs leave about 400dp) cannot stack a header, the code and more. */
    const val SHORT_HEIGHT_DP = 420

    fun shortHeight(paneHeightDp: Float): Boolean = paneHeightDp <= SHORT_HEIGHT_DP

    fun sideBySide(availableDp: Float, shortHeight: Boolean = false, spacingDp: Float = 0f): Boolean =
        availableDp - spacingDp >= ScreenFitRules.QR_MIN_DP + if (shortHeight) INFO_MIN_SHORT_DP else INFO_MIN_DP

    /** The target side, shrunk only when the container is smaller, and always square. */
    fun squareSide(target: Int, maxWidth: Int, maxHeight: Int): Int = minOf(target, maxWidth, maxHeight)
}

/** Phone-setup pane spacing. Low panes use tighter values so the header plus a full-size code fit unscrolled. */
object PhonePaneFit {
    fun padDp(compact: Boolean, short: Boolean): Int = if (short) 12 else if (compact) 16 else 28

    fun gapDp(compact: Boolean, short: Boolean): Int = if (short) 8 else if (compact) 16 else 22

    fun cardPadDp(compact: Boolean, short: Boolean): Int = if (short) 12 else if (compact) 16 else 22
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
    shortHeight: Boolean = false,
    qr: @Composable () -> Unit,
    info: @Composable (Modifier) -> Unit
) {
    BoxWithConstraints(modifier) {
        if (QrFit.sideBySide(maxWidth.value, shortHeight, spacing.value)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                // Top-aligned when short, so a tall info column cannot push the code down past the fold.
                verticalAlignment = if (shortHeight) Alignment.Top else Alignment.CenterVertically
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
