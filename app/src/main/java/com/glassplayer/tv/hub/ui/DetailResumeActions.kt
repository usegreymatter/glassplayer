package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.WatchProgressEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the film page needs for "Resume from h:mm:ss" and "Start over". */
internal class DetailResumeActions(
    val resumeEntry: WatchProgressEntry?,
    val onStartOver: () -> Unit
)

/** Wires the existing watch-progress store and `smartPlay` into the detail page; no new playback behaviour. */
@Composable
internal fun rememberDetailResumeActions(
    viewModel: HubViewModel,
    detailState: HubDetailUiState,
    fallbackMeta: MediaItemMeta
): DetailResumeActions {
    val resumeEntry by rememberResumeEntry(
        store = viewModel.watchProgressStore,
        meta = detailState.meta,
        episode = if (detailState.meta?.isTv == true) detailState.selectedEpisode else null,
        refreshKey = detailState.episodeProgressMap
    )
    val scope = rememberCoroutineScope()
    return DetailResumeActions(resumeEntry) {
        val m = detailState.meta ?: fallbackMeta
        val ep = if (m.isTv) detailState.selectedEpisode else null
        scope.launch {
            // Existing store API: drop this title's saved position so playback begins at 0:00.
            withContext(Dispatchers.IO) {
                runCatching {
                    viewModel.watchProgressStore.removeEntry(m.tmdbId, m.mediaType, ep?.seasonNumber, ep?.episodeNumber)
                }
            }
            viewModel.smartPlay(m, ep?.seasonNumber, ep?.episodeNumber, ep?.title)
        }
    }
}
