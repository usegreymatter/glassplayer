package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.TvEpisodeMeta
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.isPercentOnly
import com.glassplayer.tv.hub.data.isResumableProgress
import java.util.Locale

/** Formats a playback position as h:mm:ss (e.g. 5636000 ms -> "1:33:56"; under an hour -> "0:07:05"). */
internal fun formatResumeTime(positionMs: Long): String {
    val total = (positionMs.coerceAtLeast(0L)) / 1000L
    val h = total / 3600L
    val m = (total % 3600L) / 60L
    val s = total % 60L
    return String.format(Locale.US, "%d:%02d:%02d", h, m, s)
}

/** Returns [entry] only when the one shared rule ([isResumableProgress]) says playback would resume past 0:00. */
internal fun resumableProgressOrNull(entry: WatchProgressEntry?): WatchProgressEntry? =
    entry?.takeIf { isResumableProgress(it) }

/** Whole percent for a Trakt percent-only entry (it has no real position), else null (show a time). */
internal fun resumePercentOrNull(entry: WatchProgressEntry): Int? =
    if (entry.isPercentOnly) entry.progressPercent.toInt().coerceIn(1, 99) else null

/** Primary button text: "Resume from h:mm:ss" (or "Resume (45%)" for Trakt percent-only), else "Play S1E2" / "Play". */
@Composable
internal fun detailPlayLabel(resumeEntry: WatchProgressEntry?, episode: TvEpisodeMeta?): String = when {
    resumeEntry != null -> resumePercentOrNull(resumeEntry)
        ?.let { stringResource(R.string.detail_resume_percent, it) }
        ?: stringResource(R.string.detail_resume_from, formatResumeTime(resumeEntry.positionMs))
    episode != null -> stringResource(R.string.detail_play_episode, episode.seasonNumber, episode.episodeNumber)
    else -> stringResource(R.string.detail_play)
}
