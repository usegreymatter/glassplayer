package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import com.glassplayer.tv.hub.focus.SafeFocusTarget
import com.glassplayer.tv.hub.focus.safeFocusTarget

/** Entry rule of one horizontal row: focus arriving from outside lands on the last-focused card, else the first. */
@Stable
internal class RowEntry(private val last: MutableState<String?>, private val owner: String) {
    private val targets = HashMap<String, SafeFocusTarget>()

    private fun target(key: String): SafeFocusTarget = targets.getOrPut(key) { SafeFocusTarget() }

    /** For each card of the row. */
    fun card(key: String): Modifier = Modifier
        .safeFocusTarget(target(key))
        .onFocusChanged { if (it.hasFocus) last.value = owner + key }

    /** For the row itself. Only an attached card is ever requested. */
    @OptIn(ExperimentalComposeUiApi::class)
    fun row(firstKey: String?): Modifier = Modifier
        .focusProperties {
            enter = {
                val remembered = last.value?.takeIf { it.startsWith(owner) }?.removePrefix(owner)
                listOfNotNull(remembered, firstKey).mapNotNull { targets[it] }.firstOrNull { it.attached }?.requester
                    ?: FocusRequester.Default
            }
        }
        .focusGroup()
}

/** Whose cards the rows hold (the title on screen): a card remembered for one owner never applies to another. */
internal val LocalRowOwner = compositionLocalOf { "" }

@Composable
internal fun rememberRowEntry(): RowEntry {
    val last = rememberSaveable { mutableStateOf<String?>(null) }
    val owner = LocalRowOwner.current + "/"
    return remember(last, owner) { RowEntry(last, owner) }
}

/**
 * Offers UP to [action] before the geometric focus search. UP is consumed only when [action] returns true (it moved
 * focus); otherwise the normal search runs, so focus can never be trapped here.
 */
internal fun Modifier.onUpKey(action: (() -> Boolean)?): Modifier = if (action == null) this else onPreviewKeyEvent {
    it.type == KeyEventType.KeyDown && it.key == Key.DirectionUp && action()
}
