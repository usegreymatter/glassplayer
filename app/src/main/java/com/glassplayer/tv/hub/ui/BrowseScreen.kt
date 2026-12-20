package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.browse.BrowseRow
import com.glassplayer.tv.hub.browse.BrowseRowKind
import com.glassplayer.tv.hub.browse.BrowseTile
import com.glassplayer.tv.hub.browse.QuickAction
import com.glassplayer.tv.hub.browse.browseRestoreTarget
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.focus.SafeFocus

/** The tile's name, also used as the results header. Arabic text is never letter-spaced anywhere on Browse. */
@Composable
internal fun browseTileLabel(tile: BrowseTile, genreNames: Map<Int, String>): String = when (tile) {
    is BrowseTile.Genre -> genreNames[tile.genreId] ?: TmdbClient.GENRE_ID_TO_NAME[tile.genreId].orEmpty()
    BrowseTile.Arabic -> stringResource(R.string.browse_tile_arabic)
    is BrowseTile.Decade -> stringResource(R.string.browse_decade, tile.startYear.toString())
    is BrowseTile.Mood -> stringResource(tile.vibe.labelRes)
    is BrowseTile.Service -> tile.provider.displayName
}

private val BrowseRowKind.titleRes: Int
    get() = when (this) {
        BrowseRowKind.GENRES -> R.string.browse_row_genres
        BrowseRowKind.DECADES -> R.string.browse_row_decades
        BrowseRowKind.MOODS -> R.string.browse_row_moods
        BrowseRowKind.SERVICES -> R.string.browse_row_services
    }

/** The Browse tab: the quick-pick strip over rows of tiles. */
@Composable
internal fun BrowseScreen(
    rows: List<BrowseRow>,
    genreNames: Map<Int, String>,
    art: Map<String, String>,
    savedFocus: String?,
    onFocused: (String) -> Unit,
    onTile: (BrowseTile) -> Unit,
    onJustPlay: () -> Unit,
    onHelpPick: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    // Read once on entry: where focus was when this screen was left.
    val restore = remember(rows) { browseRestoreTarget(rows, savedFocus) }
    val entry = remember { FocusRequester() }
    // List item 0 is the strip, so starting at `row` keeps whatever sits above the restored row in view.
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = restore.row.coerceAtLeast(0))
    LaunchedEffect(rows) { SafeFocus.requestWhenAttached(entry) }

    fun entryModifier(row: Int, item: Int): Modifier =
        if (row == restore.row && item == restore.item) Modifier.focusRequester(entry) else Modifier

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = HubSafeArea.Vertical, bottom = HubSafeArea.Vertical),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "quick_picks") {
            Column(
                modifier = Modifier.padding(horizontal = HubSafeArea.Horizontal),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.browse_nav),
                    color = palette.textPrimary,
                    fontSize = HubType.Headline,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    QuickButton(
                        action = QuickAction.JUST_PLAY,
                        label = stringResource(R.string.browse_just_play),
                        onClick = onJustPlay,
                        onFocused = onFocused,
                        modifier = entryModifier(-1, QuickAction.JUST_PLAY.ordinal).reach("just_play")
                    )
                    QuickButton(
                        action = QuickAction.HELP_PICK,
                        label = stringResource(R.string.browse_help_pick),
                        onClick = onHelpPick,
                        onFocused = onFocused,
                        modifier = entryModifier(-1, QuickAction.HELP_PICK.ordinal).reach("help_pick")
                    )
                }
            }
        }
        itemsIndexed(rows, key = { _, row -> row.kind.name }) { rowIndex, row ->
            val rowState = rememberLazyListState(
                initialFirstVisibleItemIndex = if (rowIndex == restore.row) restore.item else 0
            )
            Column {
                HubSectionHeader(title = stringResource(row.kind.titleRes), bottomPadding = HubSpace.S4)
                LazyRow(
                    state = rowState,
                    contentPadding = PaddingValues(horizontal = HubSafeArea.Horizontal, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    itemsIndexed(row.tiles, key = { _, tile -> tile.id }) { index, tile ->
                        val label = browseTileLabel(tile, genreNames)
                        val modifier = entryModifier(rowIndex, index).reach("tile_${tile.id}")
                        val focused = { onFocused(tile.id) }
                        when (row.kind) {
                            BrowseRowKind.SERVICES -> HubGlassPill(
                                label = label,
                                onClick = { onTile(tile) },
                                modifier = modifier,
                                onFocused = focused
                            )
                            BrowseRowKind.GENRES ->
                                BrowseTileCard(label, art[tile.id], HubCard.WideW, HubCard.WideH, { onTile(tile) }, focused, modifier)
                            else ->
                                BrowseTileCard(label, null, 150.dp, 64.dp, { onTile(tile) }, focused, modifier)
                        }
                    }
                }
            }
        }
    }
}

/**
 * The filled primary is a tile: scale plus a focus ring drawn outside its fill (its fill alone can't show focus where
 * accent and focus colours match). The secondary keeps a muted hairline at rest and fills on focus, with no ring.
 */
@Composable
private fun QuickButton(
    action: QuickAction,
    label: String,
    onClick: () -> Unit,
    onFocused: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val shape = HubShape.Pill
    Box(
        modifier = modifier
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused(action.name)
            }
            .then(if (action.filled) Modifier.hubFocus(focused, shape) else Modifier)
            .clip(shape)
            .clickable(onClick = onClick)
            .padding(HubSpace.S4)
    ) {
        Box(
            modifier = Modifier
                .clip(shape)
                .then(
                    when {
                        action.filled -> Modifier.background(palette.accent)
                        focused -> Modifier.background(palette.focusFill)
                        else -> Modifier.border(HubStroke.Hairline, palette.textMuted, shape)
                    }
                )
                .padding(horizontal = 20.dp, vertical = 10.dp)
        ) {
            Text(
                text = label,
                color = when {
                    action.filled -> palette.canvas
                    focused -> palette.focusText
                    else -> palette.textPrimary
                },
                fontSize = HubType.Label,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** A landscape tile, over its backdrop when there is one. */
@Composable
private fun BrowseTileCard(
    label: String,
    artUrl: String?,
    width: Dp,
    height: Dp,
    onClick: () -> Unit,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val shape = HubShape.Card
    val request = rememberOptimizedImageRequest(LocalContext.current, artUrl, width, height)
    Box(
        modifier = modifier
            .size(width, height)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .hubFocus(focused, shape)
            .clip(shape)
            .background(palette.surface)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.BottomStart
    ) {
        if (request != null) {
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                Modifier.fillMaxSize()
                    .background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.82f)))
            )
        }
        Text(
            text = label,
            color = if (request != null) Color.White else palette.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        )
        // Resting hairline, drawn last so the artwork never covers it.
        if (!focused) Box(Modifier.fillMaxSize().border(HubStroke.Hairline, palette.borderSubtle, shape))
    }
}
