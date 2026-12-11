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

private data class SearchTypeChip(
    val id: String,
    val label: String
)

private data class SearchGenreChip(
    val label: String,
    val tmdbGenreName: String,
    val movieGenreId: Int,
    val tvGenreId: Int
) {
    fun genreIdFor(mediaType: String): Int =
        if (mediaType == "tv") tvGenreId else movieGenreId
}

private val SEARCH_TYPE_CHIPS = listOf(
    SearchTypeChip("all", "All"),
    SearchTypeChip("movie", "Movies"),
    SearchTypeChip("tv", "TV Shows")
)

private val SEARCH_GENRE_CHIPS = listOf(
    SearchGenreChip("Action", "Action", movieGenreId = 28, tvGenreId = 10759),
    SearchGenreChip("Sci-Fi", "Science Fiction", movieGenreId = 878, tvGenreId = 10765),
    SearchGenreChip("Comedy", "Comedy", movieGenreId = 35, tvGenreId = 35),
    SearchGenreChip("Thriller", "Thriller", movieGenreId = 53, tvGenreId = 9648),
    SearchGenreChip("Horror", "Horror", movieGenreId = 27, tvGenreId = 9648),
    SearchGenreChip("Drama", "Drama", movieGenreId = 18, tvGenreId = 18),
    SearchGenreChip("Animation", "Animation", movieGenreId = 16, tvGenreId = 16),
    SearchGenreChip("Documentary", "Documentary", movieGenreId = 99, tvGenreId = 99)
)

