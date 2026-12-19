package com.glassplayer.tv.hub.ui

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.LayoutDirection

/** startX to endX of a horizontal gradient whose stop 0 sits on the layout's start edge. */
internal fun startToEndX(direction: LayoutDirection): Pair<Float, Float> =
    if (direction == LayoutDirection.Rtl) Float.POSITIVE_INFINITY to 0f else 0f to Float.POSITIVE_INFINITY

/** [Brush.horizontalGradient] is always left to right; this one runs start to end, so scrims mirror in Arabic. */
internal fun startToEndGradient(direction: LayoutDirection, vararg stops: Pair<Float, Color>): Brush {
    val (startX, endX) = startToEndX(direction)
    return Brush.horizontalGradient(*stops, startX = startX, endX = endX)
}
