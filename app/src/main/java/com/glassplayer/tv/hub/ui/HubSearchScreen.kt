package com.glassplayer.tv.hub.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.StreamingProvider
import com.glassplayer.tv.hub.data.TmdbClient
import java.util.Locale

private enum class SearchBrowseMode(val label: String) {
    GENRES("Genres"),
    SERVICES("Services"),
    VIBES("Vibes")
}

private val SEARCH_SERVICE_CHIPS: List<StreamingProvider> =
    StreamingProvider.entries.filter { it != StreamingProvider.ALL }

private fun StreamingProvider.brandAccentColor(isLight: Boolean): Color = when (this) {
    StreamingProvider.NETFLIX -> if (isLight) Color(0xFFC8101A) else Color(0xFFE50914)
    StreamingProvider.DISNEY_PLUS -> if (isLight) Color(0xFF1152B8) else Color(0xFF2B7BF4)
    StreamingProvider.APPLE_TV -> if (isLight) Color(0xFF1C1C1E) else Color(0xFFE5E7EB)
    StreamingProvider.MAX -> if (isLight) Color(0xFF1D4ED8) else Color(0xFF4F8EF7)
    StreamingProvider.HULU -> if (isLight) Color(0xFF0E9F58) else Color(0xFF1CE783)
    StreamingProvider.PRIME_VIDEO -> if (isLight) Color(0xFF0078B8) else Color(0xFF00A8E1)
    StreamingProvider.PARAMOUNT_PLUS -> if (isLight) Color(0xFF0052CC) else Color(0xFF1A73E8)
    StreamingProvider.ALL -> Color.Unspecified
}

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
    selectedProvider: StreamingProvider? = null,
    onBrowseByProvider: ((mediaType: String, provider: StreamingProvider) -> Unit)? = null,
    onBrowseByVibe: ((mediaType: String, vibe: TmdbClient.DiscoveryVibe) -> Unit)? = null,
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
    val inferredProvider = remember(selectedProvider, state.activeChip) {
        selectedProvider?.takeIf { it != StreamingProvider.ALL }
            ?: SEARCH_SERVICE_CHIPS.firstOrNull { provider ->
                state.activeChip?.startsWith(provider.displayName, ignoreCase = true) == true
            }
    }
    val inferredGenre = remember(state.activeChip, inferredProvider) {
        if (inferredProvider == null) {
            SEARCH_GENRE_CHIPS.firstOrNull { genre ->
                state.activeChip?.startsWith(genre.label, ignoreCase = true) == true
            }
        } else {
            null
        }
    }
    var selectedGenre by remember { mutableStateOf(inferredGenre) }
    var activeProvider by remember(selectedProvider) {
        mutableStateOf(inferredProvider)
    }
    val inferredVibe = remember(state.activeChip, inferredProvider, inferredGenre) {
        if (inferredProvider == null && inferredGenre == null) {
            TmdbClient.DiscoveryVibe.entries.firstOrNull { vibe ->
                state.activeChip?.startsWith(vibe.label, ignoreCase = true) == true
            }
        } else {
            null
        }
    }
    var activeVibe by remember { mutableStateOf(inferredVibe) }
    var browseMode by remember {
        mutableStateOf(
            when {
                inferredProvider != null -> SearchBrowseMode.SERVICES
                inferredVibe != null -> SearchBrowseMode.VIBES
                else -> SearchBrowseMode.GENRES
            }
        )
    }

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

    fun triggerProviderBrowse(mediaType: String, provider: StreamingProvider) {
        val browseType = if (mediaType == "tv") "tv" else "movie"
        if (onBrowseByProvider != null) {
            onBrowseByProvider(browseType, provider)
        } else {
            val typeSuffix = if (browseType == "tv") "TV Shows" else "Movies"
            onSelectQuickChip("${provider.displayName} $typeSuffix", null, browseType)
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

            val showClear = state.query.isNotEmpty() || state.activeChip != null || !activeBrowseHeading.isNullOrBlank() || selectedGenre != null || activeProvider != null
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
                                activeProvider = null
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
                                activeProvider = null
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

        // Tier 1: Pinned Unified Media Type Segment Control + Genres/Services Toggle + Live Result Count
        val onSegmentSelect: (String) -> Unit = { nextType ->
            updateSelectedType(nextType)
            val currentProvider = activeProvider
            val currentVibe = activeVibe
            val activeGenre = selectedGenre ?: if (currentProvider == null && currentVibe == null) {
                SEARCH_GENRE_CHIPS.firstOrNull { genre ->
                    state.activeChip?.startsWith(genre.label, ignoreCase = true) == true
                }
            } else {
                null
            }
            if (state.query.isNotBlank()) {
                // Filter existing search results by selectedType
            } else if (nextType == "all") {
                selectedGenre = null
                activeProvider = null
                activeVibe = null
                if (onBrowseByGenre != null) {
                    onBrowseByGenre("all", 0, "Trending")
                } else {
                    onSelectQuickChip("Trending", null, "all")
                }
            } else if (currentVibe != null && onBrowseByVibe != null) {
                onBrowseByVibe(nextType, currentVibe)
            } else if (currentProvider != null) {
                triggerProviderBrowse(nextType, currentProvider)
            } else if (activeGenre != null) {
                selectedGenre = activeGenre
                triggerGenreBrowse(nextType, activeGenre)
            } else {
                val trendingLabel = if (nextType == "tv") "Trending TV Shows" else "Trending Movies"
                if (onBrowseByGenre != null) {
                    onBrowseByGenre(nextType, 0, trendingLabel)
                } else {
                    onSelectQuickChip(trendingLabel, null, nextType)
                }
            }
        }

        if (isCompact) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                HubMediaSegmentControl(
                    selectedType = selectedType,
                    onSelectType = onSegmentSelect,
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
            Spacer(modifier = Modifier.height(6.dp))
            SearchBrowseModeToggle(
                selectedMode = browseMode,
                onSelectMode = { browseMode = it }
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    HubMediaSegmentControl(
                        selectedType = selectedType,
                        onSelectType = onSegmentSelect,
                        modifier = Modifier.focusRequester(firstChipFocus)
                    )
                    SearchBrowseModeToggle(
                        selectedMode = browseMode,
                        onSelectMode = { browseMode = it }
                    )
                }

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
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Tier 2: Horizontal Genre Chips, Streaming Service Chips, or Mood Vibe Chips
        when (browseMode) {
            SearchBrowseMode.GENRES -> {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    contentPadding = PaddingValues(vertical = 2.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    itemsIndexed(SEARCH_GENRE_CHIPS, key = { _, genre -> "genre_${genre.label}" }) { _, genre ->
                        val isSelected = selectedGenre?.label == genre.label ||
                            (activeProvider == null && activeVibe == null && state.activeChip?.startsWith(genre.label, ignoreCase = true) == true)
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
                                activeProvider = null
                                activeVibe = null
                                selectedGenre = genre
                                triggerGenreBrowse(effectiveType, genre)
                            }
                        )
                    }
                }
            }

            SearchBrowseMode.SERVICES -> {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    contentPadding = PaddingValues(vertical = 2.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    itemsIndexed(SEARCH_SERVICE_CHIPS, key = { _, provider -> "service_${provider.name}" }) { _, provider ->
                        val isSelected = activeProvider == provider
                        SearchServiceChip(
                            provider = provider,
                            selected = isSelected,
                            onClick = {
                                val effectiveType = if (selectedType == "tv") {
                                    "tv"
                                } else {
                                    if (selectedType == "all") {
                                        updateSelectedType("movie")
                                    }
                                    "movie"
                                }
                                selectedGenre = null
                                activeVibe = null
                                activeProvider = provider
                                triggerProviderBrowse(effectiveType, provider)
                            }
                        )
                    }
                }
            }

            SearchBrowseMode.VIBES -> {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    contentPadding = PaddingValues(vertical = 2.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    itemsIndexed(TmdbClient.DiscoveryVibe.entries, key = { _, vibe -> "vibe_${vibe.name}" }) { _, vibe ->
                        val isSelected = activeVibe == vibe
                        HubGlassPill(
                            label = vibe.label,
                            icon = Icons.Rounded.AutoAwesome,
                            selected = isSelected,
                            horizontalPadding = 14.dp,
                            verticalPadding = 7.dp,
                            onClick = {
                                val effectiveType = if (selectedType == "tv") {
                                    "tv"
                                } else {
                                    if (selectedType == "all") {
                                        updateSelectedType("movie")
                                    }
                                    "movie"
                                }
                                selectedGenre = null
                                activeProvider = null
                                activeVibe = vibe
                                onBrowseByVibe?.invoke(effectiveType, vibe)
                            }
                        )
                    }
                }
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
                                posterUrl = item.posterUrl("w500"),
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
                            text = "Type a title above or browse by genre or streaming service.",
                            color = palette.textSecondary,
                            fontSize = 15.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchBrowseModeToggle(
    selectedMode: SearchBrowseMode,
    onSelectMode: (SearchBrowseMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val selectedFill = if (palette.isLight) palette.pillSelectedFill else Color.White.copy(alpha = 0.18f)
    val selectedBorder = if (palette.isLight) Color.Black.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.30f)

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(palette.surface.copy(alpha = 0.78f))
            .border(1.dp, palette.borderSubtle, RoundedCornerShape(999.dp))
            .padding(3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        SearchBrowseMode.entries.forEach { mode ->
            val isSelected = selectedMode == mode
            var isFocused by remember { mutableStateOf(false) }
            val bg = when {
                isFocused -> palette.focusFill
                isSelected -> selectedFill
                else -> Color.Transparent
            }
            val textColor = when {
                isFocused -> palette.focusText
                isSelected -> palette.textPrimary
                else -> palette.textMuted
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(bg)
                    .then(
                        if (isSelected && !isFocused) {
                            Modifier.border(1.dp, selectedBorder, RoundedCornerShape(999.dp))
                        } else {
                            Modifier
                        }
                    )
                    .onFocusChanged { isFocused = it.isFocused }
                    .clickable { onSelectMode(mode) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = mode.label,
                    color = textColor,
                    fontSize = 13.sp,
                    fontWeight = if (isSelected || isFocused) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SearchServiceChip(
    provider: StreamingProvider,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val brandAccent = provider.brandAccentColor(palette.isLight)
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.04f else 1.0f,
        animationSpec = tween(100),
        label = "service_chip_focus_scale"
    )

    val bg = when {
        focused -> palette.focusFill
        selected -> brandAccent.copy(alpha = if (palette.isLight) 0.16f else 0.24f)
        else -> palette.pillFill
    }
    val borderColor = when {
        focused -> palette.focusFill
        selected -> brandAccent.copy(alpha = 0.88f)
        else -> brandAccent.copy(alpha = if (palette.isLight) 0.42f else 0.48f)
    }
    val borderWidth = when {
        focused -> 2.dp
        selected -> 1.5.dp
        else -> 1.dp
    }
    val textColor = if (focused) palette.focusText else palette.textPrimary
    val dotColor = if (focused && provider == StreamingProvider.APPLE_TV) {
        palette.focusText
    } else {
        brandAccent
    }

    Row(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(borderWidth, borderColor, RoundedCornerShape(999.dp))
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = provider.displayName,
            color = textColor,
            fontSize = 14.sp,
            fontWeight = if (focused || selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
