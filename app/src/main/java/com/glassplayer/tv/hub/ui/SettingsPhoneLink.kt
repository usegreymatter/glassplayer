package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R

/** Settings -> Phone setup: one plain button that revokes the current phone link and shows a new QR. */
@Composable
internal fun ResetPhoneLinkRow(onReset: () -> Unit, leftSidebarFocus: FocusRequester, focusChain: Modifier = Modifier) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        HubGlassPill(
            label = stringResource(R.string.phone_reset_link),
            icon = Icons.Rounded.Refresh,
            onClick = onReset,
            modifier = Modifier.focusProperties { start = leftSidebarFocus }.then(focusChain).reach("phone_reset_link")
        )
        Text(
            text = stringResource(R.string.phone_reset_link_help),
            color = palette.textMuted,
            fontSize = 11.sp
        )
    }
}
