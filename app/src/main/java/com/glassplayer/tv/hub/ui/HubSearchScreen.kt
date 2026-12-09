package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.hub.data.MediaItemMeta
import java.util.Locale

private data class QuickSearchChip(
    val label: String,
    val genreName: String? = null,
    val mediaType: String = "movie"
)

private val QUICK_SEARCH_CHIPS = listOf(
    QuickSearchChip("Trending Movies", null, "movie"),
    QuickSearchChip("Trending TV", null, "tv"),
    QuickSearchChip("Sci-Fi", "Science Fiction", "movie"),
    QuickSearchChip("Thriller", "Thriller", "movie"),
    QuickSearchChip("Action", "Action", "movie"),
    QuickSearchChip("Comedy", "Comedy", "movie"),
    QuickSearchChip("Animation", "Animation", "movie"),
    QuickSearchChip("Drama Series", "Drama", "tv"),
    QuickSearchChip("Documentary", "Documentary", "movie")
)

/**
 * Minimal Glass TV Search screen — works with or without an OpenAI key.
 * Provides an on-screen TV search field, quick trending/genre chips, and a 5-column TMDB poster grid.
 */
@Composable
fun HubSearchScreen(
    state: HubSearchUiState,
    gridState: LazyGridState = rememberLazyGridState(),
    onBack: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSubmitSearch: (String) -> Unit = onQueryChange,
    onClearQuery: () -> Unit,
    onSelectQuickChip: (label: String, genreName: String?, mediaType: String) -> Unit,
    onOpenDetails: (MediaItemMeta) -> Unit,
    onVoiceClick: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val keyboardController = LocalSoftwareKeyboardController.current
    val searchFieldFocus = remember { FocusRequester() }
    val firstChipFocus = remember { FocusRequester() }
    val firstResultFocus = remember { FocusRequester() }
    var containerFocused by remember { mutableStateOf(false) }
    var fieldFocused by remember { mutableStateOf(false) }
    var focusResultsAfterSubmit by remember { mutableStateOf(false) }
    val barFocused = containerFocused || fieldFocused

    fun activateKeyboard() {
        runCatching { searchFieldFocus.requestFocus() }
        keyboardController?.show()
    }

    fun submitAndFocusResults() {
        keyboardController?.hide()
        focusResultsAfterSubmit = true
        onSubmitSearch(state.query)
        if (state.results.isNotEmpty()) {
            focusResultsAfterSubmit = false
            runCatching { firstResultFocus.requestFocus() }
        }
    }

    // Only auto-focus text input when fresh & empty — returning from Detail preserves grid scroll & avoids reopening TV IME
    LaunchedEffect(Unit) {
        if (state.results.isEmpty() && state.query.isEmpty()) {
            runCatching { searchFieldFocus.requestFocus() }
        }
    }

    LaunchedEffect(state.results, state.isSearching, focusResultsAfterSubmit) {
        if (focusResultsAfterSubmit && !state.isSearching) {
            focusResultsAfterSubmit = false
            if (state.results.isNotEmpty()) {
                runCatching { firstResultFocus.requestFocus() }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas)
            .padding(horizontal = 44.dp, vertical = 24.dp)
    ) {
        // Top Header + Search Bar + Voice Shortcut
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            HubGlassPill(
                label = "Back",
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                onClick = onBack
            )

            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (barFocused) palette.pillSelectedFill else palette.surface)
                    .border(
                        width = if (barFocused) 2.dp else 1.dp,
                        color = if (barFocused) palette.focusFill else palette.borderSubtle,
                        shape = RoundedCornerShape(999.dp)
                    )
                    .onFocusChanged { containerFocused = it.isFocused }
                    .clickable { activateKeyboard() }
                    .onPreviewKeyEvent { keyEvent ->
                        if (keyEvent.type == KeyEventType.KeyDown) {
                            when (keyEvent.key) {
                                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                    activateKeyboard()
                                    true
                                }
                                Key.DirectionDown -> {
                                    runCatching { firstChipFocus.requestFocus() }
                                    true
                                }
                                else -> false
                            }
                        } else {
                            false
                        }
                    }
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = "Search",
                    tint = palette.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (state.query.isEmpty()) {
                        Text(
                            text = "Search movies, TV shows, actors...",
                            color = palette.textMuted,
                            fontSize = 15.sp
                        )
                    }
                    BasicTextField(
                        value = state.query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = TextStyle(
                            color = palette.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        cursorBrush = SolidColor(palette.textPrimary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { submitAndFocusResults() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(searchFieldFocus)
                            .onFocusChanged { fieldFocused = it.isFocused }
                            .onPreviewKeyEvent { keyEvent ->
                                if (keyEvent.type == KeyEventType.KeyDown) {
                                    when (keyEvent.key) {
                                        Key.DirectionCenter -> {
                                            keyboardController?.show()
                                            true
                                        }
                                        Key.Enter, Key.NumPadEnter -> {
                                            if (state.query.isNotBlank()) {
                                                submitAndFocusResults()
                                            } else {
                                                keyboardController?.show()
                                            }
                                            true
                                        }
                                        Key.DirectionDown -> {
                                            runCatching { firstChipFocus.requestFocus() }
                                            true
                                        }
                                        else -> false
                                    }
                                } else {
                                    false
                                }
                            }
                    )
                }
                if (state.isSearching) {
                    CircularProgressIndicator(
                        color = palette.textPrimary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            if (state.query.isNotBlank()) {
                HubGlassPill(
                    label = "Search",
                    icon = Icons.Rounded.Search,
                    selected = true,
                    onClick = { submitAndFocusResults() }
                )
            }

            if (state.query.isNotEmpty() || state.activeChip != null) {
                HubGlassPill(
                    label = "Clear",
                    icon = Icons.Rounded.Close,
                    onClick = onClearQuery
                )
            }

            HubGlassPill(
                label = "Voice",
                icon = Icons.Rounded.Mic,
                accentBorder = palette.textPrimary.copy(alpha = 0.45f),
                onClick = onVoiceClick
            )
        }

        Text(
            text = "Press OK to type · or click 🎤 Voice",
            color = palette.textMuted,
            fontSize = 12.sp,
            modifier = Modifier.padding(start = 104.dp, top = 6.dp)
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Quick Genre & Trending Chips
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            itemsIndexed(QUICK_SEARCH_CHIPS, key = { _, chip -> chip.label }) { idx, chip ->
                HubGlassPill(
                    label = chip.label,
                    selected = state.activeChip == chip.label,
                    onClick = { onSelectQuickChip(chip.label, chip.genreName, chip.mediaType) },
                    modifier = if (idx == 0) Modifier.focusRequester(firstChipFocus) else Modifier
                )
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        // Results / Status Area
        when {
            !state.errorMessage.isNullOrBlank() -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (palette.isLight) Color(0x1FB91C1C) else Color(0xCC241216))
                        .border(1.dp, HubTokens.AccentDanger.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                        .padding(20.dp)
                ) {
                    Text(text = state.errorMessage, color = palette.textPrimary, fontSize = 14.sp)
                }
            }

            state.results.isNotEmpty() -> {
                val heading = when {
                    state.query.isNotBlank() -> "${state.results.size} results for \"${state.query}\""
                    !state.activeChip.isNullOrBlank() -> "${state.activeChip} · ${state.results.size} titles"
                    else -> "${state.results.size} titles"
                }
                Text(
                    text = heading,
                    color = palette.textSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    val columns = adaptiveGridColumns(maxWidth.value.toInt())
                    val spacing = 16.dp
                    val cardWidth = ((maxWidth - spacing * (columns - 1)) / columns).coerceIn(96.dp, 180.dp)
                    val cardHeight = cardWidth * 1.45f

                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(columns),
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(spacing),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                        contentPadding = PaddingValues(bottom = 28.dp)
                    ) {
                        itemsIndexed(state.results, key = { _, it -> "${it.mediaType}_${it.tmdbId}" }) { idx, item ->
                            val sub = listOfNotNull(
                                item.year?.toString(),
                                if (item.rating > 0.1) String.format(Locale.US, "★ %.1f", item.rating) else null
                            ).joinToString(" · ")
                            HubPosterCard(
                                title = item.title,
                                subtitle = sub,
                                posterUrl = item.posterUrl("w342"),
                                badge = if (item.isTv) "TV" else "MOVIE",
                                width = cardWidth,
                                height = cardHeight,
                                modifier = if (idx == 0) Modifier.focusRequester(firstResultFocus) else Modifier,
                                onClick = { onOpenDetails(item) }
                            )
                        }
                    }
                }
            }

            state.isSearching -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = palette.textPrimary, strokeWidth = 2.5.dp)
                }
            }

            state.query.isNotBlank() -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "No movies or TV shows matched \"${state.query}\".",
                        color = palette.textMuted,
                        fontSize = 15.sp
                    )
                }
            }

            else -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = palette.textMuted,
                            modifier = Modifier.size(36.dp)
                        )
                        Text(
                            text = "Type a title above or pick a quick genre chip to browse.",
                            color = palette.textSecondary,
                            fontSize = 15.sp
                        )
                    }
                }
            }
        }
    }
}
