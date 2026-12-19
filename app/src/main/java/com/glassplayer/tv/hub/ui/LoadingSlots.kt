package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Loading placeholders must be exactly as tall as what replaces them, or the rows below jump.

/**
 * The two lines under a poster. Always two lines tall (a blank line is kept), and shared with the placeholders.
 * [centered] is the Search grid's form: centred, with the fixed line height its layout math counts on.
 */
@Composable
internal fun ColumnScope.PosterCaption(
    title: String = "",
    subtitle: String = "",
    titleAlpha: () -> Float = { 1f },
    subtitleAlpha: () -> Float = { 1f },
    centered: Boolean = false,
    /** The title always occupies exactly this many lines, so card height never depends on the title. */
    titleLines: Int = 1
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val line = if (centered) SearchDimens.CAPTION_LINE_SP.sp else TextUnit.Unspecified
    // A fixed line height keeps two-line titles equally tall in Latin and Arabic fonts.
    val titleLine = if (!centered && titleLines > 1) 17.sp else line
    val place = if (centered) Modifier.align(Alignment.CenterHorizontally) else Modifier
    Spacer(modifier = Modifier.height(7.dp))
    Text(
        text = title.ifBlank { " " },
        color = palette.textPrimary,
        fontSize = 13.sp,
        lineHeight = titleLine,
        fontWeight = FontWeight.Medium,
        minLines = titleLines,
        maxLines = titleLines,
        overflow = TextOverflow.Ellipsis,
        modifier = place.graphicsLayer { alpha = titleAlpha() }
    )
    Text(
        text = subtitle.ifBlank { " " },
        color = palette.textMuted,
        fontSize = 11.sp,
        lineHeight = line,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = place.graphicsLayer { alpha = subtitleAlpha() }
    )
}

/**
 * Non-focusable placeholder for the Detail cast ([round]) or similar-titles row. Mirrors the spacing of
 * [DetailCastSection] / [CastMemberCard] and [DetailSimilarSection] / [HubPosterCard].
 */
@Composable
internal fun DetailSectionSkeleton(title: String, round: Boolean) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val fill = palette.surface.copy(alpha = 0.55f)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(text = title, color = palette.textMuted, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Row(
            modifier = Modifier.padding(vertical = if (round) 0.dp else 10.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            repeat(6) {
                if (round) {
                    Column(
                        modifier = Modifier.width(112.dp).padding(horizontal = 8.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(modifier = Modifier.size(86.dp).clip(CircleShape).background(fill))
                        Text(text = " ", fontSize = 13.sp, lineHeight = scaledLineHeight(13, 17), minLines = 2, maxLines = 2)
                        Text(text = " ", fontSize = 11.sp, lineHeight = scaledLineHeight(11, 15), minLines = 2, maxLines = 2)
                    }
                } else {
                    Column(modifier = Modifier.width(142.dp)) {
                        Box(modifier = Modifier.size(142.dp, 212.dp).clip(RoundedCornerShape(14.dp)).background(fill))
                        PosterCaption()
                    }
                }
            }
        }
    }
}
