package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

/**
 * Stable "reach:<screen>:<name>" ids on actionable controls, so a D-pad walk can prove each one takes focus.
 * A test tag only: it adds no behaviour. Only the debug matrix activity names the screen and exposes the ids to
 * uiautomator (testTagsAsResourceId).
 */
object ReachTags {
    const val APP_SCREEN = "app"

    fun of(screen: String, name: String): String = "reach:$screen:$name"
}

val LocalReachScreen = staticCompositionLocalOf { ReachTags.APP_SCREEN }

/** Put it on the same modifier chain as the control's focus/click, so the focused node carries the id. */
@Composable
fun Modifier.reach(name: String): Modifier = testTag(ReachTags.of(LocalReachScreen.current, name))
