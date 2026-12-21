package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.CastMember

/** Cast photos are only useful if at least one exists; otherwise a names line is calmer than grey circles. */
internal fun castHasAnyPhoto(cast: List<CastMember>): Boolean = cast.any { it.profileUrl() != null }

/** Names-only line, capped so it stays a single glanceable paragraph. */
internal fun castNamesLine(
    cast: List<CastMember>,
    max: Int = 10,
    lang: com.glassplayer.tv.hub.versions.LabelLang = com.glassplayer.tv.hub.versions.LabelLang.EN
): String = com.glassplayer.tv.hub.versions.joinMeta(cast.map { it.name.trim() }.filter { it.isNotEmpty() }.take(max), lang)

/** Name and role column under a person's circle. */
internal val CAST_CARD_WIDTH: Dp = HubCard.PersonSize + HubSpace.S16

@Composable
internal fun DetailCastSection(
    castList: List<CastMember>,
    directorName: String?,
    onOpenPersonCredits: (CastMember) -> Unit,
    sidePadding: Dp = HubSafeArea.Horizontal,
    onUp: (() -> Boolean)? = null
) {
    val castRow = rememberRowEntry()
    Column {
        HubSectionHeader(
            title = stringResource(R.string.detail_cast_and_crew),
            count = directorName?.let { stringResource(R.string.detail_directed_by, it) },
            sidePadding = sidePadding
        )
        if (castList.isNotEmpty() && !castHasAnyPhoto(castList)) {
            DetailCastNamesLine(castList, Modifier.padding(start = sidePadding, end = sidePadding))
        } else if (castList.isNotEmpty()) {
            HubPosterRow(
                items = castList,
                key = { it.personId },
                modifier = Modifier.onUpKey(onUp).then(castRow.row(castList.firstOrNull()?.personId?.toString())),
                sidePadding = sidePadding
            ) { person ->
                CastMemberCard(
                    person = person,
                    onClick = { onOpenPersonCredits(person) },
                    modifier = castRow.card(person.personId.toString())
                )
            }
        }
    }
}

/** Cast with no photos: heading + one names line instead of empty grey circles. */
@Composable
internal fun DetailCastNamesLine(castList: List<CastMember>, modifier: Modifier = Modifier) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = castNamesLine(castList, lang = com.glassplayer.tv.hub.versions.rememberLabelLang()),
            style = contentStyle(),
            color = palette.textSecondary,
            fontSize = HubType.Body,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.Normal
        )
    }
}

/** A person: the focus scale and outline follow the circle only; name and role sit outside it. */
@Composable
internal fun CastMemberCard(
    person: CastMember,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val context = LocalContext.current
    val avatarRequest = rememberOptimizedImageRequest(
        context = context,
        url = person.profileUrl("w185"),
        widthDp = HubCard.PersonSize,
        heightDp = HubCard.PersonSize
    )

    Column(
        modifier = modifier
            .width(CAST_CARD_WIDTH)
            .onFocusChanged { focused = it.isFocused }
            // No indication: the default one would paint a rectangle over the whole column.
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(HubSpace.S8)
    ) {
        Box(
            modifier = Modifier
                .size(HubCard.PersonSize)
                .hubFocus(focused, CircleShape)
                .clip(CircleShape)
                .background(palette.surface)
                .then(
                    if (!focused) Modifier.border(HubStroke.Hairline, palette.borderSubtle, CircleShape)
                    else Modifier
                ),
            contentAlignment = Alignment.Center
        ) {
            if (avatarRequest != null) {
                AsyncImage(
                    model = avatarRequest,
                    contentDescription = person.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Person,
                    contentDescription = person.name,
                    tint = palette.textMuted,
                    modifier = Modifier.size(34.dp)
                )
            }
        }
        Text(
            text = person.name,
            style = contentStyle(),
            color = palette.textPrimary,
            fontSize = 13.sp,
            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
            lineHeight = scaledLineHeight(13, 17),
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        // Always laid out (blank when unknown) so every card in the row has the same height.
        Text(
            text = person.character.orEmpty(),
            style = contentStyle(),
            color = palette.textMuted,
            fontSize = 11.sp,
            lineHeight = scaledLineHeight(11, 15),
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}
