package com.glassplayer.tv.hub.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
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
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.StreamingProvider
import com.glassplayer.tv.hub.data.TmdbClient
import kotlinx.coroutines.launch
import java.util.Locale

private enum class SearchBrowseMode(val labelRes: Int) {
    GENRES(R.string.home_browse_genres),
    SERVICES(R.string.home_browse_services),
    VIBES(R.string.home_browse_vibes)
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
    val labelRes: Int,
    val tmdbGenreName: String,
    val movieGenreId: Int,
    val tvGenreId: Int
) {
    fun genreIdFor(mediaType: String): Int =
        if (mediaType == "tv") tvGenreId else movieGenreId
}

private val SEARCH_GENRE_CHIPS = listOf(
    SearchGenreChip(R.string.home_row_genre_action, "Action", movieGenreId = 28, tvGenreId = 10759),
    SearchGenreChip(R.string.home_row_genre_scifi, "Science Fiction", movieGenreId = 878, tvGenreId = 10765),
    SearchGenreChip(R.string.home_row_genre_comedy, "Comedy", movieGenreId = 35, tvGenreId = 35),
    SearchGenreChip(R.string.home_row_genre_thriller, "Thriller", movieGenreId = 53, tvGenreId = 80),
    SearchGenreChip(R.string.home_row_genre_horror, "Horror", movieGenreId = 27, tvGenreId = 9648),
    SearchGenreChip(R.string.home_row_genre_drama, "Drama", movieGenreId = 18, tvGenreId = 18),
    SearchGenreChip(R.string.home_row_animation, "Animation", movieGenreId = 16, tvGenreId = 16),
    SearchGenreChip(R.string.home_genre_documentary, "Documentary", movieGenreId = 99, tvGenreId = 99)
)

/**
 * VisionOS / Apple TV+ luxury cinema Search screen — works with or without an OpenAI key.
 * Pairs a living w1280 backdrop + movie-matched ambient glow with a floating frosted glass
 * Search Capsule (manual typing), dedicated glowing Voice Mic Orb, minimalist filter dock,
 * focused cinema quick-info strip, and an adaptive w500 ARGB_8888 poster grid.
 */
