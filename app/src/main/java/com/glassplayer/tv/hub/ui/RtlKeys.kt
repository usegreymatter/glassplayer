package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

/** The D-pad key that points toward the layout's end (from a sidebar into its pane). */
internal fun endwardKey(rtl: Boolean): Key = if (rtl) Key.DirectionLeft else Key.DirectionRight

@Composable
internal fun rememberEndwardKey(): Key = endwardKey(LocalLayoutDirection.current == LayoutDirection.Rtl)

/** The D-pad key that points toward the layout's start (from a pane back to its sidebar). */
internal fun startwardKey(rtl: Boolean): Key = endwardKey(!rtl)
