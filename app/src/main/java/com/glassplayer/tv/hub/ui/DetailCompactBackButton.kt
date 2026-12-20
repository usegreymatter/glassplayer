package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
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
import androidx.compose.ui.unit.dp

/** Frosted circular Back button for the phone layout of the detail screen (a TV uses the remote's BACK key). */
@Composable
internal fun DetailCompactGlassBackButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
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

    Box(
        modifier = modifier
            .size(44.dp)
            .shadow(
                elevation = if (focused) 12.dp else 8.dp,
                shape = CircleShape,
                ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.12f else 0.38f),
                spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.16f else 0.46f)
            )
            .clip(CircleShape)
            .background(fill)
            .then(
                if (focused) {
                    Modifier.border(HubFocus.OutlineWidth, palette.focusFill, CircleShape)
                } else {
                    Modifier.border(HubStroke.Hairline, specularBorder, CircleShape)
                }
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = androidx.compose.ui.res.stringResource(com.glassplayer.tv.R.string.detail_cd_back),
            tint = contentColor,
            modifier = Modifier.size(19.dp)
        )
    }
}
