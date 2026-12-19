package com.glassplayer.tv.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.StreamingProvider
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.focus.SafeFocus

internal val SEARCH_SERVICE_CHIPS: List<StreamingProvider> =
    StreamingProvider.entries.filter { it != StreamingProvider.ALL }

internal data class SearchGenreChip(
    val labelRes: Int,
    val tmdbGenreName: String,
    val movieGenreId: Int,
    val tvGenreId: Int
) {
    fun genreIdFor(mediaType: String): Int =
        if (mediaType == "tv") tvGenreId else movieGenreId
}

internal val SEARCH_GENRE_CHIPS = listOf(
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
 * The Filters popover: Genres, Services and Vibes, one row each. Focus stays inside until a chip is picked or
 * Back closes it. Opens on the active chip, otherwise on the first genre.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun SearchFiltersSheet(
    selectedGenre: SearchGenreChip?,
    selectedProvider: StreamingProvider?,
    selectedVibe: TmdbClient.DiscoveryVibe?,
    onGenre: (SearchGenreChip) -> Unit,
    onProvider: (StreamingProvider) -> Unit,
    onVibe: (TmdbClient.DiscoveryVibe) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val vibes = TmdbClient.DiscoveryVibe.entries
    val initialFocus = remember { FocusRequester() }
    val genreIndex = SEARCH_GENRE_CHIPS.indexOfFirst { it.labelRes == selectedGenre?.labelRes }
    val providerIndex = SEARCH_SERVICE_CHIPS.indexOf(selectedProvider)
    val vibeIndex = vibes.indexOf(selectedVibe)
    // Which of the three rows takes the first focus.
    val focusSection = when {
        providerIndex >= 0 -> 1
        vibeIndex >= 0 -> 2
        else -> 0
    }
    val genres = rememberLazyListState(genreIndex.coerceAtLeast(0))
    val services = rememberLazyListState(providerIndex.coerceAtLeast(0))
    val vibeRow = rememberLazyListState(vibeIndex.coerceAtLeast(0))

    fun anchor(section: Int, index: Int, selected: Int): Modifier =
        if (section == focusSection && index == selected.coerceAtLeast(0)) Modifier.focusRequester(initialFocus) else Modifier

    BackHandler(onBack = onDismiss)
    LaunchedEffect(Unit) { SafeFocus.requestWhenAttached(initialFocus) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = if (palette.isLight) 0.32f else 0.66f))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 32.dp, vertical = 72.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(palette.surface)
                .border(1.dp, palette.borderSubtle, RoundedCornerShape(22.dp))
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SheetSectionTitle(stringResource(R.string.home_browse_genres))
            LazyRow(
                state = genres,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
            ) {
                itemsIndexed(SEARCH_GENRE_CHIPS, key = { _, it -> it.tmdbGenreName }) { index, genre ->
                    HubGlassPill(
                        label = stringResource(genre.labelRes),
                        selected = index == genreIndex,
                        horizontalPadding = 14.dp,
                        verticalPadding = 7.dp,
                        modifier = anchor(0, index, genreIndex),
                        onClick = { onGenre(genre) }
                    )
                }
            }

            SheetSectionTitle(stringResource(R.string.home_browse_services))
            LazyRow(
                state = services,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
            ) {
                itemsIndexed(SEARCH_SERVICE_CHIPS, key = { _, it -> it.name }) { index, provider ->
                    SearchServiceChip(
                        provider = provider,
                        selected = index == providerIndex,
                        modifier = anchor(1, index, providerIndex),
                        onClick = { onProvider(provider) }
                    )
                }
            }

            SheetSectionTitle(stringResource(R.string.home_browse_vibes))
            LazyRow(
                state = vibeRow,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
            ) {
                itemsIndexed(vibes, key = { _, it -> it.name }) { index, vibe ->
                    HubGlassPill(
                        label = stringResource(vibe.labelRes),
                        icon = Icons.Rounded.AutoAwesome,
                        selected = index == vibeIndex,
                        horizontalPadding = 14.dp,
                        verticalPadding = 7.dp,
                        modifier = anchor(2, index, vibeIndex),
                        onClick = { onVibe(vibe) }
                    )
                }
            }
        }
    }
}

@Composable
private fun SheetSectionTitle(text: String) {
    Text(
        text = text,
        color = hubThemePalette(LocalHubThemeMode.current).textMuted,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1
    )
}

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
