package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.focus.SafeFocus
import com.glassplayer.tv.hub.focus.SafeFocusTarget
import com.glassplayer.tv.hub.focus.safeFocusTarget
import kotlinx.coroutines.launch

/**
 * The phone-setup pane: one scrolling column on every screen size. Title, QR card, then the buttons.
 *
 * Deliberately not a lazy list: the pane holds a handful of static items, and a lazy list leaves the ones below the
 * fold uncomposed, so D-pad focus search cannot find them. Every control here is always composed.
 * [qr] is told whether the pane is short.
 *
 * Nothing above the first button takes focus, so D-pad UP cannot scroll back to the QR card. The column therefore
 * returns to the top when that button is focused, and when [qrKey] changes (a new QR).
 */
@Composable
internal fun PhonePaneFrame(
    hasLink: Boolean,
    isCompact: Boolean,
    firstFocus: SafeFocusTarget,
    onOpenLink: () -> Unit,
    onRefreshQr: () -> Unit,
    qrKey: Any?,
    qr: @Composable (short: Boolean) -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(qrKey) { scroll.animateScrollTo(0) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val short = QrFit.shortHeight(maxHeight.value)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(PhonePaneFit.padDp(isCompact, short).dp),
            verticalArrangement = Arrangement.spacedBy(PhonePaneFit.gapDp(isCompact, short).dp)
        ) {
            PhonePaneHeader(oneLineLead = short)
            qr(short)
            HubGlassPill(
                label = stringResource(if (hasLink) R.string.phone_open_browser else R.string.phone_refresh_qr),
                icon = if (hasLink) Icons.Rounded.OpenInBrowser else Icons.Rounded.Refresh,
                primary = true,
                onClick = if (hasLink) onOpenLink else onRefreshQr,
                modifier = Modifier
                    .safeFocusTarget(firstFocus)
                    .onFocusChanged { if (it.isFocused) scope.launch { scroll.animateScrollTo(0) } }
                    .reach("phone_primary")
            )
            val afterReset: () -> Unit = {
                applyPhoneResetPlan(
                    focus = { SafeFocus.requestNow(firstFocus.requester) },
                    scrollToTop = { scope.launch { scroll.animateScrollTo(0) } }
                )
            }
            CompositionLocalProvider(LocalAfterPhoneReset provides afterReset) { content() }
        }
    }
}

@Composable
private fun PhonePaneHeader(oneLineLead: Boolean) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
