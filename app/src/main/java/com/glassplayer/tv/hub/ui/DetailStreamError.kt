package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.RankedStream

/**
 * What a title page says when no source is ready, with the ways out. A viewer who may not order gets no download
 * button and, when there are copies to choose from, is told that a grown-up is needed.
 */
@Composable
internal fun DetailStreamError(
    errorMessage: String,
    hasStreams: Boolean,
    orderable: RankedStream?,
    isOrdering: Boolean,
    hasConfiguredAddons: Boolean,
    onOrder: (RankedStream) -> Unit,
    onRetryStreams: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    onPasteMagnetQr: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val dangerColor = if (palette.isLight) Color(0xFFB91C1C) else HubTokens.AccentDanger
    val noOrder = kidsHides(KidsFeature.TV_ORDER_ADMITTED)
    val canDownloadToCloud = !noOrder && orderable != null && hasConfiguredAddons
    val needsGrownUp = noOrder && hasStreams
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = if (needsGrownUp) {
                stringResource(R.string.detail_kids_needs_grown_up)
            } else if (canDownloadToCloud) {
                stringResource(R.string.detail_cloud_not_ready)
            } else {
                errorMessage
            },
            color = if (canDownloadToCloud || needsGrownUp) palette.textSecondary else dangerColor,
            fontSize = 13.sp,
            lineHeight = 18.sp
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (canDownloadToCloud) {
                HubGlassPill(
                    label = stringResource(if (isOrdering) R.string.detail_cloud_downloading else R.string.detail_cloud_download),
                    icon = Icons.Rounded.CloudDownload,
                    selected = !isOrdering,
                    onClick = {
                        if (!isOrdering && orderable != null) onOrder(orderable)
                    }
                )
            }
            DetailStreamRecoveryPills(
                hasConfiguredAddons = hasConfiguredAddons,
                onRetryStreams = onRetryStreams,
                onOpenSettings = onOpenSettings,
                onPasteMagnetQr = onPasteMagnetQr
            )
        }
    }
}
