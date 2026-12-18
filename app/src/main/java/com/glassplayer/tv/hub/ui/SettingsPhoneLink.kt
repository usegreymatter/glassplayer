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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Settings -> Phone setup: one plain button that revokes the current phone link and shows a new QR. */
@Composable
internal fun ResetPhoneLinkRow(onReset: () -> Unit, leftSidebarFocus: FocusRequester) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        HubGlassPill(
            label = "Reset phone link",
            icon = Icons.Rounded.Refresh,
            onClick = onReset,
            modifier = Modifier.focusProperties { start = leftSidebarFocus }
        )
        Text(
            text = "Use this if someone else may have your setup link. Old links stop working; scan the new QR code.",
            color = palette.textMuted,
            fontSize = 11.sp
        )
    }
}
