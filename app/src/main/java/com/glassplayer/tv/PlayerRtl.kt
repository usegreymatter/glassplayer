package com.glassplayer.tv

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.glassplayer.tv.hub.ui.startwardKey

/*
 * Player overlay direction contract:
 *  - Direct seeking is PHYSICAL in every language: D-pad LEFT rewinds, RIGHT goes forward (double-tap halves too).
 *  - Scrubbing the FOCUSED timeline follows what is drawn: the dot moves the way the arrow points, so keys swap in RTL.
 *    A press that began with the HUD hidden stays physical until released, so a hold never turns around.
 *  - Walking a row Compose mirrors (pills, chips, value steppers, two-button cards) follows the layout: LEFT in the
 *    key handlers means "toward the start".
 *  - Anything drawn or dragged along the timeline runs from the start edge, so it is mirrored in RTL.
 */

/** `downTime` of the latest press seen with the HUD hidden; its auto-repeats share it. */
private var hiddenHudPressDownTime = -1L

/**
 * True when LEFT/RIGHT seek directly, so the physical key must be kept: the HUD is hidden, or this press
 * ([downTime]) began that way and has since revealed the HUD with the timeline focused.
 */
internal fun horizontalKeysSeek(
    tapSyncShowing: Boolean,
    sheetOpen: Boolean,
    hudVisible: Boolean,
    upNextCardVisible: Boolean,
    focusOnTimeline: Boolean,
    downTime: Long
): Boolean {
    if (!hudVisible) hiddenHudPressDownTime = downTime
    return !tapSyncShowing && !sheetOpen &&
        if (hudVisible) focusOnTimeline && downTime == hiddenHudPressDownTime else !upNextCardVisible
}

/** Timeline focus lives only as long as the HUD that draws it, else a later arrow is swapped as a scrub. */
internal fun timelineFocusAfter(hudVisible: Boolean, focusOnTimeline: Boolean): Boolean = hudVisible && focusOnTimeline

/**
 * The key the overlay's handlers should act on. With [keepPhysical] the arrow is returned as pressed;
 * otherwise DirectionLeft means "toward the start" of a mirrored row or timeline. Other keys are unchanged.
 */
internal fun logicalDpadKey(key: Key, rtl: Boolean, keepPhysical: Boolean): Key = when {
    keepPhysical ||(key != Key.DirectionLeft && key != Key.DirectionRight) -> key
    key == startwardKey(rtl) -> Key.DirectionLeft
    else -> Key.DirectionRight
}

/** Position from the physical left edge (0..1) of a point [fraction] of the way along the timeline. */
internal fun visualFraction(fraction: Float, rtl: Boolean): Float = if (rtl) 1f - fraction else fraction

/** Horizontal drag distance, positive toward the end of the timeline. */
internal fun timelineDx(dx: Float, rtl: Boolean): Float = if (rtl) -dx else dx

/** Which arrow key nudges subtitle timing which way: earlier is "toward the start", so the keys swap in RTL. */
internal fun subTimingKeysHint(rtl: Boolean): String =
    if (rtl) "\u2066◀ +0.25s   |   -0.25s ▶\u2069" else "◀ -0.25s   |   +0.25s ▶"

/** Keeps a signed number such as "+2:30" from being reordered to "2:30+" in a right-to-left paragraph. */
internal fun ltrSigned(text: String): String =
    if (text.firstOrNull().let { it == '+' || it == '-' || it == '−' }) "\u2066$text\u2069" else text

@Composable
internal fun rememberRtl(): Boolean = LocalLayoutDirection.current == LayoutDirection.Rtl

/** Flips a drawing that is laid out left to right. Use once per drawing, never around text or icons. */
@Composable
internal fun Modifier.mirrorInRtl(): Modifier = if (rememberRtl()) scale(scaleX = -1f, scaleY = 1f) else this
