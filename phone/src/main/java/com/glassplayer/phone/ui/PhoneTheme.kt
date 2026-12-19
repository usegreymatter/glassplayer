package com.glassplayer.phone.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp

/** Copied from the TV app's `HubTokens`. Dark only, like the TV. */
object PhoneTokens {
    val BgDeep = Color(0xFF090B10)
    val BgSurface = Color(0xFF121620)
    val GlassFill = Color(0xB8111318)
    val GlassCard = Color(0xCC131721)
    val GlassBorder = Color(0x38FFFFFF)
    val TextPrimary = Color.White
    val TextSecondary = Color(0xB8FFFFFF)
    val TextMuted = Color(0x80FFFFFF)
    val Accent = Color(0xFFDDE3EE)
    val AccentDanger = Color(0xFFFF7B7B)
    val ProgressTrack = Color(0x2EFFFFFF)

    val BackgroundBrush = Brush.verticalGradient(listOf(Color(0xFF141925), BgDeep, Color(0xFF06070B)))

    /** Muted stand-ins shown until a poster loads, or when there is none. */
    val PosterTints = listOf(
        Color(0xFF5B3E2B), Color(0xFF2F4652), Color(0xFF3A332A),
        Color(0xFF374957), Color(0xFF594D3A), Color(0xFF2E3A34)
    )
}

private val Colors = darkColorScheme(
    primary = PhoneTokens.Accent,
    onPrimary = PhoneTokens.BgDeep,
    secondaryContainer = Color(0x33DDE3EE),
    onSecondaryContainer = PhoneTokens.TextPrimary,
    background = PhoneTokens.BgDeep,
    onBackground = PhoneTokens.TextPrimary,
    surface = PhoneTokens.BgDeep,
    onSurface = PhoneTokens.TextPrimary,
    onSurfaceVariant = PhoneTokens.TextSecondary,
    surfaceContainer = PhoneTokens.BgSurface,
    surfaceContainerHigh = PhoneTokens.BgSurface,
    outline = PhoneTokens.GlassBorder,
    error = PhoneTokens.AccentDanger
)

// Material's default tracking breaks joined Arabic letters, so every style gets zero.
private fun TextStyle.flat() = copy(letterSpacing = 0.sp)

private val Type = Typography().run {
    copy(
        displayLarge = displayLarge.flat(),
        displayMedium = displayMedium.flat(),
        displaySmall = displaySmall.flat(),
        headlineLarge = headlineLarge.flat(),
        headlineMedium = headlineMedium.flat(),
        headlineSmall = headlineSmall.flat(),
        titleLarge = titleLarge.flat(),
        titleMedium = titleMedium.flat(),
        titleSmall = titleSmall.flat(),
        bodyLarge = bodyLarge.flat(),
        bodyMedium = bodyMedium.flat(),
        bodySmall = bodySmall.flat(),
        labelLarge = labelLarge.flat(),
        labelMedium = labelMedium.flat(),
        labelSmall = labelSmall.flat()
    )
}

@Composable
fun PhoneTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, typography = Type, content = content)
}
