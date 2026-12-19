package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.focus.SafeFocus

/**
 * The one filter row: the All / Movies / Shows tabs and a single "Filters" button, then the quiet result heading.
 * For a person search the same row leads with their photo, name and counts, and the tabs read All / Films / Shows.
 * [tabFocus] sits on the selected tab, so coming Up from the results does not change the choice.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun SearchFilterRow(
    selectedType: String,
    onSelectType: (String) -> Unit,
    person: PersonSummary?,
    isCompact: Boolean,
    activeFilter: String?,
    heading: String?,
    tabFocus: FocusRequester,
    filtersFocus: FocusRequester,
    above: FocusRequester,
    below: FocusRequester,
    onOpenFilters: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val labels = listOf(
        stringResource(R.string.home_nav_all),
        stringResource(if (person != null) R.string.home_search_tab_films else R.string.home_nav_movies),
        stringResource(R.string.home_label_shows)
    )
    val links = Modifier
        .focusProperties {
            up = above
            down = below
        }
        .onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (event.key) {
                Key.DirectionUp -> SafeFocus.requestNow(above)
                Key.DirectionDown -> below != FocusRequester.Cancel && SafeFocus.requestNow(below)
                else -> false
            }
        }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(SearchDimens.FILTER_ROW.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (isCompact) 8.dp else 12.dp)
    ) {
        // weight(fill = false): measured after the tabs and Filters, so a long person header never squeezes them.
        if (person != null) SearchPersonTitle(person, isCompact, Modifier.weight(1f, fill = false))

        HubMediaSegmentControl(
            selectedType = selectedType,
            onSelectType = onSelectType,
            modifier = links,
            labels = labels,
            segmentModifier = { type, selected ->
                (if (selected) Modifier.focusRequester(tabFocus) else Modifier).reach("type_$type")
            }
        )

        HubGlassPill(
            label = activeFilter?.let { stringResource(R.string.home_search_filters_active, it) }
                ?: stringResource(R.string.home_search_filters),
            icon = Icons.Rounded.Tune,
            selected = activeFilter != null,
            horizontalPadding = 14.dp,
            verticalPadding = 6.dp,
            modifier = links
                .focusRequester(filtersFocus)
                .reach("filters"),
            onClick = onOpenFilters
        )

        // A person search has no heading; an empty weighted Text would take half the header's space.
        if (person == null) Text(
            text = heading.orEmpty(),
            color = palette.textMuted,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f)
        )
    }
}

/** Slim person header: photo, name, "Films N · Shows M", and the timeframe those counts cover. */
@Composable
private fun SearchPersonTitle(person: PersonSummary, isCompact: Boolean, modifier: Modifier) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Row(
        modifier = modifier.reach("person"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(if (isCompact) 32.dp else SearchDimens.FILTER_ROW.dp)
                .clip(CircleShape)
                .background(palette.surface),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.Person, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(20.dp))
            if (person.photoUrl != null) {
                AsyncImage(
                    model = person.photoUrl,
                    contentDescription = person.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Text(
            text = person.name,
            color = palette.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).widthIn(max = if (isCompact) 72.dp else 200.dp)
        )
        if (!isCompact) {
            Text(
                text = stringResource(R.string.home_search_person_counts, person.films, person.shows),
                color = palette.textMuted,
                fontSize = 13.sp,
                maxLines = 1
            )
        }
        person.timeframeLabel?.let {
            Text(text = it, color = palette.textSecondary, fontSize = 13.sp, maxLines = 1)
        }
    }
}