/**
 * Minimal Glass TV Search screen — works with or without an OpenAI key.
 * Provides an on-screen TV search field, Voice Search shortcut, 1-click type & genre filters,
 * and a 5-column TMDB poster grid.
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
    onVoiceClick: (() -> Unit)? = null,
    onBrowseByGenre: ((mediaType: String, genreId: Int, genreLabel: String) -> Unit)? = null,
    activeBrowseHeading: String? = null
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val keyboardController = LocalSoftwareKeyboardController.current
    val searchFieldFocus = remember { FocusRequester() }
    val firstChipFocus = remember { FocusRequester() }
    val firstResultFocus = remember { FocusRequester() }
    var fieldFocused by remember { mutableStateOf(false) }
    var focusResultsAfterSubmit by remember { mutableStateOf(false) }
    var selectedType by remember { mutableStateOf("all") }
    var selectedGenre by remember { mutableStateOf<SearchGenreChip?>(null) }

    val displayedResults = remember(state.results, state.query, selectedType) {
        if (state.query.isNotBlank() && selectedType != "all") {
            state.results.filter { item ->
                if (selectedType == "tv") item.isTv else !item.isTv
            }
        } else {
            state.results
        }
    }

    fun triggerGenreBrowse(mediaType: String, genre: SearchGenreChip) {
        val browseType = if (mediaType == "tv") "tv" else "movie"
        val genreId = genre.genreIdFor(browseType)
        val typeSuffix = if (browseType == "tv") "TV Shows" else "Movies"
        val label = "${genre.label} $typeSuffix"
        if (onBrowseByGenre != null) {
            onBrowseByGenre(browseType, genreId, label)
        } else {
            onSelectQuickChip(label, genre.tmdbGenreName, browseType)
        }
    }

    fun submitAndFocusResults() {
        keyboardController?.hide()
        focusResultsAfterSubmit = true
        onSubmitSearch(state.query)
        if (displayedResults.isNotEmpty()) {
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

    LaunchedEffect(displayedResults, state.isSearching, focusResultsAfterSubmit) {
        if (focusResultsAfterSubmit && !state.isSearching) {
            focusResultsAfterSubmit = false
            if (displayedResults.isNotEmpty()) {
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

            val showClear = state.query.isNotEmpty() || state.activeChip != null || !activeBrowseHeading.isNullOrBlank() || selectedGenre != null
            var clearFocused by remember { mutableStateOf(false) }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (fieldFocused) palette.pillSelectedFill else palette.surface)
                    .border(
                        width = if (fieldFocused) 2.dp else 1.dp,
                        color = if (fieldFocused) palette.focusFill else palette.borderSubtle,
                        shape = RoundedCornerShape(999.dp)
                    )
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
                        onValueChange = { updated ->
                            if (updated.isNotBlank()) {
                                selectedGenre = null
                            }
                            onQueryChange(updated)
                        },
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
                if (showClear) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (clearFocused) palette.focusFill else palette.pillFill)
                            .border(
                                width = if (clearFocused) 1.5.dp else 1.dp,
                                color = if (clearFocused) palette.focusFill else palette.borderSubtle,
                                shape = RoundedCornerShape(999.dp)
                            )
                            .onFocusChanged { clearFocused = it.isFocused }
                            .clickable {
                                selectedType = "all"
                                selectedGenre = null
                                onClearQuery()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Clear",
                            tint = if (clearFocused) palette.focusText else palette.textSecondary,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }

            if (onVoiceClick != null) {
                HubGlassPill(
                    label = "Voice",
                    icon = Icons.Rounded.Mic,
                    accentBorder = palette.textPrimary.copy(alpha = 0.55f),
                    onClick = onVoiceClick
                )
            }
        }

        Text(
            text = if (onVoiceClick != null) {
                "Press OK to type · or click Voice"
            } else {
                "Press OK to type · or pick a filter below"
            },
            color = palette.textMuted,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 6.dp)
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Unified 1-Click Type + Genre Filter Row
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            contentPadding = PaddingValues(vertical = 4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            itemsIndexed(SEARCH_TYPE_CHIPS, key = { _, chip -> "type_${chip.id}" }) { idx, typeChip ->
                HubGlassPill(
                    label = typeChip.label,
                    selected = selectedType == typeChip.id,
                    horizontalPadding = 14.dp,
                    verticalPadding = 7.dp,
                    onClick = {
                        selectedType = typeChip.id
                        val activeGenre = selectedGenre
                        if (state.query.isNotBlank()) {
                            // Filter existing search results by selectedType
                        } else if (typeChip.id == "all") {
                            selectedGenre = null
                            if (onBrowseByGenre != null) {
                                onBrowseByGenre("all", 0, "Trending")
                            } else {
                                onSelectQuickChip("Trending", null, "all")
                            }
                        } else if (activeGenre != null) {
                            triggerGenreBrowse(typeChip.id, activeGenre)
                        } else {
                            val trendingLabel = if (typeChip.id == "tv") "Trending TV Shows" else "Trending Movies"
                            if (onBrowseByGenre != null) {
                                onBrowseByGenre(typeChip.id, 0, trendingLabel)
                            } else {
                                onSelectQuickChip(trendingLabel, null, typeChip.id)
                            }
                        }
                    },
                    modifier = if (idx == 0) Modifier.focusRequester(firstChipFocus) else Modifier
                )
            }

            item(key = "filter_divider") {
                Box(
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .width(1.dp)
                        .height(20.dp)
                        .background(palette.borderSubtle)
                )
            }

            itemsIndexed(SEARCH_GENRE_CHIPS, key = { _, genre -> "genre_${genre.label}" }) { _, genre ->
                val isSelected = selectedGenre?.label == genre.label ||
                    state.activeChip?.startsWith(genre.label, ignoreCase = true) == true
                HubGlassPill(
                    label = genre.label,
                    selected = isSelected,
                    horizontalPadding = 14.dp,
                    verticalPadding = 7.dp,
                    onClick = {
                        val effectiveType = if (selectedType == "all") {
                            selectedType = "movie"
                            "movie"
                        } else {
                            selectedType
                        }
                        selectedGenre = genre
                        triggerGenreBrowse(effectiveType, genre)
                    }
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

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

            displayedResults.isNotEmpty() -> {
                val heading = when {
                    !activeBrowseHeading.isNullOrBlank() -> "$activeBrowseHeading · ${displayedResults.size} titles"
                    state.query.isNotBlank() -> {
                        val typeSuffix = when (selectedType) {
                            "movie" -> " (Movies)"
                            "tv" -> " (TV Shows)"
                            else -> ""
                        }
                        "${displayedResults.size} results for \"${state.query}\"$typeSuffix"
                    }
                    !state.activeChip.isNullOrBlank() -> "${state.activeChip} · ${displayedResults.size} titles"
                    else -> "${displayedResults.size} titles"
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
                    val cardWidth = ((maxWidth - 16.dp - spacing * (columns - 1)) / columns).coerceIn(96.dp, 180.dp)
                    val cardHeight = cardWidth * 1.45f

                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(columns),
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(spacing),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                        contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 10.dp, bottom = 32.dp)
                    ) {
                        itemsIndexed(displayedResults, key = { _, it -> "${it.mediaType}_${it.tmdbId}" }) { idx, item ->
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
                val emptyTarget = when (selectedType) {
                    "movie" -> "movies"
                    "tv" -> "TV shows"
                    else -> "movies or TV shows"
                }
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "No $emptyTarget matched \"${state.query}\".",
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
                            text = "Type a title above or pick a genre chip to browse.",
                            color = palette.textSecondary,
                            fontSize = 15.sp
                        )
                    }
                }
            }
        }
    }
}
