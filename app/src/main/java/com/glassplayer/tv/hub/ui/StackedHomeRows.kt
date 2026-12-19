package com.glassplayer.tv.hub.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.tmdbImageUrl
import com.glassplayer.tv.hub.focus.SafeFocus
import com.glassplayer.tv.hub.home.HomeRow
import kotlinx.coroutines.delay
import java.util.Locale

// ---- Pure helpers (unit-tested in StackedHomeRowsTest) -------------------------------------------------------------

/** Index of the row that gets initial focus: the saved deck when it is still a row, else the first one. */
internal fun entryRowIndex(deckKeys: List<String>, savedKey: String?): Int =
    deckKeys.indexOf(savedKey).coerceAtLeast(0)

/** Card index to restore when UP/DOWN re-enters a row: the last focused one, clamped to the row's current size. */
internal fun rowFocusRestoreIndex(saved: Int?, size: Int): Int = (saved ?: 0).coerceIn(0, (size - 1).coerceAtLeast(0))

/** A remote deck loads when its row is composed (i.e. scrolled near view) and it has nothing yet and is idle. */
internal fun shouldLazyLoadRow(isLazyRemote: Boolean, hasItems: Boolean, isLoading: Boolean): Boolean =
    isLazyRemote && !hasItems && !isLoading

/** One poster / landscape card of a stacked row, already resolved from the D2 builder row. */
internal data class RowCardModel(
    val key: String,
    val title: String,
    val subtitle: String,
    val artUrl: String?,
    val badge: String?,
    val newEpisode: Boolean,
    val progress: Float?,
    val meta: MediaItemMeta,
    val resume: WatchProgressEntry?
)

internal fun WatchProgressEntry.toMeta() = MediaItemMeta(
    tmdbId = tmdbId, imdbId = imdbId, mediaType = mediaType, title = title,
    posterPath = posterPath, backdropPath = backdropPath
)

/** Cards of one deck: Continue Watching (landscape + progress), My List, or any meta deck. Presentation only. */
internal fun buildRowCards(
    deck: SpatialDeckKind,
    row: HomeRow?,
    fallbackItems: List<MediaItemMeta>,
    trendingById: Map<Int, MediaItemMeta>,
    newEpisodeBadges: Map<Int, String>,
    tvBadge: String = "TV",
    cwSubtitle: (WatchProgressEntry) -> String
): List<RowCardModel> = when (deck) {
    SpatialDeckKind.CONTINUE_WATCHING -> row?.entries.orEmpty().map { e ->
        val newEp = if (e.mediaType.equals("tv", true)) newEpisodeBadges[e.tmdbId] else null
        RowCardModel(
            key = "spatial_cw_${e.storageKey}", title = e.title, subtitle = cwSubtitle(e),
            artUrl = tmdbImageUrl(e.backdropPath, "w780") ?: tmdbImageUrl(e.posterPath, "w500"),
            badge = newEp ?: if (e.mediaType.equals("tv", true)) tvBadge else null, newEpisode = newEp != null,
            progress = e.progressPercent / 100f, meta = e.toMeta(), resume = e
        )
    }
    SpatialDeckKind.MY_LIBRARY -> row?.watchlist.orEmpty().map { w ->
        val newEp = if (w.mediaType.equals("tv", true)) newEpisodeBadges[w.tmdbId] else null
        RowCardModel(
            key = "spatial_wl_${w.mediaType}_${w.tmdbId}", title = w.title, subtitle = w.year.orEmpty(),
            artUrl = w.posterUrl("w500"),
            badge = newEp ?: if (w.mediaType.equals("tv", true)) tvBadge else null, newEpisode = newEp != null,
            progress = null,
            meta = trendingById[w.tmdbId] ?: MediaItemMeta(
                tmdbId = w.tmdbId, mediaType = w.mediaType, title = w.title,
                year = w.year?.toIntOrNull(), posterPath = w.posterPath
            ),
            resume = null
        )
    }
    else -> (row?.metas ?: fallbackItems).map { m ->
        RowCardModel(
            key = "spatial_${deck.deckKey}_${m.mediaType}_${m.tmdbId}", title = m.title,
            subtitle = listOfNotNull(
                m.year?.toString(),
                if (m.rating > 0.1) String.format(Locale.US, "★ %.1f", m.rating) else null
            ).joinToString(" · "),
            artUrl = m.posterUrl("w500"), badge = if (m.isTv) tvBadge else null, newEpisode = false,
            progress = null, meta = m, resume = null
        )
    }
}

