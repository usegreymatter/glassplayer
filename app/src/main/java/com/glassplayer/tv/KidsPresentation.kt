package com.glassplayer.tv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.res.stringResource
import com.glassplayer.tv.hub.ui.HubPlaybackSession
import com.glassplayer.tv.hub.ui.LocalKidsViewer
import com.glassplayer.tv.hub.versions.LabelLang
import com.glassplayer.tv.hub.versions.joinMeta
import com.glassplayer.tv.hub.versions.rememberLabelLang

/*
 * Kids Mode presentation boundary. Raw names stay in the engine, the request and stored data; a Kids viewer
 * sees (and the player sends) only text made here. Nothing in this file changes playback identity.
 */

/** Localized words that stand in for raw names. */
@Immutable
data class KidsWords(val video: String, val chapterTemplate: String, val error: String) {
    fun chapter(number: Int): String = String.format(chapterTemplate, number)
}

internal fun kidsText(kids: Boolean, raw: String, safe: String): String = if (kids) safe else raw

/** The one rule for a chapter name that is shown or sent. [index] is 0-based; [words] gets the 1-based number. */
internal fun shownChapterTitle(kids: Boolean, index: Int, raw: String, words: (Int) -> String): String =
    if (kids) words(index + 1) else raw

/** Same times and indexes. Never feed the result to skip or credits detection: that reads raw chapters. */
internal fun shownChapters(kids: Boolean, chapters: List<MediaChapter>, words: (Int) -> String): List<MediaChapter> =
    if (!kids) chapters else chapters.mapIndexed { i, c -> c.copy(title = shownChapterTitle(true, i, c.title, words)) }

/**
 * A track title is file data. Only what [trackLabels] reads from it survives: a full language name, or the
 * SDH / forced / commentary keywords. Never a localized label.
 */
private fun MediaTrack.kidsSafe(): MediaTrack {
    val name = title.trim()
    val safe = if (LANGUAGE_OPTIONS.any { it.label.equals(name, ignoreCase = true) }) name else listOfNotNull(
        "SDH".takeIf { SDH_TITLE.containsMatchIn(name) },
        "Forced".takeIf { FORCED_TITLE.containsMatchIn(name) },
        "Commentary".takeIf { COMMENTARY_TITLE.containsMatchIn(name) }
    ).joinToString(" ")
    return copy(title = safe)
}

/** Adults get the same instance. Chapters are left raw on purpose (see [shownChapters]). */
internal fun PlayerUiState.presentedFor(kids: Boolean, catalogTitle: String?, words: KidsWords): PlayerUiState =
    if (!kids) this else copy(
        title = catalogTitle?.takeIf { it.isNotBlank() } ?: words.video,
        audioTracks = audioTracks.map { it.kidsSafe() },
        subtitleTracks = subtitleTracks.map { it.kidsSafe() },
        errorMessage = errorMessage?.let { if (it.isBlank()) it else words.error }
    )

/** Series + SxEy + episode name, from catalogue values only; null without a catalogue title. */
internal fun kidsCatalogTitle(
    series: String?,
    seasonTag: String?,
    episodeTag: String?,
    episodeName: String?,
    lang: LabelLang
): String? {
    val name = series?.takeIf { it.isNotBlank() } ?: return null
    val number = listOfNotNull(seasonTag, episodeTag).joinToString(" ")
    return joinMeta(listOf(name, number, episodeName.orEmpty()).filter { it.isNotBlank() }, lang)
}

/** Launch-screen title when the catalogue has none. */
internal fun launchFallbackTitle(kids: Boolean, presented: String, engine: String, request: String): String =
    if (kids) presented else engine.takeIf { it.isNotBlank() && it != "GlassPlayer" }
        ?: request.takeIf { it.isNotBlank() }
        ?: engine

/** [state] is for the screen; the functions read the viewer at call time, for callbacks and outgoing text. */
internal class PresentedPlayback(
    val state: PlayerUiState,
    private val kids: State<Boolean>,
    private val catalogTitle: String?,
    private val words: KidsWords
) {
    fun shown(raw: String, safe: String): String = kidsText(kids.value, raw, safe)
    fun outgoing(rawTitle: String): String = shown(rawTitle, catalogTitle ?: words.video)
    fun chapters(raw: List<MediaChapter>): List<MediaChapter> = shownChapters(kids.value, raw, words::chapter)
    fun launchTitle(engine: String, request: String): String =
        launchFallbackTitle(kids.value, state.title, engine, request)
}

/** Pass the chrome state (position zeroed), so position ticks neither allocate nor recompose. */
@Composable
internal fun rememberPresentedPlayback(raw: PlayerUiState, session: HubPlaybackSession?): PresentedPlayback {
    val kids = rememberUpdatedState(LocalKidsViewer.current)
    val video = stringResource(R.string.player_neutral_video)
    val chapter = stringResource(R.string.player_chapter_number)
    val error = stringResource(R.string.player_neutral_error)
    val words = remember(video, chapter, error) { KidsWords(video, chapter, error) }
    val seasonTag = session?.season?.let { stringResource(R.string.player_season_tag, it) }
    val episodeTag = session?.episode?.let { stringResource(R.string.player_episode_tag, it) }
    val catalog = kidsCatalogTitle(session?.meta?.title, seasonTag, episodeTag, session?.episodeTitle, rememberLabelLang())
    val isKids = kids.value
    val state = remember(raw, isKids, catalog, words) { raw.presentedFor(isKids, catalog, words) }
    return remember(state, catalog, words) { PresentedPlayback(state, kids, catalog, words) }
}
