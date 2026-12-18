package com.glassplayer.tv.hub.versions

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import com.glassplayer.tv.SwitchableSource

/** Pure: the source a picked version maps back to, or null when it is the one already playing. */
internal fun sourceToSwitch(
    sources: List<SwitchableSource>,
    pickedId: String,
    activeSourceId: String?
): SwitchableSource? = if (pickedId == activeSourceId) null else sources.firstOrNull { it.id == pickedId }

/**
 * The in-player "Switch Version" list: the SAME [VersionsPanel] the Detail page uses (same rows, chips, labels,
 * availability). Picking a row still hands the original [SwitchableSource] plus the current position to the host.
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
    val entry = remember { FocusRequester() }
    val panel = rememberVersionsPanel(
        items = items, env = env, style = VersionsStyle.glass(), listState = listState,
        playingId = activeSourceId, entryFocus = entry,
        onPlay = { v ->
            sourceToSwitch(sources, v.id, activeSourceId)?.let { onSwitchSource?.invoke(it, positionMs()) }
            onDone()
        },
        onOrder = { onDone() }
    )
    LaunchedEffect(items.isNotEmpty()) {
        if (items.isEmpty()) return@LaunchedEffect
        repeat(4) {
            withFrameNanos { }
            if (runCatching { entry.requestFocus(); true }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    VersionsPanelList(panel, listState, modifier)
}
