package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Lock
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.UserProfile

/** Who's Watching profile card. Focus uses the shared [hubFocus] treatment. */
@Composable
internal fun ProfileAvatarTile(
    profile: UserProfile,
    isActive: Boolean,
    isCompact: Boolean = false,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
    onClick: () -> Unit
) {
    val themeMode = LocalHubThemeMode.current
    val palette = hubThemePalette(themeMode)
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    var focused by remember { mutableStateOf(false) }
    val avatarColor = remember(profile.avatarColorHex) { Color(profile.avatarColorHex) }
    val initial = remember(profile.name) {
        profile.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "G"
    }

    val cardShape = RoundedCornerShape(24.dp)
    val cardFill = when {
        palette.isLight && focused -> Color(0xFCFFFFFF)
        palette.isLight -> Color(0xE8FFFFFF)
        themeMode == HubThemeMode.PURE_OLED && focused -> Color(0xEB151822)
        themeMode == HubThemeMode.PURE_OLED -> Color(0xCC0D1017)
        focused -> palette.surface.copy(alpha = 0.94f)
        else -> Color(0xBD121620)
    }
    val specularBorder = remember(palette.isLight, isActive, successColor) {
        when {
            isActive -> Brush.verticalGradient(
                listOf(successColor.copy(alpha = 0.72f), successColor.copy(alpha = 0.22f))
            )
            palette.isLight -> Brush.verticalGradient(
                listOf(Color.Black.copy(alpha = 0.15f), Color.Black.copy(alpha = 0.05f))
            )
            else -> Brush.verticalGradient(
                listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.07f))
            )
        }
    }
    val cardWidth = if (isCompact) 156.dp else 184.dp
    val avatarSize = if (isCompact) 96.dp else 120.dp

    Column(
        modifier = modifier
            .width(cardWidth)
            .hubFocus(focused, cardShape)
            .shadow(
                elevation = if (focused) 18.dp else 10.dp,
                shape = cardShape,
                ambientColor = if (palette.isLight) Color.Black.copy(alpha = 0.14f) else avatarColor.copy(alpha = if (focused) 0.48f else 0.22f),
                spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.16f else 0.50f)
            )
            .clip(cardShape)
            .background(cardFill)
            .then(if (focused) Modifier else Modifier.border(1.2.dp, specularBorder, cardShape))
            .onFocusChanged { state ->
                focused = state.isFocused
                if (state.isFocused) onFocused()
            }
            .clickable(onClick = onClick)
            .padding(horizontal = if (isCompact) 12.dp else 16.dp, vertical = if (isCompact) 16.dp else 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(avatarSize)
                .shadow(
                    elevation = if (focused) 12.dp else 6.dp,
                    shape = CircleShape,
                    ambientColor = avatarColor.copy(alpha = 0.50f),
                    spotColor = Color.Black.copy(alpha = 0.35f)
                )
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            avatarColor.copy(alpha = if (focused) 1.0f else if (palette.isLight) 0.92f else 0.84f),
                            avatarColor.copy(alpha = if (focused) 0.82f else if (palette.isLight) 0.78f else 0.60f)
                        )
                    )
                )
                // Focus is the card's single [hubFocus] outline; the avatar only shows the resting active/idle ring.
                .then(
                    if (focused) Modifier else Modifier.border(
                        width = if (isActive) 2.dp else 1.dp,
                        color = if (isActive) successColor else (if (palette.isLight) Color.Black.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.32f)),
                        shape = CircleShape
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = initial,
                color = Color.White,
                fontSize = if (isCompact) 40.sp else 54.sp,
                fontWeight = FontWeight.Bold
            )

            if (profile.hasPin) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(if (isCompact) 4.dp else 6.dp)
                        .size(if (isCompact) 30.dp else 38.dp)
                        .clip(CircleShape)
                        .background(palette.surface)
                        .border(1.dp, palette.borderSubtle, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = stringResource(R.string.profile_pin_protected),
                        tint = warnColor,
                        modifier = Modifier.size(if (isCompact) 17.dp else 22.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = profile.name,
            color = if (focused || isActive) palette.textPrimary else palette.textSecondary,
            fontSize = if (isCompact) 16.sp else 20.sp,
            fontWeight = if (focused || isActive) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.heightIn(min = 22.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (profile.isKids) {
                HubBadge(
                    text = stringResource(R.string.profile_kids_badge),
                    tint = successColor.copy(alpha = 0.16f),
                    borderTint = successColor.copy(alpha = 0.45f),
                    textColor = successColor
                )
            }
        }
    }
}

/** The "Add Profile" card at the end of the Who's Watching row. */
@Composable
internal fun AddProfileTile(
    isCompact: Boolean = false,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
    onClick: () -> Unit
) {
    val themeMode = LocalHubThemeMode.current
    val palette = hubThemePalette(themeMode)
    var focused by remember { mutableStateOf(false) }
    val cardShape = RoundedCornerShape(24.dp)
    val cardFill = when {
        palette.isLight && focused -> Color(0xFCFFFFFF)
        palette.isLight -> Color(0xDEFFFFFF)
        themeMode == HubThemeMode.PURE_OLED && focused -> Color(0xEB151822)
        themeMode == HubThemeMode.PURE_OLED -> Color(0xBD0D1017)
        focused -> palette.surface.copy(alpha = 0.94f)
        else -> Color(0xB3121620)
    }
    val specularBorder = remember(palette.isLight) {
        if (palette.isLight) {
            Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.15f), Color.Black.copy(alpha = 0.05f)))
        } else {
            Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.07f)))
        }
    }
    val cardWidth = if (isCompact) 156.dp else 184.dp
    val avatarSize = if (isCompact) 96.dp else 120.dp

    Column(
        modifier = modifier
            .width(cardWidth)
            .hubFocus(focused, cardShape)
            .shadow(
                elevation = if (focused) 16.dp else 10.dp,
                shape = cardShape,
                ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.12f else 0.40f),
                spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.16f else 0.48f)
            )
            .clip(cardShape)
            .background(cardFill)
            .then(if (focused) Modifier else Modifier.border(1.2.dp, specularBorder, cardShape))
            .onFocusChanged { state ->
                focused = state.isFocused
                if (state.isFocused) onFocused()
            }
            .clickable(onClick = onClick)
            .padding(horizontal = if (isCompact) 12.dp else 16.dp, vertical = if (isCompact) 16.dp else 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(avatarSize)
                .clip(CircleShape)
                .background(if (focused) palette.focusFill else palette.pillFill)
                .then(if (focused) Modifier else Modifier.border(1.2.dp, palette.borderSubtle, CircleShape)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = stringResource(R.string.profile_add),
                tint = if (focused) palette.focusText else palette.textPrimary,
                modifier = Modifier.size(if (isCompact) 34.dp else 40.dp)
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = stringResource(R.string.profile_add),
            color = if (focused) palette.textPrimary else palette.textSecondary,
            fontSize = if (isCompact) 15.sp else 16.sp,
            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(8.dp))
        Spacer(modifier = Modifier.height(22.dp))
    }
}
