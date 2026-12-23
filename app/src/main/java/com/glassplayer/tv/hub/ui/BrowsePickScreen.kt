package com.glassplayer.tv.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.browse.BrowseTile
import com.glassplayer.tv.hub.browse.PickAnswers
import com.glassplayer.tv.hub.browse.PickStep
import com.glassplayer.tv.hub.browse.PickTime
import com.glassplayer.tv.hub.browse.PickWho
import com.glassplayer.tv.hub.browse.pickMoodOptions
import com.glassplayer.tv.hub.browse.pickReason
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.focus.SafeFocus
import com.glassplayer.tv.hub.versions.rememberLabelLang

private data class PickOption(val label: String, val next: PickAnswers)

private val PickTime.labelRes: Int
    get() = when (this) {
        PickTime.UNDER_90 -> R.string.browse_time_under90
        PickTime.ABOUT_2H -> R.string.browse_time_about2h
        PickTime.ANY -> R.string.browse_time_any
    }

private val PickWho.labelRes: Int
    get() = when (this) {
        PickWho.ME -> R.string.browse_who_me
        PickWho.FAMILY -> R.string.browse_who_family
        PickWho.KIDS -> R.string.browse_who_kids
    }

/** "Help me pick tonight": up to three questions, then six picks. Back returns to the previous question. */
@Composable
internal fun BrowsePickScreen(
    kidsViewer: Boolean,
    pick: BrowsePickState,
    genreNames: Map<Int, String>,
    savedFocus: String?,
    onFocused: (String) -> Unit,
    onAnswer: (PickAnswers) -> Unit,
    onRetry: () -> Unit,
    onOpen: (MediaItemMeta) -> Unit,
    onStepBack: () -> Boolean,
    onExit: () -> Unit
) {
    BackHandler { if (!onStepBack()) onExit() }
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val answers = pick.answers
    val step = answers.step

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(vertical = HubSafeArea.Vertical),
        verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.Start
    ) {
        if (step != PickStep.DONE) {
            val total = if (kidsViewer) 2 else 3
            val options = when (step) {
                PickStep.MOOD -> pickMoodOptions(kidsViewer).map {
                    PickOption(browseTileLabel(it, genreNames), answers.copy(mood = it))
                }
                PickStep.TIME -> PickTime.entries.map {
                    PickOption(stringResource(it.labelRes), answers.withTime(it, kidsViewer))
                }
                else -> PickWho.entries.map { PickOption(stringResource(it.labelRes), answers.copy(who = it)) }
            }
            val first = remember(step) { FocusRequester() }
            LaunchedEffect(step) { SafeFocus.requestWhenAttached(first) }
            Text(
                text = stringResource(R.string.browse_step, (step.ordinal + 1).toString(), total.toString()),
                color = palette.textMuted,
                fontSize = HubType.Caption,
                letterSpacing = 0.sp,
                modifier = Modifier.padding(horizontal = HubSafeArea.Horizontal)
            )
            HubSectionHeader(
                stringResource(
                    when (step) {
                        PickStep.MOOD -> R.string.browse_q_mood
                        PickStep.TIME -> R.string.browse_q_time
                        else -> R.string.browse_q_who
                    }
                )
            )
            key(step) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = HubSafeArea.Horizontal, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    options.forEachIndexed { index, option ->
                        HubGlassPill(
                            label = option.label,
                            onClick = { onAnswer(option.next) },
                            modifier = (if (index == 0) Modifier.focusRequester(first) else Modifier).reach("answer_$index")
                        )
                    }
                }
            }
        } else {
            PickResults(pick, genreNames, savedFocus, onFocused, onRetry, onOpen, onRestart = { onAnswer(PickAnswers()) })
        }
    }
}

@Composable
private fun PickResults(
    pick: BrowsePickState,
    genreNames: Map<Int, String>,
    savedFocus: String?,
    onFocused: (String) -> Unit,
    onRetry: () -> Unit,
    onOpen: (MediaItemMeta) -> Unit,
    onRestart: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val context = LocalContext.current
    if (pick.loading) {
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = palette.textPrimary, strokeWidth = 2.dp)
        }
        return
    }
    val restartFocus = remember { FocusRequester() }
    val cardFocus = remember { FocusRequester() }
    val anchor = remember(pick.picks) { gridRestoreIndex(pick.picks, savedFocus) }
    LaunchedEffect(pick.picks, pick.failed) {
        SafeFocus.requestWhenAttached(if (pick.picks.isEmpty()) restartFocus else cardFocus)
    }
    // A Kids audience drops an adult mood's genres, so the reason must not claim that mood.
    val moodLabel = pick.answers.mood
        ?.takeUnless { pick.answers.who == PickWho.KIDS && it is BrowseTile.Mood }
        ?.let { browseTileLabel(it, genreNames) }

    HubSectionHeader(
        stringResource(
            when {
                pick.failed -> R.string.browse_load_failed
                pick.picks.isEmpty() -> R.string.browse_no_picks
                else -> R.string.browse_picks_title
            }
        )
    )
    if (pick.picks.isNotEmpty()) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            // Six across on a TV; narrower screens scroll.
            val cardWidth = ((maxWidth - HubSafeArea.Horizontal * 2 - 60.dp) / 6).coerceAtLeast(112.dp)
            LazyRow(
                state = rememberLazyListState(),
                contentPadding = PaddingValues(horizontal = HubSafeArea.Horizontal, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                itemsIndexed(pick.picks, key = { _, it -> it.returnKey }) { index, item ->
                    Column(modifier = Modifier.width(cardWidth), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        HubPosterCard(
                            title = item.title,
                            posterUrl = item.posterUrl("w342"),
                            // The cell stays six-across for the reason text; the poster is the shared row size.
                            width = cardWidth,
                            posterWidth = HubCard.PosterW,
                            height = HubCard.PosterH,
                            modifier = (if (index == anchor) Modifier.focusRequester(cardFocus) else Modifier)
                                .reach("pick_$index"),
                            onFocused = { onFocused(item.returnKey) },
                            onClick = { onOpen(item) }
                        )
                        Text(
                            text = pickReason(
                                item,
                                moodLabel,
                                runtimeLabel = { hours, minutes ->
                                    if (hours > 0) {
                                        context.getString(R.string.browse_runtime_hm, hours.toString(), minutes.toString())
                                    } else {
                                        context.getString(R.string.browse_runtime_m, minutes.toString())
                                    }
                                },
                                lang = rememberLabelLang()
                            ),
                            color = palette.textSecondary,
                            fontSize = HubType.Caption,
                            letterSpacing = 0.sp,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
    Row(
        modifier = Modifier.padding(horizontal = HubSafeArea.Horizontal),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (pick.failed) HubGlassPill(label = stringResource(R.string.home_row_retry), onClick = onRetry)
        HubGlassPill(
            label = stringResource(R.string.browse_start_over),
            onClick = onRestart,
            modifier = Modifier.focusRequester(restartFocus).reach("start_over")
        )
    }
}
