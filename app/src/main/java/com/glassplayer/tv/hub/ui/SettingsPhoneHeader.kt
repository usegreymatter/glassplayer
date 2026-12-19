package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.focus.SafeFocusTarget
import com.glassplayer.tv.hub.focus.safeFocusTarget

/**
 * The phone-setup pane: a plain scrolling column, header (with the first focus target) first.
 *
 * Deliberately not a lazy list: the pane holds a handful of static items, and a lazy list leaves the ones below the
 * fold uncomposed, so D-pad focus search cannot find them. Every control here is always composed.
 * [content] is told whether the pane is short.
 */
@Composable
internal fun PhonePaneFrame(
    hasLink: Boolean,
    isCompact: Boolean,
    firstFocus: SafeFocusTarget,
    leftSidebarFocus: FocusRequester,
    onOpenLink: () -> Unit,
    onRefreshQr: () -> Unit,
    primaryChain: Modifier = Modifier,
    content: @Composable ColumnScope.(short: Boolean) -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val short = QrFit.shortHeight(maxHeight.value)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(PhonePaneFit.padDp(isCompact, short).dp),
            verticalArrangement = Arrangement.spacedBy(PhonePaneFit.gapDp(isCompact, short).dp)
        ) {
            PhonePaneHeader(hasLink, isCompact, short, firstFocus, leftSidebarFocus, onOpenLink, onRefreshQr, primaryChain)
            content(short)
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun PhonePaneHeader(
    hasLink: Boolean,
    stacked: Boolean,
    oneLineLead: Boolean,
    firstFocus: SafeFocusTarget,
    leftSidebarFocus: FocusRequester,
    onOpenLink: () -> Unit,
    onRefreshQr: () -> Unit,
    primaryChain: Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val titles: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.phone_title),
                color = palette.textPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = stringResource(R.string.phone_lead),
                color = palette.textSecondary,
                fontSize = 13.sp,
                maxLines = if (oneLineLead) 1 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
    val action: @Composable () -> Unit = {
        HubGlassPill(
            label = stringResource(if (hasLink) R.string.phone_open_browser else R.string.phone_refresh_qr),
            icon = if (hasLink) Icons.Rounded.OpenInBrowser else Icons.Rounded.Refresh,
            primary = true,
            onClick = if (hasLink) onOpenLink else onRefreshQr,
            modifier = Modifier
                .safeFocusTarget(firstFocus)
                .focusProperties { start = leftSidebarFocus }
                .then(primaryChain)
                .reach("phone_primary")
        )
    }
    if (stacked) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            titles(Modifier.fillMaxWidth())
            action()
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            titles(Modifier.weight(1f))
            action()
        }
    }
}
