package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.CastMember

/** Cast photos are only useful if at least one exists; otherwise a names line is calmer than grey circles. */
internal fun castHasAnyPhoto(cast: List<CastMember>): Boolean = cast.any { it.profileUrl() != null }

/** Names-only line, capped so it stays a single glanceable paragraph. */
internal fun castNamesLine(cast: List<CastMember>, max: Int = 10): String =
    cast.map { it.name.trim() }.filter { it.isNotEmpty() }.take(max).joinToString(" · ")

@Composable
internal fun DetailCastSection(
    castList: List<CastMember>,
    directorName: String?,
    onOpenPersonCredits: (CastMember) -> Unit,
    onUp: (() -> Boolean)? = null
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val castRow = rememberRowEntry()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.detail_cast_and_crew),
                color = palette.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold
            )
            if (directorName != null) {
                HubBadge(
                    text = stringResource(R.string.detail_directed_by, directorName),
                    tint = palette.pillSelectedFill,
                    borderTint = palette.borderSubtle,
                    textColor = palette.textSecondary
                )
            }
        }
        if (castList.isNotEmpty() && !castHasAnyPhoto(castList)) {
            DetailCastNamesLine(castList)
        } else if (castList.isNotEmpty()) {
            LazyRow(
                modifier = Modifier.onUpKey(onUp).then(castRow.row(castList.firstOrNull()?.personId?.toString())),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                items(castList, key = { it.personId }) { person ->
                    CastMemberCard(
                        person = person,
                        onClick = { onOpenPersonCredits(person) },
                        modifier = castRow.card(person.personId.toString())
                    )
                }
            }
        }
    }
}

/** Cast with no photos: heading + one names line instead of empty grey circles. */
@Composable
internal fun DetailCastNamesLine(castList: List<CastMember>) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = castNamesLine(castList),
            color = palette.textSecondary,
            fontSize = HubType.Body,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.Normal
        )
    }
}