@OptIn(ExperimentalComposeUiApi::class)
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
    onLoadMore: () -> Unit = {},
    activeBrowseHeading: String? = null,
    initialType: String = "all",
    onTypeChanged: ((String) -> Unit)? = null
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val context = LocalContext.current
    val isCompact = LocalConfiguration.current.screenWidthDp < 600
    val keyboardController = LocalSoftwareKeyboardController.current
    val coroutineScope = rememberCoroutineScope()
    val endwardKey = rememberEndwardKey()
    // 4 vertical focus tiers for TV D-pad. Tier 0: searchFieldFocus (Top Bar: Back / Search Capsule / Clear / Mic Orb)
    // Tier 1: modeBarFocus (All | Movies | TV Shows + Genres | Services | Vibes)
    // Tier 2: activeChipRowFocus (Horizontal chip row: selected chip or index 0)
    // Tier 3: firstResultFocus (Poster Grid: top row idx < columns returns Up -> Tier 2)
    val searchFieldFocus = remember { FocusRequester() }
    val clearButtonFocus = remember { FocusRequester() }
    val voiceMicFocus = remember { FocusRequester() }
    val modeBarFocus = remember { FocusRequester() }
    val browseModeFocus = remember { FocusRequester() }
    val activeChipRowFocus = remember { FocusRequester() }
    val firstResultFocus = remember { FocusRequester() }
    val genresRowState = rememberLazyListState()
    val servicesRowState = rememberLazyListState()
    val vibesRowState = rememberLazyListState()
    var fieldFocused by remember { mutableStateOf(false) }
    var focusResultsAfterSubmit by remember { mutableStateOf(false) }
    var selectedType by remember(initialType) { mutableStateOf(initialType) }
    val inferredProvider = remember(selectedProvider, state.activeChip) {
        selectedProvider?.takeIf { it != StreamingProvider.ALL }
            ?: SEARCH_SERVICE_CHIPS.firstOrNull { provider ->
                state.activeChip?.headingStartsWith(provider.displayName, ignoreCase = true) == true
            }
    }
    val inferredGenre = remember(state.activeChip, inferredProvider) {
        if (inferredProvider == null) {
            SEARCH_GENRE_CHIPS.firstOrNull { genre ->
                state.activeChip?.headingStartsWith(context.getString(genre.labelRes), ignoreCase = true) == true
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
                state.activeChip?.headingStartsWith(context.getString(vibe.labelRes), ignoreCase = true) == true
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
    val hasRecoveryActions = !state.errorMessage.isNullOrBlank() ||
        (!state.isSearching && state.query.isNotBlank() && displayedResults.isEmpty())
    val hasFocusableResults = (state.errorMessage.isNullOrBlank() && displayedResults.isNotEmpty()) || hasRecoveryActions
    val modeBarDownTarget = if (isCompact) browseModeFocus else activeChipRowFocus
    val tier2UpTarget = if (isCompact) browseModeFocus else modeBarFocus
    var focusedResultMeta by remember { mutableStateOf<MediaItemMeta?>(null) }
    val activePreviewMeta = remember(focusedResultMeta, displayedResults) {
        val current = focusedResultMeta
        if (current != null && displayedResults.any { it.tmdbId == current.tmdbId && it.mediaType == current.mediaType }) {
            current
        } else {
            displayedResults.firstOrNull()
        }
    }
    val targetGlowColor = remember(activePreviewMeta?.tmdbId, activePreviewMeta?.genres, activePreviewMeta?.title) {
        resolveMovieAmbientGlow(activePreviewMeta)
    }
    val ambientGlowColor by animateColorAsState(
        targetValue = targetGlowColor,
        animationSpec = tween(420),
        label = "search_ambient_glow"
    )
    fun triggerGenreBrowse(mediaType: String, genre: SearchGenreChip) {
        val browseType = if (mediaType == "tv") "tv" else "movie"
        val genreId = genre.genreIdFor(browseType)
        val headingRes = if (browseType == "tv") R.string.home_search_heading_tv else R.string.home_search_heading_movies
        val label = context.getString(headingRes, context.getString(genre.labelRes))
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
            val headingRes = if (browseType == "tv") R.string.home_search_heading_tv else R.string.home_search_heading_movies
            onSelectQuickChip(context.getString(headingRes, provider.displayName), null, browseType)
        }
    }

    fun submitAndFocusResults() {
        keyboardController?.hide()
        focusResultsAfterSubmit = true
        onSubmitSearch(state.query)
        if (displayedResults.isNotEmpty()) {
            focusResultsAfterSubmit = false
            com.glassplayer.tv.hub.focus.SafeFocus.requestNow(firstResultFocus)
        }
    }

    // Only auto-focus text input when fresh & empty — returning from Detail preserves grid scroll & avoids reopening TV IME
    val returnIdx = rememberReturnIndex("search", displayedResults, displayedResults)
    LaunchedEffect(Unit) {
        if (returnIdx.intValue >= 0) { com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(firstResultFocus); returnIdx.intValue = -1 }
        else if (state.results.isEmpty() && state.query.isEmpty()) {
            com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(searchFieldFocus)
        }
    }

    LaunchedEffect(state.query) {
        if (state.query.isNotBlank()) {
            selectedGenre = null
            activeProvider = null
            activeVibe = null
            val parsedPerson = TmdbClient.parsePersonQuery(state.query)
            if (parsedPerson.isExplicitPersonIntent) {
                val targetType = parsedPerson.mediaTypeFilter ?: "all"
                if (selectedType != targetType) {
                    updateSelectedType(targetType)
                }
            }
        }
    }

    LaunchedEffect(displayedResults, state.isSearching, focusResultsAfterSubmit) {
        if (focusResultsAfterSubmit && !state.isSearching) {
            focusResultsAfterSubmit = false
            if (displayedResults.isNotEmpty()) {
                com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(firstResultFocus)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas)
    ) {
        // 1. Living Cinema w1280 Backdrop + Movie-Matched Ambient Glow + Theme-Anchored Glass Scrim
        SearchCinemaBackdropLayer(
            meta = activePreviewMeta,
            ambientGlowColor = ambientGlowColor,
            canvasColor = palette.canvas,
            isLight = palette.isLight
        )

        // 2. Foreground Search UI
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = if (isCompact) 16.dp else 44.dp,
                    vertical = if (isCompact) 14.dp else 24.dp
                )
        ) {
            // Floating VisionOS Glass Header: Back + Search Capsule (Manual Typing) + Dedicated Voice Mic Orb
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isCompact) 10.dp else 14.dp)
            ) {
                SearchGlassBackButton(
                    isCompact = isCompact,
                    onClick = onBack,
                    modifier = Modifier.focusProperties { down = modeBarFocus }
                )

                val showClear = state.query.isNotEmpty() ||
                    state.activeChip != null ||
                    !activeBrowseHeading.isNullOrBlank() ||
                    selectedGenre != null ||
                    activeProvider != null ||
                    activeVibe != null
                var clearFocused by remember { mutableStateOf(false) }

                val capsuleFill = when {
                    fieldFocused && palette.isLight -> Color(0xF5FFFFFF)
                    fieldFocused -> Color(0xDC1B2232)
                    palette.isLight -> Color(0xE6FFFFFF)
                    else -> Color(0xBD121620)
                }
                val capsuleUnfocusedBorder = if (palette.isLight) {
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.16f), Color.Black.copy(alpha = 0.06f))
                    )
                } else {
                    Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.32f), Color.White.copy(alpha = 0.10f))
                    )
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(if (isCompact) 44.dp else 48.dp)
                        .shadow(
                            elevation = if (fieldFocused) 14.dp else 10.dp,
                            shape = RoundedCornerShape(999.dp),
                            ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.14f else 0.42f),
                            spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.18f else 0.52f)
                        )
                        .clip(RoundedCornerShape(999.dp))
                        .background(capsuleFill)
                        .then(
                            if (fieldFocused) {
                                Modifier.border(2.dp, palette.focusFill, RoundedCornerShape(999.dp))
                            } else {
                                Modifier.border(1.dp, capsuleUnfocusedBorder, RoundedCornerShape(999.dp))
                            }
                        )
                        .padding(horizontal = if (isCompact) 14.dp else 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = stringResource(R.string.home_top_search),
                        tint = if (fieldFocused) palette.textPrimary else palette.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (state.query.isEmpty()) {
                            Text(
                                text = stringResource(if (isCompact) R.string.home_search_placeholder_short else R.string.home_search_placeholder),
                                color = palette.textMuted,
                                fontSize = if (isCompact) 14.sp else 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = state.query,
                            onValueChange = { updated ->
                                if (updated.isNotBlank()) {
                                    selectedGenre = null
                                    activeProvider = null
                                    activeVibe = null
                                }
                                onQueryChange(updated)
                            },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = palette.textPrimary,
                                fontSize = if (isCompact) 14.sp else 15.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            cursorBrush = SolidColor(palette.textPrimary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { submitAndFocusResults() }),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(searchFieldFocus)
                                .focusProperties {
                                    down = modeBarFocus
                                    if (showClear) {
                                        end = clearButtonFocus
                                    } else if (onVoiceClick != null) {
                                        end = voiceMicFocus
                                    }
                                }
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
                                            endwardKey -> {
                                                if (showClear) {
                                                    com.glassplayer.tv.hub.focus.SafeFocus.requestNow(clearButtonFocus)
                                                } else if (onVoiceClick != null) {
                                                    com.glassplayer.tv.hub.focus.SafeFocus.requestNow(voiceMicFocus)
                                                } else {
                                                    false
                                                }
                                            }
                                            Key.Escape, Key.Delete -> {
                                                if (showClear) {
                                                    updateSelectedType("all")
                                                    selectedGenre = null
                                                    activeProvider = null
                                                    activeVibe = null
                                                    onClearQuery()
                                                    true
                                                } else {
                                                    false
                                                }
                                            }
                                            Key.DirectionDown -> {
                                                com.glassplayer.tv.hub.focus.SafeFocus.requestNow(modeBarFocus)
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
                        Row(
                            modifier = Modifier
                                .height(30.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (clearFocused) palette.focusFill else palette.pillFill)
                                .border(
                                    width = if (clearFocused) 1.5.dp else 1.dp,
                                    color = if (clearFocused) palette.focusFill else palette.borderSubtle,
                                    shape = RoundedCornerShape(999.dp)
                                )
                                .focusRequester(clearButtonFocus)
                                .focusProperties {
                                    start = searchFieldFocus
                                    down = modeBarFocus
                                    if (onVoiceClick != null) end = voiceMicFocus
                                }
                                .onFocusChanged { clearFocused = it.isFocused }
                                .clickable {
                                    updateSelectedType("all")
                                    selectedGenre = null
                                    activeProvider = null
                                    activeVibe = null
                                    onClearQuery()
                                    com.glassplayer.tv.hub.focus.SafeFocus.requestNow(searchFieldFocus)
                                    keyboardController?.show()
                                }
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.home_search_clear_cd),
                                tint = if (clearFocused) palette.focusText else palette.textSecondary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = stringResource(R.string.settings_clear),
                                color = if (clearFocused) palette.focusText else palette.textSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                if (onVoiceClick != null) {
                    SearchVoiceMicOrb(
                        isCompact = isCompact,
                        ambientGlowColor = ambientGlowColor,
                        onClick = {
                            keyboardController?.hide()
                            selectedGenre = null
                            activeProvider = null
                            activeVibe = null
                            if (state.query.isBlank() && selectedType != "all") {
                                updateSelectedType("all")
                            }
                            onVoiceClick()
                        },
                        modifier = Modifier
                            .focusRequester(voiceMicFocus)
                            .focusProperties {
                                down = modeBarFocus
                                end = FocusRequester.Cancel
                            }
                    )
                }
            }

            Spacer(modifier = Modifier.height(if (isCompact) 12.dp else 14.dp))

            // Minimalist Frosted Filter Dock: Tier 1 (All | Movies | TV Shows + Genres | Services | Vibes)
            val onSegmentSelect: (String) -> Unit = { nextType ->
                updateSelectedType(nextType)
                coroutineScope.launch { gridState.scrollToItem(0) }
                val currentProvider = activeProvider
                val currentVibe = activeVibe
                val activeGenre = selectedGenre ?: if (currentProvider == null && currentVibe == null) {
                    SEARCH_GENRE_CHIPS.firstOrNull { genre ->
                        state.activeChip?.headingStartsWith(context.getString(genre.labelRes), ignoreCase = true) == true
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
                        onBrowseByGenre("all", 0, context.getString(R.string.home_search_trending))
                    } else {
                        onSelectQuickChip(context.getString(R.string.home_search_trending), null, "all")
                    }
                } else if (currentVibe != null && onBrowseByVibe != null) {
                    onBrowseByVibe(nextType, currentVibe)
                } else if (currentProvider != null) {
                    triggerProviderBrowse(nextType, currentProvider)
                } else if (activeGenre != null) {
                    selectedGenre = activeGenre
                    triggerGenreBrowse(nextType, activeGenre)
                } else {
                    val trendingLabel = context.getString(if (nextType == "tv") R.string.home_search_trending_tv else R.string.home_search_trending_movies)
                    if (onBrowseByGenre != null) {
                        onBrowseByGenre(nextType, 0, trendingLabel)
                    } else {
                        onSelectQuickChip(trendingLabel, null, nextType)
                    }
                }
            }

            val segmentBarModifier = Modifier
                .focusRequester(modeBarFocus)
                .focusProperties {
                    up = searchFieldFocus
                    down = modeBarDownTarget
                }
                .onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.type == KeyEventType.KeyDown) {
                        when (keyEvent.key) {
                            Key.DirectionUp -> com.glassplayer.tv.hub.focus.SafeFocus.requestNow(searchFieldFocus)
                            Key.DirectionDown -> com.glassplayer.tv.hub.focus.SafeFocus.requestNow(modeBarDownTarget)
                            else -> false
                        }
                    } else {
                        false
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
                        modifier = segmentBarModifier
                    )
                    if (displayedResults.isNotEmpty() && state.query.isBlank()) {
                        Text(
                            text = pluralStringResource(R.plurals.home_title_count, displayedResults.size, displayedResults.size),
                            color = palette.textMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                SearchBrowseModeToggle(
                    selectedMode = browseMode,
                    onSelectMode = { browseMode = it },
                    upFocus = modeBarFocus,
                    downFocus = activeChipRowFocus,
                    focusRequester = browseModeFocus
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
                            modifier = segmentBarModifier
                        )
                        SearchBrowseModeToggle(
                            selectedMode = browseMode,
                            onSelectMode = { browseMode = it },
                            upFocus = searchFieldFocus,
                            downFocus = activeChipRowFocus
                        )
                    }

                    if (displayedResults.isNotEmpty() && state.query.isBlank()) {
                        Text(
                            text = pluralStringResource(R.plurals.home_title_count, displayedResults.size, displayedResults.size),
                            color = palette.textMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Minimalist Frosted Filter Dock: Tier 2 (Genre / Streaming Service / Mood Vibe Chips)
            when (browseMode) {
                SearchBrowseMode.GENRES -> {
                    val selectedGenreIdx = remember(selectedGenre, activeProvider, activeVibe, state.activeChip) {
                        SEARCH_GENRE_CHIPS.indexOfFirst { genre ->
                            selectedGenre?.labelRes == genre.labelRes ||
                                (activeProvider == null && activeVibe == null && state.activeChip?.headingStartsWith(context.getString(genre.labelRes), ignoreCase = true) == true)
                        }
                    }
                    val genreAnchorIndex by remember(selectedGenreIdx, genresRowState) {
                        derivedStateOf {
                            val visible = genresRowState.layoutInfo.visibleItemsInfo
                            when {
                                selectedGenreIdx >= 0 && visible.any { it.index == selectedGenreIdx } -> selectedGenreIdx
                                selectedGenreIdx == 0 && visible.isEmpty() -> 0
                                else -> genresRowState.firstVisibleItemIndex.coerceIn(0, SEARCH_GENRE_CHIPS.lastIndex)
                            }
                        }
                    }
                    LazyRow(
                        state = genresRowState,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        contentPadding = PaddingValues(vertical = 2.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        itemsIndexed(
                            SEARCH_GENRE_CHIPS,
                            key = { _, genre -> "genre_${genre.tmdbGenreName}" },
                            contentType = { _, _ -> "search_genre_chip" }
                        ) { idx, genre ->
                            val isSelected = selectedGenre?.labelRes == genre.labelRes ||
                                (activeProvider == null && activeVibe == null && state.activeChip?.headingStartsWith(context.getString(genre.labelRes), ignoreCase = true) == true)
                            HubGlassPill(
                                label = stringResource(genre.labelRes),
                                selected = isSelected,
                                horizontalPadding = 14.dp,
                                verticalPadding = 7.dp,
                                modifier = Modifier
                                    .then(if (idx == genreAnchorIndex) Modifier.focusRequester(activeChipRowFocus) else Modifier)
                                    .focusProperties {
                                        up = tier2UpTarget
                                        down = if (hasFocusableResults) firstResultFocus else FocusRequester.Cancel
                                    },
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
                                    coroutineScope.launch { gridState.scrollToItem(0) }
                                    triggerGenreBrowse(effectiveType, genre)
                                }
                            )
                        }
                    }
                }

                SearchBrowseMode.SERVICES -> {
                    val selectedServiceIdx = remember(activeProvider) {
                        SEARCH_SERVICE_CHIPS.indexOfFirst { it == activeProvider }
                    }
                    val serviceAnchorIndex by remember(selectedServiceIdx, servicesRowState) {
                        derivedStateOf {
                            val visible = servicesRowState.layoutInfo.visibleItemsInfo
                            when {
                                selectedServiceIdx >= 0 && visible.any { it.index == selectedServiceIdx } -> selectedServiceIdx
                                selectedServiceIdx == 0 && visible.isEmpty() -> 0
                                else -> servicesRowState.firstVisibleItemIndex.coerceIn(0, SEARCH_SERVICE_CHIPS.lastIndex)
                            }
                        }
                    }
                    LazyRow(
                        state = servicesRowState,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        contentPadding = PaddingValues(vertical = 2.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        itemsIndexed(
                            SEARCH_SERVICE_CHIPS,
                            key = { _, provider -> "service_${provider.name}" },
                            contentType = { _, _ -> "search_service_chip" }
                        ) { idx, provider ->
                            val isSelected = activeProvider == provider
                            SearchServiceChip(
                                provider = provider,
                                selected = isSelected,
                                modifier = Modifier
                                    .then(if (idx == serviceAnchorIndex) Modifier.focusRequester(activeChipRowFocus) else Modifier)
                                    .focusProperties {
                                        up = tier2UpTarget
                                        down = if (hasFocusableResults) firstResultFocus else FocusRequester.Cancel
                                    },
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
                                    coroutineScope.launch { gridState.scrollToItem(0) }
                                    triggerProviderBrowse(effectiveType, provider)
                                }
                            )
                        }
                    }
                }

                SearchBrowseMode.VIBES -> {
                    val vibeEntries = TmdbClient.DiscoveryVibe.entries
                    val selectedVibeIdx = remember(activeVibe) {
                        vibeEntries.indexOfFirst { it == activeVibe }
                    }
                    val vibeAnchorIndex by remember(selectedVibeIdx, vibesRowState) {
                        derivedStateOf {
                            val visible = vibesRowState.layoutInfo.visibleItemsInfo
                            when {
                                selectedVibeIdx >= 0 && visible.any { it.index == selectedVibeIdx } -> selectedVibeIdx
                                selectedVibeIdx == 0 && visible.isEmpty() -> 0
                                else -> vibesRowState.firstVisibleItemIndex.coerceIn(0, vibeEntries.lastIndex)
                            }
                        }
                    }
                    LazyRow(
                        state = vibesRowState,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        contentPadding = PaddingValues(vertical = 2.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        itemsIndexed(
                            vibeEntries,
                            key = { _, vibe -> "vibe_${vibe.name}" },
                            contentType = { _, _ -> "search_vibe_chip" }
                        ) { idx, vibe ->
                            val isSelected = activeVibe == vibe
                            HubGlassPill(
                                label = stringResource(vibe.labelRes),
                                icon = Icons.Rounded.AutoAwesome,
                                selected = isSelected,
                                horizontalPadding = 14.dp,
                                verticalPadding = 7.dp,
                                modifier = Modifier
                                    .then(if (idx == vibeAnchorIndex) Modifier.focusRequester(activeChipRowFocus) else Modifier)
                                    .focusProperties {
                                        up = tier2UpTarget
                                        down = if (hasFocusableResults) firstResultFocus else FocusRequester.Cancel
                                    },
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
                                    coroutineScope.launch { gridState.scrollToItem(0) }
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
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (palette.isLight) Color(0x1FB91C1C) else Color(0xCC241216))
                            .border(1.dp, HubTokens.AccentDanger.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(text = state.errorMessage, color = palette.textPrimary, fontSize = 14.sp)
                        HubGlassPill(
                            label = stringResource(R.string.home_row_retry),
                            icon = Icons.Rounded.Refresh,
                            horizontalPadding = 14.dp,
                            verticalPadding = 8.dp,
                            modifier = Modifier
                                .focusRequester(firstResultFocus)
                                .focusProperties { up = activeChipRowFocus },
                            onClick = {
                                val currentVibe = activeVibe
                                val currentProvider = activeProvider
                                val currentGenre = selectedGenre
                                when {
                                    state.query.isNotBlank() -> onSubmitSearch(state.query)
                                    currentVibe != null && onBrowseByVibe != null -> {
                                        onBrowseByVibe(if (selectedType == "tv") "tv" else "movie", currentVibe)
                                    }
                                    currentProvider != null -> {
                                        triggerProviderBrowse(if (selectedType == "tv") "tv" else "movie", currentProvider)
                                    }
                                    currentGenre != null -> {
                                        triggerGenreBrowse(if (selectedType == "tv") "tv" else "movie", currentGenre)
                                    }
                                    else -> {
                                        val fallbackLabel = when (selectedType) {
                                            "movie" -> context.getString(R.string.home_search_trending_movies)
                                            "tv" -> context.getString(R.string.home_search_trending_tv)
                                            else -> context.getString(R.string.home_search_trending)
                                        }
                                        if (onBrowseByGenre != null) {
                                            onBrowseByGenre(selectedType, 0, fallbackLabel)
                                        } else {
                                            onSelectQuickChip(fallbackLabel, null, selectedType)
                                        }
                                    }
                                }
                            }
                        )
                    }
                }

                displayedResults.isNotEmpty() -> {
                    val titleCount = pluralStringResource(R.plurals.home_title_count, displayedResults.size, displayedResults.size)
                    val heading = when {
                        !activeBrowseHeading.isNullOrBlank() -> "$activeBrowseHeading · $titleCount"
                        state.query.isNotBlank() -> {
                            val resultsRes = when (selectedType) {
                                "movie" -> R.string.home_search_results_movies
                                "tv" -> R.string.home_search_results_tv
                                else -> R.string.home_search_results
                            }
                            stringResource(resultsRes, displayedResults.size, state.query)
                        }
                        !state.activeChip.isNullOrBlank() -> "${state.activeChip} · $titleCount"
                        else -> titleCount
                    }

                    // Quiet 1-Line Cinema Preview Strip for the Currently Focused Poster
                    SearchFocusedCinemaStrip(
                        meta = activePreviewMeta,
                        heading = heading,
                        ambientGlowColor = ambientGlowColor,
                        isCompact = isCompact,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp)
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
                        val firstResultAnchorIndex by remember(displayedResults.size, gridState, returnIdx) {
                            derivedStateOf {
                                returnIdx.intValue.takeIf { it >= 0 } ?: gridState.firstVisibleItemIndex.coerceIn(0, (displayedResults.size - 1).coerceAtLeast(0))
                            }
                        }

                        LazyVerticalGrid(
                            state = gridState,
                            columns = GridCells.Fixed(columns),
                            modifier = Modifier.fillMaxSize(),
                            horizontalArrangement = Arrangement.spacedBy(spacing),
                            verticalArrangement = Arrangement.spacedBy(if (isCompact) 14.dp else 20.dp),
                            contentPadding = PaddingValues(start = sidePad, end = sidePad, top = 8.dp, bottom = 32.dp)
                        ) {
                            itemsIndexed(
                                displayedResults,
                                key = { _, it -> "${it.mediaType}_${it.tmdbId}" },
                                contentType = { _, _ -> "search_poster" }
                            ) { idx, item ->
                                val sub = remember(item.year, item.rating) {
                                    listOfNotNull(
                                        item.year?.toString(),
                                        if (item.rating > 0.1) String.format(Locale.US, "★ %.1f", item.rating) else null
                                    ).joinToString(" · ")
                                }
                                HubPosterCard(
                                    title = item.title,
                                    subtitle = sub,
                                    posterUrl = item.posterUrl("w500"),
                                    badge = stringResource(if (item.isTv) R.string.home_badge_tv else R.string.home_badge_movie),
                                    width = cardWidth,
                                    height = cardHeight,
                                    modifier = Modifier
                                        .then(if (idx == firstResultAnchorIndex) Modifier.focusRequester(firstResultFocus) else Modifier)
                                        .then(
                                            if (idx < columns) {
                                                Modifier.focusProperties { up = activeChipRowFocus }
                                            } else {
                                                Modifier
                                            }
                                        ),
                                    onFocused = {
                                        focusedResultMeta = item
                                        prefetchBackdrop(context, displayedResults.getOrNull(idx + 1)?.backdropUrl("w1280"))
                                        prefetchBackdrop(context, displayedResults.getOrNull(idx - 1)?.backdropUrl("w1280"))
                                        if (state.hasMore && !state.isLoadingMore && idx >= (displayedResults.size - 6).coerceAtLeast(0)) {
                                            onLoadMore()
                                        }
                                    },
                                    onClick = { returnFocus.save("search", item.returnKey); onOpenDetails(item) }
                                )
                            }
                            if (state.isLoadingMore) {
                                item(
                                    key = "search_loading_more",
                                    span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 16.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        CircularProgressIndicator(
                                            color = palette.textPrimary,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text(
                                            text = stringResource(R.string.home_search_loading_more),
                                            color = palette.textSecondary,
                                            fontSize = 13.sp
                                        )
                                    }
                                }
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
                    val emptyRes = when (selectedType) {
                        "movie" -> R.string.home_search_no_results_movies
                        "tv" -> R.string.home_search_no_results_tv
                        else -> R.string.home_search_no_results_all
                    }
                    // Top-anchored (not centered): the on-screen keyboard covers the lower half of the
                    // window on TV, which hid this message when it was vertically centered.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = if (isCompact) 12.dp else 28.dp),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Text(
                                text = stringResource(emptyRes, state.query),
                                color = palette.textSecondary,
                                fontSize = 18.sp
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (selectedType != "all") {
                                    HubGlassPill(
                                        label = stringResource(R.string.home_search_show_all_types),
                                        icon = Icons.Rounded.Apps,
                                        horizontalPadding = 14.dp,
                                        verticalPadding = 8.dp,
                                        modifier = Modifier
                                            .focusRequester(firstResultFocus)
                                            .focusProperties { up = activeChipRowFocus },
                                        onClick = { updateSelectedType("all") }
                                    )
                                }
                                HubGlassPill(
                                    label = stringResource(R.string.settings_clear),
                                    icon = Icons.Rounded.Close,
                                    horizontalPadding = 14.dp,
                                    verticalPadding = 8.dp,
                                    modifier = Modifier
                                        .then(if (selectedType == "all") Modifier.focusRequester(firstResultFocus) else Modifier)
                                        .focusProperties { up = activeChipRowFocus },
                                    onClick = {
                                        updateSelectedType("all")
                                        selectedGenre = null
                                        activeProvider = null
                                        activeVibe = null
                                        onClearQuery()
                                        com.glassplayer.tv.hub.focus.SafeFocus.requestNow(searchFieldFocus)
                                    }
                                )
                            }
                        }
                    }
                }

                else -> {
                    val emptyCardFill = if (palette.isLight) Color(0xCCFFFFFF) else Color(0x80121620)
                    val emptyCardBorder = if (palette.isLight) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.14f)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = if (isCompact) 12.dp else 28.dp),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(22.dp))
                                .background(emptyCardFill)
                                .border(1.dp, emptyCardBorder, RoundedCornerShape(22.dp))
                                .padding(horizontal = 28.dp, vertical = 22.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = palette.textMuted,
                                modifier = Modifier.size(34.dp)
                            )
                            Text(
                                text = stringResource(R.string.home_search_prompt),
                                color = palette.textSecondary,
                                fontSize = 15.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BoxScope.SearchCinemaBackdropLayer(
    meta: MediaItemMeta?,
    ambientGlowColor: Color,
    canvasColor: Color,
    isLight: Boolean
) {
    val backdropUrl = meta?.backdropUrl("w1280")
    val context = LocalContext.current

    // Subtle full-bleed living w1280 ARGB_8888 backdrop with 220ms crossfade
    Crossfade(
        targetState = backdropUrl,
        animationSpec = HubMotion.spec(),
        label = "search_cinema_backdrop",
        modifier = Modifier.fillMaxSize()
    ) { url ->
        val backdropRequest = rememberOptimizedImageRequest(
            context = context,
            url = url,
            widthDp = 960.dp,
            heightDp = 540.dp,
            highQuality = true,
            crossfadeMs = 0
        )
        if (backdropRequest != null) {
            AsyncImage(
                model = backdropRequest,
                contentDescription = meta?.title,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = if (isLight) 0.24f else 0.44f
                    }
            )
        }
    }

    // Movie-matched ambient radial glow (0ms GPU gradient, zero Modifier.blur())
    val glowAlpha = if (isLight) 0.12f else 0.24f
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val radius = maxOf(size.width, size.height) * 0.75f
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            ambientGlowColor.copy(alpha = glowAlpha),
                            ambientGlowColor.copy(alpha = glowAlpha * 0.42f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.35f, size.height * 0.18f),
                        radius = radius.coerceAtLeast(1f)
                    )
                )
            }
    )

    // Theme-anchored vertical glass scrim preserving Daylight Paper & Pure OLED contrast
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0.0f to canvasColor.copy(alpha = if (isLight) 0.60f else 0.50f),
                    0.26f to canvasColor.copy(alpha = if (isLight) 0.74f else 0.64f),
                    0.56f to canvasColor.copy(alpha = if (isLight) 0.88f else 0.80f),
                    1.0f to canvasColor.copy(alpha = 0.96f)
                )
            )
    )

    // Subtle horizontal edge vignette anchored to palette.canvas
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.horizontalGradient(
                    0.0f to canvasColor.copy(alpha = if (isLight) 0.45f else 0.48f),
                    0.18f to Color.Transparent,
                    0.82f to Color.Transparent,
                    1.0f to canvasColor.copy(alpha = if (isLight) 0.45f else 0.48f)
                )
            )
    )
}

