package com.glassplayer.tv.hub.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R

/** The collapsible left icon rail of the Left Rail home layout. */
@Composable
internal fun HomeLeftIconRail(
    activeMediaType: String,
    profileLabel: String,
    isKidsProfile: Boolean,
    homeFocusRequester: FocusRequester,
    onBrowse: () -> Unit,
    onSearch: () -> Unit,
    onVoice: () -> Unit,
    onHome: () -> Unit,
    onMovies: () -> Unit,
    onTv: () -> Unit,
    onLibrary: () -> Unit,
    onSettings: () -> Unit,
    onProfiles: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val canvasColor = palette.canvas
    var railExpanded by remember { mutableStateOf(false) }
    val railWidth by animateDpAsState(
        targetValue = if (railExpanded) 196.dp else 68.dp,
        animationSpec = HubMotion.spec(),
        label = "left_rail_width"
    )

    Box(
        modifier = modifier
            .fillMaxHeight()
            .onFocusChanged { state -> railExpanded = state.hasFocus }
    ) {
        Box(
            modifier = Modifier
                .width(if (railExpanded) 268.dp else 96.dp)
                .fillMaxHeight()
                .background(
                    if (railExpanded) {
                        startToEndGradient(androidx.compose.ui.platform.LocalLayoutDirection.current,
                            0f to canvasColor.copy(alpha = 0.96f),
                            0.68f to canvasColor.copy(alpha = 0.88f),
                            1f to Color.Transparent
                        )
                    } else {
                        startToEndGradient(androidx.compose.ui.platform.LocalLayoutDirection.current,
                            0f to canvasColor.copy(alpha = 0.88f),
                            0.52f to canvasColor.copy(alpha = 0.64f),
                            0.80f to canvasColor.copy(alpha = 0.24f),
                            1f to Color.Transparent
                        )
                    }
                )
        )
        Column(
            modifier = Modifier
                .width(railWidth)
                .fillMaxHeight()
                .padding(horizontal = 10.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = if (railExpanded) Alignment.Start else Alignment.CenterHorizontally
        ) {
            HomeRailNavItem(
                icon = Icons.Rounded.Mic,
                label = stringResource(R.string.home_top_voice),
                selected = false,
                expanded = railExpanded,
                onClick = onVoice, modifier = Modifier.reach("voice")
            )
            HomeRailNavItem(
                icon = Icons.Rounded.Home,
                label = stringResource(R.string.home_nav_home),
                selected = activeMediaType == "all",
                expanded = railExpanded,
                onClick = onHome,
                modifier = Modifier.focusRequester(homeFocusRequester)
            )
            HomeRailNavItem(
                icon = Icons.Rounded.GridView,
                label = stringResource(R.string.browse_nav),
                selected = false,
                expanded = railExpanded,
                onClick = onBrowse, modifier = Modifier.reach("browse")
            )
            HomeRailNavItem(
                icon = Icons.Rounded.Search,
                label = stringResource(R.string.home_top_search),
                selected = false,
                expanded = railExpanded,
                onClick = onSearch, modifier = Modifier.reach("search")
            )
            HomeRailNavItem(
                icon = Icons.Rounded.Movie,
                label = stringResource(R.string.home_nav_movies),
                selected = activeMediaType == "movie",
                expanded = railExpanded,
                onClick = onMovies
            )
            HomeRailNavItem(
                icon = Icons.Rounded.Tv,
                label = stringResource(R.string.home_nav_tv_shows),
                selected = activeMediaType == "tv",
                expanded = railExpanded,
                onClick = onTv
            )
            HomeRailNavItem(
                icon = Icons.Rounded.VideoLibrary,
                label = stringResource(R.string.home_top_library),
                selected = false,
                expanded = railExpanded,
                onClick = onLibrary, modifier = Modifier.reach("library")
            )

            Spacer(modifier = Modifier.weight(1f))

            HomeRailNavItem(
                icon = Icons.Rounded.Settings,
                label = stringResource(R.string.settings_title),
                selected = false,
                expanded = railExpanded,
                onClick = onSettings, modifier = Modifier.reach("settings")
            )
            HomeRailNavItem(
                icon = if (isKidsProfile) Icons.Rounded.ChildCare else Icons.Rounded.Person,
                label = profileLabel,
                selected = false,
                expanded = railExpanded,
                onClick = onProfiles, modifier = Modifier.reach("profile")
            )
        }
    }
}

@Composable
private fun HomeRailNavItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }

    val bg = when {
        focused -> palette.focusFill
        selected -> palette.pillSelectedFill
        else -> Color.Transparent
    }
    val fg = when {
        focused -> palette.focusText
        selected -> palette.textPrimary
        else -> palette.textMuted
    }

    Row(
        modifier = modifier
            .then(if (expanded) Modifier.fillMaxWidth() else Modifier.size(44.dp))
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = if (expanded) 14.dp else 0.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (expanded) Arrangement.spacedBy(12.dp) else Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = fg,
            modifier = Modifier.size(20.dp)
        )
        if (expanded) {
            Text(
                text = label,
                color = fg,
                fontSize = 14.sp,
                fontWeight = if (focused || selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
