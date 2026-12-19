package com.glassplayer.tv.hub.ui

import androidx.compose.ui.graphics.Color

/** Result line of an API key test. [verified] decides the colour, so it never depends on the message's language. */
data class KeyTestStatus(val message: String, val verified: Boolean = false)

internal fun KeyTestStatus.color(success: Color, other: Color): Color = if (verified) success else other
