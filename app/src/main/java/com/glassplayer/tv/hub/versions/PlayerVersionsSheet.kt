package com.glassplayer.tv.hub.versions

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.glassplayer.tv.SwitchableSource

/** Pure: the source a picked version maps back to, or null when it is the one already playing. */
internal fun sourceToSwitch(
    sources: List<SwitchableSource>,
    pickedId: String,
    activeSourceId: String?
): SwitchableSource? = if (pickedId == activeSourceId) null else sources.firstOrNull { it.id == pickedId }

/**
 * The in-player "Switch Version" list: the SAME [VersionsPanel] the Detail page uses (same rows, chips, labels,
 * availability, per-profile remembered view that defaults to Simple). Picking a row still hands the original
 * [SwitchableSource] plus the current position to the host. There is no "Order" here (nothing to order from inside
 * a player), so the panel hides it rather than offering a button that does nothing.
 */
@Composable
fun PlayerVersionsList(
    sources: List<SwitchableSource>,
    activeSourceId: String?,
    positionMs: () -> Long,
    onSwitchSource: ((SwitchableSource, Long) -> Unit)?,
    onDone: () -> Unit,
    modifier: Modifier = Modifier
) {
    val env = rememberVersionsEnv()
    val items = remember(sources, env) {
        sources.map { VersionMapper.fromSwitchable(it, env.caps, preferArabic = env.lang == LabelLang.AR) }
            .distinctBy { it.id }
    }
    val listState = rememberLazyListState()
    val panel = rememberVersionsPanel(
        items = items, env = env, style = VersionsStyle.glass(), listState = listState,
        playingId = activeSourceId, allowOrder = false,
        onPlay = { v ->
            sourceToSwitch(sources, v.id, activeSourceId)?.let { onSwitchSource?.invoke(it, positionMs()) }
            onDone()
        }
    )
    LaunchedEffect(items.isNotEmpty()) {
        if (items.isNotEmpty()) panel.focusEntry()
    }
    VersionsPanelList(panel, listState, modifier)
}
