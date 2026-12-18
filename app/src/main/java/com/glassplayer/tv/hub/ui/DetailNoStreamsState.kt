package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.glassplayer.tv.R

/** No streams yet: finish-setup prompt when no Addon Link exists, otherwise the retry sentence and recovery pills. */
@Composable
internal fun DetailNoStreams(
    hasConfiguredAddons: Boolean,
    onRetryStreams: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    onPasteMagnetQr: () -> Unit
) {
    if (!hasConfiguredAddons) {
        // Opens Settings, where Quick Setup (phone QR) lives.
        DetailFinishSetupPrompt(onFinishSetup = onOpenSettings)
        return
    }
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(text = stringResource(R.string.detail_no_streams), color = palette.textMuted, fontSize = HubType.Body)
        DetailStreamRecoveryPills(
            hasConfiguredAddons = true,
            onRetryStreams = onRetryStreams,
            onOpenSettings = onOpenSettings,
            onPasteMagnetQr = onPasteMagnetQr
        )
    }
}

/** Shown when no Addon Link is configured: one plain sentence and one button. */
@Composable
internal fun DetailFinishSetupPrompt(onFinishSetup: (() -> Unit)?, modifier: Modifier = Modifier) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = stringResource(R.string.detail_setup_sentence),
            color = palette.textMuted,
            fontSize = HubType.Body
        )
        if (onFinishSetup != null) {
            HubGlassPill(
                label = stringResource(R.string.detail_setup_button),
                icon = Icons.Rounded.PhoneAndroid,
                horizontalPadding = 14.dp,
                verticalPadding = 8.dp,
                onClick = onFinishSetup
            )
        }
    }
}