@Composable
private fun SearchGlassBackButton(
    isCompact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.04f else 1.0f,
        animationSpec = HubMotion.spec(),
        label = "search_back_focus_scale"
    )
    val fill = when {
        focused -> palette.focusFill
        palette.isLight -> Color(0xD9FFFFFF)
        else -> Color(0xB312151E)
    }
    val contentColor = if (focused) palette.focusText else palette.textPrimary
    val specularBorder = if (palette.isLight) {
        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.14f), Color.Black.copy(alpha = 0.06f)))
    } else {
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.10f)))
    }

    Row(
        modifier = modifier
            .height(if (isCompact) 44.dp else 48.dp)
            .then(if (isCompact) Modifier.width(44.dp) else Modifier)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(
                elevation = if (focused) 12.dp else 8.dp,
                shape = RoundedCornerShape(999.dp),
                ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.12f else 0.38f),
                spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.16f else 0.46f)
            )
            .clip(RoundedCornerShape(999.dp))
            .background(fill)
            .then(
                if (focused) {
                    Modifier.border(2.dp, palette.focusFill, RoundedCornerShape(999.dp))
                } else {
                    Modifier.border(1.dp, specularBorder, RoundedCornerShape(999.dp))
                }
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = if (isCompact) 0.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.settings_cd_back),
            tint = contentColor,
            modifier = Modifier.size(19.dp)
        )
        if (!isCompact) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.settings_cd_back),
                color = contentColor,
                fontSize = 14.sp,
                fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun SearchVoiceMicOrb(
    isCompact: Boolean,
    ambientGlowColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    var lastClickMs by remember { mutableStateOf(0L) }
    val handleMicClick: () -> Unit = {
        val now = System.currentTimeMillis()
        if (now - lastClickMs >= 500L) {
            lastClickMs = now
            onClick()
        }
    }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.05f else 1.0f,
        animationSpec = HubMotion.spec(),
        label = "voice_orb_focus_scale"
    )
    val orbSize = if (isCompact) 44.dp else 48.dp
    val orbFill = when {
        focused -> palette.focusFill
        palette.isLight -> Color(0xE6FFFFFF)
        else -> Color(0xC4161D2C)
    }
    val contentColor = if (focused) palette.focusText else palette.textPrimary
    val unfocusedBorder = if (palette.isLight) {
        Brush.verticalGradient(
            listOf(
                palette.accent.copy(alpha = 0.55f),
                Color.Black.copy(alpha = 0.12f)
            )
        )
    } else {
        Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = 0.48f),
                palette.accent.copy(alpha = 0.28f)
            )
        )
    }

    Row(
        modifier = modifier
            .height(orbSize)
            .defaultMinSize(minWidth = orbSize)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(
                elevation = if (focused) 16.dp else 10.dp,
                shape = RoundedCornerShape(999.dp),
                ambientColor = if (palette.isLight) Color.Black.copy(alpha = 0.14f) else ambientGlowColor.copy(alpha = 0.65f),
                spotColor = if (palette.isLight) Color.Black.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.28f)
            )
            .clip(RoundedCornerShape(999.dp))
            .background(orbFill)
            .then(
                if (!focused) {
                    Modifier.drawBehind {
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    palette.accent.copy(alpha = if (palette.isLight) 0.12f else 0.18f),
                                    Color.Transparent
                                ),
                                center = Offset(size.width * 0.5f, size.height * 0.5f),
                                radius = (maxOf(size.width, size.height) * 0.65f).coerceAtLeast(1f)
                            )
                        )
                    }
                } else {
                    Modifier
                }
            )
            .then(
                if (focused) {
                    Modifier.border(2.dp, palette.focusFill, RoundedCornerShape(999.dp))
                } else {
                    Modifier.border(1.2.dp, unfocusedBorder, RoundedCornerShape(999.dp))
                }
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                onClickLabel = stringResource(R.string.home_search_voice_cd),
                onClick = handleMicClick
            )
            .padding(horizontal = if (focused) 15.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.Mic,
            contentDescription = stringResource(R.string.home_search_voice_cd),
            tint = contentColor,
            modifier = Modifier.size(20.dp)
        )
        AnimatedVisibility(
            visible = focused,
            enter = HubMotion.fadeIn() + expandHorizontally(HubMotion.spec()),
            exit = HubMotion.fadeOut() + shrinkHorizontally(HubMotion.spec())
        ) {
            Text(
                text = stringResource(R.string.home_search_speak),
                color = contentColor,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier.padding(start = 7.dp)
            )
        }
    }
}

