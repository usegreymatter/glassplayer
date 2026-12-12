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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.hub.data.MediaItemMeta
import java.util.Locale

private data class SearchGenreChip(
    val label: String,
    val tmdbGenreName: String,
    val movieGenreId: Int,
    val tvGenreId: Int
) {
    fun genreIdFor(mediaType: String): Int =
        if (mediaType == "tv") tvGenreId else movieGenreId
}

private val SEARCH_GENRE_CHIPS = listOf(
    SearchGenreChip("Action", "Action", movieGenreId = 28, tvGenreId = 10759),
    SearchGenreChip("Sci-Fi", "Science Fiction", movieGenreId = 878, tvGenreId = 10765),
    SearchGenreChip("Comedy", "Comedy", movieGenreId = 35, tvGenreId = 35),
    SearchGenreChip("Thriller", "Thriller", movieGenreId = 53, tvGenreId = 80),
    SearchGenreChip("Horror", "Horror", movieGenreId = 27, tvGenreId = 9648),
    SearchGenreChip("Drama", "Drama", movieGenreId = 18, tvGenreId = 18),
    SearchGenreChip("Animation", "Animation", movieGenreId = 16, tvGenreId = 16),
    SearchGenreChip("Documentary", "Documentary", movieGenreId = 99, tvGenreId = 99)
)

/**
 * Minimal Glass TV Search screen — works with or without an OpenAI key.
 * Provides an on-screen TV search field, Voice Search shortcut, 2-tier type & genre filters,
 * and an adaptive TMDB poster grid.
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
    activeBrowseHeading: String? = null,
    initialType: String = "all",
    onTypeChanged: ((String) -> Unit)? = null
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val isCompact = LocalConfiguration.current.screenWidthDp < 600
    val keyboardController = LocalSoftwareKeyboardController.current
    val searchFieldFocus = remember { FocusRequester() }
    val firstChipFocus = remember { FocusRequester() }
    val firstResultFocus = remember { FocusRequester() }
    var fieldFocused by remember { mutableStateOf(false) }
    var focusResultsAfterSubmit by remember { mutableStateOf(false) }
    var selectedType by remember(initialType) { mutableStateOf(initialType) }
    var selectedGenre by remember { mutableStateOf<SearchGenreChip?>(null) }

    fun updateSelectedType(next: String) {
        selectedType = next
        onTypeChanged?.invoke(next)
    }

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
            .padding(
                horizontal = if (isCompact) 16.dp else 44.dp,
                vertical = if (isCompact) 14.dp else 24.dp
            )
    ) {
        // Top Header + Search Bar + Voice Shortcut
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isCompact) 8.dp else 14.dp)
        ) {
            if (isCompact) {
                var backFocused by remember { mutableStateOf(false) }
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (backFocused) palette.focusFill else palette.pillFill)
                        .border(
                            width = if (backFocused) 2.dp else 1.dp,
                            color = if (backFocused) palette.focusFill else palette.borderSubtle,
                            shape = RoundedCornerShape(999.dp)
                        )
                        .onFocusChanged { backFocused = it.isFocused }
                        .clickable(onClick = onBack),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = if (backFocused) palette.focusText else palette.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            } else {
                HubGlassPill(
                    label = "Back",
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    onClick = onBack
                )
            }

            val showClear = state.query.isNotEmpty() || state.activeChip != null || !activeBrowseHeading.isNullOrBlank() || selectedGenre != null
            var clearFocused by remember { mutableStateOf(false) }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(if (isCompact) 44.dp else 48.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (fieldFocused) palette.pillSelectedFill else palette.surface)
                    .border(
                        width = if (fieldFocused) 2.dp else 1.dp,
                        color = if (fieldFocused) palette.focusFill else palette.borderSubtle,
                        shape = RoundedCornerShape(999.dp)
                    )
                    .padding(horizontal = if (isCompact) 14.dp else 18.dp),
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
                            text = if (isCompact) "Search movies & TV..." else "Search movies, TV shows, actors...",
                            color = palette.textMuted,
                            fontSize = if (isCompact) 14.sp else 15.sp,
                            maxLines = 1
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
                                updateSelectedType("all")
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
                if (isCompact) {
                    var voiceFocused by remember { mutableStateOf(false) }
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (voiceFocused) palette.focusFill else palette.pillFill)
                            .border(
                                width = if (voiceFocused) 2.dp else 1.dp,
                                color = if (voiceFocused) palette.focusFill else palette.textPrimary.copy(alpha = 0.55f),
                                shape = RoundedCornerShape(999.dp)
                            )
                            .onFocusChanged { voiceFocused = it.isFocused }
                            .clickable(onClick = onVoiceClick),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = "Voice",
                            tint = if (voiceFocused) palette.focusText else palette.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                } else {
                    HubGlassPill(
                        label = "Voice",
                        icon = Icons.Rounded.Mic,
                        accentBorder = palette.textPrimary.copy(alpha = 0.55f),
                        onClick = onVoiceClick
                    )
                }
            }
        }

        if (!isCompact) {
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
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Tier 1: Pinned Unified Media Type Segment Control + Live Result Count on the right
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            HubMediaSegmentControl(
                selectedType = selectedType,
                onSelectType = { nextType ->
                    updateSelectedType(nextType)
                    val activeGenre = selectedGenre
                    if (state.query.isNotBlank()) {
                        // Filter existing search results by selectedType
                    } else if (nextType == "all") {
                        selectedGenre = null
                        if (onBrowseByGenre != null) {
                            onBrowseByGenre("all", 0, "Trending")
                        } else {
                            onSelectQuickChip("Trending", null, "all")
                        }
                    } else if (activeGenre != null) {
                        triggerGenreBrowse(nextType, activeGenre)
                    } else {
                        val trendingLabel = if (nextType == "tv") "Trending TV Shows" else "Trending Movies"
                        if (onBrowseByGenre != null) {
                            onBrowseByGenre(nextType, 0, trendingLabel)
                        } else {
                            onSelectQuickChip(trendingLabel, null, nextType)
                        }
                    }
                },
                modifier = Modifier.focusRequester(firstChipFocus)
            )

            if (displayedResults.isNotEmpty()) {
                Text(
                    text = "${displayedResults.size} ${if (displayedResults.size == 1) "title" else "titles"}",
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Tier 2: Horizontal Genre Chips
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            contentPadding = PaddingValues(vertical = 2.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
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
                            updateSelectedType("movie")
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

        Spacer(modifier = Modifier.height(12.dp))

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
                    val spacing = if (isCompact) 10.dp else 16.dp
                    val sidePad = if (isCompact) 4.dp else 8.dp
                    val cardWidth = adaptiveGridCardWidth(
                        availableWidthDp = maxWidth,
                        columns = columns,
                        gapDp = spacing,
                        horizontalContentPadDp = sidePad * 2
                    )
                    val cardHeight = cardWidth * 1.45f

                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(columns),
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(spacing),
                        verticalArrangement = Arrangement.spacedBy(if (isCompact) 14.dp else 20.dp),
                        contentPadding = PaddingValues(start = sidePad, end = sidePad, top = 10.dp, bottom = 32.dp)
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