private fun cwSubtitleFor(ctx: Context, e: WatchProgressEntry): String {
    val pct = e.progressPercent.toInt()
    val s = e.season
    val ep = e.episode
    return if (s != null && ep != null) ctx.getString(R.string.home_cw_episode_progress, s, ep, pct)
    else ctx.getString(R.string.home_cw_percent_watched, pct)
}

// ---- Composables ---------------------------------------------------------------------------------------------------

private val POSTER_W = 112.dp
private val POSTER_H = 168.dp
private val LANDSCAPE_W = 190.dp
private val LANDSCAPE_H = 107.dp
private const val SKELETON_SLOTS = 6

/**
 * Vertically stacked D2 rows (title + horizontal strip) like Netflix / Apple TV / Google TV. Host gives it a fixed
 * height so ~1.5 rows peek below the hero. Per-row focus memory: UP/DOWN re-enters a row on the card last focused
 * there. Directions follow [androidx.compose.ui.platform.LocalLayoutDirection] (LazyRow mirrors in Arabic).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun StackedHomeRows(
    decks: List<SpatialDeckKind>,
    rowByDeck: Map<SpatialDeckKind, HomeRow>,
    state: HubHomeUiState,
    trendingById: Map<Int, MediaItemMeta>,
    newEpisodeBadges: Map<Int, String>,
    kidsViewer: Boolean,
    entryDeckKey: String?,
    focusNonce: Int,
    entryFocus: FocusRequester,
    rowsAnchor: FocusRequester,
    topNavFocus: FocusRequester,
    onFocusHero: (MediaItemMeta) -> Unit,
    onOpenDetails: (MediaItemMeta) -> Unit,
    onResumeWatching: (WatchProgressEntry) -> Unit,
    onOpenQuickMenu: (MediaItemMeta) -> Unit,
    onLoadMoreTrending: ((String) -> Unit)?,
    onLoadSpatialDeck: ((String, Boolean) -> Unit)?,
    onOpenSpatialDeckGrid: ((String, List<MediaItemMeta>, String) -> Unit)?,
    onSpatialNavStateChanged: ((String, Int) -> Unit)?,
    onDeckFocused: (SpatialDeckKind) -> Unit,
    onCwFocus: (MediaItemMeta?) -> Unit,
    onOpenExplore: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    val savedKey = remember { state.spatialActiveDeckKey }
    val memory = remember {
        mutableMapOf<String, Int>().apply { savedKey?.let { put(it, state.spatialCarouselIndex.coerceAtLeast(0)) } }
    }
    val keys = decks.map { it.deckKey }
    val entryIdx = entryRowIndex(keys, entryDeckKey ?: savedKey)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = entryIdx)

    LaunchedEffect(decks.isNotEmpty(), entryDeckKey, focusNonce) {
        if (decks.isEmpty()) return@LaunchedEffect
        runCatching { listState.scrollToItem(entryIdx) }
        delay(40)
        if (!SafeFocus.requestWhenAttached(entryFocus)) SafeFocus.requestWhenAttached(rowsAnchor)
    }

    // Lazy remote decks load through one queue: one request in flight, row order, no automatic second attempt.
    var queue by remember { mutableStateOf(LazyDeckQueue()) }
    val lazyKeys = decks.filter { it.isLazyRemote }.map { it.deckKey }
    LaunchedEffect(queue, lazyKeys, rowByDeck, state.spatialDeckItems, state.spatialDeckSettled) {
        val load = onLoadSpatialDeck ?: return@LaunchedEffect
        val next = queue.step(
            rowOrder = lazyKeys,
            hasItems = { key ->
                val deck = decks.first { it.deckKey == key }
                (rowByDeck[deck]?.metas ?: state.spatialDeckItems[key]).orEmpty().isNotEmpty()
            },
            settled = { state.spatialDeckSettled[it] ?: 0 }
        )
        val started = next.inFlight?.takeIf { it != queue.inFlight }
        queue = next
        if (started != null) load(started, false)
    }
    // A load that was cancelled or refused never settles: give the slot back once the ViewModel is not on it.
    val stalled = queue.inFlight?.takeIf { it != state.spatialDeckLoadingKey }
    LaunchedEffect(stalled) {
        if (stalled != null) {
            delay(LAZY_DECK_STALL_MS)
            queue = queue.abandon(stalled)
        }
    }

    FocusPivotScroll(listState) { LazyColumn(
        state = listState,
        // Always composed while there are rows, so the capsule's DOWN never points at a card that is not there.
        modifier = modifier.focusRequester(rowsAnchor).focusGroup(),
        contentPadding = PaddingValues(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        itemsIndexed(decks, key = { _, d -> "row_${d.deckKey}" }, contentType = { _, _ -> "stacked_row" }) { rowIdx, deck ->
            val row = rowByDeck[deck]
            val title = row?.let { homeRowTitle(it, kidsViewer) }
                ?: if (deck == SpatialDeckKind.EXPLORE) stringResource(R.string.home_row_explore) else deck.label
            val fallback = state.spatialDeckItems[deck.deckKey].orEmpty()
            val tvBadge = stringResource(R.string.home_badge_tv)
            val cards = remember(deck, row, fallback, trendingById, newEpisodeBadges, tvBadge) {
                buildRowCards(deck, row, fallback, trendingById, newEpisodeBadges, tvBadge) { cwSubtitleFor(ctx, it) }
            }
            val isLoading = state.spatialDeckLoadingKey == deck.deckKey
            // Remote decks ask to load only while their row is composed (scrolled near view), never all at once.
            val needsLoad = shouldLazyLoadRow(deck.isLazyRemote, cards.isNotEmpty(), isLoading = false)
            DisposableEffect(deck, needsLoad) {
                if (needsLoad) queue = queue.want(deck.deckKey)
                onDispose { queue = queue.drop(deck.deckKey) }
            }
            if (cards.isEmpty() && deck != SpatialDeckKind.EXPLORE && !isLoading && !deck.isLazyRemote) return@itemsIndexed
            StackedRow(
                deck = deck, title = title, cards = cards, isLoading = isLoading,
                needsRetry = queue.needsRetry(deck.deckKey), onRetry = { queue = queue.retry(deck.deckKey) },
                isEntryRow = deck.deckKey == (keys.getOrNull(entryIdx)), isFirstRow = rowIdx == 0,
                entryFocus = entryFocus, topNavFocus = topNavFocus, memory = memory,
                onFocusHero = onFocusHero, onOpenDetails = onOpenDetails, onResumeWatching = onResumeWatching,
                onOpenQuickMenu = onOpenQuickMenu, onLoadMoreTrending = onLoadMoreTrending,
                onLoadSpatialDeck = onLoadSpatialDeck, onOpenSpatialDeckGrid = onOpenSpatialDeckGrid,
                onSpatialNavStateChanged = onSpatialNavStateChanged, onDeckFocused = onDeckFocused,
                onCwFocus = onCwFocus, onOpenExplore = onOpenExplore
            )
        }
    } }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun StackedRow(
    deck: SpatialDeckKind,
    title: String,
    cards: List<RowCardModel>,
    isLoading: Boolean,
    needsRetry: Boolean,
    onRetry: () -> Unit,
    isEntryRow: Boolean,
    isFirstRow: Boolean,
    entryFocus: FocusRequester,
    topNavFocus: FocusRequester,
    memory: MutableMap<String, Int>,
    onFocusHero: (MediaItemMeta) -> Unit,
    onOpenDetails: (MediaItemMeta) -> Unit,
    onResumeWatching: (WatchProgressEntry) -> Unit,
    onOpenQuickMenu: (MediaItemMeta) -> Unit,
    onLoadMoreTrending: ((String) -> Unit)?,
    onLoadSpatialDeck: ((String, Boolean) -> Unit)?,
    onOpenSpatialDeckGrid: ((String, List<MediaItemMeta>, String) -> Unit)?,
    onSpatialNavStateChanged: ((String, Int) -> Unit)?,
    onDeckFocused: (SpatialDeckKind) -> Unit,
    onCwFocus: (MediaItemMeta?) -> Unit,
    onOpenExplore: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val context = LocalContext.current
    val landscape = deck == SpatialDeckKind.CONTINUE_WATCHING
    val cardW = if (landscape) LANDSCAPE_W else POSTER_W
    val cardH = if (landscape) LANDSCAPE_H else POSTER_H
    val playedKey = remember(deck) { if (landscape) returnFocus.take(ReturnFocus.HOME_CONTINUE_WATCHING) else null }
    val playedIdx = cards.indexOfFirst { it.key == playedKey }.takeIf { it >= 0 }
    val restoreIdx = rowFocusRestoreIndex(playedIdx ?: memory[deck.deckKey], cards.size)
    var focusedIdx by remember(deck) { mutableIntStateOf(restoreIdx) }
    val ownRequester = remember { FocusRequester() }
    val requester = if (isEntryRow) entryFocus else ownRequester
    val rowState = rememberLazyListState(initialFirstVisibleItemIndex = restoreIdx)
    // The refresh after playback reorders Continue Watching later than focusedIdx was first set.
    var syncedIdx by remember(deck) { mutableIntStateOf(restoreIdx) }
    LaunchedEffect(playedIdx) {
        val target = playedSyncTarget(playedIdx, focusedIdx, syncedIdx) ?: return@LaunchedEffect
        focusedIdx = target
        syncedIdx = target
        memory[deck.deckKey] = target
        rowState.scrollToItem(target)
    }
    val upToTop = if (isFirstRow) Modifier.focusProperties { up = topNavFocus } else Modifier
    val content = rowContent(deck == SpatialDeckKind.EXPLORE, cards.isNotEmpty(), isLoading, deck.isLazyRemote, needsRetry)
    // Clamped: a row that shrank must still put its requester on a card that exists.
    val targetIdx = rowTargetIndex(content, focusedIdx, cards.size)
    // A focused placeholder that gets replaced (skeleton -> cards / Retry) hands focus to the new content.
    val liveContent by rememberUpdatedState(content)
    var heldBy by remember(deck) { mutableStateOf<RowContent?>(null) }
    LaunchedEffect(content) {
        if (reclaimsFocus(heldBy, content)) {
            heldBy = null
            SafeFocus.requestWhenAttached(requester)
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            color = palette.textPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = HubSafeArea.Horizontal, vertical = 2.dp)
        )
        LazyRow(
            state = rowState,
            // Re-enter the row on the card last focused in it (requester sits on exactly that composed card).
            modifier = Modifier.focusProperties { enter = { if (cards.isNotEmpty()) requester else FocusRequester.Default } }
                .focusGroup(),
            contentPadding = PaddingValues(horizontal = HubSafeArea.Horizontal, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            if (deck == SpatialDeckKind.EXPLORE) {
                item(key = "explore_open") {
                    RowActionCard(Icons.Rounded.Explore, stringResource(R.string.home_row_explore), "", cardW, cardH,
                        false, Modifier.focusRequester(requester).then(upToTop)) { onOpenExplore() }
                }
            } else if (content == RowContent.SKELETON) {
                items(SKELETON_SLOTS, key = { "loading_${deck.deckKey}_$it" }) { slot ->
                    var focused by remember { mutableStateOf(false) }
                    Column { Box(
                        modifier = (if (slot == targetIdx) Modifier.focusRequester(requester) else Modifier)
                            .then(upToTop)
                            .size(cardW, cardH).clip(RoundedCornerShape(14.dp))
                            .background(palette.surface.copy(alpha = 0.65f))
                            .border(if (focused) 2.dp else 1.dp, if (focused) palette.focusFill else palette.borderSubtle, RoundedCornerShape(14.dp))
                            .onFocusChanged {
                                heldBy = heldAfterFocusEvent(heldBy, RowContent.SKELETON, liveContent, focused, it.isFocused)
                                focused = it.isFocused
                                if (it.isFocused) onDeckFocused(deck)
                            }
                            .focusable(),
                        contentAlignment = Alignment.Center
                    ) {
                        if (slot == 0) CircularProgressIndicator(color = palette.textPrimary, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                    }
                    PosterCaption() }
                }
            } else if (content == RowContent.RETRY) {
                item(key = "retry_${deck.deckKey}") {
                    var focused by remember { mutableStateOf(false) }
                    val track = Modifier.onFocusChanged {
                        heldBy = heldAfterFocusEvent(heldBy, RowContent.RETRY, liveContent, focused, it.isFocused)
                        focused = it.isFocused
                    }
                    Column { RowActionCard(Icons.Rounded.Refresh, stringResource(R.string.home_row_retry), title, cardW, cardH,
                        false, Modifier.focusRequester(requester).then(upToTop).then(track)) { onRetry() }
                    PosterCaption() }
                }
            } else {
                itemsIndexed(cards, key = { _, c -> c.key }, contentType = { _, _ -> if (landscape) "cw_card" else "poster" }) { index, c ->
                    val isNew = c.newEpisode
                    HubPosterCard(
                        title = c.title,
                        subtitle = c.subtitle,
                        posterUrl = c.artUrl,
                        badge = c.badge,
                        badgeTint = if (isNew) Color(0xE61F2A12) else Color(0xCC0D1017),
                        badgeBorderTint = if (isNew) HubTokens.AccentWarn.copy(alpha = 0.9f) else Color(0x66FFFFFF),
                        badgeTextColor = if (isNew) HubTokens.AccentWarn else Color.White,
                        progressFraction = c.progress,
                        width = cardW,
                        height = cardH,
                        maxDecodeWidthPx = if (landscape) CONTINUE_WATCHING_MAX_DECODE_WIDTH_PX else null,
                        modifier = (if (index == targetIdx)Modifier.focusRequester(requester) else Modifier)
                            .then(upToTop)
                            .onFocusChanged { fs ->
                                if (landscape && !fs.isFocused) onCwFocus(null)
                            },
                        onClick = {
                            onSpatialNavStateChanged?.invoke(deck.deckKey, index)
                            val resume = c.resume
                            if (resume != null) {
                                returnFocus.save(ReturnFocus.HOME_CONTINUE_WATCHING, c.key)
                                onResumeWatching(resume)
                            } else onOpenDetails(c.meta)
                        },
                        onLongClick = { onOpenQuickMenu(c.meta) },
                        onFocused = {
                            focusedIdx = index
                            memory[deck.deckKey] = index
                            onDeckFocused(deck)
                            onSpatialNavStateChanged?.invoke(deck.deckKey, index)
                            if (landscape) onCwFocus(c.meta)
                            onFocusHero(c.meta)
                            prefetchBackdrop(context, cards.getOrNull(index + 1)?.meta?.backdropUrl("w1280"), fullBleed = true)
                            prefetchBackdrop(context, cards.getOrNull(index - 1)?.meta?.backdropUrl("w1280"), fullBleed = true)
                            requestRowPageIfNeeded(deck.deckKey, index, cards.size, deck.isLazyRemote, onLoadMoreTrending, onLoadSpatialDeck)
                        }
                    )
                }
                if (!landscape && deck != SpatialDeckKind.MY_LIBRARY && onOpenSpatialDeckGrid != null) {
                    item(key = "browse_all_${deck.deckKey}") {
                        RowActionCard(
                            Icons.Rounded.GridView,
                            if (isLoading) stringResource(R.string.home_row_loading) else stringResource(R.string.home_row_view_all),
                            title, cardW, cardH, isLoading, upToTop
                        ) { onOpenSpatialDeckGrid(title, cards.map { it.meta }, deck.deckKey) }
                    }
                }
            }
        }
    }
}

/** One glass action tile at the end of / in place of a row: View All, Retry, or Explore. */
@Composable
private fun RowActionCard(
    icon: ImageVector,
    label: String,
    sub: String,
    width: Dp,
    height: Dp,
    busy: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> palette.focusFill
        palette.isLight -> Color(0xCCFFFFFF)
        else -> Color(0x88141925)
    }
    val fg = if (focused) palette.focusText else palette.textPrimary
    Column(
        modifier = modifier
            .size(width, height)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, if (focused) palette.focusFill else palette.borderSubtle, RoundedCornerShape(14.dp))
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (busy) CircularProgressIndicator(color = fg, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
        else Icon(imageVector = icon, contentDescription = label, tint = fg, modifier = Modifier.size(26.dp))
        Spacer(modifier = Modifier.height(8.dp))
        Text(text = label, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        if (sub.isNotBlank()) {
            Text(text = sub, color = fg.copy(alpha = 0.72f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