@Composable
private fun SearchFocusedCinemaStrip(
    meta: MediaItemMeta?,
    heading: String,
    ambientGlowColor: Color,
    isCompact: Boolean,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val stripFill = if (palette.isLight) Color(0xCCFFFFFF) else Color(0x8C10141D)
    val stripBorder = if (palette.isLight) Color.Black.copy(alpha = 0.09f) else Color.White.copy(alpha = 0.14f)

    val typeLabel = stringResource(if (meta?.isTv == true) R.string.home_type_series else R.string.home_type_movie)
    val previewText = remember(meta, typeLabel, palette.textPrimary, palette.textSecondary, palette.textMuted) {
        if (meta == null) {
            null
        } else {
            val details = buildList {
                meta.year?.let { add(it.toString()) }
                if (meta.rating > 0.1) add(String.format(Locale.US, "★ %.1f", meta.rating))
                val primaryGenre = meta.genres.firstOrNull() ?: typeLabel
                add(primaryGenre)
            }.joinToString(" · ")

            buildAnnotatedString {
                withStyle(SpanStyle(color = palette.textPrimary, fontWeight = FontWeight.SemiBold)) {
                    append(meta.title)
                }
                if (details.isNotBlank()) {
                    withStyle(SpanStyle(color = palette.textMuted, fontWeight = FontWeight.Normal)) {
                        append("  ·  ")
                    }
                    withStyle(SpanStyle(color = palette.textSecondary, fontWeight = FontWeight.Medium)) {
                        append(details)
                    }
                }
            }
        }
    }

    if (isCompact) {
        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = heading,
                color = palette.textMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (previewText != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(stripFill)
                        .border(1.dp, stripBorder, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (palette.isLight) palette.accent else ambientGlowColor.copy(alpha = 0.95f))
                    )
                    Text(
                        text = previewText,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    } else {
        Row(
            modifier = modifier
                .clip(RoundedCornerShape(999.dp))
                .background(stripFill)
                .border(1.dp, stripBorder, RoundedCornerShape(999.dp))
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (palette.isLight) palette.accent else palette.textPrimary.copy(alpha = 0.78f))
                )
                if (previewText != null) {
                    Text(
                        text = previewText,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.width(16.dp))
            Text(
                text = heading,
                color = palette.textMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SearchBrowseModeToggle(
    selectedMode: SearchBrowseMode,
    onSelectMode: (SearchBrowseMode) -> Unit,
    upFocus: FocusRequester,
    downFocus: FocusRequester,
    focusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val dockFill = if (palette.isLight) Color(0xCCFFFFFF) else Color(0x8C10141D)
    val dockBorder = if (palette.isLight) Color.Black.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.16f)
    val selectedFill = if (palette.isLight) palette.pillSelectedFill else Color.White.copy(alpha = 0.18f)
    val selectedBorder = if (palette.isLight) Color.Black.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.30f)

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(dockFill)
            .border(1.dp, dockBorder, RoundedCornerShape(999.dp))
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
                    .then(
                        if (focusRequester != null && isSelected) {
                            Modifier.focusRequester(focusRequester)
                        } else {
                            Modifier
                        }
                    )
                    .focusProperties {
                        up = upFocus
                        down = downFocus
                    }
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
                    text = stringResource(mode.labelRes),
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
        animationSpec = HubMotion.spec(),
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
