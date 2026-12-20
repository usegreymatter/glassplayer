package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp

/**
 * The one section header: title, optional count pill, then [accessory] (e.g. a spinner) and end-aligned [trailing]
 * text. It pads itself by [sidePadding], so the host must not add side padding of its own.
 */
@Composable
fun HubSectionHeader(
    title: String,
    count: String? = null,
    modifier: Modifier = Modifier,
    sidePadding: Dp = HubSafeArea.Horizontal,
    trailing: String? = null,
    accessory: @Composable () -> Unit = {}
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = sidePadding, end = sidePadding, bottom = HubSpace.S12),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HubSpace.S12)
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(HubSpace.S12)
        ) {
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (count != null) {
                HubBadge(
                    text = count,
                    tint = palette.pillSelectedFill,
                    borderTint = palette.borderSubtle,
                    textColor = palette.textSecondary
                )
            }
            accessory()
        }
        if (!trailing.isNullOrBlank()) {
            Text(text = trailing, color = palette.textMuted, fontSize = 13.sp)
        }
    }
}
