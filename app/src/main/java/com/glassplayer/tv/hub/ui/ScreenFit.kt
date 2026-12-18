package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.sp
import kotlin.math.max

/** Pure "fits any screen" rules: TV-safe area, smallest readable text, smallest scannable QR. */
object ScreenFitRules {
    const val SAFE_FRACTION = 0.05f
    /** 26 px on a 1080p TV (density 2). */
    const val MIN_TEXT_SP = 13f
    /** Below this an `sp` value is letter spacing, not a font size, and is left alone. */
    const val FONT_SIZE_FROM_SP = 9f
    const val QR_MIN_DP = 280

    fun safeInsetDp(current: Float, screenDp: Int): Float = max(current, screenDp * SAFE_FRACTION)

    fun flooredSp(sp: Float): Float = if (sp >= FONT_SIZE_FROM_SP && sp < MIN_TEXT_SP) MIN_TEXT_SP else sp
}

private data class MinTextDensity(val base: Density) : Density {
    override val density: Float get() = base.density
    override val fontScale: Float get() = base.fontScale

    override fun TextUnit.toDp(): Dp {
        val unit = if (type == TextUnitType.Sp) ScreenFitRules.flooredSp(value).sp else this
        return with(base) { unit.toDp() }
    }
}

/**
 * Root wrapper, keyed on the launch: every screen underneath (hub and player) gets the minimum text size.
 */
@Composable
fun ScreenFit(launchKey: Any, content: @Composable () -> Unit) {
    key(launchKey) {
        val base = LocalDensity.current
        val fitted = remember(base) { MinTextDensity(base) }
        CompositionLocalProvider(LocalDensity provides fitted, content = content)
    }
}

/** Start/end padding for edge UI: at least 5% of the screen width. */
@Composable
fun tvSafeHorizontal(current: Dp = 0.dp): Dp =
    ScreenFitRules.safeInsetDp(current.value, LocalConfiguration.current.screenWidthDp).dp

/** Top/bottom padding for edge UI: at least 5% of the screen height. */
@Composable
fun tvSafeVertical(current: Dp = 0.dp): Dp =
    ScreenFitRules.safeInsetDp(current.value, LocalConfiguration.current.screenHeightDp).dp
