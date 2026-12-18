package com.glassplayer.tv.hub.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import kotlin.coroutines.cancellation.CancellationException

/** Settings sidebar entries, in display order. Titles and subtitles are plain-word string resources. */
internal enum class SettingsCategory(
    @StringRes val titleRes: Int,
    /** Static description for rows whose [settingsRowValue] can be null; null when the row always shows a live value. */
    @StringRes val subtitleRes: Int?,
    val icon: ImageVector,
    val part: PlaybackPart? = null
) {
    PICTURE_SOUND(R.string.settings_cat_picture_sound, null, Icons.Rounded.Tune, PlaybackPart.PICTURE_SOUND),
    SUBTITLES_LANG(R.string.settings_cat_subtitles, null, Icons.Rounded.Subtitles, PlaybackPart.SUBTITLES_LANGUAGE),
    PROFILES_PIN(R.string.settings_cat_profiles, R.string.settings_cat_profiles_sub, Icons.Rounded.People),
    ACCOUNTS_ADDONS(R.string.settings_cat_sources, R.string.settings_cat_sources_sub, Icons.Rounded.CloudQueue),
    HELP(R.string.settings_cat_help, null, Icons.Rounded.Info, PlaybackPart.HELP),
    SETUP_QR(R.string.settings_cat_phone, R.string.settings_cat_phone_sub, Icons.Rounded.QrCode2)
}

/**
 * Focuses [category]'s sidebar entry. In the compact (<600dp) chip row [rowState] is non-null and the chip may be
 * off-screen (no focus target), so it is scrolled into view first. Never throws; cancellation is rethrown.
 */
internal suspend fun focusSettingsCategory(requester: FocusRequester, rowState: LazyListState?, category: SettingsCategory) {
    try {
        if (rowState != null) {
            rowState.scrollToItem(category.ordinal)
            withFrameNanos { }
        }
        com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(requester)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Focus target not attached yet; the user can still navigate to it.
    }
}

@Composable
internal fun SidebarCategoryItem(
    category: SettingsCategory,
    selected: Boolean,
    modifier: Modifier = Modifier,
    /** Current value of this setting (e.g. "Automatic"); replaces the static description line when known. */
    value: String? = null,
    onFocused: () -> Unit,
    onClick: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val itemShape = RoundedCornerShape(16.dp)
    val bg = when {
        focused -> palette.focusFill
        selected -> if (palette.isLight) Color(0xFFEBE9E2) else Color(0x28FFFFFF)
        else -> Color.Transparent
    }
    // Focus outline + scale come from [hubFocus]; only the resting selected/idle border is drawn here.
    val borderModifier = when {
        focused -> Modifier
        selected -> Modifier.border(
            width = 1.dp,
            brush = if (palette.isLight) {
                Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.16f), Color.Black.copy(alpha = 0.06f)))
            } else {
                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.08f)))
            },
            shape = itemShape
        )
        else -> Modifier.border(1.dp, Color.Transparent, itemShape)
    }
    val contentColor = when {
        focused -> palette.focusText
        selected -> palette.textPrimary
        else -> palette.textSecondary
    }
    val subtitleColor = when {
        focused -> palette.focusText.copy(alpha = 0.78f)
        selected -> palette.textSecondary
        else -> palette.textMuted
    }
    val indicatorColor = when {
        focused -> palette.focusText
        selected -> if (palette.isLight) palette.textPrimary else palette.accent
        else -> Color.Transparent
    }
    val iconContainerBg = when {
        focused -> palette.focusText.copy(alpha = 0.14f)
        selected -> if (palette.isLight) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.14f)
        else -> if (palette.isLight) Color.Black.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.07f)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .hubFocus(focused, itemShape, HubFocus.WideScale)
            .clip(itemShape)
            .background(bg)
            .then(borderModifier)
            .onFocusChanged { state ->
                focused = state.isFocused
                if (state.isFocused) onFocused()
            }
            .clickable(onClick = onClick)
            .padding(start = 10.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .width(3.5.dp)
                .height(24.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(indicatorColor)
        )
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(iconContainerBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = category.icon,
                contentDescription = stringResource(category.titleRes),
                tint = contentColor,
                modifier = Modifier.size(19.dp)
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(category.titleRes),
                color = contentColor,
                fontSize = 15.sp,
                fontWeight = if (focused || selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value ?: category.subtitleRes?.let { stringResource(it) }.orEmpty(),
                color = subtitleColor,
                fontSize = HubType.Caption,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
