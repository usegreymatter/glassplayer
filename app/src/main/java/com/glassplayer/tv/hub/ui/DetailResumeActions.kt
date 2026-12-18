package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.WatchProgressEntry

/** What the film page needs for the Resume label and "Start over". Pure UI wiring: no store access. */
internal class DetailResumeActions(
    val resumeEntry: WatchProgressEntry?,
    val onStartOver: () -> Unit
)

/**
 * Resume state comes from [HubDetailUiState.resumeEntry] (kept fresh by the ViewModel). "Start over"
 * hands a start-from-beginning intent to `smartPlay`; the saved position is left untouched until
 * playback actually runs and normal progress saving replaces it.
 */
@Composable
internal fun rememberDetailResumeActions(
    viewModel: HubViewModel,
    detailState: HubDetailUiState,
    fallbackMeta: MediaItemMeta
): DetailResumeActions = DetailResumeActions(detailState.resumeEntry) {
    val m = detailState.meta ?: fallbackMeta
    val ep = if (m.isTv) detailState.selectedEpisode else null
    viewModel.smartPlay(m, ep?.seasonNumber, ep?.episodeNumber, ep?.title, startFromBeginning = true)
}
