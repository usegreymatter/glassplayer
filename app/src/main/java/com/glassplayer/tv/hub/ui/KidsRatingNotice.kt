package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.focus.SafeFocus

/** Kids only: a neutral line and a retry after a failed age check. It names no title. Never over the player. */
@Composable
internal fun KidsRatingNotice(viewModel: HubViewModel, modifier: Modifier = Modifier) {
    val failed by viewModel.kidsRatings.checkFailed.collectAsState()
    val profile by viewModel.activeProfile.collectAsState()
    val route by viewModel.currentRoute.collectAsState()
    if (!failed || !profile.isKids || route is HubRoute.Player) return
    var focused by remember { mutableStateOf(false) }
    // It floats over a screen the D-pad may never leave, so it takes focus when it appears and hands it back.
    val retryFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { SafeFocus.requestWhenAttached(retryFocus) }
    Row(
        modifier = modifier
            .clip(HubShape.Pill)
            .background(HubTokens.GlassFillFocused)
            .border(HubStroke.Hairline, Color(0x77FFFFFF), HubShape.Pill)
            .padding(horizontal = 22.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = stringResource(R.string.kids_ratings_check_failed), color = Color.White, fontSize = 14.sp)
        Text(
            text = stringResource(R.string.kids_ratings_retry),
            color = if (focused) Color.Black else Color.White,
            fontSize = 14.sp,
            modifier = Modifier
                .clip(HubShape.Pill)
                .focusRequester(retryFocus)
                .onFocusChanged { focused = it.isFocused }
                .background(if (focused) Color.White else Color.Transparent)
                .clickable {
                    focusManager.moveFocus(FocusDirection.Up)
                    viewModel.retryKidsRatings()
                }
                .padding(horizontal = 14.dp, vertical = 4.dp)
        )
    }
}
